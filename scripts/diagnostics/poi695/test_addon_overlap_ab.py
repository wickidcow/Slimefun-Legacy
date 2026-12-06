"""Offline 33/32 source-pinned overlap controls for true POI shutdown isolation."""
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
import addon_cohort_ab as cohort
import core_only_ticket_ab as core
import trio_ticket_ab as trio
import trio_worldedit_ab as quartet


def digest(data: bytes) -> str:
    return hashlib.sha256(data).hexdigest()


class OverlapAdmissionTests(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.addCleanup(self.tmp.cleanup)
        self.root = Path(self.tmp.name)
        self.manifest = {"bundle_revision": 160, "addons": []}
        self.expected = {}
        self.payloads = {}
        for i in range(43):
            repo = f"wickidcow/TEST_{i:02d}"
            name = f"SF_Test{i:02d}.jar"
            buf = io.BytesIO()
            with zipfile.ZipFile(buf, "w") as archive:
                archive.writestr("plugin.yml",
                    f"name: Synthetic{i:02d}\nversion: '1.0.0'\n"
                    "main: example.Plugin\napi-version: '1.21.11'\n"
                    "depend: [Slimefun]\n")
            b = buf.getvalue()
            self.payloads[name] = b
            self.expected[name] = digest(b)
            self.manifest["addons"].append({
                "repository": repo, "jar": name,
                "sha256": digest(b), "commit": f"{i:040x}"})
        for repo, (name, _, _) in trio.SELECTED.items():
            self.expected[name] = "a" * 64
            self.manifest["addons"].append({
                "repository": repo, "jar": name,
                "sha256": "a" * 64, "commit": "b" * 40})
        self.bundle = self.root / "original.zip"
        with zipfile.ZipFile(self.bundle, "w") as z:
            for name, content in self.payloads.items():
                z.writestr(name, content)
        self.p = patch.object(overlap.full, "exact_bundle",
                              return_value=(self.manifest, self.expected))
        self.p.start()
        self.addCleanup(self.p.stop)

    def template(self, name):
        work = self.root / name
        plugins = work / "plugins"
        plugins.mkdir(parents=True)
        for name in (core.CORE_NAME, quartet.WORLDEDIT_JAR,
                     *(row[0] for row in trio.SELECTED.values())):
            (plugins / name).write_bytes(name.encode())
        return work

    def test_overlap_intersections_are_exact_and_cover_original_b_halves(self):
        a = overlap.select_and_stage(self.bundle, self.template("first"), "A_B_FIRST")
        b = overlap.select_and_stage(self.bundle, self.template("last"), "A_B_LAST")
        self.assertEqual(33, a["count"])
        self.assertEqual(32, b["count"])
        self.assertEqual(11, a["added_b_count"])
        self.assertEqual(10, b["added_b_count"])
        ra, rb = set(a["source_commit_order"]), set(b["source_commit_order"])
        base = {f"wickidcow/TEST_{i:02d}" for i in range(22)}
        self.assertEqual(base, ra & rb)
        self.assertEqual(43, len(ra | rb))
        self.assertEqual(22, len(ra & rb))
        self.assertEqual(33, len(a["plugins"]))
        self.assertEqual(32, len(b["plugins"]))

    def test_unknown_group_fails_and_a_changed_manifest_hash_is_rejected(self):
        work = self.template("bad")
        with self.assertRaisesRegex(RuntimeError, "unknown fixed"):
            overlap.select_and_stage(self.bundle, work, "WRONG")
        self.expected["SF_Test00.jar"] = "0" * 64
        with self.assertRaisesRegex(RuntimeError, "manifest mismatch"):
            overlap.select_and_stage(self.bundle, work, "A_B_FIRST")
        self.assertEqual(4, len(list((work / "plugins").glob("*.jar"))))

    def test_classification_preserves_actual_red_negative(self):
        boot = {"complete_clean": True}
        arm = {"proven_clean": True, "audit": {"primary_poi_events": 0}}
        prep = {"complete_clean": True, "paced_steps_complete": 81,
                "regions": {"histogram": {"minecraft:full": 81}},
                "forceload_add_observed": True,
                "forceload_remove_observed": True,
                "forceload_clear_observed": True}
        values = {"bootstrap_first": boot, "bootstrap_second": boot,
                  "on_demand": arm, "pre_generated": arm,
                  "pregeneration": prep}
        self.assertEqual("BOTH_OVERLAP_A_B_FIRST_ARMS_CLEAN_DIAGNOSTIC_ONLY",
                         overlap.classify(values, "A_B_FIRST"))
        bad = json.loads(json.dumps(values))
        bad["on_demand"]["proven_clean"] = False
        bad["on_demand"]["audit"]["primary_poi_events"] = 2
        self.assertEqual("GENUINE_OVERLAP_A_B_LAST_POI_FAILURE_RECORDED",
                         overlap.classify(bad, "A_B_LAST"))
        bad = json.loads(json.dumps(values))
        bad["pregeneration"]["regions"]["histogram"] = {
            "minecraft:full": 80, "minecraft:initialize_light": 1}
        self.assertEqual("PREGENERATION_INCOMPLETE_OR_FAILED",
                         overlap.classify(bad, "A_B_LAST"))

    def test_live_runner_keeps_original_commands_and_source_identity(self):
        src = Path(overlap.__file__).read_text(encoding="utf-8")
        for term in ("full.exact_bundle(bundle)", "core.stage_core_only(",
                     "trio.stage_trio(", "quartet.stage_worldedit(",
                     "cohort.run_arm(", "minimal.compile_helper(",
                     "minimal.freeze_failure(", "paper.pregeneration_commands()",
                     '"minecraft:full": 81', "OVERLAPS ="):
            self.assertIn(term, src)
        self.assertNotIn("allow-poi", src)
        self.assertNotIn("rerun_workflow", src)
        self.assertNotIn("time.sleep(", src)
        self.assertEqual({"A_B_FIRST": 33, "A_B_LAST": 32,
                          "A_B_FIRST6": 28, "A_B_NEXT5": 27,
                          "A_B_FIRST3": 25, "A_B_NEXT3": 25,
                          "A_B_FIRST3_LUCKY": 26,
                          "A_B_FIRST3_MAGIC": 26,
                          "A_B_FIRST3_MILITARY": 26,
                          "A_B_LUCKY_ONLY": 23,
                          "A_B_MAGIC_ONLY": 23,
                          "A_B_LUCKY_IE2": 24,
                          "A_B_LUCKY_JEG": 24,
                          "A_B_LUCKY_LITE": 24,
                          "A_B_MAGIC_IE2": 24,
                          "A_B_MAGIC_JEG": 24,
                          "A_B_MAGIC_LITE": 24,
                          "A_B_LUCKY_IE2_JEG": 25, "A_B_LUCKY_IE2_LITE": 25, "A_B_LUCKY_JEG_LITE": 25,
                          "B_MAGIC_ONLY": 1, "B_LITE_ONLY": 1,
                          "B_MAGIC_LITE": 2,
                          "A_FIRST11_MAGIC_LITE": 13,
                          "A_LAST11_MAGIC_LITE": 13,
                          "A_MINUS_Q1_MAGIC_LITE": 19,
                          "A_MINUS_Q2_MAGIC_LITE": 18,
                          "A_MINUS_Q3_MAGIC_LITE": 19,
                          "A_MINUS_Q4_MAGIC_LITE": 18,
                          "A_MINUS_ALCHIMIA_MAGIC_LITE": 23,
                          "A_MINUS_EXTRAHEADS_MAGIC_LITE": 23,
                          "A_MINUS_FLOWERPOWER_MAGIC_LITE": 23,
                          "A_MINUS_HOTBARPETS_MAGIC_LITE": 23}, overlap.OVERLAPS)
        self.assertEqual(-5989838413632257055, overlap.paper.SEED)


if __name__ == "__main__":
    unittest.main()
