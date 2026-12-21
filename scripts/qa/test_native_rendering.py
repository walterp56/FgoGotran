"""Native replay evidence contracts using only temporary local fixtures."""
import json
from pathlib import Path
import shutil
import tempfile
import unittest

from PIL import Image

import screen_dashboard
import screen_qa as qa
import screen_typography as typography


class NativeRenderChecks(unittest.TestCase):
    def setUp(self):
        directory = tempfile.TemporaryDirectory()
        self.addCleanup(directory.cleanup)
        root = Path(directory.name)
        self.library, self.screen = root / "library", root / "run/screens"
        self.renders = self.screen / "renders"
        self.renders.mkdir(parents=True)
        (self.library / "cases").mkdir(parents=True)
        (self.screen / "display").mkdir()
        self.case = dict(id="A", kind="choice", count=1, size=[200, 100],
                         image="source.png", regions=[dict(id="choice1", color="#DADADA")])
        self.jpg = self.screen / "display/A.jpg"
        Image.new("RGB", (200, 100), "navy").save(self.jpg)
        self.views = []
        qa.write_json(self.screen / "input.json", [self.case])
        for name, size in qa.expected_variants(self.case).items():
            locale = next(k for k in typography.FONTS if name.startswith(k + "-"))
            variant = "renders/0-" + name + ".png"
            image = Image.new("RGBA", size)
            panel = dict(kind="CHOICE_BUTTON", color="#DADADA", box=[10, 10, 190, 90],
                         translationComplete=True, originalComplete=True,
                         ink=dict(pixels=400, bounds=[20, 20, 40, 40], cyan=400, originalBounds=[20, 50, 40, 70]))
            def line(language, start, color):
                box = [20, start, 40, start + 20]
                image.paste(color, box)
                return dict(x=20, y=start+20, width=20, fontPx=20, kind="text",
                            face=typography.FONTS[language], missingGlyph=False, color=color, glyphBox=box)
            draws = [line(locale, 20, panel["color"])]
            if "bilingual" in name:
                draws.append(line("en", 50, typography.CYAN))
            image.save(self.screen / variant)
            self.views.append(dict(path=variant, variant=name, draws=draws, regions=[panel],
                                   width=size[0], height=size[1], renderMs=1))

    def check(self):
        qa.write_json(self.screen / "results.json", [dict(id="A", renders=self.views)])
        return qa.rendering(self.screen, self.library, native=True)

    def approved_images(self, native):
        destination = self.library / "baselines"
        if native:
            destination /= "android"
        destination /= "A"
        destination.mkdir(parents=True)
        for row in self.views:
            shutil.copyfile(self.screen / row["path"], destination / (row["variant"] + ".png"))

    def test_no_cross_platform_baseline_or_self_approval(self):
        self.approved_images(native=False)
        stage = self.check()
        self.assertEqual(("PASS", "PARTIAL", 6, 0),
                         (stage["status"], stage["strict"], stage["pending"], stage["matched"]))
        self.assertFalse((self.library / "baselines/android").exists())
        self.assertFalse((self.library / "cases/typography-android.json").exists())
        self.assertTrue(all(v["strict"] == "REVIEW" for v in qa.read(self.screen / "visual.json")))

    def test_reference_requires_verified_metrics_and_matching_pixels(self):
        self.approved_images(native=True)
        self.assertEqual("BLOCKED", self.check()["strict"])
        typography.index_approved(self.screen, self.library, native=True)
        self.assertEqual("PASS", self.check()["strict"])
        before = self.screen / self.views[0]["path"]
        with Image.open(before) as image:
            changed = image.copy()
        changed.putpixel((25, 29), (200, 207, 207, 255))
        changed.save(before)
        stage = self.check()
        self.assertEqual(("PASS", "FAIL", 5), (stage["status"], stage["strict"], stage["matched"]))

    def test_bad_draws_fail_even_without_any_reference(self):
        self.views[0]["draws"][0]["face"] = "system"
        self.views[1]["regions"][0]["originalComplete"] = False
        self.views[2]["draws"][0]["missingGlyph"] = True
        self.views[3]["draws"][1]["glyphBox"] = [20, 20, 40, 40]
        self.views[4]["regions"][0]["ink"]["pixels"] = 0
        self.views[5]["regions"][0]["translationComplete"] = False
        self.assertEqual({"FAIL": 6}, self.check()["counts"])

    def test_display_jpeg_is_required_and_must_match_geometry(self):
        self.jpg.unlink()
        self.assertEqual("FAIL", self.check()["status"])
        Image.new("RGB", (10, 10)).save(self.jpg)
        self.assertEqual("FAIL", self.check()["status"])

    def test_native_dashboard_uses_android_and_display_only(self):
        stage = self.check()
        qa.write_json(self.screen / "ocr.json", [dict(case="A", actual="unused-desktop-value")])
        qa.write_json(self.screen / "android-ocr.json", [dict(case="A", mode="MANUAL", actual="Android")])
        run = dict(schema=8, started="1", mode="full", stages=[dict(stage, name="Rendering")],
                   decision="FUNCTIONAL PASS", head="abc", version="1", cases=[])
        screen_dashboard.dashboard(self.screen.parent, run)
        html = (self.screen.parent / "index.html").read_text(encoding="utf-8")
        payload = json.JSONDecoder().raw_decode(html.split("const data=", 1)[1])[0]
        card = payload["cases"][0]
        self.assertTrue(payload["native"])
        self.assertEqual(([], "Android", "screens/display/A.jpg"),
                         (card["ocr"], card["android"][0]["actual"], card["display"]))


if __name__ == "__main__":
    unittest.main()
