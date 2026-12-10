"""Offline acceptance, rejection and stopped-world retention for the loaded comparison."""
from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch
import zipfile

import loaded_lifetime as loaded
import test_version_lifetime as base

v = loaded.control


def log(stack, runtime, label):
    raw = base.console(runtime, label)
    arm = label in v.matched.MODES
    raw = raw.replace(f"Initialized {int(arm)} plugin" + ("" if arm else "s"), f"Initialized {45 + arm} plugins")
    names = dict(stack.versions)
    if arm:
        names["POI695MatchedTicket"] = "1.0.0"
    def lines(verb, entries):
        return "".join(f"[09:12:34 INFO]: [{name}] {verb} {name} v{ver}\n" for name, ver in entries.items())
    raw = lines("Loading server plugin", names) + lines("Enabling", stack.versions) + raw
    if not arm:
        raw = raw.replace("Done (1.234s)!", "Done (1.234s)!\nSlimefun Upgrade Readiness\n"
                          "Overall status: READY\nStorage: Ready | previous shutdown Clean")
    return raw.replace("Stopping server\n", "Stopping server\n" + lines("Disabling", stack.versions))


class LoadedControls(unittest.TestCase):
    def setUp(self):
        self.stack = loaded.Loaded()
        self.stack.versions = {"Slimefun": "4.1.83", **{f"Test{i}": "1.1" for i in range(44)}}
        self.stack.jars = {name + ".jar": "a" * 64 for name in self.stack.versions}

    def check(self, label, raw, runtime=base.PAPER):
        row = dict(label=label, complete_clean=True, exit_code=0, forced_kill=False, stop_sent=True,
                   ready_wait_seconds=15)
        v.audit(raw, row, runtime, base.WORLD, self.stack)
        return row

    def test_all_versions_phases(self):
        self.assertEqual(set(v.PINS), set(self.stack.PATCHED))
        for runtime in v.PINS:
            for label in v.matched.BOOTS + v.matched.MODES:
                row = self.check(label, log(self.stack, runtime, label), runtime)
                self.assertEqual(45 + (label in v.matched.MODES), len(row["verified_plugins"]))

    def test_wrong_identity_or_lifetime(self):
        raw = log(self.stack, base.PAPER, "ticket")
        for old, wrong in (("Initialized 46", "Initialized 45"), ("Enabling Slimefun v4.1.83", "Enabling Slimefun v4.1.84"),
                           ("Loading server plugin Test3", "Loading server plugin Test4"), ("[Test2]", "[Test8]"),
                           ("Disabling Test9 v1.1", "Disabling Test9 v1.10"), ("Enabling Test6", "Enabling Test3"),
                           ("Disabling POI695MatchedTicket", "Disabling Missing"),
                           ("REMOVE true", "REMOVE false"), ("seed=-59", "seed=59")):
            with self.subTest(old=old), self.assertRaises(RuntimeError):
                self.check("ticket", raw.replace(old, wrong))
        with self.assertRaises(RuntimeError):
            self.check("ticket", raw + "[Test7] Disabling Test7 v1.1\n")
        with self.assertRaises(RuntimeError):
            self.check("ticket", raw + "[12:00:00 ERROR]: late fault\n")

    def test_restart_must_be_clean_and_ready(self):
        label = "bootstrap_second"
        raw = log(self.stack, base.PAPER, label)
        for old, wrong in (("READY", "BLOCKED"), ("shutdown Clean", "shutdown Unknown")):
            with self.assertRaises(RuntimeError):
                self.check(label, raw.replace(old, wrong))

    def test_every_failed_arm_frozen_without_plugins(self):
        with tempfile.TemporaryDirectory() as tmp:
            output = Path(tmp)
            for mode in v.matched.MODES:
                work = output / mode
                (work / v.paper.WORLD_NAME).mkdir(parents=True)
                (work / "plugins").mkdir()
                (work / "plugins/Slimefun.jar").write_bytes(b"excluded")
                (work / "server.properties").write_text("level-name=poi695-world\n")
                path = work / (mode + ".console.log")
                path.write_text(log(self.stack, base.PAPER, mode) + base.POI)
                row = dict(v.paper.audit_log(path, 0, False), label=mode, stop_sent=True, ready_wait_seconds=15)
                with patch.object(v, "check_server"), patch.object(v.matched, "verify_jars") as verify, \
                        patch.object(v.paper, "run_server", return_value=row):
                    result = v.phase(work, output, Path("java"), base.PAPER, mode, base.WORLD, self.stack)
                self.assertEqual(2, verify.call_count)
                self.assertEqual(46, len(verify.call_args.args[1]))
                self.assertFalse(result["accepted"])
                self.assertEqual([base.POI], result["fault_lines"])
                self.assertEqual(1, result["primary_poi_events"])
                with zipfile.ZipFile(result["stopped_world"]["path"]) as archive:
                    self.assertFalse(any(x.endswith(".jar") for x in archive.namelist()))
