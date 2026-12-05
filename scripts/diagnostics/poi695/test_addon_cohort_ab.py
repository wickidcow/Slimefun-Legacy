"""Offline fixed-roster 22/21 addon cohort and genuine POI failure contracts.

Never downloads server data or starts a Java process. Actual native execution
remains in the standalone read-only-principle diagnostic GitHub workflow.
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

import addon_cohort_ab as a
import core_only_ticket_ab as core
import minimal_ticket_ab as minimal
import trio_ticket_ab as trio
import trio_worldedit_ab as quartet


def sha(data: bytes) -> str:
    return hashlib.sha256(data).hexdigest()


class CohortAdmissionTests(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.addCleanup(self.tmp.cleanup)
        self.root = Path(self.tmp.name)
        self.template = self.root / "template"
        self.plugins = self.template / "plugins"
        self.plugins.mkdir(parents=True)
        self.source = {}
        for name in [core.CORE_NAME, quartet.WORLDEDIT_JAR,
                     *(t[0] for t in trio.SELECTED.values())]:
            payload = f"immutable {name}".encode()
            (self.plugins / name).write_bytes(payload)
            self.source[name] = sha(payload)
        self.manifest = {"bundle_revision": 160, "addons": []}
        self.expected = {}
        self.jarbytes = {}
        for i in range(a.ALL_REMAINING):
            name = f"SF_Synthetic{i:02d}.jar"
            repo = f"wickidcow/TEST_{i:02d}"
            data = io.BytesIO()
            with zipfile.ZipFile(data, "w") as zip:
                zip.writestr("plugin.yml",
                             f"name: Synthetic{i:02d}\nversion: 1.0.0\n"
                             "main: example.Plugin\napi-version: '1.21.11'\n"
                             "depend: [Slimefun]\n")
            payload = data.getvalue()
            self.jarbytes[name] = payload
            self.expected[name] = sha(payload)
            self.manifest["addons"].append({
                "repository": repo, "jar": name,
                "commit": f"{i:040x}", "sha256": sha(payload),
            })
        for name in (trio.SELECTED["wickidcow/SF_NetworksExp"][0],
                     trio.SELECTED["wickidcow/SF_FluffyMachines"][0]):
            self.manifest["addons"].append({
                "repository": "wickidcow/SF_NetworksExp" if "Networks" in name else "wickidcow/SF_FluffyMachines",
                "jar": name, "sha256": self.source[name], "commit": "a"*40})
            self.expected[name] = self.source[name]
        self.bundle = self.root / "official.zip"
        with zipfile.ZipFile(self.bundle, "w") as archive:
            for name, payload in self.jarbytes.items():
                archive.writestr(name, payload)
        self.patcher = patch.object(a.full, "exact_bundle",
                                    return_value=(self.manifest, self.expected))
        self.patcher.start()
        self.addCleanup(self.patcher.stop)

    def test_partition_disjoint_and_exact_original_43_count(self):
        with patch.object(a, "plugin_descriptor",
                          wraps=a.plugin_descriptor) as parsed:
            cohort = a.select_and_stage(self.bundle, self.template, "A")
        self.assertEqual(22, cohort["count"])
        self.assertEqual(45, cohort["all_official_roster_size"])
        self.assertEqual(22, parsed.call_count)
        a_names = set(cohort["plugins"])
        b_dir = self.root / "template_b/plugins"
        b_dir.mkdir(parents=True)
        for file in self.plugins.iterdir():
            if file.is_file() and file.name in self.source:
                (b_dir / file.name).write_bytes(file.read_bytes())
        other = a.select_and_stage(self.bundle, b_dir.parent, "B")
        self.assertEqual(21, other["count"])
        b_names = set(other["plugins"])
        self.assertFalse(a_names & b_names)
        self.assertEqual(set(self.jarbytes), a_names | b_names)
        self.assertEqual(4 + 22, len(list(self.plugins.glob("*.jar"))))
        self.assertEqual(4 + 21, len(list(b_dir.glob("*.jar"))))
        self.assertEqual(22, len(cohort["source_commit_order"]))

    def test_tampered_official_jar_fails_before_staging(self):
        self.expected["SF_Synthetic00.jar"] = "0" * 64
        with self.assertRaisesRegex(RuntimeError, "checksum/size mismatch"):
            a.select_and_stage(self.bundle, self.template, "A")
        self.assertEqual(4, len(list(self.plugins.glob("*.jar"))))

    def test_invalid_roster_or_group_refused_fail_closed(self):
        with self.assertRaisesRegex(RuntimeError, "unknown addon cohort"):
            a.select_and_stage(self.bundle, self.template, "C")
        with patch.object(a.full, "exact_bundle",
                          return_value=({"addons": self.manifest["addons"][:-1]},
                                        self.expected)):
            with self.assertRaisesRegex(RuntimeError, "roster changed"):
                a.select_and_stage(self.bundle, self.template, "B")

    def test_descriptor_must_have_exact_plugin_name_and_version(self):
        good = self.jarbytes["SF_Synthetic00.jar"]
        self.assertEqual(("Synthetic00", "1.0.0"), a.plugin_descriptor(good))
        out = io.BytesIO()
        with zipfile.ZipFile(out, "w") as z:
            z.writestr("plugin.yml", "name: WrongThing\nmain: nope\n")
        with self.assertRaisesRegex(RuntimeError, "metadata missing"):
            a.plugin_descriptor(out.getvalue())
        with self.assertRaisesRegex(zipfile.BadZipFile, "File is not a zip file"):
            a.plugin_descriptor(b"not a jar")

    def test_runtime_console_rejects_late_poi_fault_and_missing_addon(self):
        selection = a.select_and_stage(self.bundle, self.template, "A")
        helper = b"same minimal class bytes"
        (self.plugins / minimal.PLUGIN_NAME).write_bytes(helper)
        expected = {x.name: a.paper.sha(x) for x in self.plugins.glob("*.jar")}
        prelude = [
            "Enabling Slimefun v4.1.83",
            "Enabling Networks v1.0.70",
            "Enabling FluffyMachines v26.2.26",
            "Enabling WorldEdit v7.4.0",
            *(f"Enabling {info['name']} v1.0.0"
              for info in selection["plugins"].values()),
            "POI695_MINIMAL_READY",
            "POI695_MINIMAL_REQUEST_BEGIN chunk=256,256 seed="
            + str(a.paper.SEED),
            "POI695_MINIMAL_REQUEST_COMPLETE chunk=256,256",
            "POI695_MINIMAL_TICKET_ADDED chunk=256,256",
            "POI695_MINIMAL_COMMAND_PASS",
            "Stopping server",
            "POI695_MINIMAL_TICKET_REMOVED=true",
        ]
        raw = "\n".join(prelude) + "\n"
        log = self.template / "on_demand.console.log"
        log.write_text(raw)
        entry = a.check_runtime(
            self.template, {"label": "on_demand", "complete_clean": True},
            expected, selection)
        self.assertTrue(entry["complete_clean"])
        self.assertEqual(26 + 1, entry["direct_jar_count"])
        self.assertEqual(0, entry["primary_poi_events"])
        log.write_text(raw +
            "[12:47:00 ERROR]: [ca.spottedleaf.moonrise.common.util.TickThread] "
            "Thread failed main thread check: Accessing poi chunk off-main\n")
        entry = a.check_runtime(
            self.template, {"label": "on_demand", "complete_clean": True},
            expected, selection)
        self.assertEqual(1, entry["primary_poi_events"])
        self.assertFalse(entry["complete_clean"])
        log.write_text(raw.replace("Enabling Synthetic00 v1.0.0", "Synthetic00 is missing"))
        entry = a.check_runtime(
            self.template, {"label": "on_demand", "complete_clean": True},
            expected, selection)
        self.assertIn("Synthetic00", entry["missing_addons"])
        self.assertFalse(entry["complete_clean"])

    def test_classification_does_not_waive_real_error(self):
        initial = {"complete_clean": True}
        arm = {"proven_clean": True, "audit": {"primary_poi_events": 0}}
        prep = {"complete_clean": True, "paced_steps_complete": 81,
                "regions": {"histogram": {"minecraft:full": 81}},
                "forceload_add_observed": True,
                "forceload_remove_observed": True,
                "forceload_clear_observed": True}
        cases = {"bootstrap_first": initial, "bootstrap_second": initial,
                 "on_demand": arm, "pre_generated": arm,
                 "pregeneration": prep}
        self.assertEqual("BOTH_COHORT_A_ARMS_CLEAN_DIAGNOSTIC_ONLY",
                         a.classify(cases, "A"))
        real = json.loads(json.dumps(cases))
        real["on_demand"]["proven_clean"] = False
        real["on_demand"]["audit"]["primary_poi_events"] = 2
        self.assertEqual("GENUINE_COHORT_B_POI_FAILURE_RECORDED",
                         a.classify(real, "B"))
        incomplete = json.loads(json.dumps(cases))
        incomplete["pregeneration"]["regions"]["histogram"] = {
            "minecraft:full": 80, "minecraft:biomes": 1}
        self.assertEqual("PREGENERATION_INCOMPLETE_OR_FAILED",
                         a.classify(incomplete, "A"))

    def test_stays_off_release_and_unchanged_native_behavior(self):
        src = Path(a.__file__).read_text(encoding="utf-8")
        for text in ("full.exact_bundle(bundle)", "trio.stage_trio(",
                     "quartet.stage_worldedit(", "minimal.compile_helper(",
                     "minimal.freeze_failure(", "paper.pregeneration_commands()",
                     "paper.POI_MARKERS.search(data)", "A_COUNT = 22", "B_COUNT = 21"):
            self.assertIn(text, src)
        self.assertNotIn("allow-poi", src)
        self.assertNotIn("time.sleep(", src)
        self.assertNotIn("rerun_workflow", src)
        self.assertEqual(-5989838413632257055, a.paper.SEED)


if __name__ == "__main__":
    unittest.main()
