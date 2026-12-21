"""Release input checks without staging or publishing any plugin."""
import hashlib
import json
from pathlib import Path
import tempfile
import unittest

if __package__:
    from .stage_v86_translation import load_approval, verify_pair
else:
    from stage_v86_translation import load_approval, verify_pair


class TranslationPairTest(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.bundle = Path(temp.name) / "addons.zip"
        self.approval_file = Path(temp.name) / "approval.json"
        self.bundle.write_bytes(b"bundle" * 200000)
        self.core = b"tested core"
        self.source = "1" * 40
        self.lock = {"repository": "wickidcow/SFL_SlimefunTranslation", "revision": "2" * 40,
                     "version": "1.0.0"}
        self.approval = {
            "schema": 1,
            "translation_repository": self.lock["repository"],
            "translation_revision": self.lock["revision"],
            "core_source_commit": self.source,
            "version": "1.0.0",
            "approved_jar_sha256": "3" * 64,
            "approved_core_sha256": hashlib.sha256(self.core).hexdigest(),
            "approved_bundle_sha256": hashlib.sha256(self.bundle.read_bytes()).hexdigest(),
        }
        self.approval_file.write_text(json.dumps(self.approval), encoding="utf-8")

    def test_exact_pair(self):
        verify_pair(self.approval, self.core, self.bundle)

    def test_different_core(self):
        with self.assertRaisesRegex(SystemExit, "Legacy core"):
            verify_pair(self.approval, b"other build", self.bundle)

    def test_different_bundle_tail(self):
        with self.bundle.open("ab") as archive:
            archive.write(b"changed")
        with self.assertRaisesRegex(SystemExit, "Addon archive"):
            verify_pair(self.approval, self.core, self.bundle)

    def test_no_bundle(self):
        for missing in (None, self.bundle.with_name("missing.zip")):
            with self.subTest(missing=missing), self.assertRaisesRegex(SystemExit, "--addon-bundle"):
                verify_pair(self.approval, self.core, missing)

    def test_unapproved_pair(self):
        for key in ("approved_core_sha256", "approved_bundle_sha256"):
            with self.subTest(key=key), self.assertRaises(SystemExit):
                verify_pair({**self.approval, key: None}, self.core, self.bundle)

    def test_external_approval_matches_both_source_revisions(self):
        self.assertEqual(self.approval, load_approval(self.lock, self.approval_file, self.source))
        cases = [
            ({**self.approval, "schema": 2}, self.source, "Unsupported"),
            ({**self.approval, "version": "1.0.0-dev"}, self.source, "not qualified"),
            ({**self.approval, "translation_revision": "4" * 40}, self.source, "pinned source"),
            ({**self.approval, "core_source_commit": "5" * 40}, self.source, "exact core"),
            ({**self.approval, "approved_jar_sha256": "bad"}, self.source, "artifact digest"),
        ]
        for approval, source, error in cases:
            with self.subTest(error=error):
                self.approval_file.write_text(json.dumps(approval), encoding="utf-8")
                with self.assertRaisesRegex(SystemExit, error):
                    load_approval(self.lock, self.approval_file, source)

    def test_approval_file_is_required(self):
        for path in (None, self.approval_file.with_name("missing.json")):
            with self.subTest(path=path), self.assertRaisesRegex(SystemExit, "--approval-file"):
                load_approval(self.lock, path, self.source)


if __name__ == "__main__":
    unittest.main()
