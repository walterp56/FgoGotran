"""Temporary synthetic AVD registry and mocked subprocesses. Never run adb or an emulator."""
from pathlib import Path
import subprocess
import tempfile
import unittest
from unittest.mock import patch

import native_emulator as native


class NativeEmulatorTest(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.root = Path(temp.name).resolve()
        self.sdk = self.root / "sdk"
        self.home = self.root / "build/qa-avd"
        self.folder = self.home / f"{native.NAME}.avd"
        self.registry = self.home / f"{native.NAME}.ini"
        self.calls = []
        self.name = native.NAME
        self.path = str(self.folder)
        self.state = "device"
        self.network = "none"
        self.new = self.mock("subprocess.Popen")
        self.new.return_value.poll.return_value = None
        self.mock("subprocess.run", side_effect=self.fake_run)
        self.mock("time.sleep")
        for key, value in (("ROOT", self.root), ("HOME", self.home)):
            guard = patch.object(native, key, value)
            guard.start()
            self.addCleanup(guard.stop)

    def mock(self, key, **kwargs):
        guard = patch(key, **kwargs)
        self.addCleanup(guard.stop)
        return guard.start()

    def registry_files(self, existing=True):
        self.folder.mkdir(parents=True)
        self.registry.write_text(f"path={self.folder}\n", encoding="utf-8")
        lines = ["image.sysdir.1=" + native.IMAGE.replace(";", "/") + "/"]
        if existing:
            lines.extend(f"{key}={value}" for key, value in native.DISPLAY.items())
        (self.folder / "config.ini").write_text("\n".join(lines), encoding="utf-8")

    def fake_run(self, args, **kwargs):
        self.assertEqual(kwargs["env"]["ANDROID_AVD_HOME"], str(self.home))
        if args[0].endswith("avdmanager.bat"):
            self.assertEqual(args[1:], ["create", "avd", "-n", native.NAME, "-k", native.IMAGE, "-d", "pixel_6"])
            self.assertEqual(kwargs["input"], b"no\n")
            self.registry_files(existing=False)
            return subprocess.CompletedProcess(args, 0, b"", b"")
        self.assertTrue(args[0].endswith("adb.exe"))
        self.assertEqual(args[1:3], ["-s", "emulator-5584"])
        command = " ".join(args[3:])
        self.calls.append(command)
        if command == "get-state" and self.state != "device":
            error = b"device offline" if self.state == "offline" else b"device 'emulator-5584' not found"
            self.state = "device"
            return subprocess.CompletedProcess(args, 1, b"", error)
        output = {
            "get-state": "device",
            "emu avd name": self.name + "\r\nOK",
            "emu avd path": self.path + "\r\r\nOK\r\r\n",
            "shell getprop sys.boot_completed": "1",
            "shell settings get global airplane_mode_on": "1",
            "shell settings get global wifi_on": "0",
            "shell dumpsys connectivity": f"  Active default network: {self.network}\n",
        }.get(command, "")
        data = b"\xff\x00" if command == "exec-out tar" else output.encode()
        return subprocess.CompletedProcess(args, 0, data, b"")

    def test_attach_rechecks_name_and_path_and_does_not_kill(self):
        self.registry_files()
        with native.emulator(self.sdk) as device:
            self.assertFalse(device.started_here)
            self.assertEqual(device.binary("exec-out", "tar"), b"\xff\x00")
            self.assertEqual(self.calls[-3:], ["emu avd name", "emu avd path", "exec-out tar"])
            self.path = str(self.root / "personal.avd")
            with self.assertRaisesRegex(RuntimeError, "unexpected AVD path"):
                device.adb("install", "test.apk")
        self.new.assert_not_called()
        self.assertNotIn("install test.apk", self.calls)
        self.assertNotIn("emu kill", self.calls)

    def test_boot_with_local_image_and_shutdown_only_our_process(self):
        self.state = "missing"
        for path in (self.sdk / "cmdline-tools/latest/bin/avdmanager.bat",
                     self.sdk.joinpath(*native.IMAGE.split(";")) / "system.img"):
            path.parent.mkdir(parents=True)
            path.touch()
        with native.emulator(self.sdk) as device:
            self.assertTrue(device.started_here)
        args = self.new.call_args.args[0]
        self.assertEqual(args[1:5], ["-avd", native.NAME, "-port", "5584"])
        self.assertIn("-no-window", args)
        self.assertIn("-no-snapshot", args)
        self.assertEqual(self.new.call_args.kwargs["creationflags"], native.HIDDEN)
        self.assertEqual(self.calls[-3:], ["emu avd name", "emu avd path", "emu kill"])

    def test_offline_or_unrelated_target_fails_before_any_shell_or_launch(self):
        self.state = "offline"
        with self.assertRaisesRegex(RuntimeError, "offline transport"), native.emulator(self.sdk):
            self.fail("Offline target was accepted")
        self.name = "not our device"
        with self.assertRaisesRegex(RuntimeError, "unexpected AVD name"), native.emulator(self.sdk):
            self.fail("Unexpected target accepted")
        self.assertFalse(any(command.startswith("shell") for command in self.calls))
        self.new.assert_not_called()

    def test_missing_local_image_does_not_download(self):
        self.state = "missing"
        with self.assertRaisesRegex(RuntimeError, "No download"), native.emulator(self.sdk):
            self.fail("Missing image accepted")
        self.assertFalse(self.home.exists())
        self.new.assert_not_called()

    def test_connectivity_must_be_off_before_yielding(self):
        self.registry_files()
        self.network = "100"
        with self.assertRaisesRegex(RuntimeError, "offline preflight"), native.emulator(self.sdk):
            self.fail("Connected device accepted")
        self.assertNotIn("emu kill", self.calls)

    def test_shutdown_option_and_no_target_override(self):
        self.registry_files()
        self.state = "missing"
        with native.emulator(self.sdk, shutdown=False) as device:
            with self.assertRaisesRegex(RuntimeError, "Unsupported"):
                device.adb("-s", "another", "shell", "id")
        self.assertNotIn("emu kill", self.calls)


if __name__ == "__main__":
    unittest.main()
