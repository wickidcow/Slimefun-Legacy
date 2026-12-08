"""Offline rejection controls for the same-run Maven dependency seed."""
from __future__ import annotations

import json
from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch

from scripts import prime_maven_install_plugin as seed


class MavenSeedTests(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.addCleanup(self.temp.cleanup)
        self.root = Path(self.temp.name)
        self.seed = self.root / "seed"
        self.repo = self.seed / "repository"
        self.jar = self.repo / (seed.PLUGIN + ".jar")
        self.pom = self.repo / (seed.PLUGIN + ".pom")
        self.jar.parent.mkdir(parents=True)
        self.jar.write_bytes(b"plugin jar")
        self.pom.write_bytes(b"plugin pom")
        self.origin = self.jar.parent / "_remote.repositories"
        self.origin.write_text(self.jar.name + ">central=\n" + self.pom.name + ">central=\n",
                               encoding="utf-8")
        self.resources_jar = self.repo / (seed.RESOURCES_PLUGIN + ".jar")
        self.resources_pom = self.repo / (seed.RESOURCES_PLUGIN + ".pom")
        self.resources_jar.parent.mkdir(parents=True)
        self.resources_jar.write_bytes(b"resources jar")
        self.resources_pom.write_bytes(b"resources pom")
        (self.resources_jar.parent / "_remote.repositories").write_text(
            self.resources_jar.name + ">central=\n" + self.resources_pom.name + ">central=\n",
            encoding="utf-8")
        self.compiler_jar = self.repo / (seed.COMPILER_PLUGIN + ".jar")
        self.compiler_pom = self.repo / (seed.COMPILER_PLUGIN + ".pom")
        self.compiler_jar.parent.mkdir(parents=True)
        self.compiler_jar.write_bytes(b"compiler jar")
        self.compiler_pom.write_bytes(b"compiler pom")
        (self.compiler_jar.parent / "_remote.repositories").write_text(
            self.compiler_jar.name + ">central=\n" + self.compiler_pom.name + ">central=\n",
            encoding="utf-8")
        self.ant_jar = self.repo / (seed.ANTRUN_PLUGIN + ".jar")
        self.ant_pom = self.repo / (seed.ANTRUN_PLUGIN + ".pom")
        self.ant_jar.parent.mkdir(parents=True)
        self.ant_jar.write_bytes(b"antrun jar")
        self.ant_pom.write_bytes(b"antrun pom")
        (self.ant_jar.parent / "_remote.repositories").write_text(
            self.ant_jar.name + ">central=\n" + self.ant_pom.name + ">central=\n",
            encoding="utf-8")
        self.destination = self.root / "m2"
        self.write_manifest()

    def write_manifest(self):
        (self.seed / "manifest.json").write_text(json.dumps({
            "schema": 4, "goal": seed.MAVEN_INSTALL_GOAL, "resources_goal": seed.RESOURCES_GOAL,
            "compiler_goal": seed.COMPILER_GOAL, "antrun_goal": seed.ANTRUN_GOAL,
            "files": seed.inventory(self.repo)}), encoding="utf-8")

    def test_restore_missing_and_identical_bytes(self):
        seed.restore(self.seed, self.destination)
        seed.restore(self.seed, self.destination)
        self.assertEqual(self.jar.read_bytes(),
                         (self.destination / self.jar.relative_to(self.repo)).read_bytes())

    def test_missing_resources_plugin_rejected(self):
        self.resources_jar.unlink()
        (self.resources_pom.parent / "_remote.repositories").write_text(
            self.resources_pom.name + ">central=\n", encoding="utf-8")
        with self.assertRaisesRegex(RuntimeError, "resources plugin not in seed"):
            seed.restore(self.seed, self.destination)
        self.assertFalse(self.destination.exists())

    def test_missing_compiler_plugin_rejected(self):
        self.compiler_jar.unlink()
        (self.compiler_pom.parent / "_remote.repositories").write_text(
            self.compiler_pom.name + ">central=\n", encoding="utf-8")
        with self.assertRaisesRegex(RuntimeError, "compiler plugin not in seed"):
            seed.restore(self.seed, self.destination)
        self.assertFalse(self.destination.exists())

    def test_missing_antrun_plugin_rejected(self):
        self.ant_jar.unlink()
        (self.ant_pom.parent / "_remote.repositories").write_text(
            self.ant_pom.name + ">central=\n", encoding="utf-8")
        with self.assertRaisesRegex(RuntimeError, "antrun plugin not in seed"):
            seed.restore(self.seed, self.destination)
        self.assertFalse(self.destination.exists())

    def test_old_seed_schema_rejected(self):
        manifest = self.seed / "manifest.json"
        data = json.loads(manifest.read_text())
        data["schema"] = 3
        data.pop("antrun_goal")
        manifest.write_text(json.dumps(data))
        with self.assertRaisesRegex(RuntimeError, "schema or plugin version"):
            seed.restore(self.seed, self.destination)
        self.assertFalse(self.destination.exists())

    def test_tampered_seed_refused_before_copy(self):
        self.jar.write_bytes(b"changed")
        with self.assertRaisesRegex(RuntimeError, "inventory or digest"):
            seed.restore(self.seed, self.destination)
        self.assertFalse(self.destination.exists())

    def test_conflicting_jar_refused_without_overwrite(self):
        target = self.destination / self.jar.relative_to(self.repo)
        target.parent.mkdir(parents=True)
        target.write_bytes(b"existing")
        with self.assertRaisesRegex(RuntimeError, "Conflicting"):
            seed.restore(self.seed, self.destination)
        self.assertEqual(b"existing", target.read_bytes())
        self.assertFalse((self.destination / self.pom.relative_to(self.repo)).exists())

    def test_candidate_artifact_refused(self):
        bad = self.repo / "com/github/slimefun/Slimefun.jar"
        bad.parent.mkdir(parents=True)
        bad.write_bytes(b"candidate")
        with self.assertRaisesRegex(RuntimeError, "candidate"):
            seed.inventory(self.repo)

    def test_noncentral_origin_refused(self):
        self.origin.write_text(self.jar.name + ">other=\n" + self.pom.name + ">central=\n",
                               encoding="utf-8")
        with self.assertRaisesRegex(RuntimeError, "Non-Central"):
            seed.inventory(self.repo)

    def test_symlink_refused(self):
        (self.jar.parent / "linked.jar").symlink_to(self.jar)
        with self.assertRaisesRegex(RuntimeError, "Symlink"):
            seed.inventory(self.repo)

    def test_missing_parent_marker_requires_independent_verification(self):
        raw = self.root / "raw"
        import shutil
        shutil.copytree(self.repo, raw)
        parent = raw / "org/apache/apache/32/apache-32.pom"
        parent.parent.mkdir(parents=True)
        parent.write_bytes(b"parent pom")
        rebuilt = self.root / "rebuilt"
        rebuilt.mkdir()
        with patch.object(seed, "verify_central_bytes") as verify:
            entries = seed.build_seed(raw, rebuilt)
        verify.assert_called_once_with(parent, parent.relative_to(raw))
        self.assertIn(parent.relative_to(raw).as_posix(), entries)

    def test_unverified_parent_does_not_enter_seed(self):
        raw = self.root / "raw"
        import shutil
        shutil.copytree(self.repo, raw)
        parent = raw / "org/apache/apache/32/apache-32.pom"
        parent.parent.mkdir(parents=True)
        parent.write_bytes(b"unknown")
        rebuilt = self.root / "rebuilt"
        rebuilt.mkdir()
        with patch.object(seed, "verify_central_bytes", side_effect=RuntimeError("Independent Central bytes differ")):
            with self.assertRaisesRegex(RuntimeError, "Independent Central bytes differ"):
                seed.build_seed(raw, rebuilt)
        self.assertFalse((rebuilt / parent.relative_to(raw)).exists())

    def test_central_fallback_checks_exact_bytes_and_url(self):
        rel = self.pom.relative_to(self.repo)
        url = seed.CENTRAL + rel.as_posix()
        from unittest.mock import MagicMock
        response = MagicMock()
        response.__enter__.return_value = response
        response.geturl.return_value = url
        response.read.return_value = self.pom.read_bytes()
        with patch.object(seed.urllib.request, "urlopen", return_value=response) as request:
            seed.verify_central_bytes(self.pom, rel)
        self.assertEqual(url, request.call_args.args[0].full_url)
        response.read.return_value = b"wrong bytes"
        with patch.object(seed.urllib.request, "urlopen", return_value=response):
            with self.assertRaisesRegex(RuntimeError, "Independent Central bytes differ"):
                seed.verify_central_bytes(self.pom, rel)
        response.geturl.return_value = "https://example.invalid/other.pom"
        with patch.object(seed.urllib.request, "urlopen", return_value=response):
            with self.assertRaisesRegex(RuntimeError, "Unexpected Central redirect"):
                seed.verify_central_bytes(self.pom, rel)

    def test_prepare_excludes_fixture_and_negative_cache(self):
        raw = self.root / "raw"
        import shutil
        shutil.copytree(self.repo, raw)
        local = raw / "sfl/ci/install/bootstrap/probe.jar"
        local.parent.mkdir(parents=True)
        local.write_bytes(b"synthetic")
        (raw / "failed.lastUpdated").write_text("429", encoding="utf-8")
        rebuilt = self.root / "rebuilt"
        rebuilt.mkdir()
        entries = seed.build_seed(raw, rebuilt)
        self.assertEqual(seed.inventory(self.repo), entries)
        self.assertFalse((rebuilt / "sfl").exists())
        self.assertFalse((rebuilt / "failed.lastUpdated").exists())


if __name__ == "__main__":
    unittest.main()
