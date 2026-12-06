"""Offline rejection controls for the same-run Maven dependency seed."""
from __future__ import annotations

import json
from pathlib import Path
import tempfile
import unittest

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
        self.destination = self.root / "m2"
        self.write_manifest()

    def write_manifest(self):
        (self.seed / "manifest.json").write_text(json.dumps({
            "schema": 1, "goal": seed.MAVEN_INSTALL_GOAL,
            "files": seed.inventory(self.repo)}), encoding="utf-8")

    def test_restore_missing_and_identical_bytes(self):
        seed.restore(self.seed, self.destination)
        seed.restore(self.seed, self.destination)
        self.assertEqual(self.jar.read_bytes(),
                         (self.destination / self.jar.relative_to(self.repo)).read_bytes())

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
