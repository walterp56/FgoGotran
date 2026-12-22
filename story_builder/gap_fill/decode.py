#!/usr/bin/env python3
"""Decode explicitly requested FGO script TextAssets from a local bundle.

This runs only on a copied bundle. It never talks to a device, writes a game
bundle, or logs script dialogue. The FGO crypto implementation is vendored
from D1siDe/fgo-scene-translator with attribution in NOTICE.md.
"""

from __future__ import annotations

import argparse
import io
import json
import sys
from pathlib import Path

from fgo_crypto import mouse_game3, mouse_game4


def fail(message: str) -> None:
    print(json.dumps({"ok": False, "error": message}), file=sys.stderr)
    raise SystemExit(1)


def script_payload(data: object) -> str:
    value = data.m_Script
    if isinstance(value, str):
        return value.strip()
    if isinstance(value, (bytes, bytearray)):
        return bytes(value).decode("ascii").strip()
    raise TypeError("unexpected TextAsset.m_Script type: " + type(value).__name__)


def main() -> None:
    parser = argparse.ArgumentParser()
    parser.add_argument("--bundle", required=True)
    parser.add_argument("--bundle-filename", required=True)
    parser.add_argument("--keys", required=True)
    parser.add_argument("--targets", required=True)
    parser.add_argument("--out-dir", required=True)
    args = parser.parse_args()

    targets = [value.strip() for value in args.targets.split(",") if value.strip()]
    if not targets or len(set(targets)) != len(targets):
        fail("targets must be a non-empty list without duplicates")
    try:
        import UnityPy
    except Exception as exc:
        fail("UnityPy is unavailable: " + str(exc))

    key_document = json.loads(Path(args.keys).read_text(encoding="utf-8-sig"))
    keys = key_document.get("keys") if isinstance(key_document, dict) else None
    if not isinstance(keys, dict):
        fail("unsupported key table shape")
    key = keys.get(args.bundle_filename)
    if not isinstance(key, str) or not key:
        fail("key table does not cover " + args.bundle_filename)

    raw = Path(args.bundle).read_bytes()
    try:
        plain = mouse_game4(raw, key)
    except Exception as exc:
        fail("bundle decryption failed: " + type(exc).__name__)
    if not plain.startswith(b"UnityFS"):
        fail("bundle decryption did not produce a UnityFS header")

    try:
        env = UnityPy.load(io.BytesIO(plain))
    except Exception as exc:
        fail("UnityFS load failed: " + type(exc).__name__ + ": " + str(exc))

    wanted = set(targets)
    decoded: dict[str, str] = {}
    text_asset_count = 0
    for obj in env.objects:
        if obj.type.name != "TextAsset":
            continue
        text_asset_count += 1
        data = obj.read()
        name = str(getattr(data, "m_Name", None) or getattr(data, "name", ""))
        if name not in wanted:
            continue
        try:
            decoded[name] = mouse_game3(script_payload(data))
        except Exception as exc:
            fail("script decryption failed for " + name + ": " + type(exc).__name__ + ": " + str(exc))

    missing = [script_id for script_id in targets if script_id not in decoded]
    if missing:
        fail("target TextAssets missing from bundle: " + ", ".join(missing))

    out_dir = Path(args.out_dir)
    out_dir.mkdir(parents=True, exist_ok=True)
    for script_id in targets:
        (out_dir / (script_id + ".txt")).write_bytes(decoded[script_id].encode("utf-8"))

    print(json.dumps({
        "ok": True,
        "targets": targets,
        "text_asset_count": text_asset_count,
        "unityfs_bytes": len(plain),
        "unitypy_version": getattr(UnityPy, "__version__", ""),
    }))


if __name__ == "__main__":
    main()
