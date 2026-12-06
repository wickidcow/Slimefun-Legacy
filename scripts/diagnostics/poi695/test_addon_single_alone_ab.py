"""Offline exact Lucky/Magic standalone additions to clean original A22.

No server boot, source mutation, network download or release operation.
The historical A22+Bfirst3+one-addon genuine failures remain immutable.
"""
from __future__ import annotations

import hashlib
import io
import json
from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch
import zipfile

import addon_overlap_ab as overlap
import core_only_ticket_ab as core
import trio_ticket_ab as trio
import trio_worldedit_ab as quartet


def sha(data: bytes) -> str:
    return hashlib.sha256(data).hexdigest()


class BaselinePlusOneTests(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.addCleanup(self.temp.cleanup)
        self.root = Path(self.temp.name)
        self.rows = []
        self.expected = {}
        self.encoded = {}
        for i in range(43):
            repo = f"wickidcow/TEST_{i:02d}"
            name = f"SF_Test{i:02d}.jar"
            data = io.BytesIO()
            with zipfile.ZipFile(data, "w") as archive:
                archive.writestr(
                    "plugin.yml",
                    f"name: Synthetic{i:02d}\nversion: 1.0.0\n"
                    "main: example.Plugin\napi-version: '1.21.11'\n"
                    "depend: [Slimefun]\n")
            binary = data.getvalue()
            self.expected[name] = sha(binary)
            self.encoded[name] = binary
            self.rows.append({"repository": repo, "jar": name,
                              "sha256": sha(binary), "commit": f"{i:040x}"})
        for repo, (name, _plugin, _ver) in trio.SELECTED.items():
            self.rows.append({"repository": repo, "jar": name,
                              "sha256": "a" * 64, "commit": "b" * 40})
            self.expected[name] = "a" * 64
        self.bundle = self.root / "original.zip"
        with zipfile.ZipFile(self.bundle, "w") as archive:
            for name, binary in self.encoded.items():
                archive.writestr(name, binary)
        p = patch.object(overlap.full, "exact_bundle",
                         return_value=({"bundle_revision": 160,
                                        "addons": self.rows}, self.expected))
        p.start()
        self.addCleanup(p.stop)

    def template(self, label):
        runtime = self.root / label
        plugins = runtime / "plugins"
        plugins.mkdir(parents=True)
        for name in (core.CORE_NAME, quartet.WORLDEDIT_JAR,
                     *(row[0] for row in trio.SELECTED.values())):
            (plugins / name).write_bytes(name.encode())
        return runtime

    def test_each_condition_loads_only_a22_and_one_original_B_addon(self):
        a = overlap.select_and_stage(
            self.bundle, self.template("lucky"), "A_B_LUCKY_ONLY")
        b = overlap.select_and_stage(
            self.bundle, self.template("magic"), "A_B_MAGIC_ONLY")
        baseline = {f"wickidcow/TEST_{i:02d}" for i in range(22)}
        self.assertEqual(23, a["count"])
        self.assertEqual(23, b["count"])
        self.assertEqual(1, a["added_b_count"])
        self.assertEqual(1, b["added_b_count"])
        self.assertEqual(20, a["excluded_b_count"])
        self.assertEqual(20, b["excluded_b_count"])
        self.assertEqual(baseline | {"wickidcow/TEST_25"},
                         set(a["source_commit_order"]))
        self.assertEqual(baseline | {"wickidcow/TEST_26"},
                         set(b["source_commit_order"]))
        self.assertEqual(baseline,
                         set(a["source_commit_order"])
                         & set(b["source_commit_order"]))
        self.assertEqual(23, len(a["plugins"]))
        self.assertEqual(23, len(b["plugins"]))

    def test_wrong_source_hash_and_unknown_group_refused(self):
        with self.assertRaisesRegex(RuntimeError, "unknown fixed"):
            overlap.select_and_stage(self.bundle, self.template("invalid"),
                                     "A_B_LUCKY_AND_MAGIC")
        self.expected["SF_Test00.jar"] = "0" * 64
        with self.assertRaisesRegex(RuntimeError, "manifest mismatch"):
            overlap.select_and_stage(self.bundle, self.template("bad"),
                                     "A_B_MAGIC_ONLY")

    def test_poi_primary_errors_remain_red_in_both_conditions(self):
        boot = {"complete_clean": True}
        clean_arm = {"proven_clean": True,
                     "audit": {"primary_poi_events": 0}}
        prep = {"complete_clean": True, "paced_steps_complete": 81,
                "regions": {"histogram": {"minecraft:full": 81}},
                "forceload_add_observed": True,
                "forceload_remove_observed": True,
                "forceload_clear_observed": True}
        case = {"bootstrap_first": boot, "bootstrap_second": boot,
                "on_demand": clean_arm, "pre_generated": clean_arm,
                "pregeneration": prep}
        for group in ("A_B_LUCKY_ONLY", "A_B_MAGIC_ONLY"):
            with self.subTest(group=group):
                self.assertEqual(f"BOTH_OVERLAP_{group}_ARMS_CLEAN_DIAGNOSTIC_ONLY",
                                 overlap.classify(case, group))
                fault = json.loads(json.dumps(case))
                fault["on_demand"]["audit"]["primary_poi_events"] = 2
                fault["on_demand"]["proven_clean"] = False
                self.assertEqual(f"GENUINE_OVERLAP_{group}_POI_FAILURE_RECORDED",
                                 overlap.classify(fault, group))
                incomplete = json.loads(json.dumps(case))
                incomplete["pregeneration"]["regions"]["histogram"] = {
                    "minecraft:full": 80, "minecraft:initialize_light": 1}
                self.assertEqual("PREGENERATION_INCOMPLETE_OR_FAILED",
                                 overlap.classify(incomplete, group))

    def test_exact_source_selection_and_unchanged_native_error_gate(self):
        text = Path(overlap.__file__).read_text(encoding="utf-8")
        for term in ('"A_B_LUCKY_ONLY": 23', '"A_B_MAGIC_ONLY": 23',
                     '"A_B_LUCKY_ONLY": b[3:4]',
                     '"A_B_MAGIC_ONLY": b[4:5]',
                     "full.exact_bundle(bundle)",
                     "cohort.run_arm(",
                     "minimal.freeze_failure(",
                     "paper.pregeneration_commands()"):
            self.assertIn(term, text)
        self.assertNotIn("ignore-poi", text)
        self.assertNotIn("time.sleep(", text)
        self.assertNotIn("rerun_workflow", text)
        self.assertEqual(-5989838413632257055, overlap.paper.SEED)


if __name__ == "__main__":
    unittest.main()
