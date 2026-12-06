"""Offline exact A22 + Lucky/Magic + one original Bfirst3 partner contracts.

These are controlled addon load conditions, not a claim of individual plugin
fault. Never connect to a server or use genuine failures as a PASS.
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


GROUPS = {
    "A_B_LUCKY_IE2": (25, 22),
    "A_B_LUCKY_JEG": (25, 23),
    "A_B_LUCKY_LITE": (25, 24),
    "A_B_MAGIC_IE2": (26, 22),
    "A_B_MAGIC_JEG": (26, 23),
    "A_B_MAGIC_LITE": (26, 24),
}


def digest(data: bytes) -> str:
    return hashlib.sha256(data).hexdigest()


class ConditionalPartnerContracts(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.addCleanup(self.temp.cleanup)
        self.root = Path(self.temp.name)
        self.rows = []
        self.expected = {}
        self.bytes = {}
        for i in range(43):
            repo = f"wickidcow/TEST_{i:02d}"
            name = f"SF_Test{i:02d}.jar"
            stream = io.BytesIO()
            with zipfile.ZipFile(stream, "w") as archive:
                archive.writestr("plugin.yml",
                    f"name: Synthetic{i:02d}\nversion: 1.0.0\n"
                    "main: example.Plugin\napi-version: '1.21.11'\n"
                    "depend: [Slimefun]\n")
            binary = stream.getvalue()
            self.bytes[name] = binary
            self.expected[name] = digest(binary)
            self.rows.append({
                "repository": repo, "jar": name,
                "sha256": digest(binary), "commit": f"{i:040x}"})
        for repo, (name, _plugin, _version) in trio.SELECTED.items():
            self.rows.append({
                "repository": repo, "jar": name,
                "sha256": "a" * 64, "commit": "b" * 40})
            self.expected[name] = "a" * 64
        self.bundle = self.root / "bundle.zip"
        with zipfile.ZipFile(self.bundle, "w") as archive:
            for name, data in self.bytes.items():
                archive.writestr(name, data)
        mocked = patch.object(overlap.full, "exact_bundle",
                    return_value=({"bundle_revision": 160, "addons": self.rows},
                                  self.expected))
        mocked.start()
        self.addCleanup(mocked.stop)

    def runtime(self, name):
        root = self.root / name / "plugins"
        root.mkdir(parents=True)
        for binary in (core.CORE_NAME, quartet.WORLDEDIT_JAR,
                       *(row[0] for row in trio.SELECTED.values())):
            (root / binary).write_bytes(binary.encode())
        return root.parent

    def test_six_conditions_each_include_exactly_one_partner(self):
        a22 = {f"wickidcow/TEST_{i:02d}" for i in range(22)}
        for group, (primary, partner) in GROUPS.items():
            with self.subTest(group=group):
                selection = overlap.select_and_stage(
                    self.bundle, self.runtime(group), group)
                expected = a22 | {
                    f"wickidcow/TEST_{primary:02d}",
                    f"wickidcow/TEST_{partner:02d}"}
                self.assertEqual(expected, set(selection["source_commit_order"]))
                self.assertEqual(24, selection["count"])
                self.assertEqual(2, selection["added_b_count"])
                self.assertEqual(19, selection["excluded_b_count"])
                self.assertEqual(24, len(selection["plugins"]))
                self.assertEqual(28, len(list(
                    (self.root / group / "plugins").glob("*.jar"))))

    def test_wrong_source_sha_and_unknown_group_fail_closed(self):
        self.expected["SF_Test00.jar"] = "0" * 64
        with self.assertRaisesRegex(RuntimeError, "manifest mismatch"):
            overlap.select_and_stage(self.bundle, self.runtime("bad"),
                                     "A_B_LUCKY_IE2")
        with self.assertRaisesRegex(RuntimeError, "unknown fixed"):
            overlap.select_and_stage(self.bundle, self.runtime("wrong"),
                                     "A_B_LUCKY_AND_MAGIC")

    def test_true_poi_errors_cannot_become_success_in_any_condition(self):
        boot = {"complete_clean": True}
        clean = {"proven_clean": True, "audit": {"primary_poi_events": 0}}
        prep = {"complete_clean": True, "paced_steps_complete": 81,
                "regions": {"histogram": {"minecraft:full": 81}},
                "forceload_add_observed": True,
                "forceload_remove_observed": True,
                "forceload_clear_observed": True}
        fixture = {"bootstrap_first": boot, "bootstrap_second": boot,
                   "on_demand": clean, "pre_generated": clean,
                   "pregeneration": prep}
        for group in GROUPS:
            with self.subTest(group=group):
                self.assertEqual(
                    f"BOTH_OVERLAP_{group}_ARMS_CLEAN_DIAGNOSTIC_ONLY",
                    overlap.classify(fixture, group))
                fault = json.loads(json.dumps(fixture))
                fault["on_demand"]["proven_clean"] = False
                fault["on_demand"]["audit"]["primary_poi_events"] = 2
                self.assertEqual(
                    f"GENUINE_OVERLAP_{group}_POI_FAILURE_RECORDED",
                    overlap.classify(fault, group))
                malformed = json.loads(json.dumps(fixture))
                malformed["pregeneration"]["regions"]["histogram"] = {
                    "minecraft:full": 80, "minecraft:initialize_light": 1}
                self.assertEqual(
                    "PREGENERATION_INCOMPLETE_OR_FAILED",
                    overlap.classify(malformed, group))

    def test_source_guard_preserves_original_error_gate_and_no_reruns(self):
        source = Path(overlap.__file__).read_text(encoding="utf-8")
        for name in GROUPS:
            self.assertIn('"' + name + '": 24', source)
        for piece in ("full.exact_bundle(bundle)", "cohort.run_arm(",
                      "minimal.freeze_failure(",
                      "paper.pregeneration_commands()",
                      '== {"minecraft:full": 81}'):
            self.assertIn(piece, source)
        self.assertNotIn("ignore-poi", source)
        self.assertNotIn("time.sleep(", source)
        self.assertNotIn("rerun_workflow", source)
        self.assertEqual(-5989838413632257055, overlap.paper.SEED)


if __name__ == "__main__":
    unittest.main()
