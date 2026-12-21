"""Release input checks without staging or publishing any plugin."""
import hashlib
from pathlib import Path
import tempfile
import unittest

if __package__:
    from .stage_v86_translation import verify_pair
else:
    from stage_v86_translation import verify_pair


class TranslationPairTest(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.bundle = Path(temp.name) / "addons.zip"
        self.bundle.write_bytes(b"bundle" * 200000)
        self.core = b"tested core"
        self.lock = {
            "approved_core_sha256": hashlib.sha256(self.core).hexdigest(),
            "approved_bundle_sha256": hashlib.sha256(self.bundle.read_bytes()).hexdigest(),
        }

    def test_exact_pair(self):
        verify_pair(self.lock, self.core, self.bundle)

    def test_different_core(self):
        with self.assertRaisesRegex(SystemExit, "Legacy core"):
            verify_pair(self.lock, b"other build", self.bundle)

    def test_different_bundle_tail(self):
        with self.bundle.open("ab") as archive:
            archive.write(b"changed")
        with self.assertRaisesRegex(SystemExit, "Addon archive"):
            verify_pair(self.lock, self.core, self.bundle)

    def test_no_bundle(self):
        for missing in (None, self.bundle.with_name("missing.zip")):
            with self.subTest(missing=missing), self.assertRaisesRegex(SystemExit, "--addon-bundle"):
                verify_pair(self.lock, self.core, missing)

    def test_unapproved_pair(self):
        for key in self.lock:
            with self.subTest(key=key), self.assertRaises(SystemExit):
                verify_pair({**self.lock, key: None}, self.core, self.bundle)


if __name__ == "__main__":
    unittest.main()
