"""Synthetic publisher-boundary controls, not release approval evidence."""
import copy
import tempfile
import unittest
from pathlib import Path
from unittest.mock import Mock

from scripts import promote_v84_assets as promotion
from scripts import verify_v84_staged_receipt as gate


class StagedReceiptTests(unittest.TestCase):
    def setUp(self):
        self.temporary = tempfile.TemporaryDirectory()
        self.addCleanup(self.temporary.cleanup)
        self.dist = Path(self.temporary.name)
        self.inputs = ("Slimefun-Legacy4.1.84.jar", "SF_Addons_1.21.11-26.3.zip")
        companions = ("SlimefunLegacyRPv2.zip", "SlimefunRP-item-models-yml.zip",
                      "SlimefunLegacyRP_Geyser.zip")
        for name in (*self.inputs, *companions):
            (self.dist / name).write_bytes(name.encode())
        hashes = {p.name: promotion.fingerprint(p) for p in self.dist.iterdir()}
        self.pins = {name: hashes[name] for name in companions}
        self.source = {"release_id": 11, "source_commit": "a" * 40}
        self.remote = Mock(return_value={"java": {"id": 22}})
        self.receipt = {"source": self.source, "assets": self.remote.return_value,
                        "file_sha256": hashes}

    def verify(self, receipt=None):
        gate.verify(self.dist, self.receipt if receipt is None else receipt,
                    self.source, self.pins, self.inputs, self.remote)

    def test_exact_receipt_passes_without_modifying_files(self):
        self.verify()
        self.remote.assert_called_once_with()
        self.assertEqual(self.receipt["file_sha256"],
                         {p.name: promotion.fingerprint(p) for p in self.dist.iterdir()})

    def test_each_of_five_files_must_remain_byte_identical(self):
        for name in self.receipt["file_sha256"]:
            path = self.dist / name
            before = path.read_bytes()
            path.write_bytes(before + b"changed")
            with self.subTest(name=name), self.assertRaisesRegex(ValueError, "bytes changed"):
                self.verify()
            self.assertEqual(before + b"changed", path.read_bytes())
            path.write_bytes(before)

    def test_incomplete_or_invalid_receipt_fails_before_network(self):
        for change in (None, {}, {**self.receipt["file_sha256"], "extra": "a" * 64},
                       {**self.receipt["file_sha256"], self.inputs[0]: True}):
            receipt = copy.deepcopy(self.receipt)
            receipt["file_sha256"] = change
            with self.subTest(change=change), self.assertRaisesRegex(ValueError, "fingerprints"):
                self.verify(receipt)
        self.remote.assert_not_called()

    def test_receipt_cannot_override_companion_pin(self):
        receipt = copy.deepcopy(self.receipt)
        name = next(iter(self.pins))
        (self.dist / name).write_bytes(b"replacement")
        receipt["file_sha256"][name] = promotion.fingerprint(self.dist / name)
        with self.assertRaisesRegex(ValueError, "official pin"):
            self.verify(receipt)
        self.remote.assert_not_called()

    def test_changed_official_source_or_asset_identity_is_rejected(self):
        receipt = copy.deepcopy(self.receipt)
        receipt["source"]["release_id"] = 12
        with self.assertRaisesRegex(ValueError, "source differs"):
            self.verify(receipt)
        self.remote.assert_not_called()
        self.remote.return_value = {"java": {"id": 23}}
        with self.assertRaisesRegex(ValueError, "changed after staging"):
            self.verify()

    def test_extra_file_and_symlink_are_refused(self):
        extra = self.dist / "extra"
        extra.write_bytes(b"keep")
        with self.assertRaisesRegex(ValueError, "layout differs"):
            self.verify()
        self.assertEqual(b"keep", extra.read_bytes())
        extra.unlink()
        path = self.dist / self.inputs[0]
        path.unlink()
        path.symlink_to(self.dist / self.inputs[1])
        with self.assertRaisesRegex(ValueError, "Not a regular release file"):
            self.verify()
        self.assertTrue(path.is_symlink())


if __name__ == "__main__":
    unittest.main()
