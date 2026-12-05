"""Offline native A/B admission, file-safety, conservation and comparison tests.

No Java, live world, network requests, game server or real release build runs.
"""
from __future__ import annotations

from contextlib import ExitStack
import hashlib
import io
import json
from pathlib import Path
import tarfile
import tempfile
import unittest
from unittest.mock import patch
import zipfile

import native_fullstack_ab as ab


def digest(data: bytes) -> str:
    return hashlib.sha256(data).hexdigest()


class NativeABContracts(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.addCleanup(self.temp.cleanup)
        self.root = Path(self.temp.name)
        self.template = self.root / "template"
        (self.template / "plugins").mkdir(parents=True)
        self.bundle = self.root / "bundle.zip"
        self.tarball = self.root / "source.tar.gz"
        self.addon = {
            f"SF_Test_{i:02d}.jar": f"fake-{i}".encode()
            for i in range(45)
        }
        self.core = b"fake exact core"
        self.worldedit = b"fake pinned WorldEdit"
        self.expected = {name: digest(data) for name, data in self.addon.items()}
        manifest = {
            "bundle_revision": 160, "addons": [
                {"repository": f"wickidcow/SF_Test_{i:02d}",
                 "jar": name, "sha256": digest(data)}
                for i, (name, data) in enumerate(self.addon.items())
            ],
        }
        with zipfile.ZipFile(self.bundle, "w") as z:
            z.writestr("SF_ADDON_MANIFEST.json", json.dumps(manifest))
            for name, data in self.addon.items():
                z.writestr(name, data)
        source_names = [f"{name}\tTest{i:02d}" for i, name in enumerate(self.addon)]
        files = {
            "runtime/expected-addons.txt":
                ("\n".join(source_names) + "\n").encode(),
            "runtime/plugins/Slimefun-Legacy-full-stack.jar": self.core,
            "runtime/plugins/WorldEdit-runtime.jar": self.worldedit,
            "runtime/plugins/R135FluffyNetworksProbe.jar": b"obsolete helper",
            "runtime/plugins/Networks/CargoStorageUnits.db": b"historical DB must not copy",
            "runtime/poi695-world/region/r.8.8.mca": b"old world must not copy",
        }
        files.update({f"runtime/plugins/{name}": value for name, value in self.addon.items()})
        with tarfile.open(self.tarball, "w:gz") as archive:
            for name, data in files.items():
                info = tarfile.TarInfo(name)
                info.size = len(data)
                archive.addfile(info, io.BytesIO(data))
        self.patches = ExitStack()
        self.addCleanup(self.patches.close)
        self.patches.enter_context(patch.object(
            ab, "ORIGINAL_BUNDLE_SHA", ab.paper.sha(self.bundle)))
        self.patches.enter_context(patch.object(
            ab, "ORIGINAL_CORE_SHA", digest(self.core)))

    def test_exact_bundle_requires_all_real_rows_and_sha(self):
        manifest, expected = ab.exact_bundle(self.bundle)
        self.assertEqual(160, manifest["bundle_revision"])
        self.assertEqual(45, len(expected))
        self.assertEqual(self.expected, expected)
        with patch.object(ab, "ORIGINAL_BUNDLE_SHA", "0" * 64):
            with self.assertRaisesRegex(RuntimeError, "not the original failing input"):
                ab.exact_bundle(self.bundle)

    def test_stage_exact_jar_inventory_without_old_world_or_plugin_db(self):
        info = ab.stage_original_plugins(self.tarball, self.template, self.expected)
        self.assertEqual(47, info["count"])
        self.assertEqual(45, info["addon_count"])
        self.assertEqual(digest(self.core), info["core_sha256"])
        self.assertEqual(45, len(info["required_addon_names"]))
        plugins = self.template / "plugins"
        self.assertEqual(47, len(list(plugins.glob("*.jar"))))
        self.assertEqual(self.core, (plugins / "Slimefun-Legacy-full-stack.jar").read_bytes())
        self.assertFalse((plugins / "R135FluffyNetworksProbe.jar").exists())
        self.assertFalse((plugins / "Networks/CargoStorageUnits.db").exists())
        self.assertFalse((self.template / "poi695-world").exists())
        self.assertEqual("enabled: false\n",
                         (plugins / "bStats/config.yml").read_text())

    def test_stage_rejects_changed_core_or_missing_manifest_addon(self):
        with patch.object(ab, "ORIGINAL_CORE_SHA", "0" * 64):
            with self.assertRaisesRegex(RuntimeError, "genuine native failing binary"):
                ab.stage_original_plugins(self.tarball, self.template, self.expected)
        # Previous attempted extraction is not allowed to masquerade as clean.
        with self.assertRaisesRegex(RuntimeError, "not empty"):
            ab.stage_original_plugins(self.tarball, self.template, self.expected)

    def test_native_arms_reuse_exact_collector_path_without_overwrite(self):
        root_build = self.root / "build"
        staged = root_build / "poi695-native-fulladdon/on_demand/full-stack-26.3"
        staged.mkdir(parents=True)
        (staged / "seed-proof.txt").write_text("original", encoding="utf-8")
        active = root_build / "full-stack-26.3"
        capture = root_build / "full-stack-26.3-failure-evidence"
        calls = []

        def fake_native(work, java, bundle):
            self.assertEqual(active, work)
            self.assertEqual("original", (active / "seed-proof.txt").read_text())
            calls.append(work)
            capture.mkdir()
            (capture / "manifest.json").write_text("frozen first fault")
            return {"status": "FAIL", "poi_thread_errors": 2}

        with patch.object(ab.Path, "cwd", return_value=self.root):
            with patch.object(ab, "run_real_native", side_effect=fake_native):
                result = ab.run_staged_native(staged, self.root / "java", self.bundle)
        self.assertEqual([active], calls)
        self.assertFalse(active.exists())
        self.assertFalse(capture.exists())
        self.assertEqual("original", (staged / "seed-proof.txt").read_text())
        self.assertEqual("frozen first fault",
                         (staged.parent / "full-stack-26.3-failure-evidence/manifest.json").read_text())
        self.assertEqual("on_demand", result["arm"])
        self.assertIsNotNone(result["captured_failure_path"])
        # A staged run must never overwrite its earlier frozen capture.
        with patch.object(ab.Path, "cwd", return_value=self.root):
            with self.assertRaisesRegex(RuntimeError, "already occupied"):
                ab.run_staged_native(staged, self.root / "java", self.bundle)

    def test_decision_preserves_native_failures_and_never_promotes_prep(self):
        good_boot = {"complete_clean": True}
        good_native = {"status": "PASS", "shutdown_clean": True,
                       "poi_thread_errors": 0, "chunk_trace": {"sha256": "a" * 64}}
        ready = {
            "bootstrap_first": good_boot, "bootstrap_second": good_boot,
            "on_demand": good_native, "pre_generated": good_native,
            "pregeneration": {
                "complete_clean": True, "paced_steps_complete": 81,
                "regions": {"histogram": {"minecraft:full": 81}},
                "forceload_add_observed": True,
                "forceload_remove_observed": True,
                "forceload_clear_observed": True,
            },
        }
        self.assertEqual("BOTH_NATIVE_ARMS_PASS_DIAGNOSTIC_ONLY",
                         ab.decide_outcome(ready))
        self.assertEqual("SETUP_INCOMPLETE_OR_FAILED",
                         ab.decide_outcome({"bootstrap_first": good_boot}))
        missed = json.loads(json.dumps(ready))
        missed["pregeneration"]["regions"]["histogram"] = {
            "minecraft:full": 80, "minecraft:initialize_light": 1}
        self.assertEqual("PREGENERATION_INCOMPLETE_OR_FAILED",
                         ab.decide_outcome(missed))
        fault = json.loads(json.dumps(ready))
        fault["on_demand"].update(status="FAIL", shutdown_clean=False,
                                  poi_thread_errors=2)
        self.assertEqual("NATIVE_POI_FAILURE_RECORDED", ab.decide_outcome(fault))
        absent_trace = json.loads(json.dumps(ready))
        absent_trace["pre_generated"]["chunk_trace"] = None
        self.assertEqual("NATIVE_GUARD_OR_INSTRUMENTATION_FAILED",
                         ab.decide_outcome(absent_trace))

    def test_source_retains_real_native_verification_and_provenance(self):
        source = Path(ab.__file__).read_text(encoding="utf-8")
        self.assertIn("native.execute_probe(work, java, bundle, evidence, 420, True, True)", source)
        self.assertIn('paper.sha(a_world) == paper.sha(b_world)', source)
        self.assertIn("exact_bundle(bundle)", source)
        self.assertIn("paper.extract_paper(artifact, template)", source)
        self.assertIn('prep["regions"]["histogram"] == {"minecraft:full": 81}', source)
        self.assertIn('result["outcome"] = decide_outcome(cases)', source)
        self.assertIn('summary["outcome"] == "BOTH_NATIVE_ARMS_PASS_DIAGNOSTIC_ONLY"', source)
        self.assertNotIn("BAD_LOG = None", source)
        self.assertNotIn("time.sleep(", source)
        self.assertEqual(ab.paper.SEED, -5989838413632257055)


if __name__ == "__main__":
    unittest.main()
