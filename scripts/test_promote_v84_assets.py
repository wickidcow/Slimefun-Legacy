"""Synthetic release-local failure controls; no publication or native evidence."""
import os
from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch

from scripts import promote_v84_assets as promotion


class PromotionTests(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.dist = Path(temp.name) / "dist"
        self.stage = Path(temp.name) / "stage"
        self.dist.mkdir()
        self.stage.mkdir()
        self.inputs = ("core.jar", "addons.zip")
        self.packs = ("java.zip", "models.zip", "geyser.zip")
        for name in (*self.inputs, *self.packs):
            (self.stage / name).write_bytes(name.encode())
        for name in self.inputs:
            (self.dist / name).write_bytes(name.encode())
        self.expected = {p.name: promotion.fingerprint(p) for p in self.stage.iterdir()}

    def promote(self):
        promotion.promote(self.stage, self.dist, self.inputs, self.packs, self.expected)

    def assert_inputs(self):
        self.assertEqual(set(self.inputs), {p.name for p in self.dist.iterdir()})
        for name in self.inputs:
            self.assertEqual(name.encode(), (self.dist / name).read_bytes())

    def test_exact_five_assets(self):
        self.promote()
        self.assertEqual(set(self.expected), {p.name for p in self.dist.iterdir()})
        for name in self.packs:
            self.assertTrue((self.dist / name).samefile(self.stage / name))

    def test_second_link_failure_rolls_back(self):
        real_link = os.link
        def link(source, target, **kwargs):
            if target.name == self.packs[1]:
                raise OSError("injected link failure")
            real_link(source, target, **kwargs)
        with patch.object(promotion.os, "link", side_effect=link):
            with self.assertRaisesRegex(OSError, "injected"):
                self.promote()
        self.assert_inputs()
        self.promote()  # same inputs can be retried without manual cleanup

    def test_stale_input_or_companion_rejected_before_links(self):
        for path in (self.dist / self.inputs[0], self.stage / self.packs[0]):
            original = path.read_bytes()
            path.write_bytes(b"changed")
            with self.subTest(path=path), patch.object(promotion.os, "link") as link:
                with self.assertRaisesRegex(ValueError, "changed"):
                    self.promote()
                link.assert_not_called()
            path.write_bytes(original)
        self.assert_inputs()

    def test_foreign_replacement_not_removed(self):
        real_link = os.link
        foreign = self.dist / self.packs[0]
        def link(source, target, **kwargs):
            if target.name == self.packs[1]:
                foreign.unlink()
                foreign.write_bytes(b"foreign")
                raise OSError("injected replacement")
            real_link(source, target, **kwargs)
        with patch.object(promotion.os, "link", side_effect=link):
            with self.assertRaisesRegex(OSError, "injected") as raised:
                self.promote()
        self.assertEqual(b"foreign", foreign.read_bytes())
        self.assertIn("preserved", raised.exception.__notes__[0])
        self.assertEqual(set(self.inputs) | {foreign.name}, {p.name for p in self.dist.iterdir()})

    def test_final_digest_failure_rolls_back_all_links(self):
        real_link = os.link
        def link(source, target, **kwargs):
            real_link(source, target, **kwargs)
            if target.name == self.packs[-1]:
                (self.dist / self.packs[0]).write_bytes(b"changed after linking")
        with patch.object(promotion.os, "link", side_effect=link):
            with self.assertRaisesRegex(ValueError, "bytes differ"):
                self.promote()
        self.assert_inputs()

    def test_unexpected_file_or_symlink_refused(self):
        unexpected = self.dist / "unexpected"
        unexpected.write_bytes(b"foreign")
        with self.assertRaisesRegex(ValueError, "layout changed"):
            self.promote()
        self.assertEqual(b"foreign", unexpected.read_bytes())
        unexpected.unlink()
        target = self.stage / self.packs[0]
        target.unlink()
        target.symlink_to(self.stage / self.packs[1])
        with self.assertRaisesRegex(ValueError, "Not a regular"):
            self.promote()
        self.assert_inputs()


if __name__ == "__main__":
    unittest.main()
