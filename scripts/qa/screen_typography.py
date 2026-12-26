"""Functional draw checks plus optional comparisons against approved reference metrics."""
from hashlib import sha256
import json
import math
from pathlib import Path

FONTS = {"zh-Hant": "FgoStory_td.otf", "zh-Hans": "FgoStory.otf", "en": "FgoStory_en.ttf"}
CYAN = "#50EBEB"


def geometry(row):
    # JP source width may change after a label correction. Check it against the
    # current source, panel and glyph bounds instead of freezing the old width.
    return dict(regions=[[r["kind"], r["box"], r["color"]] for r in row["regions"]],
                lines=[[t["kind"], t["x"], t["y"], t["fontPx"], t["color"],
                        None if t["color"] == CYAN else t["width"]] for t in row["draws"]])


def index_approved(screens, library, *, native=False):
    """Separate setup only. Never bless pixels or learn metrics during QA."""
    records = {}
    for case in json.loads((screens / "results.json").read_text(encoding="utf-8")):
        for row in case["renders"]:
            key = case["id"] + "/" + row["variant"]
            image = (screens / row["path"]).resolve()
            references = library / "baselines"
            if native:
                references /= "android"
            baseline = (references / (key + ".png")).resolve()
            if (not image.is_relative_to((screens / "renders").resolve())
                    or not baseline.is_relative_to(references.resolve())
                    or key in records or row.get("error") or not row.get("draws")):
                raise ValueError("Invalid reference evidence")
            data = image.read_bytes()
            if data != baseline.read_bytes():
                raise ValueError("Unapproved image: " + key)
            records[key] = dict(reference=sha256(data).hexdigest(), **geometry(row))
    if not records:
        raise ValueError("Empty reference evidence")
    name = "typography-android.json" if native else "typography.json"
    with (library / "cases" / name).open("x", encoding="utf-8") as f:
        json.dump(records, f, ensure_ascii=False, sort_keys=True, separators=(",", ":"))


def verify(row, variant, reference=None):
    issues = []
    if reference is not None:
        actual = geometry(row)
        if actual["regions"] != reference["regions"]:
            issues.append("region position or colour")
        if actual["lines"] != reference["lines"]:
            issues.append("draw position, colour, size or translated width")
    original = "-bilingual" in variant
    face = next(f for locale, f in FONTS.items() if variant.startswith(locale + "-"))
    panels = row["regions"]
    required = set()
    for i, region in enumerate(panels):
        required.add((i, region["color"]))
        if region.get("translationComplete") is not True:
            issues.append("incomplete translation")
        if original and region["kind"] != "NAME_LABEL":
            required.add((i, CYAN))
            if region.get("originalComplete") is not True:
                issues.append("incomplete Japanese source")
    seen, boxes = set(), []
    for draw in row["draws"]:
        if draw["kind"] != "text":
            continue
        colour = draw["color"]
        if draw.get("face") != (FONTS["en"] if colour == CYAN else face):
            issues.append("wrong typeface")
        if draw.get("missingGlyph") is not False:
            issues.append("missing glyph")
        x, y, w = draw["x"], draw["y"], draw["width"]
        l, t, r, b = draw["glyphBox"]
        if not all(map(math.isfinite, (x, y, w, l, t, r, b))) or not (l < r and t < b and w > 0):
            issues.append("invalid glyph bounds")
        hit = [i for i, panel in enumerate(panels) for left, top, right, bottom in [panel["box"]]
               if left <= min(l, x) and max(r, x + w - 1) <= right and top <= t < b <= bottom]
        if len(hit) != 1:
            issues.append("glyphs outside panel")
        else:
            seen.add((hit[0], colour))
        if any(l < x2 and r > x1 and t < y2 and b > y1 for x1, y1, x2, y2 in boxes):
            issues.append("overlapping text")
        boxes.append((l, t, r, b))
    if seen != required:
        issues.append("wrong paint or missing region text")
    return sorted(set(issues))


def native_evidence(row, labels, size, variant):
    """Fail closed on missing measurements, even before a first approved render."""
    issues = set()
    width, height = size
    bilingual = "-bilingual" in variant
    if (row.get("width"), row.get("height")) != size:
        issues.add("incorrect Android canvas size")
    for panel, label in zip(row["regions"], labels):
        kind = {"dialogue": "DIALOGUE_BOX", "name": "NAME_LABEL"}.get(label["id"], "CHOICE_BUTTON")
        if panel["kind"] != kind:
            issues.add("wrong region kind")
        left, top, right, bottom = panel["box"]
        if not (0 <= left < right <= width and 0 <= top < bottom <= height):
            issues.add("panel outside canvas")
        ink = panel["ink"]
        required = [("pixels", "bounds")]
        if bilingual and kind != "NAME_LABEL":
            required.append(("cyan", "originalBounds"))
        for count, box in required:
            if ink[count] <= 0:
                issues.add("missing visible ink")
            else:
                l, t, r, b = ink[box]
                if not (left <= l < r <= right and top <= t < b <= bottom):
                    issues.add("ink outside panel")
    for draw in row["draws"]:
        if draw["kind"] not in ("text", "dot") or not math.isfinite(draw["fontPx"]) or draw["fontPx"] <= 0:
            issues.add("invalid draw evidence")
    return sorted(issues)


if __name__ == "__main__":
    import argparse
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("screens", type=Path)
    parser.add_argument("--native", action="store_true", help="Index explicitly approved Android PNGs separately.")
    args = parser.parse_args()
    index_approved(args.screens, Path(__file__).resolve().parents[2] / "real_fgo_screens", native=args.native)
