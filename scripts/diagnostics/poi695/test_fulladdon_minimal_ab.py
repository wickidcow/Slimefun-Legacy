"""No-server contract tests for the exact 45-addon + minimal ticket comparison."""
from __future__ import annotations

import hashlib
import json
from pathlib import Path
import tempfile
import unittest

import fulladdon_minimal_ab as probe
import minimal_ticket_ab as minimal


def digest(data: bytes) -> str:
    return hashlib.sha256(data).hexdigest()


class FullAddonMinimalContracts(unittest.TestCase):
    def setUp(self):
        self.temporary = tempfile.TemporaryDirectory()
        self.addCleanup(self.temporary.cleanup)
        self.work = Path(self.temporary.name)
        plugins = self.work / "plugins"
        plugins.mkdir()
        original = {
            "Slimefun-Legacy-full-stack.jar": b"pinned core",
            "WorldEdit-runtime.jar": b"pinned WorldEdit",
        }
        original.update({f"SF_SyntheticAddon{i:02d}.jar": f"addon{i}".encode()
                         for i in range(45)})
        self.original = {}
        for name, value in original.items():
            (plugins / name).write_bytes(value)
            self.original[name] = digest(value)
        self.helper = b"minimal original ticket"
        (plugins / minimal.PLUGIN_NAME).write_bytes(self.helper)
        self.helper_sha = digest(self.helper)
        self.names = [f"SyntheticAddon{i:02d}" for i in range(45)]
        lines = ["[12:00:00 INFO]: [Slimefun] Enabling Slimefun v4.1.83",
                 *("Enabling " + name + " v0" for name in self.names),
                 "POI695_MINIMAL_READY",
                 "POI695_MINIMAL_REQUEST_BEGIN chunk=256,256 seed="
                 + str(probe.paper.SEED),
                 "POI695_MINIMAL_REQUEST_COMPLETE chunk=256,256",
                 "POI695_MINIMAL_TICKET_ADDED chunk=256,256",
                 "POI695_MINIMAL_COMMAND_PASS",
                 "Stopping server",
                 "POI695_MINIMAL_TICKET_REMOVED=true"]
        self.log = self.work / "on_demand.console.log"
        self.clean = "\n".join(lines) + "\n"
        self.log.write_text(self.clean, encoding="utf-8")
        self.row = {"label": "on_demand", "complete_clean": True}

    def test_exact_48_jar_source_and_full_stack_console_pass(self):
        r = probe.audit_fullstack_minimal(
            self.work, self.row, self.original, self.names, self.helper_sha)
        self.assertTrue(r["complete_clean"])
        self.assertTrue(r["original_47_hashes_match"])
        self.assertEqual(48, r["direct_jar_count"])
        self.assertEqual(0, r["primary_poi_events"])
        self.assertEqual(self.helper_sha, r["minimal_jar_sha256"])
        self.assertEqual({n: 1 for n in minimal.REQUIRED_MARKERS},
                         r["marker_counts"])
        self.assertEqual([], r["missing_addon_enable_lines"])

    def test_extra_or_tampered_addons_fail_closed(self):
        jar = self.work / "plugins" / "SF_SyntheticAddon00.jar"
        jar.write_bytes(b"tampered")
        with self.assertRaisesRegex(RuntimeError, "mutated"):
            probe.audit_fullstack_minimal(
                self.work, self.row, self.original, self.names, self.helper_sha)
        jar.write_bytes(b"addon0")
        (self.work / "plugins" / "Another.jar").write_bytes(b"unexpected")
        with self.assertRaisesRegex(RuntimeError, "unexpected or missing"):
            probe.audit_fullstack_minimal(
                self.work, self.row, self.original, self.names, self.helper_sha)

    def test_post_pass_poi_error_and_missing_addon_are_not_green(self):
        self.log.write_text(self.clean + (
            "[12:00:03 ERROR]: [ca.spottedleaf.moonrise.common.util.TickThread] "
            "Thread failed main thread check: Accessing poi chunk off-main\n"))
        r = probe.audit_fullstack_minimal(
            self.work, self.row, self.original, self.names, self.helper_sha)
        self.assertEqual(1, r["primary_poi_events"])
        self.assertFalse(r["complete_clean"])
        self.log.write_text(self.clean.replace("Enabling SyntheticAddon00 v0", "missing"),
                            encoding="utf-8")
        r = probe.audit_fullstack_minimal(
            self.work, self.row, self.original, self.names, self.helper_sha)
        self.assertEqual(["Enabling SyntheticAddon00 v"],
                         r["missing_addon_enable_lines"])
        self.assertFalse(r["complete_clean"])

    def test_all_81_prepared_and_true_negative_are_mandatory(self):
        prepared = {"complete_clean": True, "paced_steps_complete": 81,
                    "regions": {"histogram": {"minecraft:full": 81}},
                    "forceload_add_observed": True,
                    "forceload_remove_observed": True,
                    "forceload_clear_observed": True}
        baseline = {"complete_clean": True}
        native = {"proven_clean": True,
                  "audit": {"primary_poi_events": 0}}
        data = {"bootstrap_first": baseline, "bootstrap_second": baseline,
                "on_demand": native, "pregeneration": prepared,
                "pre_generated": native}
        self.assertEqual("BOTH_FULLADDON_MINIMAL_ARMS_CLEAN_DIAGNOSTIC_ONLY",
                         probe.classify(data))
        mutated = json.loads(json.dumps(data))
        mutated["on_demand"]["proven_clean"] = False
        mutated["on_demand"]["audit"]["primary_poi_events"] = 2
        self.assertEqual("GENUINE_FULLADDON_MINIMAL_POI_FAILURE_RECORDED",
                         probe.classify(mutated))
        mutated = json.loads(json.dumps(data))
        mutated["pregeneration"]["paced_steps_complete"] = 80
        self.assertEqual("PREGENERATION_INCOMPLETE_OR_FAILED",
                         probe.classify(mutated))
        mutated = json.loads(json.dumps(data))
        mutated["pre_generated"]["audit"]["primary_poi_events"] = 1
        self.assertEqual("GENUINE_FULLADDON_MINIMAL_POI_FAILURE_RECORDED",
                         probe.classify(mutated))
        mutated = json.loads(json.dumps(data))
        mutated["pre_generated"] = {"proven_clean": False,
                                    "audit": {"primary_poi_events": 0}}
        self.assertEqual("FULLADDON_MINIMAL_RUNTIME_OR_RECEIPT_FAILED",
                         probe.classify(mutated))

    def test_source_keeps_pinned_full_stack_and_does_not_change_native_gate(self):
        text = Path(probe.__file__).read_text(encoding="utf-8")
        self.assertIn("full.exact_bundle(bundle)", text)
        self.assertIn("full.stage_original_plugins(", text)
        self.assertIn("full.check_boot(", text)
        self.assertIn("minimal.compile_helper(", text)
        self.assertIn("paper.pregeneration_commands()", text)
        self.assertIn('== {"minecraft:full": 81}', text)
        self.assertIn("minimal.freeze_failure(", text)
        self.assertIn('result["outcome"] = classify(cases)', text)
        self.assertNotIn("ignore-poi", text)
        self.assertNotIn("rerun_workflow", text)
        self.assertNotIn("time.sleep(", text)
        self.assertEqual("9c62f4b6817fcb995253b21490201ea9e152155f1f05fe6cc272d4ee16eae9d9",
                         probe.full.ORIGINAL_BUNDLE_SHA)
        self.assertEqual(-5989838413632257055, probe.paper.SEED)


if __name__ == "__main__":
    unittest.main()
