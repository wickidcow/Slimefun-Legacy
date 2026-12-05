"""Offline original core + Networks + Fluffy admission and POI failure tests."""
from __future__ import annotations

import hashlib
import json
from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch
import zipfile

import minimal_ticket_ab as minimal
import core_only_ticket_ab as core
import trio_ticket_ab as trio


def digest(b: bytes) -> str:
    return hashlib.sha256(b).hexdigest()


class TrioControlContracts(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.addCleanup(self.tmp.cleanup)
        self.root = Path(self.tmp.name)
        self.work = self.root / "control"
        (self.work / "plugins").mkdir(parents=True)
        self.core_data = b"original pinned core"
        (self.work / "plugins" / core.CORE_NAME).write_bytes(self.core_data)
        self.addon_bytes = {
            config[0]: (repo + "-pinned").encode()
            for repo, config in trio.SELECTED.items()
        }
        self.manifest = {"addons": [
            {"repository": repo, "jar": name, "sha256": digest(self.addon_bytes[name]),
             "commit": "a" * 40}
            for repo, (name, _plugin, _ver) in trio.SELECTED.items()
        ]}
        self.expected = {name: digest(b) for name, b in self.addon_bytes.items()}
        self.bundle = self.root / "bundle.zip"
        with zipfile.ZipFile(self.bundle, "w") as archive:
            for name, data in self.addon_bytes.items():
                archive.writestr(name, data)

    def stage(self):
        with patch.object(trio.full, "exact_bundle",
                          return_value=(self.manifest, self.expected)):
            return trio.stage_trio(self.bundle, self.work)

    def test_stage_exact_two_addons_with_original_core_and_no_extras(self):
        output = self.stage()
        self.assertEqual(2, len(output))
        self.assertEqual(
            {core.CORE_NAME, *self.expected},
            {p.name for p in (self.work / "plugins").glob("*.jar")})
        for name, row in output.items():
            self.assertEqual(self.expected[name], row["sha256"])
        with self.assertRaisesRegex(RuntimeError, "another JAR"):
            self.stage()

    def test_stage_rejects_unexpected_source_name_sha_or_version(self):
        bad = json.loads(json.dumps(self.manifest))
        bad["addons"][0]["sha256"] = "0" * 64
        with patch.object(trio.full, "exact_bundle",
                          return_value=(bad, self.expected)):
            with self.assertRaisesRegex(RuntimeError, "differs"):
                trio.stage_trio(self.bundle, self.work)

    def stage_log(self):
        self.stage()
        (self.work / "plugins" / minimal.PLUGIN_NAME).write_bytes(b"helper")
        lines = ["Enabling Slimefun v4.1.83",
                 "Enabling Networks v1.0.70",
                 "Enabling FluffyMachines v26.2.26",
                 "POI695_MINIMAL_READY",
                 "POI695_MINIMAL_REQUEST_BEGIN chunk=256,256 seed=" + str(trio.paper.SEED),
                 "POI695_MINIMAL_REQUEST_COMPLETE chunk=256,256",
                 "POI695_MINIMAL_TICKET_ADDED chunk=256,256",
                 "POI695_MINIMAL_COMMAND_PASS",
                 "Stopping server",
                 "POI695_MINIMAL_TICKET_REMOVED=true"]
        self.log = self.work / "on_demand.console.log"
        self.clean = "\n".join(lines) + "\n"
        self.log.write_text(self.clean, encoding="utf-8")
        self.pinned = {core.CORE_NAME: digest(self.core_data),
                       minimal.PLUGIN_NAME: digest(b"helper")}
        self.pinned.update(self.expected)

    def test_real_trio_full_console_and_poi_fail_closed(self):
        self.stage_log()
        row = {"label": "on_demand", "complete_clean": True}
        record = trio.audit_trio(self.work, row, self.pinned)
        self.assertTrue(record["complete_clean"])
        self.assertTrue(record["both_addons_enabled"])
        self.assertEqual(4, record["direct_jar_count"])
        self.assertEqual(0, record["primary_poi_events"])
        self.assertEqual({k: 1 for k in minimal.REQUIRED_MARKERS},
                         record["marker_counts"])
        self.log.write_text(self.clean +
            "[12:45:00 ERROR]: [ca.spottedleaf.moonrise.common.util.TickThread] "
            "Thread failed main thread check: Accessing poi chunk off-main\n",
            encoding="utf-8")
        record = trio.audit_trio(self.work, row, self.pinned)
        self.assertEqual(1, record["primary_poi_events"])
        self.assertFalse(record["complete_clean"])
        self.log.write_text(self.clean.replace("Enabling Networks v1.0.70", "Networks disabled"),
                            encoding="utf-8")
        self.assertFalse(trio.audit_trio(self.work, row, self.pinned)["complete_clean"])
        (self.work / "plugins" / "Unexpected.jar").write_bytes(b"extra")
        with self.assertRaisesRegex(RuntimeError, "altered/missing/unexpected"):
            trio.audit_trio(self.work, row, self.pinned)

    def test_stage_closure_and_classifier_keep_real_negative(self):
        good_boot = {"complete_clean": True}
        native = {"proven_clean": True, "audit": {"primary_poi_events": 0}}
        prep = {"complete_clean": True, "paced_steps_complete": 81,
                "regions": {"histogram": {"minecraft:full": 81}},
                "forceload_add_observed": True,
                "forceload_remove_observed": True,
                "forceload_clear_observed": True}
        rows = {"bootstrap_first": good_boot, "bootstrap_second": good_boot,
                "on_demand": native, "pregeneration": prep,
                "pre_generated": native}
        self.assertEqual("BOTH_TRIO_ARMS_CLEAN_DIAGNOSTIC_ONLY", trio.classify(rows))
        mutated = json.loads(json.dumps(rows))
        mutated["on_demand"]["audit"]["primary_poi_events"] = 2
        self.assertEqual("GENUINE_TRIO_POI_FAILURE_RECORDED", trio.classify(mutated))
        mutated = json.loads(json.dumps(rows))
        mutated["pregeneration"]["regions"]["histogram"] = {
            "minecraft:full": 80, "minecraft:initialize_light": 1}
        self.assertEqual("PREGENERATION_INCOMPLETE_OR_FAILED", trio.classify(mutated))
        mutated = json.loads(json.dumps(rows))
        mutated["pre_generated"]["proven_clean"] = False
        self.assertEqual("TRIO_NATIVE_ERROR_OR_RECEIPT_MISMATCH", trio.classify(mutated))

    def test_source_contract_uses_unchanged_minimal_helper_and_no_gameplay(self):
        source = Path(trio.__file__).read_text(encoding="utf-8")
        for requirement in (
            "full.exact_bundle(bundle)", "core.stage_core_only(",
            "minimal.compile_helper(", "paper.pregeneration_commands()",
            "minimal.freeze_failure(", '== {"minecraft:full": 81}',
            'result["outcome"] = classify(cases)'):
            self.assertIn(requirement, source)
        self.assertNotIn("ignore-poi", source)
        self.assertNotIn("time.sleep(", source)
        self.assertEqual(2, len(trio.SELECTED))
        self.assertEqual("SF_Networks1.0.70.jar",
                         trio.SELECTED["wickidcow/SF_NetworksExp"][0])
        self.assertEqual("SF_FluffyMachines26.2.26.jar",
                         trio.SELECTED["wickidcow/SF_FluffyMachines"][0])


if __name__ == "__main__":
    unittest.main()
