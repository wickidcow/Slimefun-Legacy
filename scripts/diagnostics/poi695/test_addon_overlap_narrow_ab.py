"""No-server 6/5 source-pinned split of the genuine first11 POI cohort."""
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


def h(value: bytes) -> str:
    return hashlib.sha256(value).hexdigest()


class NarrowOverlapTests(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.addCleanup(self.tmp.cleanup)
        self.root = Path(self.tmp.name)
        self.rows = []
        self.expected = {}
        self.payload = {}
        for i in range(43):
            repo = f"wickidcow/TEST_{i:02d}"
            filename = f"SF_Test{i:02d}.jar"
            data = io.BytesIO()
            with zipfile.ZipFile(data, "w") as z:
                z.writestr("plugin.yml",
                    f"name: Synthetic{i:02d}\nversion: 1.0.0\n"
                    "main: example.Plugin\napi-version: '1.21.11'\n"
                    "depend: [Slimefun]\n")
            self.payload[filename] = data.getvalue()
            self.expected[filename] = h(data.getvalue())
            self.rows.append({"repository": repo, "jar": filename,
                              "sha256": self.expected[filename],
                              "commit": f"{i:040x}"})
        for repo, (filename, _name, _version) in trio.SELECTED.items():
            self.rows.append({"repository": repo, "jar": filename,
                              "sha256": "a"*64, "commit": "b"*40})
            self.expected[filename] = "a"*64
        self.bundle = self.root / "original.zip"
        with zipfile.ZipFile(self.bundle, "w") as z:
            for name, binary in self.payload.items():
                z.writestr(name, binary)
        p = patch.object(overlap.full, "exact_bundle",
                         return_value=({"addons": self.rows}, self.expected))
        p.start()
        self.addCleanup(p.stop)

    def template(self, suffix):
        work = self.root / suffix
        plugins = work / "plugins"
        plugins.mkdir(parents=True)
        for name in (core.CORE_NAME, quartet.WORLDEDIT_JAR,
                     *(v[0] for v in trio.SELECTED.values())):
            (plugins / name).write_bytes(name.encode())
        return work

    def test_first_six_and_next_five_exhaust_true_red_first_eleven(self):
        first = overlap.select_and_stage(
            self.bundle, self.template("first"), "A_B_FIRST6")
        second = overlap.select_and_stage(
            self.bundle, self.template("next"), "A_B_NEXT5")
        self.assertEqual((28, 6, 15),
                         (first["count"], first["added_b_count"],
                          first["excluded_b_count"]))
        self.assertEqual((27, 5, 16),
                         (second["count"], second["added_b_count"],
                          second["excluded_b_count"]))
        one = set(first["source_commit_order"])
        two = set(second["source_commit_order"])
        common = {f"wickidcow/TEST_{i:02d}" for i in range(22)}
        self.assertEqual(one & two, common)
        self.assertEqual(len(one | two), 33)
        self.assertEqual(one | two,
                         {f"wickidcow/TEST_{i:02d}" for i in range(33)})
        self.assertEqual(28, len(first["plugins"]))
        self.assertEqual(27, len(second["plugins"]))

    def test_invalid_group_and_tampered_source_cannot_pass(self):
        with self.assertRaisesRegex(RuntimeError, "unknown fixed"):
            overlap.select_and_stage(self.bundle, self.template("invalid"),
                                     "A_B_FIRST11")
        self.expected["SF_Test00.jar"] = "f"*64
        with self.assertRaisesRegex(RuntimeError, "manifest mismatch"):
            overlap.select_and_stage(self.bundle, self.template("bad"),
                                     "A_B_FIRST6")

    def test_first_six_real_error_preserved_in_classifier(self):
        good_boot = {"complete_clean": True}
        success = {"proven_clean": True, "audit": {"primary_poi_events": 0}}
        prep = {"complete_clean": True, "paced_steps_complete": 81,
                "regions": {"histogram": {"minecraft:full": 81}},
                "forceload_add_observed": True,
                "forceload_remove_observed": True,
                "forceload_clear_observed": True}
        cases = {"bootstrap_first": good_boot, "bootstrap_second": good_boot,
                 "on_demand": success, "pre_generated": success,
                 "pregeneration": prep}
        self.assertEqual("BOTH_OVERLAP_A_B_FIRST6_ARMS_CLEAN_DIAGNOSTIC_ONLY",
                         overlap.classify(cases, "A_B_FIRST6"))
        bad = json.loads(json.dumps(cases))
        bad["on_demand"]["audit"]["primary_poi_events"] = 2
        bad["on_demand"]["proven_clean"] = False
        self.assertEqual("GENUINE_OVERLAP_A_B_NEXT5_POI_FAILURE_RECORDED",
                         overlap.classify(bad, "A_B_NEXT5"))
        bad = json.loads(json.dumps(cases))
        bad["pregeneration"]["regions"]["histogram"] = {
            "minecraft:full": 80, "minecraft:biomes": 1}
        self.assertEqual("PREGENERATION_INCOMPLETE_OR_FAILED",
                         overlap.classify(bad, "A_B_FIRST6"))

    def test_original_source_and_native_fail_closed(self):
        src = Path(overlap.__file__).read_text(encoding="utf-8")
        for required in ('"A_B_FIRST6": 28', '"A_B_NEXT5": 27',
                         '"A_B_FIRST6": b[:6]', '"A_B_NEXT5": b[6:11]',
                         "full.exact_bundle(bundle)",
                         "cohort.run_arm(", "minimal.freeze_failure(",
                         "paper.pregeneration_commands()"):
            self.assertIn(required, src)
        self.assertNotIn("ignore-poi", src)
        self.assertNotIn("time.sleep(", src)
        self.assertNotIn("rerun_workflow", src)
        self.assertEqual(-5989838413632257055, overlap.paper.SEED)


if __name__ == "__main__":
    unittest.main()
