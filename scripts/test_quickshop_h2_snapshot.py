import hashlib
import stat
import tempfile
import unittest
import zipfile
from pathlib import Path
from unittest.mock import patch

import quickshop_h2_snapshot as snapshot


class SnapshotTest(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.addCleanup(self.tmp.cleanup)
        self.root = Path(self.tmp.name)
        self.source = self.root / "source" / "shops.mv.db"
        self.archive = self.root / "copy" / "store.zip"
        self.source.parent.mkdir()
        self.archive.parent.mkdir()
        self.source.write_bytes(b"synthetic H2 payload\x00" * 100)
        self.write_zip()

    def write_zip(self, name="shops.mv.db", data=None, method=zipfile.ZIP_STORED, extra=False):
        with zipfile.ZipFile(self.archive, "w", compression=method) as z:
            z.writestr(name, self.source.read_bytes() if data is None else data)
            if extra:
                z.writestr("extra", b"unexpected")

    @staticmethod
    def sha(path):
        return hashlib.sha256(path.read_bytes()).hexdigest()

    def verify(self):
        return snapshot.verify_snapshot(self.source, self.archive, self.sha(self.source), self.sha(self.archive))

    def test_exact_payload_no_changes(self):
        original = self.source.read_bytes(), self.archive.read_bytes()
        receipt = self.verify()
        self.assertEqual(receipt["source_bytes"], len(original[0]))
        self.assertFalse(receipt["epoch_verified"])
        self.assertFalse(receipt["migration_verified"])
        self.assertEqual(original, (self.source.read_bytes(), self.archive.read_bytes()))
        self.assertEqual(list(self.source.parent.iterdir()), [self.source])
        self.assertEqual(list(self.archive.parent.iterdir()), [self.archive])

    def test_wrong_independent_pin(self):
        for s, a in (("0" * 64, self.sha(self.archive)), (self.sha(self.source), "0" * 64)):
            with self.subTest(s=s), self.assertRaises(ValueError):
                snapshot.verify_snapshot(self.source, self.archive, s, a)

    def test_missing_pin(self):
        with self.assertRaises(ValueError):
            snapshot.verify_snapshot(self.source, self.archive, None, self.sha(self.archive))

    def test_wrong_payload_same_size(self):
        self.write_zip(data=b"x" * self.source.stat().st_size)
        with self.assertRaises(ValueError):
            self.verify()

    def test_extra_member(self):
        self.write_zip(extra=True)
        with self.assertRaises(ValueError):
            self.verify()

    def test_wrong_name(self):
        for name in ("../shops.mv.db", "nested/shops.mv.db", "other.mv.db"):
            self.write_zip(name=name)
            with self.subTest(name=name), self.assertRaises(ValueError):
                self.verify()

    def test_compressed_member(self):
        self.write_zip(method=zipfile.ZIP_DEFLATED)
        with self.assertRaises(ValueError):
            self.verify()

    def test_symlink_member(self):
        entry = zipfile.ZipInfo("shops.mv.db")
        entry.create_system = 3
        entry.external_attr = (stat.S_IFLNK | 0o777) << 16
        self.write_zip(name=entry)
        with self.assertRaises(ValueError):
            self.verify()

    def test_companions(self):
        for name in ("shops.lock.db", "shops.trace.db", "SHOPS.MV.DB.temp"):
            p = self.source.parent / name
            p.touch()
            with self.subTest(name=name), self.assertRaises(ValueError):
                self.verify()
            p.unlink()

    def test_symlink_source(self):
        target = self.root / "target"
        self.source.rename(target)
        self.source.symlink_to(target)
        with self.assertRaises(ValueError):
            self.verify()

    def test_symlink_ancestor(self):
        actual = self.root / "actual"
        self.archive.parent.rename(actual)
        self.archive.parent.symlink_to(actual, target_is_directory=True)
        with self.assertRaises(ValueError):
            self.verify()

    def test_same_directory(self):
        self.archive = self.archive.rename(self.source.parent / "copy.zip")
        with self.assertRaises(ValueError):
            self.verify()

    def test_size_bound(self):
        with patch.object(snapshot, "MAX_STORE", 10), self.assertRaises(ValueError):
            self.verify()

    def test_crc_failure(self):
        raw = bytearray(self.archive.read_bytes())
        raw[30 + len("shops.mv.db")] ^= 1
        self.archive.write_bytes(raw)
        with self.assertRaises(zipfile.BadZipFile):
            self.verify()

    def test_trailing_bytes(self):
        with self.archive.open("ab") as out:
            out.write(b"extra")
        with self.assertRaises(ValueError):
            self.verify()

    def test_source_changes_during_verification(self):
        original = snapshot._zip_payload

        def mutate(*args):
            original(*args)
            self.source.write_bytes(b"x" * self.source.stat().st_size)

        with patch.object(snapshot, "_zip_payload", side_effect=mutate), self.assertRaises(ValueError):
            self.verify()

    def test_companion_appears_during_verification(self):
        original = snapshot._zip_payload

        def mutate(*args):
            original(*args)
            (self.source.parent / "shops.lock.db").touch()

        with patch.object(snapshot, "_zip_payload", side_effect=mutate), self.assertRaises(ValueError):
            self.verify()


if __name__ == "__main__":
    unittest.main()
