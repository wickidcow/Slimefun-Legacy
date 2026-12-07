"""Reject provenance drift in the storage-core RC2 comparison."""
import hashlib
from pathlib import Path
import tempfile
import unittest
import zipfile

from scripts.paper_26_4_rc2_storage_replay import verify_core, reference_pass, RC2_PIN


class StorageCoreReplayTest(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.addCleanup(self.temp.cleanup)
        self.root = Path(self.temp.name)
        self.path = self.root / "core.jar"
        self.source = "a" * 40

    def write(self, source=None, version="4.1.83", duplicate=False):
        with zipfile.ZipFile(self.path, "w") as jar:
            jar.writestr("plugin.yml", f"name: Slimefun\nversion: {version}\n")
            jar.writestr("git.properties", "git.source.commit=" + (source or self.source) + "\n")
            if duplicate:
                jar.writestr("git.properties", "git.source.commit=" + self.source + "\n")

    def test_new_exact_core(self):
        self.write()
        self.assertEqual(verify_core(self.path, self.source, "b" * 64),
                         hashlib.sha256(self.path.read_bytes()).hexdigest())

    def test_wrong_core_source_or_version_or_previous_bytes(self):
        self.write(source="c" * 40)
        with self.assertRaisesRegex(RuntimeError, "source mismatch"):
            verify_core(self.path, self.source, "b" * 64)
        self.write(version="4.1.84")
        with self.assertRaisesRegex(RuntimeError, "candidate version"):
            verify_core(self.path, self.source, "b" * 64)
        self.write()
        with self.assertRaisesRegex(RuntimeError, "older experimental core"):
            verify_core(self.path, self.source, hashlib.sha256(self.path.read_bytes()).hexdigest())

    def test_refuses_duplicate_or_linked_core(self):
        self.write(duplicate=True)
        with self.assertRaisesRegex(RuntimeError, "Invalid core archive"):
            verify_core(self.path, self.source, "b" * 64)
        self.write()
        link = self.root / "linked.jar"
        link.symlink_to(self.path)
        with self.assertRaisesRegex(RuntimeError, "Invalid newly built core"):
            verify_core(link, self.source, "b" * 64)

    def test_reference_archive_is_exact_and_launcher_not_movable(self):
        self.path.write_bytes(b"not prior evidence")
        with self.assertRaisesRegex(RuntimeError, "Prior RC2 evidence archive differs"):
            reference_pass(self.path, {}, {})
        self.assertEqual((RC2_PIN["minecraft"], RC2_PIN["build"]), ("26.4-rc-2", 48))
        self.assertEqual(RC2_PIN["launcher_bytes"], 55526585)


if __name__ == "__main__":
    unittest.main()
