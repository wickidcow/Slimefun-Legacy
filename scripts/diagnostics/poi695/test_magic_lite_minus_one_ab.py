"""Offline admission contracts for Magic/Lite with one original A22 member omitted."""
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


A22 = (
    "SF_AlchimiaVitae", "SF_BetterChests", "SF_BetterFarming",
    "SF_CrystamaeHistoria", "SF_CultivationLegacy", "SF_DankTech2",
    "SF_DracFun2", "SF_DynaTech", "SF_ElectricSpawners",
    "SF_ExoticGarden", "SF_ExtraHeads",
    "SF_FNAmplifications", "SF_FastMachines", "SF_FinalTECH",
    "SF_FlowerPower", "SF_FoxyMachines", "SF_Galactifun",
    "SF_Gastronomicon", "SF_GeneticChickEngineering", "SF_HotbarPets",
    "SF_IDreamOfEasy", "SF_InfernalExpansion",
)


class MagicLiteMinusOneContracts(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.addCleanup(self.temp.cleanup)
        self.root = Path(self.temp.name)
        self.rows = []
        self.hashes = {}
        self.bundle = self.root / "fixture.zip"
        with zipfile.ZipFile(self.bundle, "w") as archive:
            for i in range(43):
                # Preserve exact original B indices: Lite=2, Magic=4.
                if i < 22:
                    repo = "wickidcow/" + A22[i]
                elif i == 22:
                    repo = "wickidcow/SF_InfinityExpansion2"
                elif i == 23:
                    repo = "wickidcow/SF_JustEnoughGuide"
                elif i == 24:
                    repo = "wickidcow/SF_LiteXpansion"
                elif i == 25:
                    repo = "wickidcow/SF_LuckyBlocks"
                elif i == 26:
                    repo = "wickidcow/SF_MagicExpansion"
                else:
                    repo = f"wickidcow/SF_ZFixture_{i:02d}"
                jar = f"SF_Test{i:02d}.jar"
                stream = io.BytesIO()
                with zipfile.ZipFile(stream, "w") as plugin:
                    plugin.writestr("plugin.yml",
                                    f"name: Synthetic{i:02d}\nversion: 1.0.0\n"
                                    "main: example.Plugin\ndepend: [Slimefun]\n")
                raw = stream.getvalue()
                digest = hashlib.sha256(raw).hexdigest()
                archive.writestr(jar, raw)
                self.hashes[jar] = digest
                self.rows.append({"repository": repo, "jar": jar,
                                  "sha256": digest, "commit": f"{i:040x}"})
        for repo, (jar, _, _) in trio.SELECTED.items():
            self.rows.append({"repository": repo, "jar": jar,
                              "sha256": "a" * 64, "commit": "b" * 40})
            self.hashes[jar] = "a" * 64
        mocked = patch.object(overlap.full, "exact_bundle",
                              return_value=({"bundle_revision": 160, "addons": self.rows},
                                            self.hashes))
        mocked.start()
        self.addCleanup(mocked.stop)

    def runtime(self, label):
        plugins = self.root / label / "plugins"
        plugins.mkdir(parents=True)
        for jar in (core.CORE_NAME, quartet.WORLDEDIT_JAR,
                    *(row[0] for row in trio.SELECTED.values())):
            (plugins / jar).write_bytes(jar.encode())
        return plugins.parent

    def test_single_omissions_are_disjoint_equal_size_and_keep_exact_pair(self):
        pair = ("wickidcow/SF_MagicExpansion", "wickidcow/SF_LiteXpansion")
        expected_groups = {
            "A_MINUS_ALCHIMIA_MAGIC_LITE": (0, 1, 23),
            "A_MINUS_EXTRAHEADS_MAGIC_LITE": (10, 11, 23),
            "A_MINUS_FLOWERPOWER_MAGIC_LITE": (14, 15, 23),
            "A_MINUS_HOTBARPETS_MAGIC_LITE": (19, 20, 23),
        }
        all_a = {"wickidcow/" + repo for repo in A22}
        omitted_union = set()
        for group, (first, end, total) in expected_groups.items():
            with self.subTest(group=group):
                runtime = self.runtime(group)
                selected = overlap.select_and_stage(self.bundle, runtime, group)
                kept_a = A22[:first] + A22[end:]
                expected = tuple("wickidcow/" + repo for repo in kept_a) + pair
                self.assertEqual(list(expected), selected["source_commit_order"])
                self.assertEqual(total, selected["count"])
                self.assertEqual(total - 2, selected["intersection_base_count"])
                self.assertEqual(2, selected["added_b_count"])
                self.assertEqual(19, selected["excluded_b_count"])
                self.assertEqual(4 + total, len(list((runtime / "plugins").glob("*.jar"))))
                self.assertEqual(set(expected), {r["repository"] for r in selected["plugins"].values()})
                omitted = all_a - set(expected)
                self.assertFalse(omitted_union & omitted)
                omitted_union.update(omitted)
                self.assertTrue(set(kept_a) & set(A22[:11]))
                self.assertTrue(set(kept_a) & set(A22[11:]))
        self.assertEqual({"wickidcow/SF_AlchimiaVitae", "wickidcow/SF_ExtraHeads", "wickidcow/SF_FlowerPower", "wickidcow/SF_HotbarPets"}, omitted_union)

    def test_hash_roster_and_pair_mismatch_fail_closed(self):
        self.hashes["SF_Test05.jar"] = "0" * 64
        runtime = self.runtime("bad-hash")
        with self.assertRaisesRegex(RuntimeError, "manifest mismatch"):
            overlap.select_and_stage(self.bundle, runtime, "A_MINUS_ALCHIMIA_MAGIC_LITE")
        self.assertEqual(4, len(list((runtime / "plugins").glob("*.jar"))))
        # Change the omitted member; the full A22 roster must still match.
        self.rows[0]["repository"] = "wickidcow/SF_AlchimiaReplacement"
        runtime = self.runtime("bad-roster")
        with self.assertRaisesRegex(RuntimeError, "A22 source identity"):
            overlap.select_and_stage(self.bundle, runtime, "A_MINUS_ALCHIMIA_MAGIC_LITE")
        self.assertEqual(4, len(list((runtime / "plugins").glob("*.jar"))))
        self.rows[0]["repository"] = "wickidcow/" + A22[0]
        self.rows[26]["repository"] = "wickidcow/SF_MagicReplacement"
        runtime = self.runtime("bad-pair")
        with self.assertRaisesRegex(RuntimeError, "Magic/Lite pair source identity"):
            overlap.select_and_stage(self.bundle, runtime, "A_MINUS_ALCHIMIA_MAGIC_LITE")
        self.assertEqual(4, len(list((runtime / "plugins").glob("*.jar"))))

    def test_original_classification_still_rejects_true_post_stop_poi(self):
        boot = {"complete_clean": True}
        arm = {"proven_clean": True, "audit": {"primary_poi_events": 0}}
        prep = {"complete_clean": True, "paced_steps_complete": 81,
                "regions": {"histogram": {"minecraft:full": 81}},
                "forceload_add_observed": True,
                "forceload_remove_observed": True,
                "forceload_clear_observed": True}
        fixture = {"bootstrap_first": boot, "bootstrap_second": boot,
                   "on_demand": arm, "pre_generated": arm, "pregeneration": prep}
        for group in (
                "A_MINUS_ALCHIMIA_MAGIC_LITE",
                "A_MINUS_EXTRAHEADS_MAGIC_LITE",
                "A_MINUS_FLOWERPOWER_MAGIC_LITE",
                "A_MINUS_HOTBARPETS_MAGIC_LITE",
        ):
            self.assertEqual(f"BOTH_OVERLAP_{group}_ARMS_CLEAN_DIAGNOSTIC_ONLY",
                             overlap.classify(fixture, group))
            red = json.loads(json.dumps(fixture))
            red["on_demand"]["proven_clean"] = False
            red["on_demand"]["audit"]["primary_poi_events"] = 2
            self.assertEqual(f"GENUINE_OVERLAP_{group}_POI_FAILURE_RECORDED",
                             overlap.classify(red, group))
            incomplete = json.loads(json.dumps(fixture))
            incomplete["pregeneration"]["regions"]["histogram"] = {
                "minecraft:full": 80, "minecraft:initialize_light": 1}
            self.assertEqual("PREGENERATION_INCOMPLETE_OR_FAILED",
                             overlap.classify(incomplete, group))


if __name__ == "__main__":
    unittest.main()
