"""Explicit native QA only. Restrict every operation to the repository's own AVD."""
from __future__ import annotations

from contextlib import contextmanager
import os
from pathlib import Path
import re
import subprocess
import time


ROOT = Path(__file__).resolve().parents[2]
HOME = ROOT / "build" / "qa-avd"
NAME = "FgoGotran_QA_35"
PORT = 5584
SERIAL = f"emulator-{PORT}"
IMAGE = "system-images;android-35;google_apis_playstore_tablet;x86_64"
DISPLAY = {"hw.lcd.height": "2340", "hw.lcd.width": "1080",
           "hw.lcd.density": "420", "hw.ramSize": "4096"}
HIDDEN = getattr(subprocess, "CREATE_NO_WINDOW", 0)


def _run(args, env, timeout, *, stdin=None):
    try:
        return subprocess.run([str(arg) for arg in args], env=env, timeout=timeout,
                              input=stdin, stdin=subprocess.DEVNULL if stdin is None else None,
                              capture_output=True, creationflags=HIDDEN)
    except (OSError, subprocess.TimeoutExpired) as exc:
        raise RuntimeError(f"Native QA tool unavailable or timed out ({type(exc).__name__})") from None


def _settings(path):
    values = {}
    for line in path.read_text(encoding="utf-8-sig").splitlines():
        key, sep, value = line.partition("=")
        if sep:
            values[key.strip()] = value.strip()
    return values


def _prepare(sdk, env, *, allow_create):
    # Never reuse the user's Android Studio profiles or repair unknown AVDs in place.
    if HOME.resolve() != HOME or not HOME.is_relative_to(ROOT):
        raise RuntimeError("Refusing redirected native QA directory")
    home_ini = HOME / f"{NAME}.ini"
    folder = HOME / f"{NAME}.avd"
    config = folder / "config.ini"
    for path in (home_ini, folder, config):
        if path.is_symlink() or path.resolve() != path:
            raise RuntimeError("Refusing redirected AVD")
    created = not home_ini.exists() and not folder.exists()
    if created:
        if not allow_create:
            raise RuntimeError("Existing emulator has no local AVD registry")
        manager = sdk / "cmdline-tools" / "latest" / "bin" / "avdmanager.bat"
        if not manager.is_file() or not (sdk.joinpath(*IMAGE.split(";")) / "system.img").is_file():
            raise RuntimeError("Local API 35 tablet image or avdmanager missing. No download attempted.")
        HOME.mkdir(parents=True, exist_ok=True)
        proc = _run([manager, "create", "avd", "-n", NAME, "-k", IMAGE, "-d", "pixel_6"],
                    env, 120, stdin=b"no\n")
        if proc.returncode:
            raise RuntimeError("Cannot create isolated native QA AVD")
    if not home_ini.is_file() or not config.is_file():
        raise RuntimeError("Incomplete native QA AVD")
    if Path(_settings(home_ini).get("path", "")) != folder or config.resolve() != config:
        raise RuntimeError("Unexpected AVD registry path")
    settings = _settings(config)
    if settings.get("image.sysdir.1", "").replace("\\", "/").strip("/") != IMAGE.replace(";", "/"):
        raise RuntimeError("Unexpected AVD system image")
    if created:
        lines = [line for line in config.read_text(encoding="utf-8-sig").splitlines()
                 if line.partition("=")[0].strip() not in DISPLAY]
        lines.extend(f"{key}={value}" for key, value in DISPLAY.items())
        config.write_text("\n".join(lines) + "\n", encoding="utf-8")
        settings = _settings(config)
    if any(settings.get(key) != value for key, value in DISPLAY.items()):
        raise RuntimeError("Native QA AVD display or memory differs from the required profile")


class Device:
    serial = SERIAL

    def __init__(self, sdk: Path):
        self.sdk = sdk.resolve()
        self.started_here = False
        self.env = os.environ.copy()
        for key in ("ANDROID_SERIAL", "ADB_SERVER_SOCKET", "ANDROID_ADB_SERVER_ADDRESS", "ANDROID_ADB_SERVER_PORT"):
            self.env.pop(key, None)
        self.env.update(ANDROID_AVD_HOME=str(HOME), ANDROID_HOME=str(self.sdk), ANDROID_SDK_ROOT=str(self.sdk))
        jbr = Path(os.environ.get("ProgramFiles", "C:/Program Files")) / "Android/Android Studio/jbr"
        if not self.env.get("JAVA_HOME") and (jbr / "bin" / "java.exe").is_file():
            self.env["JAVA_HOME"] = str(jbr)

    def _target(self, *args, timeout=15):
        return _run([self.sdk / "platform-tools/adb.exe", "-s", SERIAL, *args], self.env, timeout)

    def _state(self):
        proc = self._target("get-state")
        if proc.returncode == 0 and proc.stdout.strip() == b"device":
            return "device"
        error = proc.stderr.decode("utf-8", "replace")
        if f"device '{SERIAL}' not found" in error:
            return "missing"
        if "offline" in error or proc.stdout.strip() == b"offline":
            return "offline"
        raise RuntimeError("Cannot establish the dedicated AVD transport state")

    def verify(self):
        for field, expected in (("name", NAME), ("path", HOME / f"{NAME}.avd")):
            result = self._target("emu", "avd", field)
            lines = [s.strip() for s in result.stdout.decode("utf-8", "replace").splitlines() if s.strip()]
            if lines and lines[-1].strip() == "OK":
                lines.pop()
            if result.returncode or len(lines) != 1:
                raise RuntimeError(f"Cannot verify AVD {field}")
            reported = lines[0].strip()
            if (Path(reported) if field == "path" else reported) != expected:
                raise RuntimeError(f"Refusing unexpected AVD {field}")

    def binary(self, *args, timeout=120):
        if not args or args[0] not in {"shell", "push", "pull", "install", "uninstall", "install-multiple",
                                        "exec-out", "logcat", "get-state"}:
            raise RuntimeError("Unsupported native QA adb command")
        self.verify()
        result = self._target(*args, timeout=timeout)
        if result.returncode:
            raise RuntimeError(f"Dedicated AVD {args[0]} failed (exit {result.returncode})")
        return result.stdout

    def adb(self, *args, timeout=120):
        return self.binary(*args, timeout=timeout).decode("utf-8", "replace")

    def _boot(self, boot_timeout):
        state = self._state()
        if state == "offline":
            raise RuntimeError("AVD port already occupied by an offline transport")
        process = None
        if state == "device":
            self.verify()
        _prepare(self.sdk, self.env, allow_create=state == "missing")
        if state == "missing":
            args = [str(self.sdk / "emulator/emulator.exe"), "-avd", NAME, "-port", str(PORT),
                    "-no-window", "-no-audio", "-no-boot-anim", "-no-snapshot", "-gpu", "swiftshader_indirect",
                    "-camera-back", "none", "-camera-front", "none", "-memory", "4096", "-cores", "4"]
            process = subprocess.Popen(args, env=self.env, stdin=subprocess.DEVNULL, stdout=subprocess.DEVNULL,
                                       stderr=subprocess.DEVNULL, creationflags=HIDDEN)
            self.started_here = True
        deadline = time.monotonic() + boot_timeout
        while time.monotonic() < deadline:
            if process is not None and process.poll() not in (None, 0):
                raise RuntimeError("Headless native QA AVD failed to start")
            if self._state() == "device" and self.adb("shell", "getprop", "sys.boot_completed").strip() == "1":
                return
            time.sleep(2)
        raise RuntimeError("Timed out waiting for dedicated AVD boot")

    def _configure(self):
        self.adb("shell", "cmd connectivity airplane-mode enable && svc wifi disable")
        for _ in range(15):
            airplane = self.adb("shell", "settings get global airplane_mode_on").strip()
            wifi = self.adb("shell", "settings get global wifi_on").strip()
            networks = self.adb("shell", "dumpsys connectivity")
            if (airplane == "1" and wifi in ("0", "3")
                    and re.search(r"^\s*Active default network:\s*none\s*$", networks, re.M)):
                break
            time.sleep(1)
        else:
            raise RuntimeError("Dedicated AVD offline preflight failed")
        self.adb("shell", "input keyevent 82 && settings put system accelerometer_rotation 0"
                          " && settings put secure immersive_mode_confirmations confirmed"
                          " && wm size reset && wm fixed-to-user-rotation enabled && wm user-rotation lock 1")

    def _shutdown(self):
        if self._state() == "missing":
            return
        self.verify()
        if self._target("emu", "kill").returncode:
            raise RuntimeError("Could not shut down the dedicated AVD")


@contextmanager
def emulator(sdk: Path, *, shutdown=True, boot_timeout=240):
    """Launch or attach to the one QA emulator. Leave an already-running AVD intact."""
    device = Device(Path(sdk))
    try:
        device._boot(boot_timeout)
        device._configure()
        yield device
    finally:
        if shutdown and device.started_here:
            device._shutdown()
