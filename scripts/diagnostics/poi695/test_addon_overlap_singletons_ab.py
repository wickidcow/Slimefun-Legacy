"""Exact source-pinned single-addition controls after the true red six-addon set.

These tests never start Java or read existing player data. The genuine failing
A22+Bfirst6 fixture must remain red and untouched.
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


def sha(raw: bytes) -> str:
    return hashlib.sha256(raw).hexdigest()


class SingleAddedAddonContracts(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.addCleanup(self.temp.cleanup)
        self.root = Path(self.temp.name)
        self.rows = []
        self.expected = {}
        self.binaries = {}
        for i in range(43):
            repo = f"wickidcow/TEST_{i:02d}"
            name = f"SF_Test{i:02d}.jar"
            binary = io.BytesIO()
            with zipfile.ZipFile(binary, "w") as z:
                z.writestr("plugin.yml",
                           f"name: Synthetic{i:02d}\nversion: 1.0.0\n"
                           "main: example.Plugin\napi-version: '1.21.11'\n"
                           "depend: [Slimefun]\n")
            raw = binary.getvalue()
            self.binaries[name] = raw
            self.expected[name] = sha(raw)
            self.rows.append({"repository": repo, "jar": name,
                              "sha256": self.expected[name],
                              "commit": f"{i:040x}"})
        for repo, (name, _plugin, _ver) in trio.SELECTED.items():
            self.rows.append({"repository": repo, "jar": name,
                              "sha256": "a" * 64, "commit": "b" * 40})
            self.expected[name] = "a" * 64
        self.bundle = self.root / "original.zip"
        with zipfile.ZipFile(self.bundle, "w") as z:
            for name, binary in self.binaries.items():
                z.writestr(name, binary)
        p = patch.object(overlap.full, "exact_bundle",
                         return_value=({"bundle_revision": 160,
                                        "addons": self.rows}, self.expected))
        p.start()
        self.addCleanup(p.stop)

    def template(self, label):
        work = self.root / label
        plugins = work / "plugins"
        plugins.mkdir(parents=True)
        for name in (core.CORE_NAME, quartet.WORLDEDIT_JAR,
                     *(v[0] for v in trio.SELECTED.values())):
            (plugins / name).write_bytes(name.encode())
        return work

    def test_exact_one_addition_per_fixed_three_baseline(self):
        groups = (
            ("A_B_FIRST3_LUCKY", 25),
            ("A_B_FIRST3_MAGIC", 26),
            ("A_B_FIRST3_MILITARY", 27),
        )
        common = {f"wickidcow/TEST_{i:02d}" for i in range(25)}
        all_additions = set()
        for group, index in groups:
            with self.subTest(group=group):
                entry = overlap.select_and_stage(
                    self.bundle, self.template(group), group)
                repos = set(entry["source_commit_order"])
                self.assertEqual(26, entry["count"])
                self.assertEqual(4, entry["added_b_count"])
                self.assertEqual(17, entry["excluded_b_count"])
                self.assertEqual(common | {f"wickidcow/TEST_{index:02d}"}, repos)
                self.assertEqual(26, len(entry["plugins"]))
                all_additions.add(f"wickidcow/TEST_{index:02d}")
        self.assertEqual({f"wickidcow/TEST_{i:02d}" for i in range(25, 28)},
                         all_additions)
        self.assertEqual(3, len(all_additions))

    def test_unlisted_source_group_or_modified_original_jar_fails(self):
        with self.assertRaisesRegex(RuntimeError, "unknown fixed"):
            overlap.select_and_stage(self.bundle, self.template("WRONG"),
                                     "A_B_FIRST3_ALL")
        self.expected["SF_Test00.jar"] = "0" * 64
        with self.assertRaisesRegex(RuntimeError, "manifest mismatch"):
            overlap.select_and_stage(self.bundle, self.template("MISMATCH"),
                                     "A_B_FIRST3_MAGIC")

    def test_all_three_real_poi_failures_stay_red(self):
        normal = {"complete_clean": True}
        passed = {"proven_clean": True, "audit": {"primary_poi_events": 0}}
        prep = {"complete_clean": True, "paced_steps_complete": 81,
                "regions": {"histogram": {"minecraft:full": 81}},
                "forceload_add_observed": True,
                "forceload_remove_observed": True,
                "forceload_clear_observed": True}
        good = {"bootstrap_first": normal, "bootstrap_second": normal,
                "on_demand": passed, "pregeneration": prep,
                "pre_generated": passed}
        for group in ("A_B_FIRST3_LUCKY", "A_B_FIRST3_MAGIC",
                      "A_B_FIRST3_MILITARY"):
            with self.subTest(group=group):
                self.assertEqual(
                    f"BOTH_OVERLAP_{group}_ARMS_CLEAN_DIAGNOSTIC_ONLY",
                    overlap.classify(good, group))
                broken = json.loads(json.dumps(good))
                broken["on_demand"]["proven_clean"] = False
                broken["on_demand"]["audit"]["primary_poi_events"] = 2
                self.assertEqual(
                    f"GENUINE_OVERLAP_{group}_POI_FAILURE_RECORDED",
                    overlap.classify(broken, group))
                not_ready = json.loads(json.dumps(good))
                not_ready["pregeneration"]["regions"]["histogram"] = {
                    "minecraft:full": 80, "minecraft:initialize_light": 1}
                self.assertEqual(
                    "PREGENERATION_INCOMPLETE_OR_FAILED",
                    overlap.classify(not_ready, group))

    def test_original_source_and_post_stop_error_gate_unchanged(self):
        source = Path(overlap.__file__).read_text(encoding="utf-8")
        for needle in (
            '"A_B_FIRST3_LUCKY": 26', '"A_B_FIRST3_MAGIC": 26',
            '"A_B_FIRST3_MILITARY": 26',
            '"A_B_FIRST3_LUCKY": b[:3] + b[3:4]',
            '"A_B_FIRST3_MAGIC": b[:3] + b[4:5]',
            '"A_B_FIRST3_MILITARY": b[:3] + b[5:6]',
            'cohort.run_arm(', 'minimal.freeze_failure(',
            'full.exact_bundle(bundle)', 'paper.pregeneration_commands()',
        ):
            self.assertIn(needle, source)
        self.assertNotIn("ignore-poi", source)
        self.assertNotIn("time.sleep(", source)
        self.assertNotIn("rerun_workflow", source)
        self.assertEqual(-5989838413632257055, overlap.paper.SEED)


if __name__ == "__main__":
    unittest.main()
