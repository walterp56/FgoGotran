"""Maintain the private FGO screenshot corpus. Requires Pillow, no device or network.

Default: ingest inbox/, verify existing snapshots and refresh the local catalog.
--discover: also scan named FGO captures in Downloads and video references in the project video/ folder.
No source is moved, removed, or automatically promoted to a test expectation.
"""
import argparse
import hashlib
import html
import json
from pathlib import Path
import re
import shutil
import tempfile
from urllib.parse import quote

from PIL import Image

ROOT = Path(__file__).resolve().parents[2]
LIBRARY = ROOT / "real_fgo_screens"
SHOT = re.compile(r"Screenshot_\d{8}_\d{6}_FateGO(?: \(?\d+\)?)?\.(?:jpe?g|png)", re.I)
VIDEO = re.compile(r"Screen_Recording_\d{8}_\d{6}_FateGO\.mp4", re.I)


def digest(path):
    sha = hashlib.sha256()
    with path.open("rb") as stream:
        for chunk in iter(lambda: stream.read(1024 * 1024), b""):
            sha.update(chunk)
    return sha.hexdigest()


def sources(inbox, discover, downloads, repo):
    for path in sorted(inbox.iterdir()):
        if path.is_file() and not path.is_symlink() and path.suffix.lower() in (".jpg", ".jpeg", ".png", ".mp4"):
            yield path, "inbox", ""
    if not discover:
        return
    for path in sorted(downloads.rglob("*FateGO*")):
        if not (SHOT.fullmatch(path.name) or VIDEO.fullmatch(path.name)):
            continue
        if path.is_file() and not path.is_symlink() and path.resolve().is_relative_to(downloads.resolve()):
            # Distinguish multiple export folders without recording private folder names.
            folder = path.parent.relative_to(downloads).as_posix()
            tag = hashlib.sha256(folder.encode()).hexdigest()[:12]
            yield path, "downloads/" + tag, ""
    for path in sorted((repo / "video").rglob("*.mp4")):
        if path.is_file() and not path.is_symlink():
            yield path, "repo/" + path.parent.relative_to(repo).as_posix(), ""


def fingerprint(image):
    # Neighbouring brightness comparisons are hints for review, never dedup keys.
    small = image.resize((17, 9)).convert("L")
    values = list(small.tobytes())
    bits = 0
    for y in range(9):
        for x in range(16):
            pos = y * 17 + x
            bits = (bits << 1) | (values[pos] > values[pos + 1])
    return f"{bits:036x}", sum(values) // len(values)


def group_similar(images):
    representatives = []
    for image in images:
        bits = int(image["dhash"], 16)
        light = image["brightness"]
        for previous, mean, key in representatives:
            if abs(light - mean) <= 10 and (bits ^ previous).bit_count() <= 8:
                image["near_group"] = key
                break
        else:
            key = image["sha256"][:16]
            image["near_group"] = key
            representatives.append((bits, light, key))


def inspect_image(path):
    try:
        with Image.open(path) as image:
            width, height = image.size
            details = {"width": width, "height": height}
            if width <= height or height < 480:
                return {**details, "reason": "portrait or small crop"}
            if image.format not in ("JPEG", "PNG") or getattr(image, "is_animated", False):
                return {**details, "reason": "unsupported image"}
            image.load()
            bits, light = fingerprint(image)
            return {**details, "dhash": bits, "brightness": light, "status": "review"}
    except (OSError, SyntaxError, Image.DecompressionBombError):
        return {"reason": "unreadable image"}


def save_snapshot(path, library, sha):
    filename = f"{sha}{path.suffix.lower()}"
    dest = library / "originals" / filename
    if not dest.exists():
        with tempfile.TemporaryDirectory(dir=library) as temp:
            pending = Path(temp) / filename
            shutil.copyfile(path, pending)
            if digest(pending) != sha:
                raise ValueError(f"Source changed during import: {sha}")
            pending.replace(dest)
    elif dest.is_symlink() or digest(dest) != sha:
        raise ValueError(f"Damaged snapshot: {sha}")
    return f"originals/{filename}"


def catalog(manifest, cases):
    esc = html.escape
    cards = []
    reviewed = {}
    for case in cases:
        label = f'{case["id"]} · {case["kind"]} · count {case.get("count", "–")}'
        reviewed.setdefault(case["sha256"], []).append(label)
    for entry in sorted(manifest["images"], key=lambda x: (x["sha256"] not in reviewed, x["near_group"])):
        label = " / ".join(reviewed.get(entry["sha256"], ["Review only"]))
        path = quote(entry["path"])
        notes = " · ".join(entry["notes"])
        cards.append(f'<article><a href="{path}"><img loading="lazy" src="{path}" alt="Open original"></a>'
                     f'<strong>{esc(label)}</strong><br>{esc(", ".join(entry["names"]))}<br>'
                     f'{entry["width"]} × {entry["height"]} · group {entry["near_group"]}<br>'
                     f'{esc(notes)}<br><code>{entry["sha256"]}</code></article>')
    return f"""<!doctype html><meta charset="utf-8"><title>FGO screen review</title>
<meta http-equiv="Content-Security-Policy" content="default-src 'none'; img-src 'self' file:; style-src 'unsafe-inline'">
<style>body{{font:15px/1.5 system-ui;background:#101829;color:#cbd5e1;margin:2rem}}
main{{display:grid;grid-template-columns:repeat(auto-fill,minmax(min(100%,360px),1fr));gap:1rem}}
article{{background:#202d40;padding:1rem;overflow-wrap:anywhere}}strong,h1{{color:white}}
img{{width:100%;aspect-ratio:2.15;object-fit:contain;background:black}}code{{font-size:11px}}</style>
<h1>FGO screen review</h1><p>{len(cards)} snapshots · {len(cases)} indexed cases ·
{len(manifest['videos'])} video references · {len(manifest['excluded'])} excluded files</p>
<p>Local only. Click to inspect original pixels. Similarity groups are review hints.
Only explicitly indexed cases supply expectations.</p><main>{''.join(cards)}</main>"""


def refresh(library=LIBRARY, discover=False, downloads=None, repo=ROOT):
    for folder in (library, library / "inbox", library / "originals"):
        if folder.is_symlink():
            raise ValueError("Refusing linked library directories")
        folder.mkdir(exist_ok=True)
    manifest = library / "manifest.json"
    previous = json.loads(manifest.read_text(encoding="utf-8")) if manifest.exists() else {}
    groups = {name: {item["sha256"]: item for item in previous.get(name, [])}
              for name in ("images", "videos", "excluded")}
    for sha, item in groups["images"].items():
        path = library / item["path"]
        if (not re.fullmatch(r"originals/[a-f0-9]{64}\.(?:jpe?g|png)", item["path"])
                or path.stem != sha or path.is_symlink()
                or not path.is_file() or digest(path) != sha):
            raise ValueError(f"Missing or damaged snapshot: {sha}")
    known = {key: item for group in groups.values() for key, item in group.items()}
    for source, origin, note in sources(library / "inbox", discover, downloads or Path.home() / "Downloads", repo):
        sha = digest(source)
        if sha not in known:
            row = {"sha256": sha, "names": [], "sources": [], "notes": [], "bytes": source.stat().st_size}
            if source.suffix.lower() == ".mp4":
                group = "videos"
                row["status"] = "reference only"
            else:
                row.update(inspect_image(source))
                group = "excluded" if "reason" in row else "images"
                if group == "images":
                    row["path"] = save_snapshot(source, library, sha)
            groups[group][sha] = known[sha] = row
        row = known[sha]
        for field, value in (("sources", f"{origin}/{source.name}"), ("names", source.name), ("notes", note)):
            if value and value not in row[field]:
                row[field].append(value)
                row[field].sort()
    data = {name: [group[key] for key in sorted(group)] for name, group in groups.items()}
    group_similar(data["images"])
    index = library / "cases" / "index.json"
    cases = json.loads(index.read_text(encoding="utf-8-sig")) if index.exists() else []
    if any(case["sha256"] not in groups["images"] for case in cases):
        raise ValueError("Indexed case has no corresponding snapshot")
    with tempfile.TemporaryDirectory(dir=library) as temp:
        payload = Path(temp) / "manifest.json"
        payload.write_text(json.dumps(data, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
        preview = Path(temp) / "index.html"
        preview.write_text(catalog(data, cases), encoding="utf-8")
        payload.replace(manifest)
        preview.replace(library / "index.html")
    return data


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--discover", action="store_true", help="also scan Downloads for FateGO captures and video/ for recordings")
    result = refresh(discover=parser.parse_args().discover)
    print({name: len(rows) for name, rows in result.items()})
