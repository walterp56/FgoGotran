"""Android evidence adapters. The only device writes are two Debug installs and instrumentation."""
from __future__ import annotations

import hashlib
import json
import os
import re
import subprocess
import xml.etree.ElementTree as ET
from pathlib import Path

PACKAGE = "com.fgogotran"
RUNNER = PACKAGE + ".test/androidx.test.runner.AndroidJUnitRunner"
ANDROID = "{http://schemas.android.com/apk/res/android}"
PHONE_SUITES = (
    "overlay.ChoiceExitDeviceRenderTest", "overlay.DialoguePlaybackRenderTest",
    "ui.component.DialoguePlaybackPreviewTest", "translation.GlossaryOcrDeviceTest",
    "ui.HomeScreenUiTest", "ui.SettingsWorkflowUiTest",
)


class Blocked(Exception):
    """A missing prerequisite or an unsafe operation, with a safe-to-report reason."""


def command(args, timeout=60, *, env=None, cwd=None):
    # Tool output can contain private diagnostic data. Only emit parsed fields.
    try:
        proc = subprocess.run(args, stdout=subprocess.PIPE, stderr=subprocess.STDOUT,
                              stdin=subprocess.DEVNULL, timeout=timeout, cwd=cwd, env=env,
                              encoding="utf-8", errors="replace")
    except subprocess.TimeoutExpired:
        raise Blocked("Command timed out. Check for a remaining process before retrying.") from None
    except OSError:
        raise Blocked("Could not start the requested tool.") from None
    return proc.returncode, proc.stdout


def sdk_tool(name):
    exe = name + (".exe" if name == "adb" else ".bat") if os.name == "nt" else name
    for location in (os.getenv("ANDROID_HOME"), os.getenv("ANDROID_SDK_ROOT"),
                     Path(os.environ.get("LOCALAPPDATA", "")) / "Android/sdk"):
        if not location:
            continue
        sdk = Path(location)
        if name == "adb":
            candidates = [sdk / "platform-tools" / exe]
        else:
            subtree = sdk / ("cmdline-tools" if name == "apkanalyzer" else "build-tools")
            candidates = sorted(subtree.glob("*/**/" + exe), reverse=True)
            candidates.insert(0, subtree / "latest/bin" / exe)
        for path in candidates:
            if path.is_file():
                return str(path.resolve())
    raise Blocked(f"Missing Android SDK tool {name}. Check ANDROID_HOME.")


def manifest_check(xml, variant, version, code):
    root = ET.fromstring(xml)
    test = variant == "debugAndroidTest"
    expected = PACKAGE + (".test" if test else "")
    if root.get("package") != expected:
        raise ValueError("Wrong APK package")
    if test:
        runner = root.find("instrumentation")
        if (runner is None or runner.get(ANDROID+"targetPackage") != PACKAGE
                or runner.get(ANDROID+"name") != RUNNER.split("/")[1]):
            raise ValueError("Unexpected instrumentation target or runner")
        return
    app = root.find("application")
    if (app is None or root.get(ANDROID+"versionName") != version
            or root.get(ANDROID+"versionCode") != str(code)):
        raise ValueError("APK version differs from source")
    debug = variant == "debug"
    if app.get(ANDROID+"debuggable", "false") != str(debug).lower():
        raise ValueError("Wrong debuggable flag")
    markers = [e.get(ANDROID+"value") for e in app.findall("meta-data")
               if e.get(ANDROID+"name") == PACKAGE+".AWS_USAGE_ANALYTICS_ENABLED"]
    if markers != [str(not debug).lower()]:
        raise Blocked("Compiled analytics marker is unsuitable or missing. Do not change owner settings.")


def inspect_apk(path, variant, version, code):
    path = Path(path).resolve()
    metadata = path.with_name("output-metadata.json")
    if not path.is_file() or not metadata.is_file():
        raise Blocked(f"Missing {variant} APK or its output-metadata.json")
    if path.suffix != ".apk" or re.search(r'[%!&^|<>"]', str(path)):
        raise Blocked("Use an APK path without shell metacharacters")
    info = json.loads(metadata.read_text(encoding="utf-8-sig"))
    elements = info["elements"]
    test = variant == "debugAndroidTest"
    if (info["variantName"] != variant or info["applicationId"] != PACKAGE + (".test" if test else "")
            or len(elements) != 1 or elements[0]["outputFile"] != path.name):
        raise ValueError("Unexpected APK output metadata")
    if not test and (elements[0]["versionName"] != version or elements[0]["versionCode"] != code):
        raise ValueError("APK metadata differs from source")
    rc, text = command([sdk_tool("apkanalyzer"), "manifest", "print", str(path)], timeout=120)
    if rc or "<manifest" not in text:
        raise Blocked("Cannot read the compiled manifest")
    manifest_check(text[text.index("<manifest"):text.rindex("</manifest>")+11], variant, version, code)
    rc, cert = command([sdk_tool("apksigner"), "verify", "--print-certs", str(path)], timeout=120)
    digest = re.findall(r"certificate SHA-256 digest:\s*([a-fA-F0-9]{64})", cert)
    if rc or len(digest) != 1:
        raise ValueError("Signature verification failed or unexpected signer count")
    sha = hashlib.sha256()
    with path.open("rb") as stream:
        for chunk in iter(lambda: stream.read(1024 * 1024), b""):
            sha.update(chunk)
    return dict(variant=variant, bytes=path.stat().st_size, sha256=sha.hexdigest(), signer=digest[0])


def _failure_detail(stack):
    lines = [line.strip() for line in stack.splitlines() if line.strip()]
    if not lines:
        return ""
    parts = [lines[0]]
    for line in lines[1:5]:
        if line.startswith("at "):
            break
        if line.startswith(("Reason:", "Expected", "Actual", "Caused by:")):
            parts.append(line)
    frame = next((line for line in lines if re.match(r"at\s+com\.fgogotran\.", line)), "")
    if not frame:
        frame = next((line for line in lines if line.startswith("at ")), "")
    if frame:
        parts.append(frame)
    summary = re.sub(r"\s+", " ", " | ".join(parts)).strip()
    return summary[:320] + ("…" if len(summary) > 320 else "")


def parse_instrumentation(text, rc, expected):
    fields, results, details, totals, finals = {}, {}, {}, set(), []
    codes = {"0": "PASS", "-1": "FAIL", "-2": "FAIL", "-3": "SKIPPED", "-4": "SKIPPED"}
    malformed = False
    active_key = None
    for line in text.splitlines():
        if line.startswith("INSTRUMENTATION_STATUS: "):
            key, _, value = line.removeprefix("INSTRUMENTATION_STATUS: ").partition("=")
            fields[key] = value.strip()
            active_key = key
        elif line.startswith("INSTRUMENTATION_STATUS_CODE:"):
            active_key = None
            code = line.split(":", 1)[1].strip()
            if "numtests" in fields:
                totals.add(fields["numtests"])
            if code in codes:
                key = fields.get("class", "") + "#" + fields.get("test", "")
                if key in results or key not in expected:
                    malformed = True
                else:
                    results[key] = codes[code]
                    if codes[code] == "FAIL":
                        detail = _failure_detail(fields.get("stack", ""))
                        if detail:
                            details[key] = detail
            elif code != "1":
                malformed = True
            fields = {}
        elif line.startswith("INSTRUMENTATION_CODE:"):
            active_key = None
            finals.append(line.split(":", 1)[1].strip())
        elif line.startswith("INSTRUMENTATION_"):
            active_key = None
        elif active_key is not None:
            fields[active_key] = (fields[active_key] + "\n" + line).strip()
    tests = []
    for k in sorted(expected):
        item = dict(id=k, status=results.get(k, "NOT RUN"))
        if k in details:
            item["detail"] = details[k]
        tests.append(item)
    complete = (rc == 0 and finals == ["-1"] and totals == {str(len(expected))} and bool(expected)
                and not malformed and len(results) == len(expected)
                and not re.search(r"INSTRUMENTATION_(FAILED|ABORTED)|shortMsg=|FAILURES!!!", text))
    if "FAIL" in results.values() or not complete:
        return "FAIL", tests
    return ("PARTIAL" if "SKIPPED" in results.values() else "PASS"), tests


def phone_tests(root):
    expected = set()
    for suite in PHONE_SUITES:
        path = root / "app/src/androidTest/java/com/fgogotran" / (suite.replace(".", "/")+".kt")
        source = path.read_text(encoding="utf-8")
        names = re.findall(r"@Test\s+fun\s+(\w+)\(", source)
        if not names or len(names) != source.count("@Test"):
            raise Blocked("Review new instrumentation declarations in " + suite)
        expected.update(PACKAGE + "." + suite + "#" + name for name in names)
    return expected


def run_phone(root, serial, paths, env):
    adb = [sdk_tool("adb"), "-s", serial]

    def shell(*args):
        rc, text = command([*adb, "shell", *args], timeout=30, env=env)
        if rc:
            raise Blocked("Device preflight failed. Confirm the authorized serial and USB access.")
        return text.strip()

    expected = phone_tests(root)
    model = shell("getprop", "ro.product.model")
    sdk = shell("getprop", "ro.build.version.sdk")
    abi = shell("getprop", "ro.product.cpu.abilist").split(",")
    if not sdk.isdigit() or int(sdk) < 30 or not {"arm64-v8a", "x86_64"}.intersection(abi):
        raise Blocked("Device API/ABI is incompatible with this project")
    if shell("am", "get-current-user") != "0":
        raise Blocked("Select an isolated primary test profile")
    services = shell("dumpsys", "activity", "services", PACKAGE)
    if "ACTIVITY MANAGER" not in services or "FgoRunnerService" in services:
        raise Blocked("Runner active or service state unknown. Finish the current session first.")
    apps = shell("pm", "list", "packages", "--user", "0", PACKAGE).splitlines()
    if any(not line.startswith("package:") for line in apps):
        raise Blocked("Could not identify installed packages")
    for package in (PACKAGE, PACKAGE + ".test"):
        if "package:" + package in apps:
            installed = shell("dumpsys", "package", package)
            if not re.search(r"(?:pkgFlags|flags)=\[[^\]]*\bDEBUGGABLE\b", installed):
                raise Blocked("Existing installation is not confirmed debuggable. Use another test device.")
    for path in paths:
        rc, text = command([*adb, "install", "--user", "0", "-r", "-t", str(path)], timeout=180, env=env)
        if rc or not re.search(r"(?m)^Success\s*$", text):
            error = re.search(r"INSTALL_[A-Z0-9_]+", text)
            raise Blocked("Install stopped at " + path.name + " " + (error[0] if error else "unknown error"))
    suites = ",".join(PACKAGE+"."+s for s in PHONE_SUITES)
    rc, output = command([*adb, "shell", "am", "instrument", "-w", "-r", "-e", "class", suites, RUNNER],
                         timeout=900, env=env)
    status, tests = parse_instrumentation(output, rc, expected)
    detail = f"{model} · Android API {sdk} · {abi[0]} · {len(expected)} selected"
    if status == "FAIL":
        detail += " · check failures, missing tests or incomplete runner output"
    return dict(name="Android instrumentation", status=status, detail=detail, tests=tests)
