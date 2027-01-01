"""Offline QA for reviewed game screens. Inputs are local and opt-in by SHA, never inferred."""
from __future__ import annotations

from collections import Counter
from hashlib import sha256
import json
import math
from pathlib import Path
import re
import statistics

from android_qa import Blocked
from qa_report import write_json

ROOT = Path(__file__).resolve().parents[2]
LIBRARY = ROOT / "real_fgo_screens"
GLOSSARY = ROOT / "term_builder/fgo_terms.db"
LANGS = ("zh-Hant", "zh-Hans", "en")
CORE = {"REG-023", "REG-023-GALLERY", "REG-024", "REG-024-B", "NEG-TITLE"}
SKIP_CONFIRMATION_SHA = "c2da50f465036a75c1c3ad9605bbcbd3e55e4e4548ee65fc26b51a6d36ba2338"
STAGES = ("Screen library", "Detection", "Sequences", "Desktop OCR", "Rendering")
ID = re.compile(r"[A-Za-z0-9][A-Za-z0-9_-]{0,90}")


def read(path):
    return json.loads(path.read_text(encoding="utf-8-sig"))


def keyed(rows, key="id"):
    result = {r[key]: r for r in rows}
    if len(rows) != len(result):
        raise ValueError("duplicate result ID")
    return result


def validate(cases, required, images):
    index = keyed(cases)
    if not CORE <= index.keys() or required != {k: c["sha256"] for k, c in index.items()}:
        raise Blocked("Review required.json and cases/index.json. Missing or changed case IDs.")
    if len(set(required.values())) != len(index):
        raise Blocked("Duplicate source in active screen set")
    if not set(range(7)) <= {c["count"] for c in cases}:
        raise Blocked("Require negative controls and one through six choices")
    for c in cases:
        item = images.get(c["sha256"])
        if not item or not ID.fullmatch(c["id"]) or c.get("source") != "native-game":
            raise Blocked("Unverified source or missing screenshot")
        if c["kind"] not in ("choice", "negative", "dialogue") or (c["kind"] == "choice") != bool(c["count"]):
            raise Blocked("Inconsistent case type")
        regions = keyed(c["regions"])
        if c["scope"] not in ("choice-count", "annotated") or not 0 <= c["count"] <= 6:
            raise Blocked("Invalid case scope or count")
        if (c["scope"] == "annotated") != bool(regions) or (c["kind"] != "negative" and not regions):
            raise Blocked("Lost text labels")
        if c["kind"] == "dialogue" and "dialogue" not in regions:
            raise Blocked("Missing dialogue label")
        if regions and {k for k in regions if k.startswith("choice")} != {
                f"choice{i+1}" for i in range(c["count"])}:
            raise Blocked("Incomplete choice list")
        for key, r in regions.items():
            if not re.fullmatch(r"name|dialogue|choice[1-6]", key) or not r["text"].strip():
                raise Blocked("Invalid label")
            if not all(r["translations"][lang].strip() for lang in LANGS):
                raise Blocked("Missing fixed translation")
            if "\n".join(line["text"] for line in r["lines"]) != r["text"]:
                raise Blocked("Inconsistent line labels")
            for span in [r, *r["lines"]]:
                x, y, right, bottom = span["box"]
                if not (0 <= x < right <= item["width"] and 0 <= y < bottom <= item["height"]):
                    raise Blocked("Invalid reference bounds")


def prepare(folder, library=LIBRARY):
    if not (library / "cases/required.json").is_file() or not (library / "manifest.json").is_file():
        raise Blocked("Restore the reviewed local screen library. See doc/qa/RUNBOOK.md")
    import screen_library
    data = screen_library.refresh(library)
    images = keyed(data["images"], "sha256")
    cases = read(library / "cases/index.json")
    validate(cases, read(library / "cases/required.json"), images)
    folder.mkdir(exist_ok=False)
    for c in cases:
        item = images[c["sha256"]]
        c["image"] = str((library / item["path"]).resolve())
        c["size"] = [item["width"], item["height"]]
    write_json(folder / "input.json", cases)
    coverage = Counter(c["count"] for c in cases)
    annotated = sum(bool(c["regions"]) for c in cases)
    pending = len(images) - len(cases)
    return dict(status="PASS", detail=f"{len(cases)} reviewed · {annotated} text fixtures · {pending} review only",
                counts=dict(coverage), total=len(cases), annotated=annotated, pending=pending,
                glossarySha256=sha256(GLOSSARY.read_bytes()).hexdigest() if GLOSSARY.is_file() else None,
                labels=sum(len(c["regions"]) for c in cases),
                manualLabels=sum(len(manual_labels(c)) for c in cases),
                variants=sum(len(expected_variants(c)) for c in cases),
                autoLabels=sum(len(auto_labels(c)) for c in cases),
                semiLabels=sum(len(auto_labels(c, "SEMI_AUTO")) for c in cases),
                expected=[c["id"] for c in cases])


def inputs(folder):
    if not (folder / "input.json").is_file():
        raise Blocked("No verified screen inputs")
    return read(folder / "input.json")


def actual(folder):
    if not (folder / "results.json").is_file():
        raise Blocked("Missing fresh Android replay results")
    return read(folder / "results.json")


def aggregate(rows):
    states = Counter(r["status"] for r in rows)
    if states["FAIL"]:
        return "FAIL"
    if not rows or states["BLOCKED"]:
        return "BLOCKED"
    return "PASS" if states["PASS"] == len(rows) else "PARTIAL"


def timing(values):
    ms = sorted(values)
    if not ms:
        return {}
    return {"n": len(ms), "p50": round(statistics.median(ms), 3),
            "p95": round(ms[math.ceil(len(ms) * .95) - 1], 3)}


def android_scans(folder, cases):
    path = folder / "android-results.json"
    if not path.is_file():
        raise Blocked("Missing Android replay. Check the Android replay stage.")
    rows = keyed(read(path))
    if rows.keys() != keyed(cases).keys():
        raise Blocked("Incomplete Android replay")
    for c in cases:
        row = rows[c["id"]]
        for mode in (["AUTO", "SEMI_AUTO", "MANUAL"] if c["regions"] else ["AUTO", "SEMI_AUTO"]):
            scan = row.get(mode, {})
            attempts = scan.get("attempts", [])
            if not attempts or len(attempts) > (1 if mode == "MANUAL" else 3) or "ms" not in scan:
                raise Blocked("Missing scan evidence")
            if mode != "MANUAL" and attempts[-1]["result"] not in ("Waiting", "Ready", "EmptyCompletedDialogue"):
                raise Blocked("Unknown Android scan result")
            if mode == "MANUAL" and attempts[-1]["result"] != "ManualScanResult":
                raise Blocked("Unknown manual scan result")
            if scan.get("source", {}).keys() != scan.get("body", {}).keys():
                raise Blocked("Incomplete Android source text")
    return rows


def auto_target(case, mode="AUTO"):
    if case["kind"] == "choice" and mode == "AUTO":
        return "choices"
    if case["kind"] == "dialogue" and case.get("diamond", True):
        return "dialogue"
    return "waiting"


def auto_labels(case, mode="AUTO"):
    target = auto_target(case, mode)
    if target == "waiting":
        return []
    if target == "choices":
        return [r for r in case["regions"] if r["id"].startswith("choice")]
    return case["regions"]


def manual_labels(case):
    """Manual tap checks the continue diamond first: diamond -> dialogue, else choices only."""
    return auto_labels(case, "AUTO")


def auto_issues(case, scan, mode="AUTO"):
    attempts = scan["attempts"]
    last = attempts[-1]
    target = auto_target(case, mode)
    body = scan.get("body", {})
    if target == "waiting":
        return [] if last["result"] == "Waiting" and not body else [f"unexpected {mode} scene"]
    if last["result"] != "Ready":
        return [mode + " " + last["result"]]
    if target == "choices":
        keys = {f"choice{i+1}" for i in range(case["count"])}
        return [] if body.keys() == keys and all(body.values()) else ["AUTO choice list or context"]
    if not body.get("dialogue") or body.keys() - {"name", "dialogue"}:
        return [mode + " dialogue content"]
    if last["strict"]:
        return []
    # A loose marker alone is insufficient. Require actual service waits, three
    # positive observations and a Ready result after the service's OCR guard.
    if (len(attempts) != 3 or not all(a["evidence"] and not a["strict"] for a in attempts)
            or not all(a["result"] == "Waiting" and not a["fallback"] for a in attempts[:2])
            or not last["fallback"]):
        return [mode + " incomplete Android fallback"]
    return []


# Width only. Do not fold kana, accents, kanji, long vowels or arbitrary NFKC forms.
WIDTH = {i: i - 0xfee0 for i in range(0xff01, 0xff5f)
         if chr(i - 0xfee0).isalnum() or chr(i - 0xfee0) in "!?()-"}
JP_EDGE = r"[\u3040-\u30ff\u3400-\u9fff々、。!?「」『』…─()]"


def comparable(text, join_lines=False):
    text = text.translate(WIDTH)
    text = re.sub(r"(?<!─)─{2,3}(?!─)", "──", text)
    # A visual gap between Japanese glyphs can be omitted. Preserve Latin word
    # boundaries and never join separate dash runs into one.
    if join_lines:
        text = text.replace("\n", " ")
    return re.sub(rf"(?<={JP_EDGE})[ \u3000]+(?={JP_EDGE})",
                  lambda m: " " if text[m.start()-1] == text[m.end()] == "─" else "", text)


def japanese_warning(expected, observed):
    """Compare complete, width-normalized strings. Never rewrite the OCR source."""
    # A trailing bang may cross the adjacent pause, but neither may disappear.
    if (re.search(r"[\u3041-\u30fa\u3400-\u9fff]──!\Z", expected)
            and observed == expected[:-3] + "!──"):
        return "句尾長橫線與驚嘆號對調"
    # A single horizontal stroke immediately before a quoted title. The title
    # must match in full, allowing the OCR middle dot only in that same title.
    if re.fullmatch(r"──『[^『』\n]+』!*", expected) and observed.startswith("一『"):
        if observed[1:] == expected[2:]:
            return "引號前長橫線讀成「一」"
        if "・" in expected and observed[1:] == expected[2:].replace("・", "·"):
            return "引號前長橫線及標題中點差異"
    # Short hiragana sentence led by a horizontal rule (`───でも。` -> `一でも。`).
    # Every character after the leading bar must match verbatim.
    if re.fullmatch(r"──[ぁ-ゖ]{1,3}。", expected) and observed == "一" + expected[2:]:
        return "句首長橫線讀成「一」"
    # Only one substitution, in the direction supported by the reviewed text.
    if len(expected) != len(observed):
        return None
    different = [i for i, pair in enumerate(zip(expected, observed)) if pair[0] != pair[1]]
    if len(different) != 1:
        return None
    i = different[0]
    if expected.startswith("一瞬", i) and observed[i] == "ー" and (not i or expected[i-1] in "、。「『!?"):
        return "「一瞬」的「一」讀成長音符"
    if (i and expected.startswith("一人", i) and observed[i] == "ー"
            and re.fullmatch(r"[ァ-ヺ]", expected[i-1])):
        return "片假名後的「一人」讀成長音符"
    if (i and expected[i] == "ー" and observed[i] == "一"
            and re.fullmatch(r"[ァ-ヺ]ー[ァ-ヺ]", expected[i-1:i+2])):
        return "片假名之間的長音符讀成「一」"
    return None


def compare_japanese(expected, actual, corrected):
    if not actual or not corrected:
        return "FAIL", "缺少文字"
    if expected == corrected:
        return "PASS", "完全相符" if actual == corrected else "Android 修正"
    standard, observed = comparable(expected), comparable(corrected)
    if standard == observed:
        return "PASS", "格式等價" if actual == corrected else "Android 修正及格式等價"
    if comparable(expected, True) == comparable(corrected, True):
        return "WARN", "換行差異"
    reason = japanese_warning(standard, observed)
    if reason:
        return "WARN", reason
    return "FAIL", "文字或標點差異"


def functional_text(label, actual, corrected, labels):
    expected = label["text"]
    status, reason = compare_japanese(expected, actual, corrected)
    if not actual.strip() or not corrected.strip():
        return "FAIL", "缺少文字"
    a, b = comparable(expected), comparable(corrected)
    if label["id"].startswith("choice") and a != b:
        # Do not accept an adjacent answer even if it only differs by one kana.
        for other in labels:
            if other["id"].startswith("choice") and other["id"] != label["id"]:
                alt = comparable(other["text"])
                if alt != a and (b == alt or comparable(actual) == alt):
                    return "FAIL", "選項內容錯置或重複"
    if status != "FAIL" or label["id"] == "name" or len(a) != len(b):
        return status, reason
    # Limit the extra tolerance to isolated substitutions within the same kana
    # script. Never trade a digit, kanji, punctuation, mask or whole line for it.
    differences = [(x, y) for x, y in zip(a, b) if x != y]
    budget = min(2, len(re.findall(r"[ぁ-ゖァ-ヺ\u3400-\u9fff]", a)) // 8)
    if (0 < len(differences) <= budget
            and all(re.fullmatch("[ぁ-ゖ]{2}|[ァ-ヺ]{2}", x+y) for x, y in differences)
            and all(x == y or len(x.strip()) >= 4 for x, y in zip(a.split("\n"), b.split("\n")))):
        return "WARN", "局部假名誤讀"
    return status, reason


def android_ocr(folder):
    cases = inputs(folder)
    scans = android_scans(folder, cases)
    rows, durations, problems = [], [], []
    for c in cases:
        scan = scans[c["id"]]
        for mode in ("MANUAL", "AUTO", "SEMI_AUTO"):
            if mode not in scan:
                continue
            current = scan[mode]
            durations.append(current["ms"])
            body = current.get("body", {})
            corrected = current.get("corrected")
            if not isinstance(corrected, dict) or corrected.keys() != body.keys():
                raise Blocked("Missing Android correction evidence. Check term_builder/fgo_terms.db and Android replay.")
            # Manual and AUTO both enforce strict diamond-first routing: diamond -> dialogue, else choices only.
            expected_labels = manual_labels(c) if mode == "MANUAL" else auto_labels(c, mode)
            for label in expected_labels:
                region = label["id"]
                value = body.get(region, "")
                fixed = corrected.get(region, "")
                status, reason = functional_text(label, value, fixed, c["regions"])
                edits = distance(label["text"], value)
                rows.append(dict(case=c["id"], mode=mode, region=region, expected=label["text"],
                                 actual=value, source=current.get("source", {}).get(region, ""),
                                 edits=edits, corrected=fixed, correctedEdits=distance(label["text"], fixed),
                                 strict="PASS" if value == fixed == label["text"] else "FAIL",
                                 status=status, reason=reason))
            if mode == "MANUAL":
                expected_keys = {label["id"] for label in expected_labels}
                if sum(k.startswith("choice") for k in body) != c["count"]:
                    problems.append(c["id"] + " manual choice count")
                elif c["count"] > 0 and set(body.keys()) != expected_keys:
                    problems.append(c["id"] + " manual leaked non-choice region")
                elif not expected_keys and body:
                    problems.append(c["id"] + " unexpected manual dialogue without diamond")
    write_json(folder / "android-ocr.json", rows)
    stats = {}
    for mode in ("MANUAL", "AUTO", "SEMI_AUTO"):
        subset = [r for r in rows if r["mode"] == mode]
        if not subset:
            raise Blocked("No Android text comparisons")
        chars = sum(len(r["expected"]) for r in subset)
        stats[mode.lower()] = dict(exact=sum(r["edits"] == 0 for r in subset), total=len(subset),
                                  strictExact=sum(r["strict"] == "PASS" for r in subset),
                                  correctedExact=sum(r["correctedEdits"] == 0 for r in subset),
                                  accepted=sum(r["status"] in ("PASS", "WARN") for r in subset),
                                  warnings=sum(r["status"] == "WARN" for r in subset),
                                  cer=sum(r["edits"] for r in subset) / chars,
                                  correctedCer=sum(r["correctedEdits"] for r in subset) / chars)
    detail = " · ".join(f"{k} 原始 {v['exact']} → 修正 {v['correctedExact']} → 驗收 {v['accepted']}/{v['total']}"
                        f"（含 WARN {v['warnings']}） · CER {v['cer']:.2%} → {v['correctedCer']:.2%}"
                        for k, v in stats.items())
    failed = sorted({r["case"] for r in rows if r["status"] == "FAIL"})
    warnings = sorted({(r["case"], r["region"], r["reason"]) for r in rows if r["status"] == "WARN"})
    return dict(status="FAIL" if problems or failed else "PASS", scanned=len(scans), **stats,
                strict="FAIL" if problems or any(r["strict"] != "PASS" for r in rows) else "PASS",
                glossarySha256=sha256(GLOSSARY.read_bytes()).hexdigest() if GLOSSARY.is_file() else None,
                issues=problems, timing=timing(durations), detail=detail + "".join(" · " + p for p in problems),
                failed=failed, warned=sorted({case for case, _, _ in warnings}), warningDetails=warnings)


def skip_background(case, scan):
    """Only the reviewed skip confirmation may expose the dialogue behind it."""
    if not (case["id"] == "NEG-209" and case.get("sha256") == SKIP_CONFIRMATION_SHA
            and case["kind"] == "negative" and case.get("scope") == "choice-count"
            and case["count"] == 0 and not case["regions"]):
        return False
    attempts = scan["attempts"]
    first = attempts[0]
    body = scan.get("body", {})
    return (len(attempts) == 1 and first["result"] == "Ready" and first["strict"] is True
            and first["evidence"] is True and first.get("fallback") is False
            and body.keys() <= {"name", "dialogue"} and bool(body.get("dialogue", "").strip()))


def accepted_detection(frame):
    return frame.get("status") == "PASS" or (
        frame.get("status") == "WARN" and frame.get("id") == "NEG-209"
        and frame.get("sha256") == SKIP_CONFIRMATION_SHA
        and frame.get("expected") == frame.get("actual") == 0 and frame.get("boxes") == [])


def detection(folder):
    cases, rows = inputs(folder), keyed(actual(folder))
    if rows.keys() != keyed(cases).keys():
        raise Blocked("Incomplete or unexpected frame results")
    scans = android_scans(folder, cases)
    checks = []
    for c in cases:
        row = rows[c["id"]]
        errors = []
        warnings = []
        if row.get("error"):
            errors.append(row["error"])
        if row.get("count") != c["count"] or len(row.get("boxes", [])) != c["count"]:
            errors.append("choice count")
        for label in c["regions"]:
            if label["id"].startswith("choice") and row.get("count") == c["count"]:
                if row["boxes"][int(label["id"][6:])-1] != label["box"]:
                    errors.append(label["id"] + " bounds")
        scan = scans[c["id"]]["AUTO"]
        semi = scans[c["id"]]["SEMI_AUTO"]
        for mode, observed in (("AUTO", scan), ("SEMI_AUTO", semi)):
            if row.get("boxes") == [] and skip_background(c, observed):
                warnings.append(mode + " 跳過確認視窗仍讀到背景對話")
            else:
                errors.extend(auto_issues(c, observed, mode))
            first = observed["attempts"][0]
            if first["strict"] != row.get("diamond") or first["evidence"] != row.get("diamondEvidence"):
                errors.append(mode + " inconsistent marker replay")
        if c.get("diamond") is False and row.get("diamond"):
            errors.append("unexpected strict diamond")
        if "namePlate" in c and c["namePlate"] != bool(row.get("namePlate")):
            errors.append("name plate")
        checks.append(dict(id=c["id"], sha256=c.get("sha256"), expected=c["count"], actual=row.get("count"),
                           status="FAIL" if errors else "WARN" if warnings else "PASS", issues=errors + warnings,
                           raw=row.get("raw", ""), boxes=row.get("boxes", []), diamond=row.get("diamond"),
                           diamondEvidence=row.get("diamondEvidence"), attempts=scan["attempts"],
                           target=auto_target(c), autoSource=scan.get("source", {}),
                           semiTarget=auto_target(c, "SEMI_AUTO"), semiAttempts=semi["attempts"],
                           semiSource=semi.get("source", {}),
                           namePlate=row.get("namePlate"), ms=row.get("detectionMs")))
    passed = sum(r["status"] == "PASS" for r in checks)
    warned = sum(r["status"] == "WARN" for r in checks)
    recovered = sum(r["attempts"][-1]["fallback"] and r["status"] == "PASS" for r in checks)
    status = "PASS" if checks and all(map(accepted_detection, checks)) else aggregate(checks)
    return dict(status=status, detail=f"{len(checks)} frames · PASS {passed} · WARN {warned} · "
                f"FAIL {len(checks) - passed - warned} · {recovered} fallback",
                frames=checks, timing=timing(r["ms"] for r in checks if r["ms"] is not None))


def sequences(folder):
    import screen_sequences
    rows = screen_sequences.evaluate(LIBRARY, inputs(folder), actual(folder))
    return dict(status=aggregate(rows), detail=" · ".join(r["detail"] for r in rows), sequences=rows)


def distance(expected, actual):
    # Unicode code points. Do not silently discard punctuation or width differences.
    prev = list(range(len(actual)+1))
    for i, a in enumerate(expected, 1):
        curr = [i]
        for j, b in enumerate(actual, 1):
            curr.append(min(prev[j]+1, curr[-1]+1, prev[j-1]+(a != b)))
        prev = curr
    return prev[-1]


def expected_variants(case):
    if not case["regions"]:
        return {}
    sizes = ["NORMAL", *case.get("sizes", [])]
    resolutions = [case["size"], *case.get("resolutions", [])]
    return {f"{lang}-{mode}" + (f"-{s.lower()}" if s != "NORMAL" else "") +
            (f"-{w}x{h}" if [w, h] != case["size"] else ""): (w, h)
            for lang in LANGS for mode in ("mono", "bilingual")
            for s in sizes for w, h in resolutions}


def digest(path):
    return sha256(path.read_bytes()).hexdigest()


def compare_pixels(before, after, diff):
    """Strict RGBA comparison, including changes that leave alpha untouched."""
    from PIL import Image, ImageChops
    with Image.open(before) as old, Image.open(after) as new:
        if old.size != new.size:
            return -1
        delta = ImageChops.difference(old.convert("RGBA"), new.convert("RGBA"))
        bands = delta.split()
        mask = ImageChops.lighter(ImageChops.lighter(*bands[:2]), ImageChops.lighter(*bands[2:]))
        count = old.width * old.height - mask.histogram()[0]
        if count:
            mark = Image.new("RGBA", old.size, "#ff2255")
            mark.putalpha(mask.point(lambda x: 220 if x else 0))
            mark.save(diff)
        return count


def inspect_render(folder, c, row, variant, size, reference):
    from PIL import Image
    key = c["id"] + "/" + variant
    entry = dict(key=key, variant=variant, status="BLOCKED", issues=[])
    if not row:
        entry["issues"].append("missing variant")
        return entry
    path = row["path"]
    if not re.fullmatch(r"renders/\d+-[A-Za-z0-9_-]+\.png", path) or not (folder / path).is_file():
        entry["issues"].append("missing overlay")
        return entry
    file = folder / path
    entry.update(path=path, sha256=digest(file), ms=row.get("renderMs"), width=size[0], height=size[1])
    issues = entry["issues"]
    if row.get("error"):
        issues.append(row["error"])
    with Image.open(file) as overlay:
        if overlay.size != size or overlay.mode != "RGBA":
            issues.append("wrong overlay geometry or format")
        overlay.verify()
    if len(row.get("regions", [])) != len(c["regions"]) or not row.get("draws"):
        issues.append("incomplete rendering evidence")
    if list(size) == c["size"]:
        for label, region in zip(c["regions"], row.get("regions", [])):
            if "color" in label and region["color"] != label["color"]:
                issues.append(label["id"] + " ink colour changed")
    text = [d for d in row.get("draws", []) if d["kind"] == "text"]
    if not {r["color"] for r in row.get("regions", [])} <= {t.get("color") for t in text}:
        issues.append("paint colour differs from sampled ink")
    if not text or any(not math.isfinite(d["fontPx"]) or d["fontPx"] <= 0 for d in text):
        issues.append("invalid font size")
    entry["status"] = "FAIL" if issues else "REVIEW"
    # Baselines never come from this invocation. One file per approved variant.
    base = reference / c["id"] / (variant + ".png")
    if base.is_file():
        delta = folder / ("diff-" + key.replace("/", "-") + ".png")
        n = compare_pixels(base, file, delta) if entry["sha256"] != digest(base) else 0
        entry.update(delta=n, reference=digest(base))
        if n:
            issues.append("pixel change" if n > 0 else "baseline dimensions differ")
            if n > 0:
                entry["diff"] = delta.name
        entry["status"] = "FAIL" if issues else "PASS"
    return entry


def check_font_scaling(case, variants, entries):
    """Compare dialogue draws only. Exclude the name, original JP line and choices."""
    if "dialogue" not in {r["id"] for r in case["regions"]}:
        return 0
    def body_size(row):
        for region in row.get("regions", []):
            if region["kind"] == "DIALOGUE_BOX" and region.get("box"):
                _, top, _, bottom = region["box"]
                return max((t["fontPx"] for t in row["draws"] if t["kind"] == "text"
                            and t["color"] == region["color"] and top <= t["y"] < bottom), default=0)
        return 0

    checked = 0
    for name, entry in entries.items():
        if "-small" not in name and "-large" not in name:
            continue
        normal = name.replace("-small", "").replace("-large", "")
        if name not in variants or normal not in variants:
            continue  # Missing results already block the render stage.
        scaled, standard = body_size(variants[name]), body_size(variants[normal])
        entry.update(bodyFontPx=scaled, normalBodyFontPx=standard)
        checked += 1
        ordered = 0 < scaled < standard if "-small" in name else 0 < standard < scaled
        if not ordered:
            entry["issues"].append("dialogue size did not change in the expected direction")
            entry["status"] = "FAIL"
    return checked


def _display_evidence(folder, case):
    """A positive replay must include the final native composite, separate from overlays."""
    from PIL import Image
    relative = "display/" + case["id"] + ".jpg"
    path = folder / relative
    if not path.resolve().is_relative_to((folder / "display").resolve()) or not path.is_file():
        return {"error": "missing Android display JPEG"}
    try:
        with Image.open(path) as screen:
            if screen.format != "JPEG" or list(screen.size) != case["size"]:
                return {"error": "wrong Android display size or format"}
            screen.load()
        return {"path": relative, "sha256": digest(path)}
    except (OSError, ValueError):
        return {"error": "unreadable Android display JPEG"}


def _native_check(case, row, entry, profile, display):
    """Evaluate what Android drew independently of host baselines and approval state."""
    import screen_typography
    strict = entry["strict"]
    if strict == "BLOCKED":
        return
    issues = entry["issues"]
    # Exact pixel changes remain strict failures, not functional failures by themselves.
    if "pixel change" in issues:
        entry["warning"] = "pixel change"
        issues.remove("pixel change")
    if "error" in display:
        issues.append(display["error"])
    else:
        entry["display"] = display["path"]
        entry["displaySha256"] = display["sha256"]
    if not issues:
        try:
            issues.extend(screen_typography.native_evidence(
                row, case["regions"], (entry["width"], entry["height"]), entry["variant"]))
            issues.extend(screen_typography.verify(row, entry["variant"]))
        except (KeyError, IndexError, TypeError, ValueError):
            issues.append("missing or malformed native draw metrics")
    if issues:
        entry.update(status="FAIL", strict="FAIL")
        return
    entry["status"] = "PASS"
    if not profile and not entry.get("reference"):
        entry["strict"] = "REVIEW"
    elif not profile or not entry.get("reference") or profile.get("reference") != entry["reference"]:
        entry.update(strict="BLOCKED", warning="missing or stale Android reference metrics")
        entry.pop("reference", None)
    else:
        try:
            changes = screen_typography.verify(row, entry["variant"], profile)
        except (KeyError, TypeError):
            entry.update(strict="BLOCKED", warning="invalid Android reference metrics")
            return
        if changes:
            entry.update(strict="FAIL", warning=", ".join(changes))


def rendering(folder, library=LIBRARY, *, native=False):
    import screen_typography
    cases = inputs(folder)
    observed = keyed(actual(folder))
    metrics = library / "cases" / ("typography-android.json" if native else "typography.json")
    references = library / "baselines"
    if native:
        references /= "android"
    profiles = read(metrics) if metrics.is_file() else {}
    checks = []
    sizes = 0
    for case in cases:
        variants = keyed(observed.get(case["id"], {}).get("renders", []), "variant")
        wanted = expected_variants(case)
        if variants.keys() - wanted.keys():
            raise Blocked("Unexpected render variants")
        entries = {name: inspect_render(folder, case, variants.get(name), name, size, references)
                   for name, size in wanted.items()}
        sizes += check_font_scaling(case, variants, entries)
        display = _display_evidence(folder, case) if native and wanted else {}
        for name, entry in entries.items():
            entry["strict"] = entry["status"]
            if native:
                _native_check(case, variants.get(name), entry, profiles.get(entry["key"]), display)
                continue
            if entry["status"] in ("BLOCKED", "REVIEW"):
                continue
            profile = profiles.get(entry["key"])
            issues = entry["issues"]
            if not profile or not entry.get("reference") or profile["reference"] != entry["reference"]:
                if not set(issues) - {"pixel change"}:
                    entry["status"] = "BLOCKED"
                issues.append("missing or stale approved draw metrics")
                continue
            row = variants[name]
            if any("glyphBox" not in t for t in row["draws"] if t["kind"] == "text"):
                entry.update(status="BLOCKED", strict="BLOCKED")
                issues.append("missing draw evidence")
                continue
            if not set(issues) - {"pixel change"}:
                issues.extend(screen_typography.verify(row, name, profile))
                if set(issues) - {"pixel change"}:
                    entry.update(status="FAIL", strict="FAIL")
                elif issues:
                    entry.update(status="PASS", warning="pixel change", issues=[])
        checks.extend(entries.values())
    write_json(folder / "visual.json", checks)
    counts = Counter(c["status"] for c in checks)
    pixels = [c["key"] for c in checks if c.get("delta", 0) != 0]
    matched = sum(c.get("delta") == 0 and (not native or c["strict"] == "PASS") for c in checks)
    pending = sum(c["strict"] == "REVIEW" for c in checks)
    return dict(status=aggregate(checks), total=len(checks), counts=dict(counts),
                pixelChanges=pixels, matched=matched, pending=pending,
                strict=aggregate([dict(status=c["strict"]) for c in checks]),
                timing=timing(r["ms"] for r in checks if r.get("ms") is not None),
                detail=f"{len(checks)} variants · {sizes} font size comparisons · PNG {matched}/{len(checks)} · " +
                       (f"Android baselines pending {pending} · " if native else "") +
                       " · ".join(f"{s} {n}" for s, n in counts.items()))


def execute(run, folder, step, gradle):
    """Do not let blocked optional local infrastructure suppress unrelated host work."""
    out = folder / "screens"

    def guarded(action):
        def wrapper():
            try:
                return action(out)
            except Blocked:
                raise
            except (ImportError, FileNotFoundError, ValueError) as exc:
                raise Blocked(f"{type(exc).__name__} · verify screen inputs, dependencies and fresh outputs") from exc
            except Exception as exc:
                return dict(status="FAIL", detail=f"{type(exc).__name__} · inspect local replay stage")
        return wrapper

    ready = step(run, STAGES[0], guarded(prepare))
    if ready:
        import native_qa
        native_qa.run_native(run, folder, step, gradle)
    for name, action in (("Detection", detection), ("Sequences", sequences), ("Android OCR", android_ocr),
                         ("Rendering", lambda path: rendering(path, native=True))):
        step(run, name, guarded(action))
