"""No-server POI #695 core-only minimal ticket controller regression contracts."""
from __future__ import annotations

import hashlib
import io
import json
from pathlib import Path
import tarfile
import tempfile
import unittest
from unittest.mock import patch

import core_only_ticket_ab as c
import minimal_ticket_ab as minimal


def h(data: bytes) -> str:
    return hashlib.sha256(data).hexdigest()


class CoreOnlyTicketContracts(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.addCleanup(self.tmp.cleanup)
        self.root = Path(self.tmp.name)
        self.work = self.root / "test"
        (self.work / "plugins").mkdir(parents=True)
        self.original = b"original immutable Slimefun core"
        self.helper = b"minimal helper bytes"
        self.fake_tar = self.root / "captured.tar.gz"
        with tarfile.open(self.fake_tar, "w:gz") as archive:
            for name, data in {
                c.ORIGINAL_TAR_FILE: self.original,
                "runtime/plugins/SF_FluffyMachines.jar": b"exclude addon",
                "runtime/poi695-world/region/r.8.8.mca": b"exclude old world",
                "runtime/plugins/Slimefun/config.yml": b"exclude old config",
            }.items():
                row = tarfile.TarInfo(name)
                row.size = len(data)
                archive.addfile(row, io.BytesIO(data))

    def stage(self):
        with patch.object(c.full, "ORIGINAL_CORE_SHA", h(self.original)):
            return c.stage_core_only(self.fake_tar, self.work)

    def start_log(self):
        lines = ["Enabling Slimefun v4.1.83",
                 "POI695_MINIMAL_READY",
                 "POI695_MINIMAL_REQUEST_BEGIN chunk=256,256 world=abc seed="
                 + str(c.paper.SEED),
                 "POI695_MINIMAL_REQUEST_COMPLETE chunk=256,256",
                 "POI695_MINIMAL_TICKET_ADDED chunk=256,256",
                 "POI695_MINIMAL_COMMAND_PASS",
                 "Stopping server",
                 "POI695_MINIMAL_TICKET_REMOVED=true"]
        (self.work / "on_demand.console.log").write_text(
            "\n".join(lines) + "\n", encoding="utf-8")

    def test_stage_immutable_original_core_without_addons_or_old_data(self):
        out = self.stage()
        self.assertEqual(h(self.original), out["sha256"])
        self.assertEqual(1, out["direct_plugin_jars"])
        self.assertEqual([c.CORE_NAME],
                         [f.name for f in (self.work / "plugins").glob("*.jar")])
        self.assertFalse((self.work / "plugins" / "SF_FluffyMachines.jar").exists())
        self.assertFalse((self.work / "poi695-world").exists())
        self.assertEqual("enabled: false\n",
                         (self.work / "plugins/bStats/config.yml").read_text())
        with self.assertRaisesRegex(RuntimeError, "empty plugin directory"):
            self.stage()

    def test_stage_rejects_changed_core_without_replacing_source(self):
        with patch.object(c.full, "ORIGINAL_CORE_SHA", "0" * 64):
            with self.assertRaisesRegex(RuntimeError, "original failing Slimefun binary"):
                c.stage_core_only(self.fake_tar, self.work)

    def test_only_two_exact_plugin_jars_can_pass(self):
        self.stage()
        (self.work / "plugins" / minimal.PLUGIN_NAME).write_bytes(self.helper)
        self.start_log()
        info = c.audit_core_minimal(
            self.work, {"label": "on_demand", "complete_clean": True},
            h(self.original), h(self.helper))
        self.assertTrue(info["complete_clean"])
        self.assertEqual(2, info["direct_jar_count"])
        self.assertEqual(0, info["primary_poi_events"])
        self.assertEqual({m: 1 for m in minimal.REQUIRED_MARKERS}, info["markers"])
        (self.work / "plugins/ExtraAddon.jar").write_bytes(b"not allowed")
        with self.assertRaisesRegex(RuntimeError, "unexpected plugin JARs"):
            c.audit_core_minimal(
                self.work, {"label": "on_demand", "complete_clean": True},
                h(self.original), h(self.helper))

    def test_late_poi_fault_after_pass_stays_red(self):
        self.stage()
        (self.work / "plugins" / minimal.PLUGIN_NAME).write_bytes(self.helper)
        self.start_log()
        log = self.work / "on_demand.console.log"
        log.write_text(log.read_text() +
            "[11:11:11 ERROR]: [ca.spottedleaf.moonrise.common.util.TickThread] "
            "Thread failed main thread check: Accessing poi chunk off-main\n",
            encoding="utf-8")
        r = c.audit_core_minimal(
            self.work, {"label": "on_demand", "complete_clean": True},
            h(self.original), h(self.helper))
        self.assertEqual(1, r["primary_poi_events"])
        self.assertFalse(r["complete_clean"])

    def test_previous_clean_boot_and_explicit_stage_gates(self):
        log = self.work / "boot.log"
        log.write_text("Enabling Slimefun v4.1.83\n")
        c.check_boot(log, previous=False)
        with self.assertRaisesRegex(RuntimeError, "prior shutdown"):
            c.check_boot(log, previous=True)
        log.write_text("Enabling Slimefun v4.1.83\nPrevious clean shutdown: Yes\n")
        c.check_boot(log, previous=True)
        boot = {"complete_clean": True}
        native = {"proven_clean": True, "audit": {"primary_poi_events": 0}}
        prep = {"complete_clean": True, "paced_steps_complete": 81,
                "regions": {"histogram": {"minecraft:full": 81}},
                "forceload_add_observed": True,
                "forceload_remove_observed": True,
                "forceload_clear_observed": True}
        cases = {"bootstrap_first": boot, "bootstrap_second": boot,
                 "on_demand": native, "pre_generated": native,
                 "pregeneration": prep}
        self.assertEqual("BOTH_CORE_ONLY_ARMS_CLEAN_DIAGNOSTIC_ONLY",
                         c.classify(cases))
        changed = json.loads(json.dumps(cases))
        changed["on_demand"]["audit"]["primary_poi_events"] = 2
        self.assertEqual("GENUINE_CORE_ONLY_POI_FAILURE_RECORDED",
                         c.classify(changed))
        changed = json.loads(json.dumps(cases))
        changed["pregeneration"]["regions"]["histogram"] = {
            "minecraft:full": 80, "minecraft:initialize_light": 1}
        self.assertEqual("PREGENERATION_INCOMPLETE_OR_FAILED",
                         c.classify(changed))
        changed = json.loads(json.dumps(cases))
        changed["pre_generated"]["proven_clean"] = False
        self.assertEqual("CORE_ONLY_NATIVE_ERROR_OR_RECEIPT_MISMATCH",
                         c.classify(changed))

    def test_explicit_core_only_constraints_are_source_gated(self):
        text = Path(c.__file__).read_text(encoding="utf-8")
        self.assertIn("paper.extract_paper(artifact, template)", text)
        self.assertIn("stage_core_only(", text)
        self.assertIn("minimal.compile_helper(", text)
        self.assertIn("minimal.freeze_failure(", text)
        self.assertIn("paper.pregeneration_commands()", text)
        self.assertIn('== {"minecraft:full": 81}', text)
        self.assertNotIn("ignore-poi", text)
        self.assertNotIn("time.sleep(", text)
        self.assertEqual(-5989838413632257055, c.paper.SEED)


if __name__ == "__main__":
    unittest.main()
