"""Offline controls for the Paper 26.4 experimental smoke lane."""
import json
from pathlib import Path
import tempfile
import unittest

from scripts.paper_26_4_runtime_smoke import audit_log, check_launcher_version, load_pin
from scripts.paper_candidate_versions import latest_candidate

ROOT = Path(__file__).resolve().parents[1]


def console(label="first", status="READY"):
    return (
        "[Server thread/INFO]: Enabling Slimefun v4.1.83\n"
        "[Server thread/INFO]: Done (1.234s)! For help, type \"help\"\n"
        "[Server thread/INFO]: Slimefun Upgrade Readiness\n"
        "[Server thread/INFO]: Overall status: " + status + "\n"
        "[Server thread/INFO]: previous shutdown Clean\n"
        "[Server thread/INFO]: [Server] SFL_264_DOCTOR_" + label.upper() + "_COMPLETE\n"
        "[Server thread/INFO]: Stopping server\n"
        "[Server thread/INFO]: Disabling Slimefun v4.1.83\n")


class Experimental264Test(unittest.TestCase):
    def test_pin(self):
        pin = load_pin(ROOT / "compatibility/paper-26.4-experimental-runtime.json")
        self.assertEqual(pin["minecraft"], "26.4-rc-1")
        self.assertEqual(pin["build"], 32)
        check_launcher_version("26.4-rc-1-32-abc123 (MC: 26.4-rc-1)", pin)
        with self.assertRaises(RuntimeError):
            check_launcher_version("26.4-rc-1-31-abc123 (MC: 26.4-rc-1)", pin)
        with tempfile.TemporaryDirectory() as d:
            path = Path(d) / "pin.json"
            pin["sha256"] = "a" * 64
            path.write_text(json.dumps(pin))
            with self.assertRaises(RuntimeError):
                load_pin(path)

    def test_paper_2641_requires_exact_patch_and_build(self):
        pin = load_pin(ROOT / "compatibility/paper-26.4.1-build73.json")
        self.assertEqual(pin["api_coordinate"], "26.4.1.build.73-alpha")
        self.assertEqual(pin["sha256"], "bf262fac68364d9cbbec6d89773d444a984867150084dcd3fd9727e279d8ed2c")
        compact = "26.4.1-73-8e8510a"
        self.assertEqual(check_launcher_version(compact, pin), compact)
        for wrong in ("26.4-73-8e8510a", "26.4.1-72-8e8510a", "26.4.10-73-8e8510a",
                      compact + " (MC: 26.4)", "26.4-64-fa1a15d\n" + compact):
            with self.subTest(wrong=wrong), self.assertRaises(RuntimeError):
                check_launcher_version(wrong, pin)

    def test_actual_compact_rc1_launcher_output(self):
        pin = load_pin(ROOT / "compatibility/paper-26.4-experimental-runtime.json")
        output = ("Downloading mojang_26.4-rc-1.jar\nApplying patches\n"
                  "Starting org.bukkit.craftbukkit.Main\n26.4-rc-1-32-905acab\n")
        self.assertEqual(check_launcher_version(output, pin), "26.4-rc-1-32-905acab")

    def test_build64_launcher_cannot_mix_with_a_historical_build(self):
        pin = load_pin(ROOT / "compatibility/paper-26.4-final-build64.json")
        compact = "26.4-64-fa1a15d"
        output = ("Downloading mojang_26.4.jar\nApplying patches\n"
                  "Starting org.bukkit.craftbukkit.Main\n" + compact + "\n")
        self.assertEqual(check_launcher_version(output, pin), compact)
        for other in ("26.4-63-88a20a8", "26.4-53-abc123", "26.4-rc-2-48-abc123", "26.4-640-fa1a15d (MC: 26.4)"):
            for mixed in (other, other + "\n" + output, output + other):
                with self.subTest(mixed=mixed), self.assertRaises(RuntimeError):
                    check_launcher_version(mixed, pin)

    def test_build63_launcher_cannot_mix_with_a_historical_build(self):
        pin = load_pin(ROOT / "compatibility/paper-26.4-final-build63.json")
        compact = "26.4-63-88a20a8"
        output = ("Downloading mojang_26.4.jar\nApplying patches\n"
                  "Starting org.bukkit.craftbukkit.Main\n" + compact + "\n")
        self.assertEqual(check_launcher_version(output, pin), compact)
        for other in ("26.4-61-3aa4df6", "26.4-53-abc123", "26.4-rc-2-48-abc123", "26.4-630-88a20a8 (MC: 26.4)"):
            for mixed in (other, other + "\n" + output, output + other):
                with self.subTest(mixed=mixed), self.assertRaises(RuntimeError):
                    check_launcher_version(mixed, pin)

    def test_build61_launcher_cannot_mix_with_a_historical_build(self):
        pin = load_pin(ROOT / "compatibility/paper-26.4-final-build61.json")
        compact = "26.4-61-3aa4df6"
        output = ("Downloading mojang_26.4.jar\nApplying patches\n"
                  "Starting org.bukkit.craftbukkit.Main\n" + compact + "\n")
        self.assertEqual(check_launcher_version(output, pin), compact)
        for other in ("26.4-59-53b0c42", "26.4-53-abc123", "26.4-rc-2-48-abc123", "26.4-610-3aa4df6 (MC: 26.4)"):
            for mixed in (other, other + "\n" + output, output + other):
                with self.subTest(mixed=mixed), self.assertRaises(RuntimeError):
                    check_launcher_version(mixed, pin)

    def test_build59_launcher_cannot_mix_with_a_historical_build(self):
        pin = load_pin(ROOT / "compatibility/paper-26.4-final-build59.json")
        compact = "26.4-59-53b0c42"
        output = ("Downloading mojang_26.4.jar\nApplying patches\n"
                  "Starting org.bukkit.craftbukkit.Main\n" + compact + "\n")
        self.assertEqual(check_launcher_version(output, pin), compact)
        for other in ("26.4-58-7996df6", "26.4-53-abc123", "26.4-rc-2-48-abc123", "26.4-590-53b0c42 (MC: 26.4)"):
            for mixed in (other, other + "\n" + output, output + other):
                with self.subTest(mixed=mixed), self.assertRaises(RuntimeError):
                    check_launcher_version(mixed, pin)

    def test_launcher_rejects_wrong_build_and_conflicting_identity(self):
        pin = load_pin(ROOT / "compatibility/paper-26.4-experimental-runtime.json")
        for output in ("26.4-rc-1-320-905acab", "26.4-rc-2-32-905acab",
                       "wrong-prefix-26.4-rc-1-32-905acab",
                       "26.4-rc-1-32-905acab (MC: 26.3)",
                       "26.4-rc-1-32-905acab\n(MC: 26.3)",
                       "26.4-rc-1-32-905acab\n26.4-rc-1-32-905acab"):
            with self.subTest(output=output), self.assertRaises(RuntimeError):
                check_launcher_version(output, pin)

    def test_future_api_resolution(self):
        versions = ["26.3.build.273-stable", "26.4-rc-1.build.31-alpha",
                    "26.4-rc-1.build.32-alpha", "26.5.build.1-alpha"]
        self.assertEqual(latest_candidate(versions, "26.4"), "26.4-rc-1.build.32-alpha")
        self.assertIsNone(latest_candidate(["26.3.build.273-stable"], "26.4"))

    def test_two_boot_and_attention(self):
        for label in ("first", "second"):
            self.assertEqual(audit_log(console(label, "ATTENTION"), "4.1.83", label, 0, False)["result"], "PASS")

    def test_late_errors_after_success(self):
        for fault in ("[Paper Common Worker #0/ERROR]: Accessing poi chunk off-main",
                      "[12:01:00 ERROR]: Test error", "java.lang.NoSuchMethodError",
                      "Watchdog"):
            with self.subTest(fault=fault), self.assertRaises(RuntimeError):
                audit_log(console() + fault, "4.1.83", "first", 0, False)

    def test_blocked_missing_doctor_and_wrong_core(self):
        for output in (console(status="BLOCKED"), console().replace("Slimefun Upgrade Readiness", "Unknown command"),
                       console().replace("Enabling Slimefun v4.1.83", "Enabling Slimefun v4.1.82")):
            with self.assertRaises(RuntimeError):
                audit_log(output, "4.1.83", "first", 0, False)

    def test_bad_shutdown(self):
        for code, forced in ((1, False), (0, True)):
            with self.assertRaises(RuntimeError):
                audit_log(console(), "4.1.83", "first", code, forced)
        with self.assertRaises(RuntimeError):
            audit_log(console("second").replace("previous shutdown Clean", "previous shutdown Dirty"),
                      "4.1.83", "second", 0, False)

    def test_exact_core_version_and_single_lifecycle(self):
        for action in ("Enabling", "Disabling"):
            receipt = action + " Slimefun v4.1.83"
            for replacement in (receipt + "0", receipt + "-dev", receipt + "\n" + receipt,
                                receipt + "\n" + action + " Slimefun v4.1.82"):
                with self.subTest(replacement=replacement), self.assertRaises(RuntimeError):
                    audit_log(console().replace(receipt, replacement), "4.1.83", "first", 0, False)

    def test_missing_ordered_marker(self):
        with self.assertRaises(RuntimeError):
            audit_log(console().replace("SFL_264_DOCTOR_FIRST_COMPLETE", "unrelated"),
                      "4.1.83", "first", 0, False)


if __name__ == "__main__":
    unittest.main()
