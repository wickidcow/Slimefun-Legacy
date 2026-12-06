"""Exact 3+3 split of the genuine POI failing six-addon B cohort.

Offline only. Real native source, STOP, worlds and original JAR hashes must
be verified in the independent diagnostic GitHub Actions matrix.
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


def sha(b: bytes) -> str:
    return hashlib.sha256(b).hexdigest()


class TripleSplitTests(unittest.TestCase):
    def setUp(self):
        self.temporary = tempfile.TemporaryDirectory()
        self.addCleanup(self.temporary.cleanup)
        self.root = Path(self.temporary.name)
        self.rows = []
        self.expected = {}
        self.binaries = {}
        for i in range(43):
            repo = f"wickidcow/TEST_{i:02d}"
            filename = f"SF_Test{i:02d}.jar"
            data = io.BytesIO()
            with zipfile.ZipFile(data,"w") as archive:
                archive.writestr(
                    "plugin.yml",
                    f"name: Synthetic{i:02d}\nversion: 1.0.0\n"
                    "main: example.Plugin\napi-version: '1.21.11'\n"
                    "depend: [Slimefun]\n")
            binary = data.getvalue()
            self.binaries[filename] = binary
            self.expected[filename] = sha(binary)
            self.rows.append({"repository":repo, "jar":filename,
                              "sha256":sha(binary), "commit":f"{i:040x}"})
        for repo, (name, _plugin, _ver) in trio.SELECTED.items():
            self.rows.append({"repository":repo, "jar":name,
                              "sha256":"a"*64, "commit":"b"*40})
            self.expected[name] = "a"*64
        self.bundle = self.root / "original.zip"
        with zipfile.ZipFile(self.bundle,"w") as archive:
            for filename,binary in self.binaries.items():
                archive.writestr(filename,binary)
        p = patch.object(overlap.full,"exact_bundle",
                         return_value=({"addons":self.rows},self.expected))
        p.start()
        self.addCleanup(p.stop)

    def template(self, name):
        folder = self.root / name
        plugins = folder / "plugins"
        plugins.mkdir(parents=True)
        for filename in (core.CORE_NAME,quartet.WORLDEDIT_JAR,
                         *(v[0] for v in trio.SELECTED.values())):
            (plugins/filename).write_bytes(filename.encode())
        return folder

    def test_two_triples_cover_exact_six_addons_not_other_five(self):
        first = overlap.select_and_stage(self.bundle,self.template("first"),
                                         "A_B_FIRST3")
        next3 = overlap.select_and_stage(self.bundle,self.template("next"),
                                         "A_B_NEXT3")
        self.assertEqual((25,3,18),(first["count"],first["added_b_count"],
                                    first["excluded_b_count"]))
        self.assertEqual((25,3,18),(next3["count"],next3["added_b_count"],
                                    next3["excluded_b_count"]))
        s1,s2 = set(first["source_commit_order"]),set(next3["source_commit_order"])
        base={f"wickidcow/TEST_{i:02d}" for i in range(22)}
        self.assertEqual(base,s1 & s2)
        self.assertEqual({f"wickidcow/TEST_{i:02d}" for i in range(28)},s1 | s2)
        self.assertEqual(len(first["plugins"]),25)
        self.assertEqual(len(next3["plugins"]),25)

    def test_bad_manifest_source_and_unknown_cohort_fail_closed(self):
        with self.assertRaisesRegex(RuntimeError,"unknown fixed"):
            overlap.select_and_stage(self.bundle,self.template("bad_group"),"A_B_ALL")
        self.expected["SF_Test03.jar"]="0"*64
        with self.assertRaisesRegex(RuntimeError,"manifest mismatch"):
            overlap.select_and_stage(self.bundle,self.template("bad_sha"),"A_B_FIRST3")

    def test_unchanged_native_classifier_preserves_true_poi_failure(self):
        first={"complete_clean":True}
        arm={"proven_clean":True,"audit":{"primary_poi_events":0}}
        prep={"complete_clean":True, "paced_steps_complete":81,
              "regions":{"histogram":{"minecraft:full":81}},
              "forceload_add_observed":True,
              "forceload_remove_observed":True,
              "forceload_clear_observed":True}
        cases={"bootstrap_first":first,"bootstrap_second":first,
               "on_demand":arm,"pre_generated":arm,"pregeneration":prep}
        self.assertEqual("BOTH_OVERLAP_A_B_FIRST3_ARMS_CLEAN_DIAGNOSTIC_ONLY",
                         overlap.classify(cases,"A_B_FIRST3"))
        failure=json.loads(json.dumps(cases))
        failure["on_demand"]["proven_clean"]=False
        failure["on_demand"]["audit"]["primary_poi_events"]=2
        self.assertEqual("GENUINE_OVERLAP_A_B_NEXT3_POI_FAILURE_RECORDED",
                         overlap.classify(failure,"A_B_NEXT3"))
        failure=json.loads(json.dumps(cases))
        failure["pregeneration"]["regions"]["histogram"]={
            "minecraft:full":80,"minecraft:initialize_light":1}
        self.assertEqual("PREGENERATION_INCOMPLETE_OR_FAILED",
                         overlap.classify(failure,"A_B_FIRST3"))

    def test_predeclared_source_pins_no_original_error_waivers(self):
        source=Path(overlap.__file__).read_text(encoding="utf-8")
        for invariant in ('"A_B_FIRST3": 25','"A_B_NEXT3": 25',
                          '"A_B_FIRST3": b[:3]','"A_B_NEXT3": b[3:6]',
                          "cohort.run_arm(","minimal.freeze_failure(",
                          "full.exact_bundle(bundle)","paper.pregeneration_commands()"):
            self.assertIn(invariant,source)
        self.assertNotIn("ignore-poi",source)
        self.assertNotIn("time.sleep(",source)
        self.assertNotIn("rerun_workflow",source)
        self.assertEqual(-5989838413632257055,overlap.paper.SEED)


if __name__=="__main__":
    unittest.main()
