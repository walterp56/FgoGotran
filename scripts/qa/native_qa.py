"""Offline Android QA. All mutable state belongs to the dedicated AVD and QA packages."""
from hashlib import sha256
import io
import json
import os
from pathlib import Path
import re
import shutil
import tarfile

from android_qa import Blocked, parse_instrumentation
from native_emulator import emulator, NAME
from host_cases import METHOD
from screen_qa import inputs, ROOT, GLOSSARY, LIBRARY

PKG = "com.fgogotran.qa"
PLAYER = "com.fgogotran.replay"
RUNNER = PKG + ".test/androidx.test.runner.AndroidJUnitRunner"
REPLAY = "com.fgogotran.overlay.NativeReplayTest"
BUILD = ROOT / "build/qa-native"
ASSETS = ("traditional_glossary_overrides.tsv", "character_context_prompts.tsv")
APKS = {
    PKG: BUILD / "app/outputs/apk/debug/app-debug.apk",
    PKG + ".test": BUILD / "app/outputs/apk/androidTest/debug/app-debug-androidTest.apk",
    PLAYER: ROOT / "qa-replay/build/outputs/apk/debug/qa-replay-debug.apk",
}


def expected_tests():
    tests = []
    for path in sorted((ROOT / "app/src/androidTest/java").rglob("*.kt")):
        source = path.read_text(encoding="utf-8-sig")
        if "@Test" not in source:
            continue
        names = METHOD.findall(source)
        if len(names) != source.count("@Test") or not re.search(r"\bclass\s+" + path.stem + r"\b", source):
            raise Blocked("Review Android test declarations in " + path.name)
        package = re.search(r"(?m)^package\s+([\w.]+)", source)[1]
        tests.extend(package + "." + path.stem + "#" + (quoted or plain) for quoted, plain in names)
    if not tests or len(set(tests)) != len(tests):
        raise Blocked("Missing or duplicate Android tests")
    return sorted(tests)


def stage_frames(out):
    frames = ROOT / "build/qa-replay-input/frames"
    frames.mkdir(parents=True, exist_ok=True)
    if frames.resolve() != frames or set(frames.parent.iterdir()) != {frames}:
        raise Blocked("Unexpected replay asset directory")
    cases = inputs(out)
    for old in frames.iterdir():
        if not old.is_file() or old.is_symlink() or not re.fullmatch(r"\d+\.img", old.name):
            raise Blocked("Unexpected replay asset")
        if int(old.stem) >= len(cases):
            old.unlink()
    for index, case in enumerate(cases):
        data = Path(case.pop("image")).read_bytes()
        if sha256(data).hexdigest() != case["sha256"]:
            raise Blocked("Screenshot changed during build")
        target = frames / f"{index}.img"
        if not target.exists() or target.read_bytes() != data:
            target.write_bytes(data)
        case["frame"] = index
    # Present each ordered series once. Subsequent frames must be reached by a tap.
    pending = {c["id"]: c for c in cases}
    ordered = []
    for group in json.loads((LIBRARY / "sequences/index.json").read_text(encoding="utf-8-sig")):
        series = [pending.pop(f["id"]) for f in group["frames"]]
        if len(series) < 2 or len({tuple(c["size"]) for c in series}) != 1:
            raise Blocked("A tap sequence needs consecutive frames with a common resolution")
        series[0]["playlist"] = [c["frame"] for c in series]
        for case in series[1:]:
            case["tap"] = True
        ordered.extend(series)
    cases = ordered + list(pending.values())
    # The player APK contains no labels. Only the instrumentation process sees the fixtures.
    (out / "qa.json").write_text(json.dumps(cases), encoding="ascii")
    (out / "qa.db.online").write_text("contentVersion=offline-fixture\nsha256=" +
                                      sha256(GLOSSARY.read_bytes()).hexdigest() + "\n", encoding="ascii")


def build(out, gradle):
    stage_frames(out)
    rc = gradle("-PfgoAndroidQa=true", ":app:assembleDebug", ":app:assembleDebugAndroidTest",
                ":qa-replay:assembleDebug")
    if rc:
        return dict(status="FAIL", detail=f"QA debug build · Gradle exit {rc}")
    hashes = {}
    for package, apk in APKS.items():
        meta = json.loads(apk.with_name("output-metadata.json").read_text(encoding="utf-8"))
        if meta["applicationId"] != package:
            raise Blocked("Unexpected QA application ID")
        hashes[package] = sha256(apk.read_bytes()).hexdigest()
    return dict(status="PASS", detail="Isolated debug, instrumentation and player APKs", hashes=hashes)


def install(device, out):
    for package, apk in APKS.items():
        if "Success" not in device.adb("install", "-r", "-t", str(apk), timeout=180):
            raise Blocked("QA install failed for " + package)
        if "android.permission.INTERNET" in device.adb("shell", "dumpsys", "package", package):
            raise Blocked("Network permission detected on " + package)
    if RUNNER + " (target=" + PKG + ")" not in device.adb("shell", "pm list instrumentation"):
        raise Blocked("Instrumentation target mismatch")
    device.adb("push", str(GLOSSARY), *(str(GLOSSARY.parent / a) for a in ASSETS), str(out / "qa.db.online"), str(out / "qa.json"), "/data/local/tmp/")
    device.adb("shell", "settings put global animator_duration_scale 0 && "
                        "settings put global transition_animation_scale 0 && settings put global window_animation_scale 0")
    return dict(status="PASS", detail=f"{NAME} · Android 15 · {device.serial} · offline")


def reset(device, rotation):
    device.adb("shell", f"settings delete secure enabled_accessibility_services && am force-stop {PLAYER} && "
                        f"wm size reset && wm user-rotation lock {rotation}")
    if "Success" not in device.adb("shell", "pm", "clear", PKG):
        raise Blocked("QA application reset failed")
    device.adb("shell", f"appops set {PKG} SYSTEM_ALERT_WINDOW allow && "
                        f"pm grant {PKG} android.permission.POST_NOTIFICATIONS && "
                        f"run-as {PKG} mkdir -p files/translation_assets databases")
    for src, dest in (("fgo_terms.db", "databases/fgo_terms.db"), ("qa.db.online", "databases/fgo_terms.db.online"),
                      ("qa.json", "files/qa.json"), *((a, "files/translation_assets/" + a) for a in ASSETS)):
        device.adb("shell", f"cat /data/local/tmp/{src} | run-as {PKG} sh -c 'cat > {dest}'")


def instrument(device, selector, expected, timeout):
    output = device.adb("shell", "am", "instrument", "-w", "-r", *selector, RUNNER, timeout=timeout)
    status, tests = parse_instrumentation(output, 0, set(expected))
    passed = sum(t["status"] == "PASS" for t in tests)
    return dict(status=status, tests=tests, detail=f"{passed}/{len(expected)} instrumentation tests")


def ui(device, expected):
    reset(device, 0)
    return instrument(device, ["-e", "notClass", REPLAY, "-e", "preferencesUi", "true",
                               "-e", "traditionalGlossary", "true"], expected, 900)


def extract(data, out):
    # Never let an archive name, link or duplicate overwrite inputs or existing results.
    with tarfile.open(fileobj=io.BytesIO(data), mode="r:") as archive:
        for item in archive:
            name = item.name.removeprefix("./")
            if item.isdir() and name.rstrip("/") in ("", ".", "renders", "display"):
                continue
            if not item.isfile() or not re.fullmatch(
                    r"(?:android-)?results\.json|renders/\d+-[\w-]+\.png|display/[\w-]+\.jpg", name):
                raise Blocked("Unexpected Android replay output")
            path = out / name
            path.parent.mkdir(exist_ok=True)
            with archive.extractfile(item) as src, path.open("xb") as dest:
                shutil.copyfileobj(src, dest)


def replay(device, out):
    reset(device, 1)
    result = instrument(device, ["-e", "class", REPLAY], [REPLAY + "#replay"], 2400)
    if result["status"] == "PASS":
        extract(device.binary("exec-out", "run-as", PKG, "tar", "cf", "-", "-C", "files/qa-output", ".",
                              timeout=240), out)
        result.update(detail="Accessibility screenshots · JP scans · real WindowManager overlay")
    return result


def run_native(run, folder, step, gradle):
    out = folder / "screens"
    run["expected_android"] = expected_tests()
    if not step(run, "Debug build", lambda: build(out, gradle)):
        return
    sdk = Path(os.environ.get("ANDROID_HOME") or os.environ.get("ANDROID_SDK_ROOT") or
               Path(os.environ["LOCALAPPDATA"]) / "Android/Sdk")
    try:
        with emulator(sdk) as device:
            if not step(run, "Emulator", lambda: install(device, out)):
                return
            try:
                step(run, "Android UI", lambda: ui(device, run["expected_android"]))
                step(run, "Android replay", lambda: replay(device, out))
            finally:
                device.adb("shell", f"settings delete secure enabled_accessibility_services && "
                                    f"am force-stop {PKG} && am force-stop {PLAYER} && wm size reset && "
                                    "rm -f /data/local/tmp/qa.json /data/local/tmp/qa.db.online /data/local/tmp/fgo_terms.db " +
                                    " ".join("/data/local/tmp/" + a for a in ASSETS))
    except RuntimeError as exc:
        run["stages"].append(dict(name="Emulator environment", status="BLOCKED", detail=str(exc)))
        print("Emulator environment ·", exc, flush=True)
