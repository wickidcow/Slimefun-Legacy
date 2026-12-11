"""Synthetic tests of the exact inventory-art regression contract."""
import io
import unittest
from unittest.mock import patch
import zipfile

from scripts import verify_v84_ie2_art as art


class InventoryArtTests(unittest.TestCase):
    def setUp(self):
        self.ids = {1: 'IE_A', 2: 'IE_B'}
        self.pairs = {('minecraft:stone', 1): 'a', ('minecraft:stone', 2): 'b', ('minecraft:stick', 3): 'other'}
        self.atlas = {'a': {'textures': 'a'}, 'b': {'textures': 'b'}}
        self.png = b'\x89PNG\r\n\x1a\n'
        self.archive = self.make_archive(self.png + b'a', self.png + b'b')
        self.addCleanup(self.archive.close)
        count, digest = art.inventory_digest(self.ids, self.pairs, self.atlas, self.archive)
        for key, value in [('REVIEWED_COUNT', count), ('REVIEWED_DIGEST', digest)]:
            patcher = patch.object(art, key, value)
            patcher.start()
            self.addCleanup(patcher.stop)

    def make_archive(self, a, b):
        stream = io.BytesIO()
        with zipfile.ZipFile(stream, 'w') as archive:
            archive.writestr('a.png', a)
            archive.writestr('b.png', b)
        return zipfile.ZipFile(stream)

    def test_exact_inventory_and_order_independence(self):
        self.assertEqual(2, art.verify(self.ids, self.pairs, self.atlas, self.archive)['count'])
        self.assertEqual(art.verify(self.ids, self.pairs, self.atlas, self.archive),
                         art.verify(self.ids, dict(reversed(list(self.pairs.items()))), self.atlas, self.archive))

    def test_swap_valid_existing_icons_rejected(self):
        self.pairs[('minecraft:stone', 1)], self.pairs[('minecraft:stone', 2)] = 'b', 'a'
        with self.assertRaisesRegex(ValueError, 'artwork differs'):
            art.verify(self.ids, self.pairs, self.atlas, self.archive)

    def test_swap_valid_atlas_targets_rejected(self):
        self.atlas['a']['textures'], self.atlas['b']['textures'] = 'b', 'a'
        with self.assertRaisesRegex(ValueError, 'artwork differs'):
            art.verify(self.ids, self.pairs, self.atlas, self.archive)

    def test_changed_png_rejected(self):
        with self.make_archive(self.png + b'changed', self.png + b'b') as changed:
            with self.assertRaisesRegex(ValueError, 'artwork differs'):
                art.verify(self.ids, self.pairs, self.atlas, changed)

    def test_missing_route_or_changed_identity_rejected(self):
        del self.pairs[('minecraft:stone', 1)]
        with self.assertRaisesRegex(ValueError, 'artwork differs'):
            art.verify(self.ids, self.pairs, self.atlas, self.archive)
        self.pairs[('minecraft:stone', 1)] = 'a'
        self.ids[1] = 'IE_CHANGED'
        with self.assertRaisesRegex(ValueError, 'artwork differs'):
            art.verify(self.ids, self.pairs, self.atlas, self.archive)

    def test_missing_invalid_or_multiple_textures_rejected(self):
        for target in ('missing', ['a', 'b']):
            self.atlas['a']['textures'] = target
            with self.subTest(target=target), self.assertRaises(ValueError):
                art.verify(self.ids, self.pairs, self.atlas, self.archive)
        self.atlas['a']['textures'] = 'a'
        with self.make_archive(b'not png', self.png + b'b') as invalid:
            with self.assertRaisesRegex(ValueError, 'Invalid IE2 inventory PNG'):
                art.verify(self.ids, self.pairs, self.atlas, invalid)


if __name__ == '__main__':
    unittest.main()
