"""Synthetic, local-only tests for the screenshot library importer."""
import json
from pathlib import Path
import tempfile
import unittest

try:
    from PIL import Image
except ImportError:
    Image = None
else:
    import screen_library as library


@unittest.skipIf(Image is None, "Screen library requires Pillow")
class ScreenLibraryTest(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.root = Path(temp.name)
        self.data = self.root / "real_fgo_screens"
        self.downloads = self.root / "Downloads"
        self.downloads.mkdir()
        self.inbox = self.data / "inbox"
        self.inbox.mkdir(parents=True)

    def refresh(self, discover=False):
        return library.refresh(self.data, discover, self.downloads, self.root)

    def test_discovery_matches_only_game_captures_in_downloads(self):
        shot = self.downloads / "Screenshot_20261220_111111_FateGO.jpg"
        Image.new("RGB", (960, 540), "navy").save(shot)
        other = self.downloads / "private-folder"
        other.mkdir()
        (other / shot.name).write_bytes(shot.read_bytes())
        (other / "Screenshot_20261220_111111_FateGO (1).jpg").write_bytes(shot.read_bytes())
        for name in ("holiday.jpg", "Screenshot_20261220_111111_Gallery.jpg", "otherFateGO.jpg"):
            Image.new("RGB", (960, 540), "green").save(self.downloads / name)
        (self.downloads / "Screen_Recording_20261220_111111_FateGO.mp4").write_bytes(b"reference")
        self.assertEqual([], self.refresh()["images"])
        result = self.refresh(discover=True)
        self.assertEqual(1, len(result["images"]))
        self.assertEqual(1, len(result["videos"]))
        self.assertNotIn("path", result["videos"][0])
        self.assertNotIn("private-folder", json.dumps(result))
        row = next(r for r in result["images"] if shot.name in r["names"])
        self.assertEqual(2, len(row["names"]))
        self.assertEqual(3, len(row["sources"]))
        self.assertEqual(shot.read_bytes(), (self.data / row["path"]).read_bytes())
        self.assertEqual(result, self.refresh(discover=True))

    def test_gallery_capture_requires_explicit_import_and_survives_refresh(self):
        shot = self.downloads / "Screenshot_20260101_120000_Gallery.jpg"
        Image.new("RGB", (960, 540), "red").save(shot)
        self.assertEqual([], self.refresh(discover=True)["images"])
        imported = self.inbox / shot.name
        imported.write_bytes(shot.read_bytes())
        row, = self.refresh()["images"]
        self.assertEqual(["inbox/" + shot.name], row["sources"])
        imported.unlink()
        self.assertEqual([row], self.refresh(discover=True)["images"])

    def test_similarity_is_only_a_hint_and_snapshot_survives_source_changes(self):
        shot = self.inbox / "choices.png"
        Image.new("RGB", (960, 540), (15, 20, 30)).save(shot)
        original, = self.refresh()["images"]
        Image.new("RGB", (960, 540), (15, 20, 31)).save(shot)
        result = self.refresh()
        self.assertEqual(2, len(result["images"]))
        self.assertEqual(1, len({row["near_group"] for row in result["images"]}))
        self.assertTrue(all(row["status"] == "review" for row in result["images"]))
        self.assertEqual(original["sha256"], library.digest(self.data / original["path"]))
        self.assertIn("Review only", (self.data / "index.html").read_text(encoding="utf-8"))

    def test_bad_inputs_are_excluded_and_snapshot_damage_is_reported(self):
        Image.new("RGB", (960, 540)).save(self.inbox / "choice.png")
        Image.new("RGB", (196, 220)).save(self.inbox / "crop.png")
        (self.inbox / "broken.jpg").write_bytes(b"bad data")
        result = self.refresh()
        self.assertEqual(2, len(result["excluded"]))
        row, = result["images"]
        (self.data / row["path"]).write_bytes(b"corrupt")
        with self.assertRaisesRegex(ValueError, "damaged snapshot"):
            self.refresh()

    def test_expectations_are_read_only_and_must_have_a_snapshot(self):
        Image.new("RGB", (960, 540)).save(self.inbox / "A & B.png")
        row, = self.refresh()["images"]
        index = self.data / "cases" / "index.json"
        index.parent.mkdir()
        case = {"id": "case<1>", "kind": "choice", "count": 2, "sha256": row["sha256"]}
        content = json.dumps([case])
        index.write_text(content, encoding="utf-8")
        self.refresh()
        self.assertEqual(content, index.read_text(encoding="utf-8"))
        catalog = (self.data / "index.html").read_text(encoding="utf-8")
        self.assertIn("A &amp; B.png", catalog)
        self.assertIn("case&lt;1&gt;", catalog)
        case["sha256"] = "a" * 64
        index.write_text(json.dumps([case]), encoding="utf-8")
        with self.assertRaisesRegex(ValueError, "no corresponding snapshot"):
            self.refresh()


if __name__ == "__main__":
    unittest.main()
