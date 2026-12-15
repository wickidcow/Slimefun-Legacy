"""Keep integrated RC2 smoke separate from final release qualification."""
import json
from pathlib import Path
import tempfile
import unittest

from scripts.paper_26_4_runtime_smoke import check_launcher_version, load_pin
from scripts.paper_candidate_versions import latest_candidate

ROOT = Path(__file__).resolve().parents[1]
PIN = ROOT / "compatibility/paper-26.4-integrated-rc2.json"


class IntegratedRc2Test(unittest.TestCase):
    def test_reviewed_launcher_and_scope(self):
        pin = load_pin(PIN)
        self.assertEqual("26.4-rc-2", pin["minecraft"])
        self.assertEqual(48, pin["build"])
        self.assertEqual(55526585, pin["launcher_bytes"])
        self.assertEqual("experimental", pin["channel"])
        self.assertEqual("26.4-rc-2-48-abc123", check_launcher_version("26.4-rc-2-48-abc123", pin))

    def test_wrong_build_final_and_rc1_refused(self):
        pin = load_pin(PIN)
        for wrong in ("26.4-rc-2-49-abc123", "26.4-48-abc123", "26.4-rc-1-48-abc123"):
            with self.subTest(wrong=wrong), self.assertRaises(RuntimeError):
                check_launcher_version(wrong, pin)
        with tempfile.TemporaryDirectory() as folder:
            path = Path(folder) / "pin.json"
            pin["channel"] = "stable"
            path.write_text(json.dumps(pin))
            with self.assertRaises(RuntimeError):
                load_pin(path)

    def test_rc2_api_selector_never_falls_forward_or_back(self):
        versions = ["26.3.build.273-stable", "26.4-rc-1.build.32-alpha",
                    "26.4-rc-2.build.47-alpha", "26.4-rc-2.build.48-alpha", "26.4.build.1-stable"]
        self.assertEqual("26.4-rc-2.build.48-alpha", latest_candidate(versions, "26.4-rc-2"))
        self.assertIsNone(latest_candidate(["26.4.build.1-stable"], "26.4-rc-2"))


if __name__ == "__main__":
    unittest.main()
