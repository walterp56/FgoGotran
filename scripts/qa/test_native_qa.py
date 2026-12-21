"""Fail-closed native QA orchestration contracts. No SDK or device access."""
import io
from pathlib import Path
import tarfile
import tempfile
import unittest

from android_qa import Blocked
from host_cases import screen_verdicts
import native_qa as qa
from screen_qa import SKIP_CONFIRMATION_SHA


class NativeRunnerTest(unittest.TestCase):
    def test_android_tests_include_all_feature_suites(self):
        tests = qa.expected_tests()
        suites = {s.split("#")[0].split(".")[-1] for s in tests}
        self.assertTrue({"SettingsWorkflowUiTest", "HomeScreenUiTest", "TranslationPreferencesUiTest",
                         "DialoguePlaybackPreviewTest", "TraditionalGlossaryIntegrationTest",
                         "ChoiceExitDeviceRenderTest", "GlossaryOcrDeviceTest",
                         "DialoguePlaybackRenderTest"} <= suites)
        self.assertNotIn(qa.REPLAY + "#replay", tests)

    def test_android_tar_root_and_only_known_regular_files(self):
        def bundle(name, kind=tarfile.REGTYPE):
            data = io.BytesIO()
            with tarfile.open(fileobj=data, mode="w") as archive:
                for directory in (".", "./display", "./renders"):
                    item = tarfile.TarInfo(directory)
                    item.type = tarfile.DIRTYPE
                    archive.addfile(item)
                item = tarfile.TarInfo(name)
                item.type = kind
                item.size = 2
                archive.addfile(item, io.BytesIO(b"[]"))
            return data.getvalue()
        with tempfile.TemporaryDirectory() as work:
            folder = Path(work)
            qa.extract(bundle("./results.json"), folder)
            self.assertEqual((folder / "results.json").read_bytes(), b"[]")
            with self.assertRaises(FileExistsError):
                qa.extract(bundle("./results.json"), folder)
            for path in ("../results.json", "input.json", "./renders/../results.json", "unexpected"):
                with self.assertRaises(Blocked):
                    qa.extract(bundle(path), folder)
            with self.assertRaises(Blocked):
                qa.extract(bundle("./display/a.jpg", tarfile.SYMTYPE), folder)

    def test_coverage_requires_native_results_and_an_exact_test_inventory(self):
        stages = {k: dict(name=k, status="PASS") for k in (
            "Screen library", "Detection", "Android OCR", "Sequences", "Rendering",
            "Debug build", "JVM", "Lint", "Emulator", "Android UI", "Android replay")}
        stages["Screen library"].update(expected=["A"], labels=1, autoLabels=1,
                                        semiLabels=1, glossarySha256="db", variants=1)
        stages["Detection"].update(frames=[dict(id="A", status="PASS")])
        stages["Sequences"].update(sequences=["sequence"])
        stages["Rendering"].update(total=1, counts={"PASS": 1}, pending=1, strict="PARTIAL")
        stages["Android OCR"].update(scanned=1, glossarySha256="db", strict="PASS")
        for mode in ("auto", "semi_auto", "manual"):
            stages["Android OCR"][mode] = dict(total=1, accepted=1, exact=1, correctedExact=1,
                                               strictExact=1, warnings=0)
        for stage, name in (("JVM", "host"), ("Android UI", "ui"), ("Android replay", qa.REPLAY + "#replay")):
            stages[stage].update(tests=[dict(id=name, status="PASS")])
        run = dict(schema=8, mode="full", complete=True, expected_tests=["host"],
                   expected_android=["ui"], stages=list(stages.values()))

        def result():
            return screen_verdicts(run, [dict(kind="behavior", status="PASS")], False)
        self.assertEqual(result()[0], "FUNCTIONAL PASS")
        self.assertEqual(result()[1]["strict"], "HOLD")
        stages["Screen library"]["expected"] = ["NEG-209"]
        frame = stages["Detection"]["frames"][0]
        frame.update(id="NEG-209", status="WARN", sha256=SKIP_CONFIRMATION_SHA, expected=0, actual=0, boxes=[])
        self.assertEqual(result()[0], "FUNCTIONAL PASS")
        self.assertEqual(result()[1]["strict"], "FAIL")
        frame["actual"] = 1
        self.assertEqual(result()[0], "HOLD")
        frame.update(actual=0, status="PASS")
        for stage in ("Android UI", "Android replay", "Emulator"):
            run["stages"].remove(stages[stage])
            self.assertEqual(result()[0], "HOLD")
            run["stages"].append(stages[stage])
        stages["Android UI"]["tests"][0]["status"] = "SKIPPED"
        self.assertEqual(result()[0], "HOLD")
        stages["Android UI"]["status"] = "FAIL"
        self.assertEqual(result()[0], "NO-GO")


if __name__ == "__main__":
    unittest.main()
