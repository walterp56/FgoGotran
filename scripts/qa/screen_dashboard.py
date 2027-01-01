"""Self-contained offline viewer. Only the explicitly indexed fixtures are linked."""
from __future__ import annotations

import json
from pathlib import Path
from screen_qa import read, keyed, expected_variants, manual_labels


def _rows(path):
    if path.is_file():
        try:
            return read(path)
        except (ValueError, OSError):
            pass
    return []


def comparison(folder, run, cases):
    """Prior observations are informational only. Never promote a capture to a baseline."""
    def identities(rows):
        return {r["id"]: {k: v for k, v in r.items() if k != "image"} for r in rows}

    current = identities(cases)
    candidates = folder.parent.glob(f"*-{run['mode']}-*/results.json")
    for file in sorted(candidates, key=lambda p: p.parent.name.rsplit("-", 1)[-1], reverse=True):
        if file.parent == folder:
            continue
        try:
            old = read(file)
            if (old.get("schema") != run["schema"] or not old.get("complete") or old["started"] >= run["started"]
                    or old["mode"] != run["mode"] or old.get("area") != run.get("area")):
                continue
            there = file.parent / "screens"
            prior = identities(read(there / "input.json"))
            shared = {k for k in current if current[k] == prior.get(k)}
            if not shared:
                continue
            stages, prev = keyed(run["stages"], "name"), keyed(old["stages"], "name")
            def frames(group):
                return {r["id"]: tuple(r.get(k) for k in ("status", "boxes", "diamond", "namePlate"))
                        for r in group["Detection"]["frames"] if r["id"] in shared}

            def measurements(path, name):
                if name == "android":
                    return {(r["case"], r["mode"] + "/" + r["region"]): r["source"]
                            for r in read(path / "android-ocr.json") if r["case"] in shared}
                if name == "ocr":
                    return {(r["case"], r["region"]): r["actual"] for r in read(path / "ocr.json")
                            if r["case"] in shared}
                return {r["key"]: r["sha256"] for r in read(path / "visual.json")
                        if r["key"].split("/")[0] in shared and "sha256" in r}

            def change(a, b):
                common = a.keys() & b.keys()
                return {"n": len(common), "changed": sorted({(k[0] if isinstance(k, tuple) else k)
                        + ("/" + k[1] if isinstance(k, tuple) else "") for k in common if a[k] != b[k]})}

            counts = {"偵測": change(frames(prev), frames(stages))}
            series = [("visual", "PNG")] if run["schema"] >= 8 else [("ocr", "OCR"), ("visual", "PNG")]
            for name, label in series:
                counts[label] = change(measurements(there, name), measurements(folder / "screens", name))
            if run["schema"] >= 5:
                counts["Android OCR"] = change(measurements(there, "android"), measurements(folder / "screens", "android"))
            times = {}
            if current == prior:
                for name in ("Detection", "Desktop OCR", "Rendering", "Android OCR"):
                    if name not in stages or name not in prev:
                        continue
                    a, b = prev[name]["timing"], stages[name]["timing"]
                    if a.get("n") and a["n"] == b.get("n"):
                        times[name] = [round(b[k]-a[k], 3) for k in ("p50", "p95")]
            return dict(start=old["started"], head=old["head"][:10], counts=counts, times=times)
        except (OSError, ValueError, KeyError, TypeError, AttributeError):
            continue
    return None


def dashboard(folder, run):
    root = folder / "screens"
    stages = {s["name"]: s for s in run["stages"]}
    detection = keyed(stages.get("Detection", {}).get("frames", []))
    raw = _rows(root / "results.json")
    draws = {(row["id"], v["variant"]): v for row in raw for v in row["renders"]}
    cards = {}
    cases = _rows(root / "input.json")
    for row in cases:
        key = row["id"]
        case = {k: row[k] for k in ("id", "size", "kind", "count")}
        case["source"] = "../../../real_fgo_screens/originals/" + Path(row["image"]).name
        case["detection"] = detection.get(key, {"status": "BLOCKED"})
        case.update(ocr=[], android=[], views=[], labels=len(row["regions"]),
                    manualLabels=len(manual_labels(row)), variants=len(expected_variants(row)))
        cards[key] = case
    native = run["schema"] >= 8
    if not native:
        for result in _rows(root / "ocr.json"):
            cards[result["case"]]["ocr"].append({k: v for k, v in result.items() if k != "boxes"})
    if run["schema"] >= 5:
        for result in _rows(root / "android-ocr.json"):
            cards[result["case"]]["android"].append(result)
    for v in _rows(root / "visual.json"):
        key, variant = v["key"].split("/")
        if native and v.get("display") == f"display/{key}.jpg":
            cards[key]["display"] = "screens/" + v["display"]
        info = draws.get((key, variant), {})
        fonts = sorted({round(t["fontPx"], 1) for t in info.get("draws", []) if t["kind"] == "text"})
        colors = list(dict.fromkeys(t["color"] for t in info.get("regions", [])))
        faces = sorted({t["face"] for t in info.get("draws", []) if t.get("face")})
        cards[key]["views"].append(dict(v, fonts=fonts, faces=faces, colors=colors, regions=info.get("regions", [])))
    metrics = []
    for stage in stages.values():
        metric = {k: stage[k] for k in ("name", "status", "detail", "timing") if k in stage}
        metric["failed"] = [r["id"] for r in stage.get("tests", []) if r["status"] == "FAIL"]
        metrics.append(metric)
    coverage = [{k: c[k] for k in ("id", "title", "status", "verified", "limits")} for c in run["cases"]]
    if native:
        for test in stages.get("Android UI", {}).get("tests", []):
            suite, _, name = test["id"].rpartition("#")
            coverage.append(dict(id=suite.split(".")[-1], title=name, status=test["status"],
                                 verified="Android 15 模擬器", limits="離線測試"))
    data = dict(decision=run["decision"], levels=run.get("levels"), head=run["head"][:10], version=run["version"], start=run["started"],
                mode=run["mode"], metrics=metrics, cases=list(cards.values()), android=run["schema"] >= 5, native=native,
                corrected=run["schema"] >= 6, previous=comparison(folder, run, cases) if cases else None,
                coverage=coverage)
    payload = json.dumps(data, ensure_ascii=False, allow_nan=False).replace("<", "\\u003c")
    template = Path(__file__).with_name("screen_dashboard.html").read_text(encoding="utf-8")
    (folder / "index.html").write_text(template.replace("/*PAYLOAD*/", payload), encoding="utf-8")
