"""Data-only checks for QA helpers. No driver, APK, host commands or attached device."""
from pathlib import Path
import struct
import tempfile
import unittest
from unittest.mock import patch

from android_qa import Blocked, manifest_check, parse_instrumentation, phone_tests
from app_qa import ROOT, unit_result
from qa_report import create_inputs, paired_times, read_cases, read_checks, render, verdict, visual_pairs, write_json

NAMES = ["JVM", "Debug build", "Lint", "Android instrumentation", "Signed APK", "Release baseline"]


def result(name, code):
    return f"""INSTRUMENTATION_STATUS: class=example.Fixture
INSTRUMENTATION_STATUS: numtests=1
INSTRUMENTATION_STATUS: test={name}
INSTRUMENTATION_STATUS_CODE: {code}
"""


class TestHelpers(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.folder = Path(temp.name)
        guard = patch("subprocess.run", side_effect=AssertionError("External tool invocation forbidden"))
        guard.start()
        self.addCleanup(guard.stop)

    def test_catalog_and_phone_source_schema(self):
        cases = read_cases(ROOT / "doc/qa")
        self.assertTrue({"REG-01", "MOD-01", "SYS-01", "REL-03"} <= {c["id"] for c in cases})
        self.assertTrue(all(c["steps"] and c["expected"] for c in cases))
        methods = phone_tests(ROOT)
        self.assertTrue(any("DialoguePlaybackRenderTest#" in m for m in methods))
        self.assertFalse(any("TranslationPreferencesUiTest" in m or "TraditionalGlossary" in m for m in methods))

    def test_android_status_codes_and_counts(self):
        names = {"example.Fixture#one"}
        for code, status in [(0, "PASS"), (-1, "FAIL"), (-2, "FAIL"), (-3, "PARTIAL"), (-4, "PARTIAL")]:
            text = result("one", 1) + result("one", code) + "INSTRUMENTATION_CODE: -1\n"
            actual, tests = parse_instrumentation(text.replace("\n", "\r\n"), 0, names)
            self.assertEqual(actual, status)
            self.assertEqual(tests[0]["status"], "SKIPPED" if status == "PARTIAL" else status)

    def test_zero_stale_partial_and_aborted_device_output_fail(self):
        done = result("one", 0)
        end = "INSTRUMENTATION_CODE: -1\n"
        for text in ["", end, done, done + done + end, done + "FAILURES!!!\n" + end,
                     done.replace("numtests=1", "numtests=2") + end, result("two", 0) + end]:
            self.assertEqual("FAIL", parse_instrumentation(text, 0, {"example.Fixture#one"})[0])

    def test_debug_and_release_manifest_guards(self):
        sample = """<manifest xmlns:android="http://schemas.android.com/apk/res/android"
            package="com.fgogotran" android:versionName="1.0" android:versionCode="9">
            <application android:debuggable="true"><meta-data
             android:name="com.fgogotran.AWS_USAGE_ANALYTICS_ENABLED"
             android:value="false" /></application></manifest>"""
        manifest_check(sample, "debug", "1.0", 9)
        with self.assertRaises(Blocked):
            manifest_check(sample.replace("false", "true"), "debug", "1.0", 9)
        with self.assertRaises(ValueError):
            manifest_check(sample, "debug", "2.0", 9)
        release = sample.replace('android:debuggable="true"', "")
        with self.assertRaises(Blocked):
            manifest_check(release, "release", "1.0", 9)
        manifest_check(release.replace("false", "true"), "release", "1.0", 9)

    def test_optional_early_return_and_stale_junit(self):
        path = self.folder / "TEST-sample.xml"
        body = """<testsuite><testcase classname="example.Fake" name="a"/>
            <testcase classname="example.AtlasStoryPromptEvaluationTest"
            name="exportExactGeneralWireRequestsWhenFixtureIsExplicitlyProvided"/></testsuite>"""
        path.write_text(body)
        self.assertEqual(["PASS", "SKIPPED"], [x["status"] for x in unit_result(self.folder, 0, 0)["tests"]])
        self.assertEqual("FAIL", unit_result(self.folder, path.stat().st_mtime_ns + 1, 0)["status"])
        path.write_text(body.replace('name="a"/>', 'name="a"><failure/></testcase>'))
        self.assertEqual("FAIL", unit_result(self.folder, 0, 0)["status"])

    def test_gate_needs_both_machine_and_observed_evidence(self):
        stages = [dict(name=n, status="PASS") for n in NAMES]
        case = dict(id="A-01", priority="P0", scope="release", status="PASS")
        self.assertEqual(verdict("release", stages, [case]), "GO")
        self.assertEqual(verdict("release", stages, [dict(case, scope="full")]), "HOLD")
        self.assertEqual(verdict("release", stages[:-1], [case]), "HOLD")
        self.assertEqual(verdict("release", stages, [dict(case, status="NOT RUN")]), "HOLD")
        self.assertEqual(verdict("release", stages, [dict(case, priority="P1", status="FAIL")]), "NO-GO")
        self.assertEqual(verdict("release", stages, [dict(case, priority="P1", status="BLOCKED")]), "CONDITIONAL")
        self.assertEqual(verdict("full", stages, [case, dict(case, scope="optional", status="NOT RUN")]), "FULL PASS")
        self.assertEqual(verdict("quick", stages[:1], []), "QUICK PASS")

    def test_missing_or_forged_checks_do_not_pass(self):
        cases = [dict(id="TEST-01")]
        create_inputs(self.folder, cases)
        path = self.folder / "checks.tsv"
        data = path.read_text()
        for value in [data.replace("NOT RUN", "PASS"), data.replace("TEST-01", "BAD-01"),
                      data + data.splitlines()[1], data.splitlines()[0]]:
            path.write_text(value)
            with self.assertRaises(ValueError):
                read_checks(self.folder, cases)

    def test_paired_perf_and_p95(self):
        create_inputs(self.folder, [])
        path = self.folder / "timings.csv"
        rows = [f"fixture,offline,{i},ocr,100,{i+100}\n" for i in range(20)]
        with path.open("a") as f:
            f.writelines(rows[:19])
        self.assertNotIn("candidate_p95", paired_times(path)[0])
        with path.open("a") as f:
            f.write(rows[19])
        stats = paired_times(path)[0]
        self.assertEqual((stats["candidate_p95"], stats["median_delta"]), (118.0, 9.5))
        with path.open("a") as f:
            f.write(rows[0])
        with self.assertRaises(ValueError):
            paired_times(path)

    def test_size_mismatch_is_visible(self):
        create_inputs(self.folder, [])
        for which, width in (("base", 32), ("current", 64)):
            path = self.folder / "screenshots" / f"sample.{which}.png"
            path.write_bytes(b"\x89PNG\r\n\x1a\n" + struct.pack(">I4sII", 13, b"IHDR", width, 32))
        self.assertEqual("size mismatch", visual_pairs(self.folder)["sample"])

    def test_cannot_pass_latency_with_no_pairs(self):
        cases = [dict(id="PERF-01", priority="P1", scope="full", title="Timing")]
        create_inputs(self.folder, cases)
        write_json(self.folder / "run.json", dict(cases=cases))
        checks = self.folder / "checks.tsv"
        checks.write_text(checks.read_text().replace("NOT RUN\t\t", "PASS\tfast\tno-data"))
        with self.assertRaisesRegex(ValueError, "paired timings"):
            render(self.folder)

    def test_synthetic_report_only(self):
        cases = [dict(id="A-01", priority="P0", scope="full", title="Sample")]
        create_inputs(self.folder, cases)
        fixture = dict(mode="full", version="fixture", head="fake", started="t0", complete=True,
                       dirty=[], changed=[], cases=cases, baseline="",
                       stages=[dict(name=n, status="PASS", detail="fake") for n in NAMES[:4]])
        write_json(self.folder / "run.json", fixture)
        self.assertEqual("HOLD", render(self.folder))
        checks = self.folder / "checks.tsv"
        checks.write_text(checks.read_text().replace("NOT RUN\t\t", "PASS\tObserved\tcase-01"))
        self.assertEqual("FULL PASS", render(self.folder))
        fixture["complete"] = False
        write_json(self.folder / "run.json", fixture)
        self.assertEqual("INCOMPLETE", render(self.folder))
        self.assertIn("INCOMPLETE", (self.folder / "REPORT.md").read_text(encoding="utf-8"))


if __name__ == "__main__":
    unittest.main()
