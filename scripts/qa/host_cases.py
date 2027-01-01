"""Map each scenario to specific, current host evidence. Never run external checks."""
from __future__ import annotations

import csv
import re
from collections import Counter

import analytics_qa

KINDS = ("behavior", "source", "artifact", "external")
FIELDS = ("id", "kind", "tests", "verified", "limits")
METHOD = re.compile(
    r"@Test\b(?:\([^\n]*?\))?\s+(?:@Config\([^\n]*\)\s+)?"
    r"(?:fun|public\s+void)\s+(?:\x60([^\x60]+)\x60|(\w+))\s*\("
)


def declared_tests(root, packages=()):
    """Guard against empty/partial Gradle discovery. The project uses one JUnit4 suite per file."""
    methods = {}
    # :app:testDebugUnitTest runs both common and debug-only JVM suites.
    sources = (root / "app/src" / variant / "java" for variant in ("test", "testDebug"))
    for path in sorted(path for source in sources for path in source.rglob("*")):
        if path.suffix not in (".kt", ".java"):
            continue
        source = path.read_text(encoding="utf-8-sig")
        if "@Test" not in source:
            continue
        package = re.search(r"(?m)^package\s+([\w.]+)", source)
        if not package or not re.search(r"\bclass\s+" + re.escape(path.stem) + r"\b", source):
            raise ValueError(f"Review test class declaration in {path.name}")
        if packages and not any((package[1]+".").startswith(f"com.fgogotran.{p}.") for p in packages):
            continue
        names = METHOD.findall(source)
        if len(names) != len(re.findall(r"@Test\b", source)):
            raise ValueError(f"Review unsupported JUnit declaration in {path.name}")
        for quoted, plain in names:
            short = path.stem + "#" + (quoted or plain)
            if short in methods:
                raise ValueError(f"Ambiguous test selector {short}")
            methods[short] = package[1] + "." + short
    if not methods:
        raise ValueError("No matching JVM test declarations")
    return methods


def host_cases(folder, methods, catalog):
    by_id = {}
    with (folder / "HOST_CASES.tsv").open(encoding="utf-8-sig", newline="") as stream:
        rows = csv.DictReader(stream, delimiter="\t")
        if rows.fieldnames != list(FIELDS):
            raise ValueError("Unexpected HOST_CASES.tsv header")
        for row in rows:
            key, kind = row["id"], row["kind"]
            if (None in row or None in row.values() or key in by_id or kind not in KINDS
                    or not row["verified"].strip() or not row["limits"].strip()):
                raise ValueError(f"Invalid host case at row {rows.line_num}")
            selectors = row["tests"].split("|") if row["tests"] else []
            if ((kind in ("behavior", "source")) != bool(selectors)
                    or len(selectors) != len(set(selectors)) or (kind == "artifact") != (key == "REL-01")):
                raise ValueError(f"Review scope and required evidence for {key}")
            for selector in selectors:
                if selector not in methods:
                    raise ValueError(f"{key} references missing JVM test {selector}")
            by_id[key] = dict(row, tests=[methods[s] for s in selectors])
    if set(by_id) != {case["id"] for case in catalog}:
        raise ValueError("HOST_CASES.tsv must cover the complete case catalog exactly once")
    return [dict(case, **by_id[case["id"]]) for case in catalog]


def evaluate(mode, cases, stages):
    """Only read the run snapshot. A refreshed report cannot upgrade results via checks.tsv."""
    evidence = {s["name"]: s for s in stages}
    tests = evidence.get("JVM", {}).get("tests", [])
    counts = Counter(t["id"] for t in tests)
    actual = {t["id"]: t["status"] for t in tests if counts[t["id"]] == 1}
    rows = []
    for case in cases:
        kind = case["kind"]
        if kind == "external" or (kind == "artifact" and mode != "release"):
            status, refs = "NOT RUN", ""
        elif kind == "artifact":
            stage = evidence.get("Signed APK", {})
            status, refs = stage.get("status", "BLOCKED"), "Signed APK"
        else:
            needed = case["tests"]
            results = [actual.get(key, "NOT RUN") for key in needed]
            if "FAIL" in results:
                status = "FAIL"
            elif not results or set(results) != {"PASS"}:
                status = "BLOCKED"
            else:
                status = "PASS"
            refs = " | ".join(f"{key} [{result}]" for key, result in zip(needed, results))
        rows.append(dict(case, status=status, evidence=refs))
    return rows


def host_verdict(mode, stages, checks, *, analytics=False, screens=False, android=False, corrected=False,
                 functional=False, native=False):
    if mode not in ("quick", "full", "release"):
        raise ValueError("Unknown host run mode")
    if functional and mode == "full":
        # Lint keeps an independent result. It must still have run.
        lint = [s for s in stages if s["name"] == "Lint"]
        if len(lint) != 1 or lint[0]["status"] not in ("PASS", "FAIL"):
            return "HOLD"
        if lint[0]["status"] == "FAIL" and not lint[0].get("executed"):
            return "NO-GO"
        stages = [s for s in stages if s["name"] != "Lint"]
    if any(item["status"] == "FAIL" for item in stages + checks):
        return "NO-GO"
    required = {"JVM"}
    if screens:
        from screen_qa import STAGES, accepted_detection
        required.update(STAGES)
        if native:
            required.remove("Desktop OCR")
            required.update(("Emulator", "Android UI", "Android replay"))
        if android:
            required.add("Android OCR")
        by_name = {stage["name"]: stage for stage in stages}
        expected = by_name.get("Screen library", {}).get("expected", [])
        frames = by_name.get("Detection", {}).get("frames", [])
        if not expected or sorted(expected) != sorted(row["id"] for row in frames):
            return "HOLD"
        if (not native and not by_name.get("Desktop OCR", {}).get("total")) or not by_name.get("Rendering", {}).get("total"):
            return "HOLD"
        if android:
            result = by_name.get("Android OCR", {})
            library = by_name["Screen library"]
            if functional:
                visual = by_name["Rendering"]
                n = library.get("variants")
                if (not n or visual.get("total") != n or visual.get("counts", {}).get("PASS") != n
                        or not all(accepted_detection(r) if native else r.get("status") == "PASS" for r in frames)):
                    return "HOLD"
            if ((not native and by_name["Desktop OCR"]["total"] != library.get("labels"))
                    or result.get("scanned") != len(expected)):
                return "HOLD"
            if corrected and (not library.get("glossarySha256")
                              or library["glossarySha256"] != result.get("glossarySha256")
                              or result.get("failed") or result.get("issues")):
                return "HOLD"
            for key, count in (("manual", "manualLabels"), ("auto", "autoLabels"), ("semi_auto", "semiLabels")):
                stats = result.get(key, {})
                n = library.get(count) if count != "manualLabels" else library.get("manualLabels", library.get("labels"))
                if not n or stats.get("total") != n or stats.get("accepted" if corrected else "exact") != n:
                    return "HOLD"
                if corrected and any(stats.get(field) not in range(n + 1)
                                     for field in ("exact", "correctedExact", "warnings")):
                    return "HOLD"
        if not by_name.get("Sequences", {}).get("sequences"):
            return "HOLD"
    if analytics:
        required.update("Node " + suite for suite in analytics_qa.SUITES)
        for stage in stages:
            if not stage["name"].startswith("Node "):
                continue
            results = stage.get("tests", [])
            if any(t["status"] == "FAIL" for t in results):
                return "NO-GO"
            if not results or any(t["status"] != "PASS" for t in results):
                return "HOLD"
    if mode != "quick":
        required.add("Debug build")
        if not functional or mode == "release":
            required.add("Lint")
    if mode == "release":
        required.update(("Signed APK", "Release baseline"))
    if (Counter(s["name"] for s in stages) != Counter(required)
            or any(s["status"] != "PASS" and not (
                android and s["name"] == "Desktop OCR" and s["status"] == "INFO"
            ) for s in stages)):
        return "HOLD"
    tests = next(s.get("tests", []) for s in stages if s["name"] == "JVM")
    if not any(t["status"] == "PASS" for t in tests) or any(
        t["status"] != "PASS" and not (t["status"] == "SKIPPED" and t.get("optional")) for t in tests
    ):
        return "HOLD"
    if mode == "quick":
        return "QUICK PASS"
    if not any(c["kind"] == "behavior" for c in checks):
        return "HOLD"
    if mode == "release" and not any(c["kind"] == "artifact" for c in checks):
        return "HOLD"
    for item in checks:
        if item["kind"] == "external" or (item["kind"] == "artifact" and mode != "release"):
            continue
        if item["status"] != "PASS":
            return "HOLD"
    return "RELEASE CHECK PASS" if mode == "release" else "FULL PASS"


def screen_verdicts(run, checks, analytics):
    """Schema 7 daily gates. A release still requires the separate release checks."""
    stages = run["stages"]
    indexed = {s["name"]: s for s in stages}
    mode = run["mode"]
    levels = dict(functional="HOLD", strict="HOLD",
                  build=indexed.get("Debug build", {}).get("status", "NOT RUN"),
                  lint=indexed.get("Lint", {}).get("status", "NOT RUN"))
    if not run["complete"]:
        return "INCOMPLETE", levels
    daily = [s for s in stages if s["name"] not in ("Signed APK", "Release baseline")] if mode == "release" else stages
    ordinary = [c for c in checks if c["kind"] != "artifact"] if mode == "release" else checks
    native = run.get("schema") == 8
    options = dict(analytics=analytics, screens=True, android=True, corrected=True, native=native)
    verdict = host_verdict("full" if mode == "release" else mode, daily, ordinary, functional=True, **options)
    observed = [t["id"] for t in indexed.get("JVM", {}).get("tests", [])]
    if verdict.endswith("PASS") and (not observed or sorted(observed) != sorted(run["expected_tests"])):
        verdict = "HOLD"
    if native and verdict.endswith("PASS"):
        for stage, expected in (("Android UI", run.get("expected_android")),
                                ("Android replay", ["com.fgogotran.overlay.NativeReplayTest#replay"])):
            evidence = indexed[stage].get("tests", [])
            if (not expected or sorted(t["id"] for t in evidence) != sorted(expected)
                    or any(t["status"] != "PASS" for t in evidence)):
                verdict = "HOLD"
    functional = "PASS" if verdict.endswith("PASS") else "FAIL" if verdict == "NO-GO" else "HOLD"
    levels["functional"] = functional
    ocr, visual = indexed.get("Android OCR", {}), indexed.get("Rendering", {})
    detection_warn = any(r.get("status") == "WARN" for r in indexed.get("Detection", {}).get("frames", []))
    if functional == "FAIL" or detection_warn or "FAIL" in (ocr.get("strict"), visual.get("strict")):
        levels["strict"] = "FAIL"
    elif (functional == "PASS" and ocr.get("strict") == visual.get("strict") == "PASS"
          and visual.get("matched") == visual.get("total") and not ocr.get("warned")
          and all(ocr[m].get("strictExact") == ocr[m]["total"] and ocr[m]["warnings"] == 0
                  for m in ("manual", "auto", "semi_auto"))):
        levels["strict"] = "PASS"
    if mode == "release":
        release = host_verdict(mode, stages, checks, **options)
        if release.endswith("PASS") and levels["strict"] != "PASS":
            release = "NO-GO" if levels["strict"] == "FAIL" else "HOLD"
        return release, levels
    return ("FUNCTIONAL PASS" if functional == "PASS" else verdict), levels
