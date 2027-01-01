"""Offline tests for the screen evidence gates and reviewed-only library."""
import json
from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch

from PIL import Image
from android_qa import Blocked
from host_cases import host_verdict, screen_verdicts
import screen_typography as typography
import screen_qa as qa
import screen_sequences


class ScreenChecks(unittest.TestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.root = Path(tmp.name)

    def test_functional_text_rejects_empty_swapped_truncated_and_corrupt_regions(self):
        first = dict(id="choice1", text="そのような世界が他に六つ。")
        second = dict(id="choice2", text="そのような世界が他に六う。")
        def result(text, labels=(first,)):
            return qa.functional_text(first, text, text, labels)[0]
        self.assertEqual("WARN", result(second["text"]))
        self.assertEqual("FAIL", result(second["text"], (first, second)))
        for text in ("", "   ", "そのような世界", "そのような世界が他に七つ。",
                     "そのような世界が他に六つ？", "□□□□□□□□□□□□。", "ああああああああああああ。"):
            self.assertEqual("FAIL", result(text))
        for key, source, bad in [("name", first["text"], second["text"]),
                                 ("dialogue", "次の話はここまで。\nはい", "次の話はここまで。"),
                                 ("choice1", "はい", "いい")]:
            self.assertEqual("FAIL", qa.functional_text(dict(id=key, text=source), bad, bad, [])[0])

    def test_draw_evidence_checks_approved_size_face_ink_content_and_bounds(self):
        draw = dict(kind="text", x=2, y=17, width=40, fontPx=14, color="#DADADA",
                    face="FgoStory_td.otf", missingGlyph=False, glyphBox=[2, 4, 42, 18])
        panel = dict(kind="DIALOGUE_BOX", box=[0, 0, 60, 40], color=draw["color"], translationComplete=True)
        def row(t, p=panel):
            return dict(draws=[t], regions=[p])
        ref = typography.geometry(row(draw))
        def issues(t=draw, p=panel):
            return typography.verify(row(t, p), "zh-Hant-mono", ref)
        self.assertFalse(issues())
        for change in (dict(fontPx=15), dict(face="FgoStory.otf"), dict(x=5), dict(color="#000000"),
                       dict(glyphBox=[2, 4, 65, 18]), dict(missingGlyph=True)):
            self.assertTrue(issues(dict(draw, **change)), change)
        self.assertTrue(issues(p=dict(panel, translationComplete=False)))
        jp = dict(draw, face="FgoStory_en.ttf", color=typography.CYAN, fontPx=11, y=32, glyphBox=[2,21,38,32])
        bilingual = dict(regions=[dict(panel, originalComplete=True)], draws=[draw, jp])
        ref = typography.geometry(bilingual)
        self.assertFalse(typography.verify(bilingual, "zh-Hant-bilingual", ref))
        jp["glyphBox"] = [2, 16, 38, 32]
        self.assertIn("overlapping text", typography.verify(bilingual, "zh-Hant-bilingual", ref))

    def test_functional_and_strict_are_independent_of_full_lint_but_not_missing_evidence(self):
        stage = {k: dict(name=k, status="PASS") for k in (*qa.STAGES, "JVM", "Android OCR", "Debug build", "Lint")}
        stage["JVM"].update(tests=[dict(id="T", status="PASS")])
        stage["Screen library"].update(expected=["A"], labels=1, autoLabels=1, semiLabels=1,
                                       variants=1, glossarySha256="hash")
        stage["Detection"].update(frames=[dict(id="A", status="PASS")])
        stage["Sequences"].update(sequences=["A"])
        stage["Desktop OCR"].update(status="INFO", total=1)
        stage["Rendering"].update(total=1, counts=dict(PASS=1), matched=0, strict="FAIL")
        stage["Lint"].update(status="FAIL", executed=True)
        ocr = stage["Android OCR"]
        ocr.update(scanned=1, glossarySha256="hash", strict="FAIL", warned=["A"])
        for m in ("manual", "auto", "semi_auto"):
            ocr[m] = dict(total=1, accepted=1, exact=0, correctedExact=0, strictExact=0, warnings=1)
        run = dict(mode="full", complete=True, expected_tests=["T"], stages=list(stage.values()))
        def result():
            return screen_verdicts(run, [dict(kind="behavior", status="PASS")], False)
        self.assertEqual(("FUNCTIONAL PASS", dict(functional="PASS", strict="FAIL", build="PASS", lint="FAIL")), result())
        stage["Lint"]["executed"] = False
        self.assertEqual("NO-GO", result()[0])
        stage["Lint"]["executed"] = True
        for m in ("manual", "auto", "semi_auto"):
            ocr[m].update(exact=1, correctedExact=1, strictExact=1, warnings=0)
        ocr.update(strict="PASS", warned=[])
        self.assertEqual("FAIL", result()[1]["strict"])
        stage["Rendering"].update(matched=1, strict="PASS")
        self.assertEqual("PASS", result()[1]["strict"])
        stage["Screen library"]["variants"] = 2
        self.assertEqual("HOLD", result()[0])
        stage["Screen library"]["variants"] = 1
        for required in ("Detection", "Android OCR", "Rendering", "Debug build", "JVM"):
            stage[required]["status"] = "FAIL"
            self.assertEqual("NO-GO", result()[0])
            stage[required]["status"] = "PASS"
        run.update(mode="release")
        run["stages"].extend([dict(name="Signed APK", status="PASS"), dict(name="Release baseline", status="PASS")])
        self.assertEqual("NO-GO", result()[0])

    def test_required_set_rejects_wrong_source_and_rendered_inputs(self):
        cases = [dict(id=name, sha256=str(i), count=i, regions=[], scope="choice-count",
                      kind="choice" if i else "negative", source="native-game")
                 for i, name in enumerate(["A", "B", "C", "D", "E", "F", "G"])]
        for c in cases[1:]:
            c.update(scope="annotated", regions=[dict(id=f"choice{n+1}", box=[0, 0, 4, 4],
                     text="A", translations=dict.fromkeys(qa.LANGS, "B"),
                     lines=[dict(text="A", box=[0, 0, 4, 4])]) for n in range(c["count"])])
        locked = {c["id"]: c["sha256"] for c in cases}
        images = {sha: {"width": 2340, "height": 1080} for sha in locked.values()}
        with patch.object(qa, "CORE", set()):
            qa.validate(cases, locked, images)
            with self.assertRaises(Blocked):
                qa.validate(cases[1:], locked, images)
            cases[1]["source"] = "translated-overlay"
            with self.assertRaises(Blocked):
                qa.validate(cases, locked, images)

    def test_detect_must_measure_all_frames_and_keeps_first_failure(self):
        qa.write_json(self.root / "input.json", [dict(id="A", count=2, kind="choice", regions=[])])
        qa.write_json(self.root / "results.json", [])
        with self.assertRaises(Blocked):
            qa.detection(self.root)
        qa.write_json(self.root / "results.json", [dict(id="A", count=0, boxes=[], raw="partial",
                                                        diamond=False, diamondEvidence=False)])
        with self.assertRaises(Blocked):
            qa.detection(self.root)
        wait = dict(result="Waiting", strict=False, evidence=False, fallback=False)
        waiting = dict(ms=1, attempts=[wait])
        qa.write_json(self.root / "android-results.json", [dict(id="A", AUTO=waiting, SEMI_AUTO=waiting)])
        out = qa.detection(self.root)
        self.assertEqual("FAIL", out["status"])
        self.assertEqual("partial", out["frames"][0]["raw"])

    def test_skip_confirmation_warns_only_for_background_dialogue(self):
        case = dict(id="NEG-209", sha256=qa.SKIP_CONFIRMATION_SHA, kind="negative",
                    count=0, scope="choice-count", regions=[])
        ready = dict(result="Ready", strict=True, evidence=True, fallback=False)
        text = dict(name="紅閻魔", dialogue="なるlconfirmation───")
        background = dict(ms=1, attempts=[ready], body=text, source=text)
        waiting = dict(ms=1, attempts=[dict(ready, result="Waiting")])

        def check(auto=background, semi=background, fixture=case, **changes):
            key = fixture["id"]
            row = dict(id=key, count=0, boxes=[], diamond=True, diamondEvidence=True)
            qa.write_json(self.root / "input.json", [fixture])
            qa.write_json(self.root / "results.json", [dict(row, **changes)])
            qa.write_json(self.root / "android-results.json", [dict(id=key, AUTO=auto, SEMI_AUTO=semi)])
            stage = qa.detection(self.root)
            return stage["status"], stage["frames"][0]["status"]

        self.assertEqual(check(), ("PASS", "WARN"))
        self.assertEqual(check(semi=waiting), ("PASS", "WARN"))
        self.assertEqual(check(auto=waiting), ("PASS", "WARN"))
        self.assertEqual(check(waiting, waiting), ("PASS", "PASS"))
        for wrong in (dict(text, choice1="はい"), dict(name="紅閻魔"), dict(dialogue=" ")):
            self.assertEqual(check(auto=dict(background, source=wrong, body=wrong)), ("FAIL", "FAIL"))
        for changes in (dict(count=1, boxes=[[0, 0, 4, 4]]), dict(boxes=[[0, 0, 4, 4]]),
                        dict(diamond=False), dict(error="broken capture")):
            self.assertEqual(check(**changes), ("FAIL", "FAIL"))
        for changes in (dict(id="NEG-TITLE"), dict(sha256="different")):
            self.assertEqual(check(fixture=dict(case, **changes)), ("FAIL", "FAIL"))
        self.assertEqual(check(semi=dict(background, attempts=[dict(ready, fallback=True)])), ("FAIL", "FAIL"))

    def test_schema_five_never_passes_on_desktop_alone(self):
        stages = [dict(name=name, status="PASS") for name in (*qa.STAGES, "JVM")]
        by_name = {s["name"]: s for s in stages}
        by_name["JVM"].update(tests=[dict(status="PASS")])
        by_name["Screen library"].update(expected=["A"], labels=3, autoLabels=2, semiLabels=1)
        by_name["Detection"].update(frames=[dict(id="A")])
        by_name["Sequences"].update(sequences=["A"])
        by_name["Rendering"].update(total=1)
        by_name["Desktop OCR"].update(total=3)
        self.assertEqual("QUICK PASS", host_verdict("quick", stages, [], screens=True))
        def verdict(corrected=False):
            return host_verdict("quick", stages, [], screens=True, android=True, corrected=corrected)
        self.assertEqual("HOLD", verdict())
        by_name["Desktop OCR"].update(status="INFO")
        stages.append(dict(name="Android OCR", status="PASS", scanned=1,
                           manual=dict(total=3, exact=3), auto=dict(total=1, exact=1)))
        self.assertEqual("HOLD", verdict())
        stages[-1].update(auto=dict(total=2, exact=2))
        self.assertEqual("HOLD", verdict())
        stages[-1].update(semi_auto=dict(total=1, exact=1))
        self.assertEqual("QUICK PASS", verdict())
        self.assertEqual("HOLD", verdict(True))
        by_name["Screen library"]["glossarySha256"] = "db"
        stages[-1]["glossarySha256"] = "db"
        for key in ("manual", "auto", "semi_auto"):
            stats = stages[-1][key]
            stats.update(exact=0, correctedExact=0, accepted=stats["total"], warnings=1)
        self.assertEqual("HOLD", verdict())
        self.assertEqual("QUICK PASS", verdict(True))
        stages[-1]["semi_auto"]["accepted"] = 0
        self.assertEqual("HOLD", verdict(True))
        stages[-1]["semi_auto"]["accepted"] = 1
        stages[-1]["glossarySha256"] = "different"
        self.assertEqual("HOLD", verdict(True))
        stages[-1].update(status="FAIL")
        self.assertEqual("NO-GO", verdict())

    def test_loose_marker_requires_real_three_frame_acceptance(self):
        case = dict(kind="dialogue", diamond=True)
        wait = dict(result="Waiting", strict=False, evidence=True, fallback=False)
        ready = dict(wait, result="Ready", fallback=True)
        scan = dict(body={"dialogue": "本文"}, attempts=[wait, wait, ready])
        self.assertEqual([], qa.auto_issues(case, scan))
        for attempts in ([ready], [wait] * 3, [wait, dict(wait, evidence=False), ready],
                         [wait, wait, dict(ready, fallback=False)], [wait, wait, dict(ready, result="Waiting")]):
            self.assertTrue(qa.auto_issues(case, dict(scan, attempts=attempts)))

    def test_auto_requires_exact_choice_set_and_rejects_modal(self):
        case = dict(kind="choice", count=2)
        scan = dict(body=dict(choice1="A", choice2="B"), attempts=[dict(result="Ready")])
        self.assertEqual([], qa.auto_issues(case, scan))
        self.assertTrue(qa.auto_issues(case, scan, "SEMI_AUTO"))
        self.assertEqual([], qa.auto_issues(case, dict(attempts=[dict(result="Waiting")]), "SEMI_AUTO"))
        for body in [dict(choice1="A"), dict(scan["body"], name="C")]:
            self.assertTrue(qa.auto_issues(case, dict(scan, body=body)))
        self.assertTrue(qa.auto_issues(dict(kind="negative"), scan))
        self.assertEqual("waiting", qa.auto_target(dict(kind="dialogue", diamond=False)))

    def test_japanese_tolerances_preserve_meaning(self):
        for a, b in [("本当？！", "本当?!"), ("（４Ｘ）", "(4X)"), ("警告　警告", "警告 警告"),
                     ("──本文──", "───本文───"), ("そう？　次は", "そう?次は")]:
            self.assertEqual("PASS", qa.compare_japanese(a, b, b)[0], (a, b))
        for a, b in [("本当？", "本当!"), ("！", ""), ("！？", "?!"), ("……", "…"),
                     ("───本文───", "本文───"), ("───本文───", "───本文"),
                     ("──！", "!───"), ("六つ", "六う"), ("ぴ", "び"),
                     ("かるであ", "かるであと"), ("A B", "AB"), ("１ ２", "12")]:
            self.assertEqual("FAIL", qa.compare_japanese(a, b, b)[0], (a, b))
        self.assertEqual("WARN", qa.compare_japanese("夜\n月", "夜月", "夜月")[0])
        self.assertEqual("FAIL", qa.compare_japanese("夜\n月", "夜日", "夜日")[0])
        self.assertEqual("FAIL", qa.compare_japanese("六つ", "六つ", "六う")[0])
        name, raw = "Ｕ－オルガマリー", "Uーオルガマリー"
        self.assertEqual("FAIL", qa.compare_japanese(name, raw, raw)[0])
        self.assertEqual("PASS", qa.compare_japanese(name, raw, "U-オルガマリー")[0])

    def test_reviewed_strokes_warn_only_with_matching_context(self):
        for expected, ocr in [
            ("いま、一瞬モニターに──", "いま、ー瞬モニターに───"),
            ("ここからは、アンタ一人で行けるか？", "ここからは、アンター人で行けるか?"),
            ("そのありあまる覇気とポジティブさは──！", "そのありあまる覇気とポジティブさは！───"),
            ("カール大帝共々", "カ一ル大帝共々"),
            ("───『蘭丸・Ｘ』！！！", "一『蘭丸·X』！！！"),
            ("──『題名』", "一『題名』"),
            ("───でも。", "一でも。"),
        ]:
            with self.subTest(expected=expected):
                state, reason = qa.compare_japanese(expected, ocr, ocr)
                self.assertEqual("WARN", state)
                self.assertNotEqual("換行差異", reason)
                self.assertEqual("FAIL", qa.compare_japanese(expected, ocr, ocr + "あ")[0])
        for expected, ocr in [
            ("一人", "ー人"), ("あなた一人", "あなたー人"), ("アンタ一人", "アンター入"),
            ("第一瞬間", "第ー瞬間"), ("一瞬", "ー時"),
            ("カール", "カル"), ("カール", "カー一"), ("カール", "カ一ラ"),
            ("カール大帝", "カ一ル大王"), ("カールカール", "カ一ルカ一ル"),
            ("そうだ──！", "そうだ！"), ("そうだ──！", "そうだ？──"),
            ("そうだ──！次", "そうだ！──次"), ("──『蘭丸』", "『蘭丸』"),
            ("──『蘭丸』", "一『蘭九』"), ("──そうだ", "一そうだ"),
            ("───でも。", "でも。"), ("───でも。", "一でむ。"),
            ("───そうだ。ここが生と死の境界なら───", "そうだ。ここが生と死の境界なら"),
            ("かるであと……？", "かるであ……?"), ("クラーッシュ", "クラッシュ"),
        ]:
            self.assertEqual("FAIL", qa.compare_japanese(expected, ocr, ocr)[0], (expected, ocr))

    def test_manual_and_auto_are_independent_and_require_correction_evidence(self):
        labels = [dict(id="choice1", text="本当？"), dict(id="name", text="甲")]
        case = dict(id="A", kind="choice", count=1, regions=labels)
        dialogue = dict(id="B", kind="dialogue", count=0, regions=[dict(id="dialogue", text="本文")])
        no_diamond = dict(id="C", kind="dialogue", count=0, diamond=False, regions=[dict(id="dialogue", text="未完")])
        qa.write_json(self.root / "input.json", [case, dialogue, no_diamond])
        def scan(result, **text):
            return dict(ms=1, attempts=[dict(result=result)], body=text, source=text, corrected=text.copy())
        row = dict(id="A", AUTO=scan("Ready", choice1="本当?"), SEMI_AUTO=scan("Waiting"),
                   MANUAL=scan("ManualScanResult", choice1="本当？"))
        control = dict(id="B", MANUAL=scan("ManualScanResult", dialogue="本文"),
                       AUTO=scan("Ready", dialogue="本文"), SEMI_AUTO=scan("Ready", dialogue="本文"))
        skipped = dict(id="C", MANUAL=scan("ManualScanResult"),
                       AUTO=scan("Waiting"), SEMI_AUTO=scan("Waiting"))
        def save():
            qa.write_json(self.root / "android-results.json", [row, control, skipped])
        save()
        outcome = qa.android_ocr(self.root)
        self.assertEqual(("PASS", 2, 1), (outcome["status"], outcome["manual"]["exact"], outcome["auto"]["exact"]))
        self.assertEqual(2, outcome["auto"]["accepted"])
        # Strict manual choice scans must not leak background speaker/dialogue.
        row["MANUAL"] = scan("ManualScanResult", choice1="本当？", name="甲")
        save()
        self.assertEqual("FAIL", qa.android_ocr(self.root)["status"])
        row["MANUAL"] = scan("ManualScanResult", choice1="本当？")
        # Strict manual scans must not read dialogue when the continue diamond is absent.
        skipped["MANUAL"] = scan("ManualScanResult", dialogue="未完")
        save()
        self.assertEqual("FAIL", qa.android_ocr(self.root)["status"])
        skipped["MANUAL"] = scan("ManualScanResult")
        row["AUTO"]["corrected"]["choice1"] = "本当！"
        save()
        self.assertEqual("FAIL", qa.android_ocr(self.root)["status"])
        row["AUTO"]["corrected"]["choice1"] = "本当？"
        control["SEMI_AUTO"] = scan("Ready", dialogue="本\n文")
        save()
        outcome = qa.android_ocr(self.root)
        self.assertEqual(("PASS", 2, 1), (outcome["status"], outcome["auto"]["correctedExact"],
                                         outcome["semi_auto"]["warnings"]))
        del control["SEMI_AUTO"]["corrected"]
        save()
        with self.assertRaises(Blocked):
            qa.android_ocr(self.root)
        control["SEMI_AUTO"] = scan("Ready", dialogue="本")
        save()
        self.assertEqual("FAIL", qa.android_ocr(self.root)["status"])
        del row["MANUAL"]
        save()
        with self.assertRaises(Blocked):
            qa.android_ocr(self.root)

    def test_cer_does_not_hide_missing_dashes_or_width(self):
        self.assertEqual(2, qa.distance("──はい", "はい"))
        self.assertEqual(1, qa.distance("？", "?"))
        self.assertEqual(0, qa.distance("夜\n月", "夜\n月"))
        self.assertEqual(1, qa.distance("", "!"))

    def test_no_silent_promotion_and_rgb_diff(self):
        frame = self.root / "renders/1-en-mono.png"
        frame.parent.mkdir()
        gold = self.root / "gold/A/en-mono.png"
        gold.parent.mkdir(parents=True)
        img = Image.new("RGBA", (64, 64), "blue")
        img.save(frame)
        entry = dict(path="renders/1-en-mono.png", draws=[{"kind": "text", "fontPx": 10}])
        def compare():
            return qa.inspect_render(self.root, dict(id="A", size=[64, 64], regions=[]),
                                     entry, "en-mono", img.size, self.root / "gold")
        self.assertEqual("REVIEW", compare()["status"])
        self.assertFalse(gold.exists())
        img.save(gold)
        self.assertEqual("PASS", compare()["status"])
        before = gold.read_bytes()
        img.putpixel((3, 3), (255, 0, 0, 255))
        img.save(frame)
        result = compare()
        self.assertEqual(("FAIL", 1), (result["status"], result["delta"]))
        self.assertTrue((self.root / result["diff"]).is_file())
        self.assertEqual(before, gold.read_bytes())

    def test_dialogue_scaling_ignores_name_and_original_font(self):
        def draw(px):
            return dict(regions=[dict(kind="DIALOGUE_BOX", box=[0, 80, 120, 160], color="white")],
                        draws=[dict(kind="text", color="white", y=51, fontPx=55),
                               dict(kind="text", color="cyan", y=95, fontPx=31),
                               dict(kind="text", color="white", y=115, fontPx=px)])
        variants = {"en-mono": draw(40), "en-mono-small": draw(20), "en-mono-large": draw(40)}
        entries = {k: dict(status="REVIEW", issues=[]) for k in variants}
        case = dict(regions=[dict(id="dialogue")])
        self.assertEqual(2, qa.check_font_scaling(case, variants, entries))
        self.assertEqual("REVIEW", entries["en-mono-small"]["status"])
        self.assertEqual("FAIL", entries["en-mono-large"]["status"])

    def test_all_dimensions_and_modes_must_be_present(self):
        case = dict(size=[2340, 1080], regions=[1], sizes=["SMALL", "LARGE"], resolutions=[[1280, 720]])
        matrix = qa.expected_variants(case)
        self.assertEqual(36, len(matrix))
        self.assertEqual((1280, 720), matrix["zh-Hant-bilingual-large-1280x720"])
        self.assertEqual("BLOCKED", qa.aggregate([]))
        self.assertEqual("PARTIAL", qa.aggregate([dict(status="REVIEW")]))
        self.assertEqual("HOLD", host_verdict("quick", [dict(name="JVM", status="PASS",
                            tests=[dict(status="PASS")])], [], screens=True))

    def test_previous_run_uses_only_same_labels_and_is_not_a_baseline(self):
        from screen_dashboard import comparison
        old, current = self.root / "v-full-1", self.root / "v-full-2"
        cases = [dict(id="A", sha256="a"), dict(id="B", sha256="b")]
        run = dict(schema=4, mode="full", complete=True, head="test", started="1",
                   stages=[dict(name="Detection", frames=[dict(id="A"), dict(id="B")])])
        for folder in [old, current]:
            screens = folder / "screens"
            screens.mkdir(parents=True)
            qa.write_json(screens / "input.json", cases)
            qa.write_json(screens / "ocr.json", [])
            qa.write_json(screens / "visual.json", [dict(key=k+"/en", sha256=folder.name) for k in "AB"])
        qa.write_json(old / "results.json", run)
        cases[1]["sha256"] = "changed"
        prior = comparison(current, dict(run, started="2"), cases)
        self.assertEqual(dict(n=1, changed=["A/en"]), prior["counts"]["PNG"])
        self.assertEqual({}, prior["times"])
        self.assertFalse((current / "baselines").exists())

    def test_sequences_missing_or_duplicate_frame_blocks(self):
        self.assertEqual("BLOCKED", screen_sequences.evaluate(self.root, [], [])[0]["status"])
        (self.root / "sequences").mkdir()
        frame = dict(id="A", order=1, sha256="hash", boxes=[])
        qa.write_json(self.root / "sequences/index.json", [dict(id="test", frames=[frame, frame])])
        self.assertEqual("BLOCKED", screen_sequences.evaluate(self.root, [], [])[0]["status"])


if __name__ == "__main__":
    unittest.main()
