import argparse
import json
import tempfile
import unittest
from pathlib import Path

import package_translation_assets as package


CHARACTER_HEADER = "\t".join(package.CHARACTER_CONTEXT_HEADER)
TRADITIONAL_HEADER = "\t".join(package.TRADITIONAL_GLOSSARY_HEADER)
CHARACTER_ROW = "\t".join(
    [
        "テスト",
        "テスト",
        "childlike and polite.",
        "Childlike and polite.",
        "",
        "",
        "",
        "礼儀正しい子ども。",
    ]
)
TRADITIONAL_ROW = "\t".join(["オベロン", "奥伯龙", "奧伯龍"])


class TranslationAssetPackageTests(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.root = Path(self.temp.name)
        self.character = self.root / "character_context_prompts.tsv"
        self.traditional = self.root / "traditional_glossary_overrides.tsv"
        self.character.write_text(
            f"{CHARACTER_HEADER}\n{CHARACTER_ROW}\n", encoding="utf-8"
        )
        self.traditional.write_text(
            f"{TRADITIONAL_HEADER}\n{TRADITIONAL_ROW}\n", encoding="utf-8"
        )
        self.output = self.root / "release"

    def tearDown(self):
        self.temp.cleanup()

    def args(self, **overrides):
        values = {
            "character_context": self.character,
            "traditional_glossary": self.traditional,
            "output": self.output,
            "base_url": "https://cdn.example.test",
            "content_version": "2026.12.03.1",
            "minimum_app_version": "5.0.2",
            "release_notes": "test",
        }
        values.update(overrides)
        return argparse.Namespace(**values)

    def test_packages_versioned_files_and_latest_manifest(self):
        result = package.package_release(self.args())

        release_dir = self.output / "translation-assets" / "releases" / "2026.12.03.1"
        manifest_path = self.output / "translation-assets" / "latest" / "manifest.json"
        self.assertTrue((release_dir / package.CHARACTER_CONTEXT_FILE).is_file())
        self.assertTrue((release_dir / package.TRADITIONAL_GLOSSARY_FILE).is_file())
        self.assertTrue(manifest_path.is_file())

        manifest = json.loads(manifest_path.read_text(encoding="utf-8"))
        self.assertEqual("2026.12.03.1", manifest["contentVersion"])
        self.assertEqual(1, manifest["files"]["characterContext"]["count"])
        self.assertEqual(1, manifest["files"]["traditionalGlossary"]["count"])
        self.assertEqual(
            "https://cdn.example.test/translation-assets/releases/2026.12.03.1/"
            "character_context_prompts.tsv",
            manifest["files"]["characterContext"]["url"],
        )
        self.assertEqual(result["characterContextCount"], 1)

    def test_check_accepts_matching_release(self):
        package.package_release(self.args())
        result = package.check_release(self.output)
        self.assertEqual("2026.12.03.1", result["contentVersion"])
        self.assertEqual(1, result["files"]["characterContext"]["count"])

    def test_check_rejects_tampered_file(self):
        package.package_release(self.args())
        release = self.output / "translation-assets" / "releases" / "2026.12.03.1"
        with (release / package.TRADITIONAL_GLOSSARY_FILE).open("ab") as handle:
            handle.write(b"\n")
        with self.assertRaises(RuntimeError):
            package.check_release(self.output)

    def test_rejects_malformed_character_header(self):
        self.character.write_text("speaker_id\taliases\n", encoding="utf-8")
        with self.assertRaises(RuntimeError):
            package.validate_character_context(self.character)

    def test_rejects_duplicate_traditional_source(self):
        self.traditional.write_text(
            f"{TRADITIONAL_HEADER}\n{TRADITIONAL_ROW}\n{TRADITIONAL_ROW}\n",
            encoding="utf-8",
        )
        with self.assertRaises(RuntimeError):
            package.validate_traditional_glossary(self.traditional)

    def test_rejects_character_conditional_fields_without_pattern(self):
        fields = CHARACTER_ROW.split("\t")
        fields[5] = "conditional text"
        malformed = "\t".join(fields)
        self.character.write_text(
            f"{CHARACTER_HEADER}\n{malformed}\n", encoding="utf-8"
        )
        with self.assertRaises(RuntimeError):
            package.validate_character_context(self.character)

    def test_rejects_invalid_version(self):
        with self.assertRaises(RuntimeError):
            package.package_release(self.args(content_version="../escape"))


if __name__ == "__main__":
    unittest.main()
