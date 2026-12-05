"""Offline source/hash, real-error and immutable WorldEdit addition contracts."""
from __future__ import annotations

import hashlib
import io
import json
from pathlib import Path
import tarfile
import tempfile
import unittest
from unittest.mock import patch

import trio_worldedit_ab as test
import trio_ticket_ab as trio
import minimal_ticket_ab as minimal
import core_only_ticket_ab as core


def hash_bytes(value: bytes) -> str:
    return hashlib.sha256(value).hexdigest()


class WorldEditContributionContracts(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.addCleanup(self.temp.cleanup)
        self.root = Path(self.temp.name)
        self.work = self.root / "runtime"
        (self.work / "plugins").mkdir(parents=True)
        for name in (core.CORE_NAME, *(x[0] for x in trio.SELECTED.values())):
            (self.work / "plugins" / name).write_bytes(("pinned " + name).encode())
        self.worldedit = b"original WorldEdit JAR"
        self.tarball = self.root / "captured.tar.gz"
        with tarfile.open(self.tarball, "w:gz") as archive:
            for name, value in {
                test.WORLDEDIT_ARCHIVE_NAME: self.worldedit,
                "runtime/plugins/R135FluffyNetworksProbe.jar": b"not copied",
                "runtime/plugins/Slimefun/config.yml": b"historical config",
                "runtime/world/region/r.8.8.mca": b"do not reuse",
            }.items():
                entry = tarfile.TarInfo(name)
                entry.size = len(value)
                archive.addfile(entry, io.BytesIO(value))

    def stage(self):
        with patch.object(test, "WORLDEDIT_SHA256", hash_bytes(self.worldedit)):
            return test.stage_worldedit(self.tarball, self.work)

    def test_stage_adds_only_original_worldedit_and_no_old_world(self):
        r = self.stage()
        self.assertEqual(4, r["total_production_jars"])
        self.assertEqual(hash_bytes(self.worldedit), r["sha256"])
        self.assertEqual(4, len(list((self.work / "plugins").glob("*.jar"))))
        self.assertFalse((self.work / "world").exists())
        self.assertFalse((self.work / "plugins/R135FluffyNetworksProbe.jar").exists())
        with self.assertRaisesRegex(RuntimeError, "known clean core trio"):
            self.stage()

    def test_wrong_worldedit_sha_fails_without_acceptance(self):
        with patch.object(test, "WORLDEDIT_SHA256", "0" * 64):
            with self.assertRaisesRegex(RuntimeError, "differs from original"):
                test.stage_worldedit(self.tarball, self.work)

    def make_log(self):
        self.stage()
        (self.work / "plugins" / minimal.PLUGIN_NAME).write_bytes(b"small helper")
        row = {"label": "on_demand", "complete_clean": True}
        lines = ["Enabling Slimefun v4.1.83",
                 "Enabling Networks v1.0.70",
                 "Enabling FluffyMachines v26.2.26",
                 "Enabling WorldEdit v7.4.0",
                 "POI695_MINIMAL_READY",
                 "POI695_MINIMAL_REQUEST_BEGIN chunk=256,256 seed=" + str(test.paper.SEED),
                 "POI695_MINIMAL_REQUEST_COMPLETE chunk=256,256",
                 "POI695_MINIMAL_TICKET_ADDED chunk=256,256",
                 "POI695_MINIMAL_COMMAND_PASS",
                 "Stopping server",
                 "POI695_MINIMAL_TICKET_REMOVED=true"]
        self.clean = "\n".join(lines) + "\n"
        self.log = self.work / "on_demand.console.log"
        self.log.write_text(self.clean, encoding="utf-8")
        exact = {p.name: test.paper.sha(p)
                 for p in (self.work / "plugins").glob("*.jar")}
        return row, exact

    def test_loaded_four_provider_jars_and_successful_ticket(self):
        row, exact = self.make_log()
        r = test.audit(self.work, row, exact)
        self.assertTrue(r["complete_clean"])
        self.assertEqual(0, r["primary_poi_events"])
        self.assertTrue(r["worldedit_enabled"])
        self.assertEqual({n: 1 for n in minimal.REQUIRED_MARKERS},
                         r["minimal_markers"])
        (self.work / "plugins/Extra.jar").write_bytes(b"disallowed")
        with self.assertRaisesRegex(RuntimeError, "original JARs"):
            test.audit(self.work, row, exact)

    def test_real_post_stop_error_is_not_a_false_pass(self):
        row, exact = self.make_log()
        self.log.write_text(self.clean +
            "[20:16:01 ERROR]: [ca.spottedleaf.moonrise.common.util.TickThread] "
            "Thread failed main thread check: Accessing poi chunk off-main\n",
            encoding="utf-8")
        r = test.audit(self.work, row, exact)
        self.assertEqual(1, r["primary_poi_events"])
        self.assertFalse(r["complete_clean"])
        self.log.write_text(self.clean.replace("Enabling WorldEdit v7.4.0", "WorldEdit disabled"),
                            encoding="utf-8")
        self.assertFalse(test.audit(self.work, row, exact)["complete_clean"])

    def test_classifier_preserves_real_negative_and_incomplete_pregeneration(self):
        boot = {"complete_clean": True}
        arm = {"proven_clean": True, "audit": {"primary_poi_events": 0}}
        prep = {"complete_clean": True, "paced_steps_complete": 81,
                "regions": {"histogram": {"minecraft:full": 81}},
                "forceload_add_observed": True,
                "forceload_remove_observed": True,
                "forceload_clear_observed": True}
        evidence = {"bootstrap_first": boot, "bootstrap_second": boot,
                    "on_demand": arm, "pregeneration": prep, "pre_generated": arm}
        self.assertEqual("BOTH_TRIO_WORLDEDIT_ARMS_CLEAN_DIAGNOSTIC_ONLY",
                         test.classify(evidence))
        changed = json.loads(json.dumps(evidence))
        changed["on_demand"]["audit"]["primary_poi_events"] = 2
        self.assertEqual("GENUINE_TRIO_WORLDEDIT_POI_FAILURE_RECORDED",
                         test.classify(changed))
        changed = json.loads(json.dumps(evidence))
        changed["pregeneration"]["regions"]["histogram"] = {
            "minecraft:full": 80, "minecraft:biomes": 1}
        self.assertEqual("PREGENERATION_INCOMPLETE_OR_FAILED",
                         test.classify(changed))
        changed = json.loads(json.dumps(evidence))
        changed["pre_generated"]["proven_clean"] = False
        self.assertEqual("TRIO_WORLDEDIT_NATIVE_ERROR_OR_RECEIPT_MISMATCH",
                         test.classify(changed))

    def test_source_pins_unchanged_trio_and_native_scanners(self):
        raw = Path(test.__file__).read_text(encoding="utf-8")
        for s in ("core.stage_core_only(", "trio.stage_trio(", "stage_worldedit(",
                  "minimal.compile_helper(", "minimal.freeze_failure(",
                  "paper.pregeneration_commands()", '== {"minecraft:full": 81}',
                  'result["outcome"] = classify(cases)'):
            self.assertIn(s, raw)
        self.assertNotIn("ignore-poi", raw)
        self.assertNotIn("time.sleep(", raw)
        self.assertEqual(
            "166365c44bad4cd916200b288cf391d3770e3197d1eca84ff74f3914d933e289",
            test.WORLDEDIT_SHA256)


if __name__ == "__main__":
    unittest.main()
