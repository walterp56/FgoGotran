"""PC-only Android QA. No install, device discovery or live FGO steps."""
from __future__ import annotations

import argparse
import datetime as dt
import json
import os
from pathlib import Path
import re
import shutil
import sys
import time
import xml.etree.ElementTree as ET

import analytics_qa
from android_qa import Blocked, command, inspect_apk
from host_cases import declared_tests, host_cases
from qa_report import read_cases, render, summary, write_json

ROOT = Path(__file__).resolve().parents[2]
OUTPUT = ROOT / "build/qa"
APP = ROOT / "app/build"
AREAS = {
    "core": "runner game network story",
    "ui": "ui overlay localization",
    "ocr": "ocr accessibility overlay crop",
    "story": "story storylibrary runner",
    "voice": "speech voice runner",
    "subtitles": "battle dialoguesubtitle speech",
    "translation": "translation network text",
    "analytics": "analytics",
}
# These opt-in methods return early or assume a response recording. Suppress external
# inputs/exports for repeatable runs and always show the limitation in the evidence.
OPTIONAL_METHODS = (
    "AtlasStoryPromptEvaluationTest#exportExactGeneralWireRequestsWhenFixtureIsExplicitlyProvided",
    "AtlasStoryPromptEvaluationTest#validateRecordedResponsesWithProductionContractsWhenProvided",
    "GeneralPromptEvaluationFixtureTest#validate imported recorded outputs with production contracts when explicitly provided",
    "EmphasisCollectedResponseTest#collected A B results never leak controls or drop translated body",
)


def now():
    return dt.datetime.now(dt.timezone.utc).isoformat(timespec="seconds")


def git(*args):
    rc, text = command(["git", "--no-optional-locks", "-c", "core.quotepath=false", *args], cwd=ROOT)
    if rc:
        raise Blocked("Cannot read Git state or comparison commit")
    return text.rstrip()


def identity():
    return (git("rev-parse", "HEAD"),
            git("status", "--porcelain=v1", "--untracked-files=all").splitlines())


def source_version():
    text = (ROOT / "app/build.gradle.kts").read_text(encoding="utf-8")
    version = re.search(r'(?m)^\s*versionName\s*=\s*"([\w.-]+)"', text)
    code = re.search(r"(?m)^\s*versionCode\s*=\s*(\d+)", text)
    if not version or not code:
        raise Blocked("Review current version declarations in app/build.gradle.kts")
    return version[1], int(code[1])


def unit_result(directory, start_ns, rc, expected=()):
    tests = []
    seen = set()
    for path in sorted(directory.glob("TEST-*.xml")):
        if path.stat().st_mtime_ns < start_ns:
            continue
        root = ET.parse(path).getroot()
        for case in root.iter("testcase"):
            name = case.attrib["classname"] + "#" + case.attrib["name"]
            if name in seen:
                raise ValueError("Duplicate JUnit test result")
            seen.add(name)
            suite = case.attrib["classname"].rsplit(".", 1)[-1]
            optional = f"{suite}#{case.attrib['name']}" in OPTIONAL_METHODS
            if case.find("failure") is not None or case.find("error") is not None:
                status = "FAIL"
            elif optional or case.find("skipped") is not None:
                status = "SKIPPED"
            else:
                status = "PASS"
            tests.append(dict(id=name, status=status, optional=optional,
                              seconds=float(case.get("time", 0))))
    missing = set(expected) - seen
    tests.extend(dict(id=name, status="NOT RUN") for name in sorted(missing))
    if rc or any(t["status"] == "FAIL" for t in tests):
        status = "FAIL"
    elif missing or not any(t["status"] == "PASS" for t in tests):
        status = "BLOCKED"
    elif any(t["status"] == "SKIPPED" and not t["optional"] for t in tests):
        status = "PARTIAL"
    else:
        status = "PASS"
    return dict(name="JVM", status=status, tests=tests, detail=(
        f"Gradle exit {rc} · {summary(tests)} · app/build/reports/tests/testDebugUnitTest/index.html"
        if seen else f"Gradle exit {rc} · no fresh JUnit results"))


# Reviewed at 62da862. Each full-only exception covers exactly one occurrence.
# Keep source positions strict so moved or edited findings require review.
_SRC = "app/src/main/java/com/fgogotran/"
FULL_LINT_EXCEPTIONS = {
    ("WrongCall", _SRC + "overlay/DialoguePlaybackView.kt", "220", "15",
     "super.onDraw(canvas)"),
    ("WrongConstant", _SRC + "dialoguesubtitle/DialogueSubtitleOverlay.kt", "173", "35",
     ".setBreakStrategy(Layout.BREAK_STRATEGY_SIMPLE)"),
    ("AppCompatCustomView", _SRC + "overlay/DialoguePlaybackView.kt", "14", "57",
     "internal class DialoguePlaybackView(context: Context) : ImageView(context) {"),
    ("AppCompatCustomView", _SRC + "overlay/RubyTextView.kt", "17", "49",
     "internal class RubyTextView(context: Context) : TextView(context) {"),
}


def lint_result(path, rc, mode):
    if not path.is_file():
        return dict(status="FAIL" if rc else "BLOCKED", detail=f"Gradle exit {rc} · no lint XML")
    root = ET.parse(path).getroot()
    if root.tag != "issues" or any(e.tag != "issue" or e.get("severity") not in
                                  ("Fatal", "Error", "Warning", "Information", "Informational", "Ignore")
                                  for e in root):
        raise ValueError("Unexpected lint XML")
    remaining = FULL_LINT_EXCEPTIONS.copy() if mode == "full" else set()
    findings = []
    for issue in root:
        if issue.get("severity") not in ("Error", "Fatal"):
            continue
        locations = issue.findall("location")
        loc = locations[0].attrib if locations else {}
        source = Path(loc.get("file", "").replace("\\", "/"))
        # Never write local absolute paths into the summary.
        file = (ROOT / source).resolve()
        relative = file.relative_to(ROOT).as_posix() if file.is_relative_to(ROOT) else "?"
        key = (issue.get("id", "?"), relative, loc.get("line", "?"), loc.get("column", "?"),
               issue.get("errorLine1", "").strip())
        allowed = issue.get("severity") == "Error" and len(locations) == 1 and key in remaining
        if allowed:
            remaining.remove(key)
        findings.append(dict(id=key[0], file=relative, line=key[2], severity=issue.get("severity"),
                             allowed=allowed))
    warnings = sum(e.get("severity") == "Warning" for e in root)
    allowed_count = sum(f["allowed"] for f in findings)
    blocking = len(findings) - allowed_count
    report = path.name if mode == "full" else "app/build/reports/lint-results-debug.xml"
    note = f"⚠ full 既有例外 {allowed_count} · " if allowed_count else ""
    return dict(status="FAIL" if rc or blocking else "PASS",
                detail=f"Gradle exit {rc} · {len(findings)} errors · {warnings} warnings · "
                       f"{note}攔截 {blocking} · {report}",
                errors=[f["id"] for f in findings], findings=findings, warnings=warnings)


def gradle_home():
    return Path(os.environ.get("GRADLE_USER_HOME") or Path.home() / ".gradle")


def local_jdk():
    # Match gradle-daemon-jvm.properties before starting Gradle. Studio's
    # bundled runtime can be newer than the project's Kotlin compiler supports.
    policy = (ROOT / "gradle/gradle-daemon-jvm.properties").read_text(encoding="utf-8")
    version = re.search(r"(?m)^toolchainVersion=(\d+)$", policy)
    if not version or "toolchainVendor=JETBRAINS" not in policy.splitlines():
        raise Blocked("Review the project's Gradle daemon JDK requirement")
    homes = [Path(os.environ["JAVA_HOME"])] if os.environ.get("JAVA_HOME") else []
    homes.append(Path("C:/Program Files/Android/Android Studio/jbr"))
    homes.extend(sorted((gradle_home() / "jdks").glob("*")))
    homes.extend(sorted((Path.home() / ".jdks").glob("*")))
    if java := shutil.which("java"):
        homes.append(Path(java).resolve().parents[1])
    for home in homes:
        release = home / "release"
        if not (release.is_file() and (home / "bin" / ("javac.exe" if os.name == "nt" else "javac")).is_file()):
            continue
        metadata = release.read_text(encoding="utf-8")
        if 'IMPLEMENTOR="JetBrains' in metadata and f'JAVA_VERSION="{version[1]}.' in metadata:
            return home.resolve()
    raise Blocked(f"No local JetBrains JDK {version[1]} matching gradle-daemon-jvm.properties")


def cached_gradle():
    # A cold wrapper may download Gradle before --offline takes effect.
    config = (ROOT / "gradle/wrapper/gradle-wrapper.properties").read_text(encoding="utf-8")
    dist = re.search(r"(?m)^distributionUrl=.*/(gradle-[\d.]+)-(bin|all)\.zip\s*$", config)
    if not dist:
        raise Blocked("Review the configured Gradle distribution")
    archive = dist[1] + "-" + dist[2]
    exe = "gradle.bat" if os.name == "nt" else "gradle"
    candidates = [marker.parent / dist[1] / "bin" / exe
                  for marker in (gradle_home() / "wrapper/dists" / archive).glob("*/" + archive + ".zip.ok")]
    matches = [path for path in candidates if path.is_file()]
    if len(matches) != 1:
        raise Blocked(f"Need one locally installed {archive} in the Gradle wrapper cache")
    return matches[0]


def gradle(*tasks):
    os.environ["JAVA_HOME"] = str(local_jdk())
    rc, output = command([str(cached_gradle()), *tasks, "--offline", "--console=plain", "--no-build-cache",
                          "--no-scan", "-Pandroid.builder.sdkDownload=false",
                          "-Porg.gradle.java.installations.auto-download=false",
                          "--init-script", str(ROOT / "scripts/qa/host.init.gradle")],
                         timeout=2400, cwd=ROOT)
    if rc and "QA missing local Robolectric runtime" in output:
        raise Blocked("Missing Robolectric runtime in the local Maven cache")
    if rc and re.search("available for offline mode|offline mode.*cache", output, re.I):
        raise Blocked("Missing cached Gradle dependencies. Review dependency access before retrying.")
    return rc


def step(run, name, action):
    print(f"  {name}", flush=True)
    start = time.monotonic()
    try:
        entry = action()
    except Blocked as error:
        entry = dict(status="BLOCKED", detail=str(error))
    except (OSError, ET.ParseError, ValueError, KeyError, IndexError, TypeError) as error:
        # Never persist command output, paths to private inputs or exception contents.
        entry = dict(status="FAIL", detail=f"{type(error).__name__} · check {name} inputs and local tool reports")
    entry.update(name=name, seconds=round(time.monotonic() - start, 2))
    run["stages"].append(entry)
    print(f"    {entry['status']} · {entry['detail']}", flush=True)
    return entry["status"] == "PASS"


def run_checks(args, run, version, code, expected, folder):
    quick = args.mode == "quick"
    # Process-local only. Never override Android owner analytics settings.
    for key in list(os.environ):
        if key.startswith(("FGO_ATLAS_EVAL_", "FGO_TRANSLATION_EVAL_", "FGO_EMPHASIS_EVAL_")) or key in (
                "FGO_CHOICE_PREVIEW_DIR", "FGO_LOCAL_EXPORT_PROMPTS"):
            os.environ.pop(key)
    os.environ["FGO_HOST_QA"] = "1"

    def unit():
        filters = []
        if quick:
            for package in AREAS[args.area].split():
                filters.extend(["--tests", f"com.fgogotran.{package}.*"])
        start = time.time_ns()
        rc = gradle(":app:testDebugUnitTest", "--rerun", *filters)
        return unit_result(APP / "test-results/testDebugUnitTest", start, rc, expected)

    step(run, "JVM", unit)
    if analytics_qa.required(args.mode, args.area):
        for suite in analytics_qa.SUITES:
            step(run, "Node " + suite, lambda s=suite: analytics_qa.node_result(ROOT, s))
    if quick:
        return

    def debug():
        rc = gradle(":app:assembleDebug")
        apk = APP / "outputs/apk/debug/app-debug.apk"
        if not rc and (not apk.is_file() or not apk.stat().st_size):
            raise Blocked("Missing Debug APK after assembly")
        return dict(status="FAIL" if rc else "PASS", detail=f"assembleDebug · Gradle exit {rc}")

    step(run, "Debug build", debug)

    def lint():
        if args.mode == "full":
            # A fresh run directory prevents reusing a previous invocation's XML.
            rc = gradle(":app:lintDebug", f"-PfgoFullLintRun={folder.name}")
            return lint_result(folder / "lint-results-debug.xml", rc, args.mode)
        rc = gradle(":app:lintDebug")
        return lint_result(APP / "reports/lint-results-debug.xml", rc, args.mode)

    step(run, "Lint", lint)
    if args.mode == "release":
        def signed():
            if not args.signed_apk:
                raise Blocked("Specify the owner-signed APK for read-only inspection")
            apk = inspect_apk(args.signed_apk, "release", version, code)
            return dict(status="PASS", artifacts=[apk], detail=f"release SHA-256 {apk['sha256']}")
        step(run, "Signed APK", signed)
        run["stages"].append(dict(name="Release baseline",
            status="PASS" if run["baseline"] else "BLOCKED",
            detail="Confirm released source and any dirty paths · " + (run["baseline"] or "missing ref")))


def arguments():
    p = argparse.ArgumentParser(description=__doc__, allow_abbrev=False)
    p.add_argument("--mode", choices=["quick", "full", "release", "report"], default="quick")
    p.add_argument("--area", choices=AREAS)
    p.add_argument("--compare-to")
    p.add_argument("--signed-apk", type=Path)
    p.add_argument("--run-dir", type=Path)
    p.add_argument("--run", action="store_true")
    args = p.parse_args()
    if args.area and args.mode != "quick":
        p.error("Only quick accepts --area")
    if args.mode == "quick":
        args.area = args.area or "core"
    if args.mode != "release" and args.signed_apk:
        p.error("Only release accepts --signed-apk")
    if bool(args.run_dir) != (args.mode == "report") or (args.mode == "report" and args.compare_to):
        p.error("Specify --run-dir only with report, without a comparison ref")
    return args


def main():
    args = arguments()
    if not args.run:
        print("Plan only. No build, device access or reports.")
        print("PC only · Mode:", args.mode, "Area:", args.area or "all")
        if analytics_qa.required(args.mode, args.area):
            print("Includes offline analytics JVM and Node.js tests")
        return 0
    if args.mode == "report":
        folder = args.run_dir.resolve()
        if folder.parent != OUTPUT.resolve() or not (folder / "run.json").is_file():
            raise Blocked("Select a previous run under build/qa")
    else:
        head, dirty = identity()
        version, code = source_version()
        baseline = ""
        if args.compare_to:
            try:
                baseline = git("rev-parse", "--verify", "--end-of-options", args.compare_to+"^{commit}")
            except Blocked:
                if args.mode != "release":
                    raise
                print("Release comparison ref unavailable. Continuing independent checks.")
        changed = git("diff", "--name-status", baseline, head, "--").splitlines() if baseline else []
        methods = declared_tests(ROOT, AREAS[args.area].split() if args.mode == "quick" else ())
        catalog = ROOT / "doc/qa"
        cases = [] if args.mode == "quick" else host_cases(catalog, methods, read_cases(catalog))
        name = f"{version}-{head[:10]}-{args.mode}-" + dt.datetime.now(dt.timezone.utc).strftime("%Y%m%dT%H%M%S%fZ")
        folder = OUTPUT / name
        folder.mkdir(parents=True, exist_ok=False)
        print(folder, flush=True)
        run = dict(schema=3, started=now(), mode=args.mode, area=args.area, head=head,
                   version=f"{version} ({code})", baseline=baseline, changed=changed, dirty=dirty,
                   complete=False, stages=[], cases=cases, expected_tests=sorted(methods.values()))
        write_json(folder / "run.json", run)
        try:
            run_checks(args, run, version, code, run["expected_tests"], folder)
            if identity() != (head, dirty):
                run["stages"].append(dict(name="Source identity", status="BLOCKED", detail="Checkout changed during run"))
            run["complete"] = True
        finally:
            run["finished"] = now()
            write_json(folder / "run.json", run)
            if not run["complete"]:
                render(folder)
    result = render(folder)
    print(result, folder / "REPORT.md")
    return 0 if result in ("GO", "RELEASE CHECK PASS", "FULL PASS", "QUICK PASS") else 1 if result == "NO-GO" else 2


if __name__ == "__main__":
    try:
        sys.exit(main())
    except (Blocked, ValueError, OSError, KeyError) as exc:
        print("QA stopped:", exc if isinstance(exc, Blocked) else type(exc).__name__, file=sys.stderr)
        sys.exit(2)
