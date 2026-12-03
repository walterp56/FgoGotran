"""Package character-context and Traditional glossary TSVs for CDN release.

Source of truth:
- term_builder/character_context_prompts.tsv
- term_builder/traditional_glossary_overrides.tsv

Output:
- release/cdn/translation-assets/releases/<version>/<files>
- release/cdn/translation-assets/latest/manifest.json

This script does not upload to AWS and does not change the Android app.
"""

from __future__ import annotations

import argparse
import csv
import hashlib
import json
import re
import shutil
import unicodedata
from datetime import datetime, timedelta, timezone
from pathlib import Path
from typing import Any


SCRIPT_DIR = Path(__file__).resolve().parent
ROOT = SCRIPT_DIR.parent
REPO_ROOT = ROOT.parent

DEFAULT_CHARACTER_CONTEXT = ROOT / "character_context_prompts.tsv"
DEFAULT_TRADITIONAL_GLOSSARY = ROOT / "traditional_glossary_overrides.tsv"
DEFAULT_OUTPUT = REPO_ROOT / "release" / "cdn"
DEFAULT_BASE_URL = "https://cdn.fgogotran.com"
DEFAULT_MIN_APP_VERSION = "5.0.2"
PACKAGE_PREFIX = "translation-assets"
CHARACTER_CONTEXT_FILE = "character_context_prompts.tsv"
TRADITIONAL_GLOSSARY_FILE = "traditional_glossary_overrides.tsv"
CHARACTER_CONTEXT_HEADER = (
    "speaker_id",
    "aliases",
    "base_general",
    "base_english",
    "source_pattern",
    "conditional_general",
    "conditional_english",
    "prompt_sakura",
)
TRADITIONAL_GLOSSARY_HEADER = ("jp_source", "cn_reference", "zh_hant")
VERSION_RE = re.compile(r"^\d{4}\.\d{2}\.\d{2}\.\d+$")
HK_TIMEZONE = timezone(timedelta(hours=8))


def default_content_version(now: datetime | None = None) -> str:
    current = now or datetime.now(HK_TIMEZONE)
    return current.strftime("%Y.%m.%d.1")


def sha256_file(path: Path) -> str:
    digest = hashlib.sha256()
    with path.open("rb") as handle:
        for chunk in iter(lambda: handle.read(1024 * 1024), b""):
            digest.update(chunk)
    return digest.hexdigest()


def read_tsv(path: Path) -> tuple[list[str], list[list[str]]]:
    if not path.exists():
        raise FileNotFoundError(f"TSV does not exist: {path}")
    with path.open("r", encoding="utf-8-sig", newline="") as handle:
        reader = csv.reader(handle, delimiter="\t")
        rows = list(reader)
    if not rows:
        raise RuntimeError(f"TSV is empty: {path}")
    header = rows[0]
    body = [
        row
        for row in rows[1:]
        if row and any(field.strip() for field in row) and not row[0].lstrip().startswith("#")
    ]
    return header, body


def validate_character_context(path: Path) -> int:
    header, rows = read_tsv(path)
    if tuple(header) != CHARACTER_CONTEXT_HEADER:
        raise RuntimeError(
            f"Unexpected character context header in {path}: {header}; "
            f"expected {list(CHARACTER_CONTEXT_HEADER)}"
        )
    seen: set[str] = set()
    for line_number, row in enumerate(rows, start=2):
        if len(row) != len(CHARACTER_CONTEXT_HEADER):
            raise RuntimeError(
                f"Character context line {line_number} has {len(row)} columns; "
                f"expected {len(CHARACTER_CONTEXT_HEADER)}"
            )
        speaker_id, aliases, base_general, base_english, source_pattern, \
            conditional_general, conditional_english, sakura_prompt = (
                field.strip() for field in row
            )
        if not speaker_id:
            raise RuntimeError(f"Blank speaker_id in {path}:{line_number}")
        if speaker_id in seen:
            raise RuntimeError(f"Duplicate speaker_id {speaker_id} in {path}:{line_number}")
        seen.add(speaker_id)
        if not base_general:
            raise RuntimeError(f"Blank base_general in {path}:{line_number}")
        if not base_english:
            raise RuntimeError(f"Blank base_english in {path}:{line_number}")
        if not sakura_prompt:
            raise RuntimeError(f"Blank prompt_sakura in {path}:{line_number}")
        conditional = (source_pattern, conditional_general, conditional_english)
        if any(conditional) and not all(conditional):
            raise RuntimeError(
                f"source_pattern and both conditional prompts must be supplied together "
                f"in {path}:{line_number}"
            )
        if len(source_pattern) > 160:
            raise RuntimeError(f"source_pattern is too long in {path}:{line_number}")
        if any("\x00" <= character <= "\x1f" and character not in "\t\n\r"
               for character in "\t".join(row)):
            raise RuntimeError(f"Control character in {path}:{line_number}")
    if not rows:
        raise RuntimeError(f"Character context TSV has no profiles: {path}")
    return len(rows)


def validate_traditional_glossary(path: Path) -> int:
    header, rows = read_tsv(path)
    if tuple(header) != TRADITIONAL_GLOSSARY_HEADER:
        raise RuntimeError(
            f"Unexpected traditional glossary header in {path}: {header}; "
            f"expected {list(TRADITIONAL_GLOSSARY_HEADER)}"
        )
    seen: set[str] = set()
    for line_number, row in enumerate(rows, start=2):
        if len(row) != len(TRADITIONAL_GLOSSARY_HEADER):
            raise RuntimeError(
                f"Traditional glossary line {line_number} has {len(row)} columns; "
                f"expected {len(TRADITIONAL_GLOSSARY_HEADER)}"
            )
        source, reference, target = (field.strip() for field in row)
        if not source or not reference or not target:
            raise RuntimeError(f"Blank field in {path}:{line_number}")
        if any(
            ord(character) < 0x20 and character not in "\t\n\r"
            for field in row
            for character in field
        ):
            raise RuntimeError(f"Control character in {path}:{line_number}")
        key = unicodedata.normalize("NFKC", source).strip()
        if key in seen:
            raise RuntimeError(f"Duplicate traditional glossary source in {path}:{line_number}")
        seen.add(key)
    if not rows:
        raise RuntimeError(f"Traditional glossary TSV has no rows: {path}")
    return len(rows)


def cdn_url(base_url: str, relative_path: str) -> str:
    return f"{base_url.rstrip('/')}/{relative_path.replace(chr(92), '/')}"


def write_json(path: Path, data: dict[str, Any]) -> None:
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_text(
        json.dumps(data, ensure_ascii=False, indent=2) + "\n",
        encoding="utf-8",
    )


def file_entry(
    path: Path,
    *,
    base_url: str,
    release_prefix: str,
    file_name: str,
    count: int,
) -> dict[str, Any]:
    return {
        "fileName": file_name,
        "url": cdn_url(base_url, f"{release_prefix}/{file_name}"),
        "sha256": sha256_file(path),
        "size": path.stat().st_size,
        "count": count,
    }


def package_release(args: argparse.Namespace) -> dict[str, Any]:
    character_context = args.character_context.resolve()
    traditional_glossary = args.traditional_glossary.resolve()
    content_version = args.content_version or default_content_version()
    if not VERSION_RE.fullmatch(content_version):
        raise RuntimeError(
            f"Invalid content version {content_version!r}; expected YYYY.MM.DD.N"
        )
    if args.minimum_app_version and not args.minimum_app_version.strip():
        raise RuntimeError("minimum app version must not be blank")

    character_count = validate_character_context(character_context)
    traditional_count = validate_traditional_glossary(traditional_glossary)

    output_root = args.output.resolve()
    release_prefix = f"{PACKAGE_PREFIX}/releases/{content_version}"
    latest_prefix = f"{PACKAGE_PREFIX}/latest"
    release_dir = output_root / release_prefix
    latest_dir = output_root / latest_prefix
    release_dir.mkdir(parents=True, exist_ok=True)
    latest_dir.mkdir(parents=True, exist_ok=True)

    release_character = release_dir / CHARACTER_CONTEXT_FILE
    release_traditional = release_dir / TRADITIONAL_GLOSSARY_FILE
    shutil.copy2(character_context, release_character)
    shutil.copy2(traditional_glossary, release_traditional)

    generated_at = datetime.now(HK_TIMEZONE).isoformat(timespec="seconds")
    manifest = {
        "manifestVersion": 1,
        "contentVersion": content_version,
        "schemaVersion": 1,
        "generatedAt": generated_at,
        "minimumAppVersion": args.minimum_app_version,
        "releaseNotes": args.release_notes,
        "files": {
            "characterContext": file_entry(
                release_character,
                base_url=args.base_url,
                release_prefix=release_prefix,
                file_name=CHARACTER_CONTEXT_FILE,
                count=character_count,
            ),
            "traditionalGlossary": file_entry(
                release_traditional,
                base_url=args.base_url,
                release_prefix=release_prefix,
                file_name=TRADITIONAL_GLOSSARY_FILE,
                count=traditional_count,
            ),
        },
    }
    write_json(latest_dir / "manifest.json", manifest)

    return {
        "releaseDir": str(release_dir),
        "manifest": str(latest_dir / "manifest.json"),
        "contentVersion": content_version,
        "characterContextCount": character_count,
        "traditionalGlossaryCount": traditional_count,
    }


def check_release(output_root: Path) -> dict[str, Any]:
    manifest_path = output_root / PACKAGE_PREFIX / "latest" / "manifest.json"
    if not manifest_path.exists():
        raise FileNotFoundError(f"Missing translation asset manifest: {manifest_path}")
    manifest = json.loads(manifest_path.read_text(encoding="utf-8"))
    if manifest.get("manifestVersion") != 1:
        raise RuntimeError(f"Unsupported manifest version in {manifest_path}")
    content_version = str(manifest.get("contentVersion") or "")
    if not VERSION_RE.fullmatch(content_version):
        raise RuntimeError(f"Invalid contentVersion in {manifest_path}: {content_version!r}")
    if manifest.get("schemaVersion") != 1:
        raise RuntimeError(f"Unsupported schemaVersion in {manifest_path}")
    files = manifest.get("files")
    if not isinstance(files, dict):
        raise RuntimeError(f"Missing files map in {manifest_path}")

    release_dir = output_root / PACKAGE_PREFIX / "releases" / content_version
    checks: dict[str, Any] = {}
    for key, file_name, validator in (
        ("characterContext", CHARACTER_CONTEXT_FILE, validate_character_context),
        ("traditionalGlossary", TRADITIONAL_GLOSSARY_FILE, validate_traditional_glossary),
    ):
        entry = files.get(key)
        if not isinstance(entry, dict):
            raise RuntimeError(f"Missing {key} entry in {manifest_path}")
        if entry.get("fileName") != file_name:
            raise RuntimeError(f"Unexpected {key} fileName in {manifest_path}")
        expected_suffix = f"/{PACKAGE_PREFIX}/releases/{content_version}/{file_name}"
        if not str(entry.get("url", "")).endswith(expected_suffix):
            raise RuntimeError(f"Unexpected {key} URL in {manifest_path}")
        path = release_dir / file_name
        if not path.exists():
            raise FileNotFoundError(f"Missing release file: {path}")
        actual_sha = sha256_file(path)
        actual_size = path.stat().st_size
        if entry.get("sha256") != actual_sha:
            raise RuntimeError(f"SHA-256 mismatch for {path}")
        if entry.get("size") != actual_size:
            raise RuntimeError(f"Size mismatch for {path}")
        count = validator(path)
        if "count" in entry and entry["count"] != count:
            raise RuntimeError(f"Count mismatch for {path}")
        checks[key] = {"path": str(path), "sha256": actual_sha, "size": actual_size, "count": count}

    return {
        "manifest": str(manifest_path),
        "contentVersion": content_version,
        "files": checks,
    }


def main() -> None:
    parser = argparse.ArgumentParser(
        description="Create CDN release files for FgoGotran character context and Traditional glossary TSVs."
    )
    parser.add_argument("--character-context", type=Path, default=DEFAULT_CHARACTER_CONTEXT)
    parser.add_argument("--traditional-glossary", type=Path, default=DEFAULT_TRADITIONAL_GLOSSARY)
    parser.add_argument("--output", type=Path, default=DEFAULT_OUTPUT)
    parser.add_argument("--base-url", default=DEFAULT_BASE_URL)
    parser.add_argument("--content-version")
    parser.add_argument("--minimum-app-version", default=DEFAULT_MIN_APP_VERSION)
    parser.add_argument("--release-notes", default="FgoGotran character context and Traditional glossary update")
    parser.add_argument("--check", action="store_true", help="Verify the latest packaged release")
    args = parser.parse_args()

    if args.check:
        result = check_release(args.output.resolve())
        print("Verified translation asset CDN release")
    else:
        result = package_release(args)
        print("Packaged translation asset CDN release")
    for key, value in result.items():
        print(f"  {key}: {value}")


if __name__ == "__main__":
    main()
