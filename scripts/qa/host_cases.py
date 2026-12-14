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
    for path in sorted((root / "app/src/test/java").rglob("*")):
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


def host_verdict(mode, stages, checks, *, analytics=False):
    if mode not in ("quick", "full", "release"):
        raise ValueError("Unknown host run mode")
    if any(item["status"] == "FAIL" for item in stages + checks):
        return "NO-GO"
    required = {"JVM"}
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
        required.update(("Debug build", "Lint"))
    if mode == "release":
        required.update(("Signed APK", "Release baseline"))
    if (Counter(s["name"] for s in stages) != Counter(required)
            or any(s["status"] != "PASS" for s in stages)):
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
