"""Evidence formats. No Gradle, adb, network or repository discovery in this module."""
from __future__ import annotations

import csv
import html
import json
import math
import re
import statistics
import struct
from collections import Counter, defaultdict
from pathlib import Path

import analytics_qa
from host_cases import evaluate, host_verdict, screen_verdicts

STATUSES = ("PASS", "FAIL", "PARTIAL", "BLOCKED", "SKIPPED", "NOT RUN")
TIMING_FIELDS = ("scenario", "setup", "pair", "stage", "baseline_ms", "candidate_ms")
CHECK_FIELDS = ("id", "status", "observation", "evidence")


def read_cases(folder: Path) -> list[dict]:
    cases = {}
    for name in ("TEST_MATRIX.md", "REGRESSION_CASES.md"):
        before = len(cases)
        for line in (folder / name).read_text(encoding="utf-8-sig").splitlines():
            line = line.strip()
            if not line.startswith("|") or re.match(r"^\|\s*(ID\s*\||:?-+)", line):
                continue
            key, priority, scope, title, steps, expected = map(str.strip, line.strip("| ").split("|"))
            if (not re.fullmatch(r"[A-Z]+-\d{2,3}", key) or key in cases
                    or priority not in ("P0", "P1", "P2") or scope not in ("full", "release", "optional")
                    or not all((title, steps, expected))):
                raise ValueError(f"Invalid or duplicate case in {name}: {key}")
            cases[key] = dict(id=key, priority=priority, scope=scope, title=title, steps=steps, expected=expected)
        if len(cases) == before:
            raise ValueError(f"No QA cases in {name}")
    return list(cases.values())


def write_json(path, value):
    tmp = path.with_suffix(".tmp")
    tmp.write_text(json.dumps(value, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
    tmp.replace(path)


def create_inputs(folder, cases):
    with (folder / "checks.tsv").open("x", encoding="utf-8", newline="") as stream:
        writer = csv.writer(stream, delimiter="\t")
        writer.writerow(CHECK_FIELDS)
        for case in cases:
            writer.writerow([case["id"], "NOT RUN", "", ""])
    with (folder / "timings.csv").open("x", encoding="utf-8", newline="") as stream:
        csv.writer(stream).writerow(TIMING_FIELDS)
    (folder / "screenshots").mkdir()


def read_checks(folder, cases):
    checked = {}
    with (folder / "checks.tsv").open(encoding="utf-8-sig", newline="") as stream:
        rows = csv.DictReader(stream, delimiter="\t")
        if rows.fieldnames != list(CHECK_FIELDS):
            raise ValueError("Unexpected checks.tsv header")
        for row in rows:
            key = row["id"]
            if None in row or None in row.values() or key in checked or row["status"] not in STATUSES:
                raise ValueError(f"Invalid check or duplicate ID {key}")
            if row["status"] != "NOT RUN" and not row["observation"].strip():
                raise ValueError(f"{key} needs an observation or reason")
            if row["status"] in ("PASS", "FAIL", "PARTIAL") and not row["evidence"].strip():
                raise ValueError(f"{key} needs evidence")
            checked[key] = row
    if set(checked) != {case["id"] for case in cases}:
        raise ValueError("checks.tsv IDs differ from the original run")
    return [dict(case, **checked[case["id"]]) for case in cases]


def paired_times(path):
    groups = defaultdict(dict)
    with path.open(encoding="utf-8-sig", newline="") as stream:
        rows = csv.DictReader(stream)
        if rows.fieldnames != list(TIMING_FIELDS):
            raise ValueError("Unexpected timings.csv header")
        for row in rows:
            if None in row or not all(v and v.strip() for v in row.values()):
                raise ValueError(f"Missing or extra timing field at line {rows.line_num}")
            scenario, setup, pair, stage, old, new = [row[k].strip() for k in TIMING_FIELDS]
            values = float(old), float(new)
            group = groups[scenario, setup, stage]
            if pair in group or any(not math.isfinite(v) or v < 0 for v in values):
                raise ValueError(f"Invalid or duplicate timing at line {rows.line_num}")
            group[pair] = values
    results = []
    for (scene, setup, stage), pairs in sorted(groups.items()):
        old, new = zip(*pairs.values())
        item = dict(scenario=scene, setup=setup, stage=stage, n=len(pairs),
                    baseline_range=[min(old), max(old)], candidate_range=[min(new), max(new)],
                    baseline=statistics.median(old), candidate=statistics.median(new),
                    median_delta=statistics.median(b-a for a, b in pairs.values()))
        if len(pairs) >= 20:
            i = math.ceil(len(pairs)*.95) - 1
            item.update(baseline_p95=sorted(old)[i], candidate_p95=sorted(new)[i])
        results.append(item)
    return results


def visual_pairs(folder):
    """Local, side-by-side and blink comparison. Never send screenshots to a server."""
    files = defaultdict(dict)
    for path in (folder / "screenshots").glob("*.png"):
        m = re.fullmatch(r"([A-Za-z0-9_-]+)\.(base|current)\.png", path.name)
        if m:
            files[m[1]][m[2]] = path
    sections = []
    pairs = {}
    for key, paths in sorted(files.items()):
        sizes = set()
        for path in paths.values():
            with path.open("rb") as stream:
                header = stream.read(24)
            if len(header) != 24 or header[:8] != b"\x89PNG\r\n\x1a\n" or header[12:16] != b"IHDR":
                raise ValueError(f"Invalid PNG header for {key}")
            sizes.add(struct.unpack(">II", header[16:24]))
        result = "incomplete" if len(paths) != 2 else "size mismatch" if len(sizes) != 1 else "review"
        pairs[key] = result
        sections.append(f"<h2>{html.escape(key)} · {result}</h2>")
        if result == "review":
            sections.append('<label><input type="checkbox"> 疊放兩張，游標移入時切換</label>')
        sections.append("<div>" + "".join(
            f'<img alt="{which}" src="screenshots/{paths[which].name}">'
            for which in ("base", "current") if which in paths) + "</div>")
    page = """<!doctype html><meta charset="utf-8">
<meta http-equiv="Content-Security-Policy" content="default-src 'none'; img-src 'self' file:; style-src 'unsafe-inline'">
<title>FgoGotran QA</title><style>body{background:#161b26;color:#efefef;font:16px system-ui}
div{display:flex;align-items:flex-start;position:relative}img{width:50%}
label:has(:checked)+div img{width:100%}label:has(:checked)+div img+img{position:absolute;opacity:0}
label:has(:checked)+div:hover img+img{opacity:1}</style>
<h1>左為基準，右為候選版本</h1>請逐張核對文字、位置、遮蓋和裁切。"""
    (folder / "compare.html").write_text(page + "\n".join(sections), encoding="utf-8")
    return pairs


def verdict(mode, stages, checks):
    """Schema 1 only. Preserve the device requirements of historical reports."""
    if any(s["status"] == "FAIL" for s in stages) or any(
            c["status"] == "FAIL" and c["priority"] != "P2" for c in checks):
        return "NO-GO"
    expected = {"JVM"}
    if mode != "quick":
        expected.update(("Debug build", "Lint", "Android instrumentation"))
    if mode == "release":
        expected.update(("Signed APK", "Release baseline"))
    if any(s["status"] != "PASS" for s in stages) or not expected.issubset(s["name"] for s in stages):
        return "HOLD"
    if mode == "quick":
        return "QUICK PASS"
    required = [c for c in checks if c["scope"] != "optional"]
    if mode == "release" and not any(c["scope"] == "release" for c in required):
        return "HOLD"
    if not required or any(c["priority"] == "P0" and c["status"] != "PASS" for c in required):
        return "HOLD"
    if any(c["status"] != "PASS" for c in required) or any(c["status"] == "FAIL" for c in checks):
        return "CONDITIONAL"
    return "GO" if mode == "release" else "FULL PASS"


def cell(value):
    return str(value).replace("|", r"\|").replace("\r", " ").replace("\n", " ")


def summary(rows):
    counts = Counter(r["status"] for r in rows)
    return " · ".join(f"{s} {counts[s]}" for s in STATUSES if counts[s]) or "—"


def host_summary(folder, run, checks):
    """Write a compact report. Full test references stay in the TSV and JSON."""
    with (folder / "checks.tsv").open("w", encoding="utf-8", newline="") as stream:
        fields = ["id", "kind", "title", "status", "verified", "limits", "evidence"]
        writer = csv.DictWriter(stream, fields, delimiter="\t", extrasaction="ignore")
        writer.writeheader()
        writer.writerows(checks)
    lines = ["", "## 電腦端驗收", "",
             "本輪只驗證列出的本機行為、原始碼規則或 APK 靜態資訊。未操作手機、模擬器、FGO 或真實服務。",
             "不代表通過實機驗收或獲准發佈。完整測試方法及證據見 [checks.tsv](checks.tsv)。", ""]
    if run.get("schema") == 8:
        lines[3] = "以下為 JVM 補充證據。模擬器驗收及未通過項目請見上方 Android UI、重播、OCR 與渲染。"
    if checks:
        for kind, title in (("behavior", "行為與重播"), ("source", "僅原始碼或資源"),
                            ("artifact", "正式 APK 靜態查驗"), ("external", "範圍外")):
            lines.append(f"- {title}　{summary(c for c in checks if c['kind'] == kind)}")
        lines.extend(["", "| ID | 項目 | 類別 | 本機結果 | 本機檢查範圍 | 未涵蓋 |",
                      "|---|---|---|---|---|---|"])
        for c in checks:
            lines.append("| " + " | ".join(cell(c[k]) for k in (
                "id", "title", "kind", "status", "verified", "limits")) + " |")
    else:
        lines.append("快速模式只核對指定範圍，未驗收完整清單。")
    slow = sorted((t for s in run["stages"] if s["name"] == "JVM" for t in s.get("tests", []) if t.get("seconds")),
                  key=lambda t: t["seconds"], reverse=True)[:5]
    if slow:
        lines.extend(["", "## 本機耗時最長的五項 JVM 測試", "",
                      "含測試環境成本，無法推算手機 OCR 或上屏延遲。", ""])
        lines.extend(f"- {test['seconds']:.3f} s · {cell(test['id'])}" for test in slow)
    return lines


def render(folder):
    run = json.loads((folder / "run.json").read_text(encoding="utf-8"))
    host = run.get("schema") in (2, 3, 4, 5, 6, 7, 8)
    levels = {}
    if host:
        stages = run["stages"]
        checks = evaluate(run["mode"], run["cases"], stages)
        times, visual = [], {}
        analytics = 3 <= run["schema"] <= 7 and analytics_qa.required(run["mode"], run.get("area"))
        screens = run["schema"] >= 4 and (run["mode"] != "quick" or run.get("screens"))
        if screens and run["schema"] >= 7:
            decision, levels = screen_verdicts(run, checks, analytics)
        else:
            decision = host_verdict(run["mode"], stages, checks, analytics=analytics, screens=screens,
                                    android=screens and run["schema"] >= 5,
                                    corrected=run["schema"] >= 6) if run["complete"] else "INCOMPLETE"
            observed = [t["id"] for s in stages if s["name"] == "JVM" for t in s.get("tests", [])]
            if decision.endswith("PASS") and (not run["expected_tests"]
                                             or sorted(observed) != sorted(run["expected_tests"])):
                decision = "HOLD"
    elif run.get("schema", 1) == 1:
        checks = read_checks(folder, run["cases"])
        times = paired_times(folder / "timings.csv")
        if not times and any(c["id"] == "PERF-01" and c["status"] == "PASS" for c in checks):
            raise ValueError("PERF-01 cannot pass without paired timings")
        visual = visual_pairs(folder)
        stages = run["stages"]
        decision = verdict(run["mode"], stages, checks) if run["complete"] else "INCOMPLETE"
    else:
        raise ValueError("Unsupported QA report format")
    results = dict(run, decision=decision, cases=checks, timings=times, visual=visual)
    if levels:
        results["levels"] = levels
    write_json(folder / "results.json", results)
    lines = [
        f"# FgoGotran {'Android ' if run.get('schema') == 8 else 'PC ' if host else ''}QA · {decision}", "",
        f"{run['version']} · {run['mode']} {run.get('area') or ''} · {run['started']} · `{run['head']}`", "",
        f"比較基準 {run['baseline'] or '未指定'} · 工作目錄變更 {len(run['dirty'])} 項。",
        "只採計本輪證據，通過不代表完成發佈。", "",
        "## 自動檢查", "", "| 項目 | 結果 | 證據 |", "|---|---|---|"]
    for s in stages:
        elapsed = f" · {s['seconds']:.2f} s" if "seconds" in s else ""
        lines.append(f"| {s['name']} | {s['status']} | {cell(s['detail'])}{elapsed} |")
    for apk in run.get("debug", []):
        lines.append(f"| {apk['variant']} | SHA-256 | {apk['sha256']} |")
    if host:
        if screens:
            from screen_dashboard import dashboard
            try:
                dashboard(folder, results)
                lines.extend(["", "[真實遊戲畫面與測試明細](index.html)", ""])
            except (ValueError, OSError, KeyError, TypeError, AttributeError) as error:
                if decision.endswith("PASS"):
                    decision = "HOLD"
                    if levels:
                        levels.update(functional="HOLD", strict="HOLD")
                    lines[0] = "# FgoGotran PC QA · HOLD"
                results.update(decision=decision, dashboard_error=type(error).__name__)
                write_json(folder / "results.json", results)
                lines.extend(["", "儀表板資料不完整，請檢查本機 screens 目錄。", ""])
            if levels:
                level_summary = " · ".join(f"{k.upper()} {v}" for k, v in levels.items())
                print(level_summary)
                lines[2:2] = [f"**{level_summary}**", "",
                              "日常驗收看 Functional，Lint 獨立列示。Strict 另要求 Android 修正前後正文逐字相符、"
                              "無辨識提醒、全部 PNG 像素一致。發佈另有檢查。", ""]
                for stage in stages:
                    if stage["name"] == "Rendering" and stage.get("pixelChanges"):
                        lines.extend(["- 像素差異 · " + ", ".join(stage["pixelChanges"]), ""])
            if run["schema"] >= 6:
                lines.extend(["Android 日服劇情掃描分別記錄原始及日文修正後的逐字相符數。驗收允許指定格式等價，"
                              "WARN 計入驗收，原因見下方。桌面 OCR 僅作診斷，靜態重播無法證明實機時序。", ""])
            elif run["schema"] == 5:
                lines.extend(["Android 日服劇情重播以手動、半自動背景和 AUTO 掃描產出的正文逐字驗收。"
                              "桌面原始 OCR 僅作診斷。備援使用同張原圖重播，無法證明實機時序。", ""])
            for stage in stages:
                if stage["name"] == "Android OCR" and stage.get("warningDetails"):
                    for case, region, reason in stage["warningDetails"]:
                        lines.append(f"- Android OCR WARN · {case} · {region} · {reason}")
                elif stage["name"] == "Android OCR" and stage.get("warned"):
                    lines.append("- Android OCR 換行提醒 · " + ", ".join(stage["warned"]))
                if stage["name"] == "Android OCR" and stage.get("failed"):
                    lines.append("- Android OCR 文字差異 · " + ", ".join(stage["failed"]))
                for row in stage.get("frames", []):
                    if row["status"] != "PASS":
                        detail = f"選項預期 {row['expected']}，偵測 {row['actual']}"
                        if row.get("attempts"):
                            detail += " · AUTO " + row["target"] + " / " + " → ".join(
                                a["result"] for a in row["attempts"])
                        if row.get("semiAttempts"):
                            detail += " · 半自動背景 " + row["semiTarget"] + " / " + " → ".join(
                                a["result"] for a in row["semiAttempts"])
                        if "strict diamond shape" in row["issues"]:
                            detail += f" · 菱形形狀 {row['diamond']} · 菱形線索 {row.get('diamondEvidence')}"
                        lines.append(f"- {row['id']} · {row['status']} · {detail} · {cell(' / '.join(row['issues']))}")
        for stage in stages:
            if stage["name"] != "Lint" or not stage.get("findings"):
                continue
            lines.extend(["", "## Lint 錯誤明細", ""])
            if any(f["allowed"] for f in stage["findings"]):
                lines.extend(["**⚠ 既有錯誤仍未修正，僅 full 允許。release 仍會攔截。**", ""])
            for finding in stage["findings"]:
                label = "⚠ 既有例外" if finding["allowed"] else "攔截"
                lines.append(f"- {label} · {finding['severity']} · {cell(finding['id'])} · "
                             f"`{cell(finding['file'])}:{cell(finding['line'])}`")
    for s in stages:
        tests = s.get("tests", [])
        if tests:
            lines.extend(["", f"**{s['name']}**　{summary(tests)}", ""])
            problems = [t for t in tests if t["status"] != "PASS"]
            problems.sort(key=lambda t: (t["status"] != "FAIL", bool(t.get("optional"))))
            lines.extend(
                f"- {t['status']}　{cell(t['id'])}" + (f" · {cell(t['detail'])}" if t.get("detail") else "")
                for t in problems[:20]
            )
            if len(problems) > 20:
                lines.append(f"- 另有 {len(problems)-20} 項，詳見 [results.json](results.json)。")
    if host:
        lines.extend(host_summary(folder, run, checks))
    elif checks:
        lines.extend(["", "## 場景驗收", "",
                      "必要　" + summary(c for c in checks if c["scope"] != "optional"), "",
                      "選填　" + summary(c for c in checks if c["scope"] == "optional"), "",
                      "| ID | 優先 | 範圍 | 項目 | 結果 | 觀察 | 證據 |", "|---|---|---|---|---|---|---|"])
        for c in checks:
            lines.append("| " + " | ".join(cell(c[k]) for k in (
                "id", "priority", "scope", "title", "status", "observation", "evidence")) + " |")
        lines.extend(["", "## 畫面及效能", "",
                      "[本機截圖比較](compare.html)　" + (cell(visual) if visual else "沒有配對截圖"), "",
                      "以毫秒比較相同條件。Δ 為各對差值的中位數，正值代表變慢。至少 20 對才列 p95。", ""])
        for t in times:
            desc = f"{t['scenario']} / {t['setup']} / {t['stage']}"
            p95 = f" · p95 {t['baseline_p95']} → {t['candidate_p95']}" if "baseline_p95" in t else ""
            ranges = f" · 範圍 {t['baseline_range']} → {t['candidate_range']}"
            lines.append(f"- {cell(desc)} · n={t['n']} · p50 {t['baseline']} → {t['candidate']} · Δ {t['median_delta']:+.1f}{p95}{ranges}")
        if not times:
            lines.append("沒有配對計時資料。")
    lines.extend(["", "## 變更範圍", ""])
    if not run["dirty"] and not run["changed"]:
        lines.append("未提供差異或沒有路徑變更。")
    lines.extend(f"- `{cell(p)}`" for p in run["dirty"] + run["changed"])
    (folder / "REPORT.md").write_text("\n".join(lines) + "\n", encoding="utf-8")
    return decision
