"""Offline controls for the branch-only diagnostic, including real child-process shutdown."""
from pathlib import Path
import subprocess
import sys
from tempfile import TemporaryDirectory
import unittest
from unittest.mock import patch

import compare as c


def fixture(arm="beacon-on", phase="ALWAYS_FIRST", runtime="paper-26.3-273"):
    software, version, build = runtime.split("-")
    revision, channel = c.PINS[runtime]
    lines = [f"This server is running {software.title()} version {version}-{build}-{revision} (MC: {version}) "
             f"(Implementing API version {version}.build.{build}-{channel})",
             "Starting Minecraft server on 127.0.0.1:0"]
    beacon = arm.startswith("beacon-")
    if beacon:
        lines.append("Enabling Slimefun v4.1.83")
    lines.append("Done (20s)")
    if arm != "template":
        lines.append(f"POI695_CONTROL_PASS {arm} {phase} x=144 z=144 present={str(arm.endswith('-on')).lower()} "
                     f"seed={c.SEED} players=0")
    if beacon:
        ticket = str(phase.startswith("ALWAYS")).lower()
        lines.append(f"BEACON_NATIVE_CHUNK_POLICY_PASS {phase} ticket={ticket} mode=SINGLE owner=preserved "
                     "players=0 forceLoaded=false regionized=false")
    lines.append("Stopping server")
    if beacon:
        lines.append("Disabling Slimefun v4.1.83")
    lines.append("Waiting for all All RegionFile I/O tasks to complete")
    return "\n".join(lines) + "\n"


class CompareTests(unittest.TestCase):
    def test_matrix(self):
        self.assertEqual(c.policy.PHASES, ("ALWAYS_FIRST", "ONLINE", "OFF", "ALWAYS_RESTART"))
        self.assertEqual(set(c.ARMS), {"helper-on", "helper-off", "beacon-on", "beacon-off"})
        for runtime in c.PINS:
            c.verify(fixture("template", "initial", runtime), runtime, "template", "initial", 0)
            for arm in c.ARMS:
                for phase in c.policy.PHASES:
                    c.verify(fixture(arm, phase, runtime), runtime, arm, phase, 0)

    def reject(self, text, arm="beacon-on", code=0):
        with self.assertRaises(RuntimeError):
            c.verify(text, "paper-26.3-273", arm, "ALWAYS_FIRST", code)

    def test_wrong_receipts_and_identity(self):
        good = fixture()
        self.reject(good, code=1)
        for marker in ["main@f9a9898", "stable", "127.0.0.1:0", "v4.1.83", "Done (", "ALWAYS_FIRST",
                       "POI695_CONTROL_PASS", "x=144", "present=true", str(c.SEED), "players=0", "ticket=true",
                       "mode=SINGLE", "owner=preserved", "forceLoaded=false", "regionized=false",
                       "Stopping server", "Disabling Slimefun", "All RegionFile I/O tasks to complete"]:
            with self.subTest(marker=marker):
                self.reject(good.replace(marker, "missing"))
        self.reject(good + "POI695_CONTROL_PASS")
        self.reject(good + c.policy.PASS)
        self.reject(good.replace("Done (", "") + "Done (")
        self.reject(fixture("beacon-off"))
        self.reject(fixture("beacon-off").replace("present=false", "present=true"), "beacon-off")

    def test_helper_is_independent(self):
        self.assertNotIn("depend", c.HELPER_YML)
        self.assertNotIn("import io.github", c.HELPER.read_text())
        self.assertNotIn("import me.", c.HELPER.read_text())
        good = fixture("helper-on")
        self.reject(good + "Enabling Slimefun v4.1.83", "helper-on")
        self.reject(good + c.policy.PASS, "helper-on")
        self.reject(good.replace("present=true", "present=false"), "helper-on")

    def test_adaptation_preserves_beacon_assertions(self):
        original = c.PROBE.read_text()
        adapted = c.adapt_probe()
        self.assertEqual(original.count("require("), adapted.count("require("))
        self.assertEqual(adapted.count("OperatorControl.observe("), 2)
        self.assertNotIn("world.setChunkForceLoaded(", adapted)
        self.assertIn('require(!world.isChunkForceLoaded(cx, cz)', adapted)
        self.assertIn('require(expect == actual', adapted)
        self.assertEqual(c.sha(c.PROBE), c.PROBE_SHA)
        with patch.object(c, "PROBE_SHA", "unexpected"), self.assertRaises(RuntimeError):
            c.adapt_probe()

    def test_post_stop_errors(self):
        for error in ("[Server thread/ERROR]: late failure", "[SEVERE]", "[FATAL]", "watchdog",
                      "Thread failed main thread check", "Accessing poi chunk off-main", "ticket already absent",
                      "POI695_CONTROL_FAIL", "BEACON_NATIVE_CHUNK_POLICY_FAIL"):
            self.reject(fixture() + error)

    def test_child_reports_poi_only_after_stop_and_exits_zero(self):
        first, tail = fixture("helper-on").split("Stopping server")
        child = (f"print({first!r}, flush=True)\n"
                 "if input() != 'stop': raise SystemExit(2)\n"
                 f"print('Stopping server' + {tail!r}, flush=True)\n"
                 "print('[ERROR]: Accessing poi chunk off-main', flush=True)")
        popen = subprocess.Popen
        row = {}
        with TemporaryDirectory() as name, patch.object(
                c.subprocess, "Popen", lambda args, **kw: popen([sys.executable, "-c", child], **kw)):
            path = Path(name)
            with self.assertRaisesRegex(RuntimeError, "console error"):
                c.run_phase(path, path, "paper-26.3-273", "helper-on", "ALWAYS_FIRST", row)
            self.assertEqual(row["exit_code"], 0)
            self.assertTrue(row["poi_off_main"])
            self.assertIn("stop_seconds", row)
            self.assertEqual(row["log_sha256"], c.sha(path / "helper-on-ALWAYS_FIRST.log"))

    def test_template_digest_covers_content_and_paths(self):
        with TemporaryDirectory() as name:
            root = Path(name)
            saved = root / "level.dat"
            saved.write_bytes(b"original")
            before = c.tree_digest(root)
            saved.write_bytes(b"modified")
            self.assertNotEqual(c.tree_digest(root), before)
            saved.write_bytes(b"original")
            saved.rename(root / "other.dat")
            self.assertNotEqual(c.tree_digest(root), before)
