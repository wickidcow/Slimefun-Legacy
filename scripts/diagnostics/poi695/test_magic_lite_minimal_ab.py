"""Offline admission contracts for the original Magic/Lite pair without A22."""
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


class MagicLiteMinimalContracts(unittest.TestCase):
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
                if i < 24:
                    repo = f"wickidcow/SF_Fixture_{i:02d}"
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

    def test_exact_pair_and_singletons_exclude_every_A22_addon(self):
        expected = {
            "B_MAGIC_ONLY": ("wickidcow/SF_MagicExpansion",),
            "B_LITE_ONLY": ("wickidcow/SF_LiteXpansion",),
            "B_MAGIC_LITE": ("wickidcow/SF_MagicExpansion", "wickidcow/SF_LiteXpansion"),
        }
        for group, repos in expected.items():
            with self.subTest(group=group):
                runtime = self.runtime(group)
                selected = overlap.select_and_stage(self.bundle, runtime, group)
                self.assertEqual(list(repos), selected["source_commit_order"])
                self.assertEqual(len(repos), selected["count"])
                self.assertEqual(0, selected["intersection_base_count"])
                self.assertEqual(len(repos), selected["added_b_count"])
                self.assertEqual(21 - len(repos), selected["excluded_b_count"])
                self.assertEqual(4 + len(repos), len(list((runtime / "plugins").glob("*.jar"))))
                self.assertEqual(set(repos), {row["repository"] for row in selected["plugins"].values()})

    def test_hash_and_roster_mismatch_fail_closed(self):
        runtime = self.runtime("bad-hash")
        self.hashes["SF_Test26.jar"] = "0" * 64
        with self.assertRaisesRegex(RuntimeError, "manifest mismatch"):
            overlap.select_and_stage(self.bundle, runtime, "B_MAGIC_LITE")
        self.assertEqual(4, len(list((runtime / "plugins").glob("*.jar"))))
        self.rows[26]["repository"] = "wickidcow/SF_MagicReplacement"
        runtime = self.runtime("wrong-roster")
        with self.assertRaisesRegex(RuntimeError, "source identity"):
            overlap.select_and_stage(self.bundle, runtime, "B_MAGIC_LITE")
        self.assertEqual(4, len(list((runtime / "plugins").glob("*.jar"))))

    def test_original_classification_still_rejects_true_post_stop_poi(self):
        boot = {"complete_clean": True}
        arm = {"proven_clean": True, "audit": {"primary_poi_events": 0}}
        prep = {"complete_clean": True, "paced_steps_complete": 81,
                "regions": {"histogram": {"minecraft:full": 81}},
                "forceload_add_observed": True, "forceload_remove_observed": True,
                "forceload_clear_observed": True}
        fixture = {"bootstrap_first": boot, "bootstrap_second": boot,
                   "on_demand": arm, "pre_generated": arm, "pregeneration": prep}
        for group in ("B_MAGIC_ONLY", "B_LITE_ONLY", "B_MAGIC_LITE"):
            self.assertEqual(f"BOTH_OVERLAP_{group}_ARMS_CLEAN_DIAGNOSTIC_ONLY",
                             overlap.classify(fixture, group))
            red = json.loads(json.dumps(fixture))
            red["on_demand"]["proven_clean"] = False
            red["on_demand"]["audit"]["primary_poi_events"] = 2
            self.assertEqual(f"GENUINE_OVERLAP_{group}_POI_FAILURE_RECORDED",
                             overlap.classify(red, group))


if __name__ == "__main__":
    unittest.main()
