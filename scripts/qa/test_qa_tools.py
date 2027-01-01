"""QA tooling only. Synthetic evidence, temporary files and no external commands."""
from contextlib import redirect_stderr, redirect_stdout
from io import StringIO
import json
import os
from pathlib import Path
import struct
import sys
import tempfile
import analytics_qa
import unittest
from unittest.mock import patch
import xml.etree.ElementTree as ET

from android_qa import Blocked, manifest_check, parse_instrumentation, phone_tests
import app_qa
from app_qa import OPTIONAL_METHODS, ROOT, unit_result
from host_cases import declared_tests, host_cases, host_verdict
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

    def test_android_failure_detail_captures_reason_and_app_frame(self):
        text = (
            result("one", 1)
            + "INSTRUMENTATION_STATUS: class=example.Fixture\n"
            + "INSTRUMENTATION_STATUS: test=one\n"
            + "INSTRUMENTATION_STATUS: numtests=1\n"
            + "INSTRUMENTATION_STATUS: stack=java.lang.AssertionError: Failed: assertIsDisplayed.\n"
            + "Reason: Expected 'isDisplayed' to be true\n"
            + "\tat androidx.compose.ui.test.AssertionsKt.assert(Assertions.kt:287)\n"
            + "\tat com.fgogotran.ui.SettingsWorkflowUiTest.shortArc(SettingsWorkflowUiTest.kt:419)\n"
            + "INSTRUMENTATION_STATUS_CODE: -2\n"
            + "INSTRUMENTATION_CODE: -1\n"
        )
        status, tests = parse_instrumentation(text, 0, {"example.Fixture#one"})
        self.assertEqual("FAIL", status)
        detail = tests[0].get("detail", "")
        self.assertIn("AssertionError: Failed: assertIsDisplayed.", detail)
        self.assertIn("Reason: Expected 'isDisplayed' to be true", detail)
        self.assertIn("SettingsWorkflowUiTest.kt:419", detail)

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
        self.assertEqual("BLOCKED", unit_result(self.folder, path.stat().st_mtime_ns + 1, 0)["status"])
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

    def test_case_map_resolves_exact_kotlin_and_java_methods(self):
        folder = ROOT / "doc/qa"
        methods = declared_tests(ROOT)
        self.assertTrue(set(OPTIONAL_METHODS) <= methods.keys())
        cases = host_cases(folder, methods, read_cases(folder))
        self.assertEqual(len(cases), 69)
        self.assertIn("AppThemeModeTest#systemModeTracksBothPhoneThemes", methods)
        self.assertIn("ResponseTimingTest#disabledHiddenAndFailedProbesLeaveNoSamples", methods)
        selected = {name for case in cases for name in case["tests"]}
        self.assertTrue(selected.isdisjoint(methods[key] for key in OPTIONAL_METHODS))
        for method in ("bilingualRowsStayVisible", "lateReplyCannotReplaceCurrentRows",
                       "apiReplayRejectsInvalidRepliesAndRecovers"):
            self.assertTrue(any(name.endswith("#"+method) for name in selected))
        with self.assertRaisesRegex(ValueError, "references missing"):
            host_cases(folder, {}, read_cases(folder))
        with self.assertRaisesRegex(ValueError, "complete case catalog"):
            host_cases(folder, methods, read_cases(folder)[:-1])

    def test_prompt_replay_has_portable_inputs(self):
        inputs = ROOT / "app/src/test/resources/qa/general-prompt-cases.json"
        data = json.loads(inputs.read_text(encoding="utf-8"))
        self.assertEqual(data["targets"], ["zh-Hans", "zh-Hant", "en"])
        self.assertEqual(len({c["id"] for c in data["cases"]}), len(data["cases"]))
        self.assertTrue(all(c["checks"] and (c.get("source") or c.get("rows")) for c in data["cases"]))
        self.assertTrue({"name", "choices", "dialogue_rows", "summon", "dialogue"} <=
                        {c["mode"] for c in data["cases"]})

    def test_cli_rejects_device_flags_and_preview_has_no_side_effects(self):
        with patch.object(sys, "argv", ["qa", "--mode", "full"]), redirect_stdout(StringIO()):
            self.assertEqual(app_qa.main(), 0)
        for flag in (["--install-debug"], ["--device-serial", "fixture"]):
            with patch.object(sys, "argv", ["qa", "--mode", "full"] + flag), redirect_stderr(StringIO()):
                with self.assertRaises(SystemExit):
                    app_qa.arguments()

    def test_cold_gradle_cache_cannot_trigger_network_bootstrap(self):
        with patch.dict(os.environ, {"GRADLE_USER_HOME": str(self.folder)}):
            with self.assertRaises(Blocked):
                app_qa.cached_gradle()

    def test_qa_gradle_flags_and_dependency_failure(self):
        with patch.dict(os.environ), patch.object(app_qa, "local_jdk", return_value=self.folder), \
                patch.object(app_qa, "cached_gradle", return_value="mock-gradle"), \
                patch.object(app_qa, "command", return_value=(1, "QA missing local Robolectric runtime")) as call:
            with self.assertRaisesRegex(Blocked, "Robolectric"):
                app_qa.gradle(":app:testDebugUnitTest")
            argv = call.call_args.args[0]
            self.assertEqual(argv[0], "mock-gradle")
            self.assertIn("--offline", argv)
            self.assertIn("-Pandroid.builder.sdkDownload=false", argv)
            self.assertIn("-Porg.gradle.java.installations.auto-download=false", argv)
            self.assertEqual(argv[argv.index("--init-script")+1], str(ROOT / "scripts/qa/host.init.gradle"))

    def test_missing_or_duplicate_test(self):
        path = self.folder / "TEST-sample.xml"
        entry = '<testcase classname="com.example.Mock" name="a" time="0.123"/>'
        path.write_text("<testsuite>" + entry + "</testsuite>")
        partial = unit_result(self.folder, 0, 0, ["com.example.Mock#a", "com.example.Mock#b"])
        self.assertEqual("BLOCKED", partial["status"])
        self.assertEqual("NOT RUN", partial["tests"][-1]["status"])
        path.write_text("<testsuite>" + entry * 2 + "</testsuite>")
        with self.assertRaisesRegex(ValueError, "Duplicate"):
            unit_result(self.folder, 0, 0)

    def test_lint_blocks_all_errors_and_fatals_without_exceptions(self):
        path = self.folder / "lint-results-debug.xml"
        self.assertEqual("BLOCKED", app_qa.lint_result(path, 0, "full")["status"])
        self.assertEqual("FAIL", app_qa.lint_result(path, 1, "full")["status"])
        path.write_text("<unrelated/>")
        with self.assertRaises(ValueError):
            app_qa.lint_result(path, 0, "full")

        issues = ET.Element("issues")
        ET.SubElement(issues, "issue", id="UnusedResources", severity="Warning")
        ET.ElementTree(issues).write(path)
        clean = app_qa.lint_result(path, 0, "full")
        self.assertEqual("PASS", clean["status"])
        self.assertEqual([], clean["errors"])
        self.assertEqual(1, clean["warnings"])
        self.assertTrue(clean["executed"])
        self.assertEqual("FAIL", app_qa.lint_result(path, 1, "full")["status"])

        for severity in ("Error", "Fatal"):
            issues = ET.Element("issues")
            issue = ET.SubElement(issues, "issue", id="WrongCall", severity=severity,
                                  errorLine1="        super.onDraw(canvas)")
            ET.SubElement(issue, "location",
                          file=str(ROOT / "app/src/main/java/com/fgogotran/overlay/DialoguePlaybackView.kt"),
                          line="203", column="13")
            ET.ElementTree(issues).write(path)
            result = app_qa.lint_result(path, 0, "full")
            self.assertEqual("FAIL", result["status"])
            self.assertEqual(["WrongCall"], result["errors"])
            self.assertEqual([dict(id="WrongCall",
                                   file="app/src/main/java/com/fgogotran/overlay/DialoguePlaybackView.kt",
                                   line="203", severity=severity, allowed=False)], result["findings"])
            self.assertNotIn(str(ROOT), json.dumps(result, ensure_ascii=False))

    def test_analytics_requires_both_node_stages(self):
        self.assertTrue(analytics_qa.required("quick", "analytics"))
        self.assertFalse(analytics_qa.required("quick", "core"))
        stages = [dict(name=name, status="PASS", tests=[dict(status="PASS")])
                  for name in ("JVM", "Node app-events", "Node analytics-report")]
        self.assertEqual("QUICK PASS", host_verdict("quick", stages, [], analytics=True))
        self.assertEqual("HOLD", host_verdict("quick", stages[:2], [], analytics=True))
        stages[1]["tests"] = []
        self.assertEqual("HOLD", host_verdict("quick", stages, [], analytics=True))
        stages[1]["tests"] = [dict(status="FAIL")]
        self.assertEqual("NO-GO", host_verdict("quick", stages, [], analytics=True))

    @patch("app_qa.screen_qa.execute")
    def test_full_executes_native_suite_once_and_supplements_it_on_host(self, native):
        calls = []
        run = {"stages": [], "expected_tests": ["mock.C#x"]}
        def mock_gradle(*tasks):
            calls.append(tasks[0])
            self.assertEqual(os.environ.get("FGO_HOST_QA"), "1")
            self.assertNotIn("FGO_TRANSLATION_EVAL_RESPONSES", os.environ)
            if tasks[0] == ":app:testDebugUnitTest":
                path = self.folder / "test-results/testDebugUnitTest/TEST-fake.xml"
                path.parent.mkdir(parents=True)
                path.write_text('<testsuite><testcase classname="mock.C" name="x"/></testsuite>')
                os.utime(path, (2_000_000_000, 2_000_000_000))
            elif tasks[0] == ":app:lintDebug":
                self.assertEqual(tasks[1:], ("-PfgoFullLintRun=" + self.folder.name,))
                path = self.folder / "lint-results-debug.xml"
                path.write_text('<issues/>')
            return 0
        with patch.dict(os.environ, {"FGO_TRANSLATION_EVAL_RESPONSES": "unused"}), \
                patch.object(app_qa, "APP", self.folder), patch.object(app_qa, "gradle", mock_gradle), \
                redirect_stdout(StringIO()):
            app_qa.run_checks(run, self.folder)
        self.assertEqual(calls, [":app:testDebugUnitTest", ":app:lintDebug"])
        self.assertEqual(["PASS"]*2, [stage["status"] for stage in run["stages"]])
        native.assert_called_once()

    def test_no_legacy_or_device_selectors(self):
        for args in (["--mode", "release"], ["--mode", "quick"], ["--area", "ocr"]):
            with patch.object(sys, "argv", ["qa", *args]), redirect_stderr(StringIO()):
                with self.assertRaises(SystemExit):
                    app_qa.arguments()

    def test_host_gates_and_refresh_ignore_manual_overrides(self):
        folder = ROOT / "doc/qa"
        methods = declared_tests(ROOT)
        cases = host_cases(folder, methods, read_cases(folder))
        tests = [dict(id=value, status="SKIPPED" if key in OPTIONAL_METHODS else "PASS",
                      optional=key in OPTIONAL_METHODS) for key, value in methods.items()]
        stages = [dict(name=n, status="PASS", detail="synthetic") for n in NAMES[:3]]
        stages[0]["tests"] = tests
        run = dict(schema=2, mode="full", version="fixture", head="fake", started="t0", complete=True,
                   dirty=[], changed=[], cases=cases, baseline="", stages=stages,
                   expected_tests=sorted(methods.values()))
        def refresh():
            write_json(self.folder / "run.json", run)
            return render(self.folder)

        self.assertEqual(refresh(), "FULL PASS")
        stages[2]["findings"] = [dict(id="WrongCall", severity="Error", allowed=True,
                                      file="sample.kt", line="220")]
        self.assertEqual(refresh(), "FULL PASS")
        report = (self.folder / "REPORT.md").read_text(encoding="utf-8")
        self.assertIn("⚠ 既有例外 · Error · WrongCall · `sample.kt:220`", report)
        self.assertIn("release 仍會攔截", report)
        del stages[2]["findings"]
        checks = json.loads((self.folder / "results.json").read_text(encoding="utf-8"))["cases"]
        self.assertTrue(all(c["status"] == "NOT RUN" for c in checks if c["kind"] in ("artifact", "external")))
        self.assertEqual(host_verdict("quick", stages[:1], []), "QUICK PASS")
        self.assertEqual(host_verdict("full", stages, []), "HOLD")
        self.assertEqual(host_verdict("full", stages[:-1], checks), "HOLD")
        missing = tests.pop()
        self.assertEqual(refresh(), "HOLD")
        tests.append(missing)
        replay = next(t for t in tests if t["id"].endswith("#lateReplyCannotReplaceCurrentRows"))
        for status, decision in (("SKIPPED", "HOLD"), ("FAIL", "NO-GO")):
            replay["status"] = status
            self.assertEqual(refresh(), decision)
            (self.folder / "checks.tsv").write_text("PASS")
            self.assertEqual(render(self.folder), decision)
        replay["status"] = "PASS"
        run["mode"] = "release"
        self.assertEqual(refresh(), "HOLD")
        stages.extend(dict(name=n, status="PASS", detail="synthetic") for n in NAMES[-2:])
        self.assertEqual(refresh(), "RELEASE CHECK PASS")
        stages[-1]["status"] = "BLOCKED"
        self.assertEqual(refresh(), "HOLD")
        run["complete"] = False
        self.assertEqual(refresh(), "INCOMPLETE")


if __name__ == "__main__":
    unittest.main()
