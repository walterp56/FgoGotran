"""Local Android QA coordinator. Only main() can dispatch a run."""
from __future__ import annotations

import argparse
import datetime as dt
import json
import os
from pathlib import Path
import re
import sys
import time
import xml.etree.ElementTree as ET

from android_qa import Blocked, command, inspect_apk, run_phone
from qa_report import create_inputs, read_cases, render, summary, write_json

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


def unit_result(directory, start_ns, rc):
    tests = []
    for path in sorted(directory.glob("TEST-*.xml")):
        if path.stat().st_mtime_ns < start_ns:
            continue
        root = ET.parse(path).getroot()
        for case in root.iter("testcase"):
            name = case.attrib["classname"] + "#" + case.attrib["name"]
            optional = any(name.endswith(key) for key in OPTIONAL_METHODS)
            if case.find("failure") is not None or case.find("error") is not None:
                status = "FAIL"
            elif optional or case.find("skipped") is not None:
                status = "SKIPPED"
            else:
                status = "PASS"
            tests.append(dict(id=name, status=status, optional=optional))
    if rc or not any(t["status"] == "PASS" for t in tests) or any(t["status"] == "FAIL" for t in tests):
        status = "FAIL"
    elif any(t["status"] == "SKIPPED" and not t["optional"] for t in tests):
        status = "PARTIAL"
    else:
        status = "PASS"
    return dict(name="JVM", status=status, tests=tests, detail=(
        f"Gradle exit {rc} · {summary(tests)} · app/build/reports/tests/testDebugUnitTest/index.html"
        if tests else f"Gradle exit {rc} · no fresh JUnit results"))


def lint_result(path, rc):
    if not path.is_file():
        return dict(status="FAIL" if rc else "BLOCKED", detail=f"Gradle exit {rc} · no lint XML")
    issues = ET.parse(path).getroot().findall("issue")
    errors = [e.get("id", "?") for e in issues if e.get("severity") in ("Error", "Fatal")]
    warnings = sum(e.get("severity") == "Warning" for e in issues)
    return dict(status="FAIL" if rc or errors else "PASS",
                detail=f"Gradle exit {rc} · {len(errors)} errors · {warnings} warnings · "
                       + "app/build/reports/lint-results-debug.xml", errors=errors)


def gradle(*tasks):
    wrapper = ROOT / ("gradlew.bat" if os.name == "nt" else "gradlew")
    rc, output = command([str(wrapper), *tasks, "--offline", "--console=plain", "--no-build-cache"],
                         timeout=2400, cwd=ROOT)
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


def artifacts(paths, version, code):
    files = [inspect_apk(p, variant, version, code) for p, variant in paths]
    if len({item["signer"] for item in files}) != 1:
        raise Blocked("Debug and test APK signatures differ")
    return dict(status="PASS", artifacts=files, detail=" · ".join(
        f"{f['variant']} SHA-256 {f['sha256']}" for f in files))


def run_checks(args, run, version, code):
    quick = args.mode == "quick"
    # Process-local only. Never override Android owner analytics settings.
    for key in list(os.environ):
        if key.startswith(("FGO_ATLAS_EVAL_", "FGO_TRANSLATION_EVAL_", "FGO_EMPHASIS_EVAL_")) or key in (
                "FGO_CHOICE_PREVIEW_DIR", "FGO_LOCAL_EXPORT_PROMPTS"):
            os.environ.pop(key)
    jbr = Path("C:/Program Files/Android/Android Studio/jbr")
    if not os.environ.get("JAVA_HOME") and jbr.is_dir():
        os.environ["JAVA_HOME"] = str(jbr)

    def unit():
        filters = []
        if quick:
            for package in AREAS[args.area].split():
                filters.extend(["--tests", f"com.fgogotran.{package}.*"])
        start = time.time_ns()
        rc = gradle(":app:testDebugUnitTest", "--rerun", *filters)
        return unit_result(APP / "test-results/testDebugUnitTest", start, rc)

    step(run, "JVM", unit)
    if quick:
        return

    def debug():
        rc = gradle(":app:assembleDebug", ":app:assembleDebugAndroidTest")
        return dict(status="FAIL" if rc else "PASS", detail=f"Gradle exit {rc}")

    built = step(run, "Debug build", debug)

    def lint():
        rc = gradle(":app:lintDebug")
        return lint_result(APP / "reports/lint-results-debug.xml", rc)

    step(run, "Lint", lint)
    paths = [(APP / "outputs/apk/debug/app-debug.apk", "debug"),
             (APP / "outputs/apk/androidTest/debug/app-debug-androidTest.apk", "debugAndroidTest")]

    def device():
        if not built:
            raise Blocked("Debug build failed. Existing APKs are excluded.")
        if not args.install_debug:
            raise Blocked("No explicit Debug installation and device selection")
        if identity() != (run["head"], run["dirty"]):
            raise Blocked("Checkout changed before installation")
        verified = artifacts(paths, version, code)
        run["debug"] = verified["artifacts"]
        return run_phone(ROOT, args.device_serial, [p for p, _ in paths], os.environ)

    step(run, "Android instrumentation", device)
    if args.mode == "release":
        def signed():
            if not args.signed_apk:
                raise Blocked("Specify the owner-signed APK for read-only inspection")
            return artifacts([(args.signed_apk, "release")], version, code)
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
    p.add_argument("--device-serial")
    p.add_argument("--install-debug", action="store_true")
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
    if args.install_debug or args.device_serial:
        if (args.mode not in ("full", "release") or not args.install_debug
                or not re.fullmatch(r"[A-Za-z0-9][A-Za-z0-9._:-]*", args.device_serial or "")):
            p.error("Full/release device work requires both --install-debug and one explicit --device-serial")
    return args


def main():
    args = arguments()
    if not args.run:
        print("Plan only. No build, device access or reports.")
        print("Mode:", args.mode, "Area:", args.area or "all", "Install Debug:", args.install_debug)
        return 0
    if args.mode == "report":
        folder = args.run_dir.resolve()
        if folder.parent != OUTPUT.resolve() or not (folder / "run.json").is_file():
            raise Blocked("Select a previous run under build/qa")
    else:
        head, dirty = identity()
        version, code = source_version()
        baseline = git("rev-parse", "--verify", "--end-of-options", args.compare_to+"^{commit}") if args.compare_to else ""
        changed = git("diff", "--name-status", baseline, head, "--").splitlines() if baseline else []
        cases = [] if args.mode == "quick" else [c for c in read_cases(ROOT / "doc/qa")
                                                if args.mode == "release" or c["scope"] != "release"]
        name = f"{version}-{head[:10]}-{args.mode}-" + dt.datetime.now(dt.timezone.utc).strftime("%Y%m%dT%H%M%S%fZ")
        folder = OUTPUT / name
        folder.mkdir(parents=True, exist_ok=False)
        print(folder, flush=True)
        create_inputs(folder, cases)
        run = dict(schema=1, started=now(), mode=args.mode, area=args.area, head=head,
                   version=f"{version} ({code})", baseline=baseline, changed=changed, dirty=dirty,
                   complete=False, stages=[], cases=cases)
        write_json(folder / "run.json", run)
        try:
            run_checks(args, run, version, code)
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
    return 0 if result in ("GO", "FULL PASS", "QUICK PASS") else 1 if result == "NO-GO" else 2


if __name__ == "__main__":
    try:
        sys.exit(main())
    except (Blocked, ValueError, OSError, KeyError) as exc:
        print("QA stopped:", exc if isinstance(exc, Blocked) else type(exc).__name__, file=sys.stderr)
        sys.exit(2)
