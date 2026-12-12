"""Review-only Geyser provenance, payload equality and release rejection checks."""
import json
import os
from pathlib import Path
import tempfile
import unittest

if __package__:
    from . import rebind_v84_geyser_review as builder
else:
    import rebind_v84_geyser_review as builder


class RebindReviewTest(unittest.TestCase):
    def setUp(self):
        base = tempfile.TemporaryDirectory()
        self.addCleanup(base.cleanup)
        self.tmp = Path(base.name)
        self.out = self.tmp / 'output'

    def test_preserves_existing_output(self):
        self.out.mkdir()
        sentinel = self.out / 'keep'
        sentinel.write_bytes(b'original')
        with self.assertRaisesRegex(ValueError, 'Output already exists'):
            builder.build(self.tmp, self.tmp, self.out)
        self.assertEqual(b'original', sentinel.read_bytes())

    def test_rejects_unpinned_or_linked_input(self):
        sample = self.tmp / 'example'
        sample.write_bytes(b'original')
        sha = builder.gate.sha(b'original')
        self.assertEqual(b'original', builder.read_pinned(sample, sha))
        link = self.tmp / 'link'
        link.symlink_to(sample)
        with self.assertRaisesRegex(ValueError, 'ordinary file'):
            builder.read_pinned(link, sha)
        sample.write_bytes(b'changed')
        with self.assertRaisesRegex(ValueError, 'Unexpected input'):
            builder.read_pinned(sample, sha)
        self.assertFalse(self.out.exists())

    @unittest.skipUnless(os.environ.get('SFL_V84_REVIEW') and os.environ.get('SFL_V84_REPAIRED'),
                         'Provide the December 11 review and Java fallback repair directories')
    def test_reproducible_review_with_unchanged_payloads_and_credits(self):
        review = Path(os.environ['SFL_V84_REVIEW'])
        repaired = Path(os.environ['SFL_V84_REPAIRED'])
        with self.assertRaisesRegex(ValueError, 'Unexpected input'):
            builder.build(review, review, self.out)
        self.assertFalse(self.out.exists())
        report = builder.build(review, repaired, self.out)
        self.assertEqual(builder.REPAIRED | {'geyser': builder.GEYSER}, report['asset_sha256'])
        self.assertEqual([], report['unresolved_companion_metadata'])
        self.assertEqual(458, report['ie2_inventory_art_review']['count'])
        self.assertEqual(2596, report['model_ids'])
        self.assertEqual(2580, report['slimefun_geyser_mappings'])
        current = (self.out / builder.base.GEYSER_NAME).read_bytes()
        before = builder.base.members((review / builder.base.GEYSER_NAME).read_bytes())
        after = builder.base.members(current)
        self.assertEqual(before.keys(), after.keys())
        self.assertEqual({'README.txt', builder.base.PROVENANCE},
                         {name for name in before if before[name] != after[name]})
        self.assertEqual(29, sum(name.startswith('Geyser-Spigot/') for name in before))
        self.assertEqual(before['AUDIT/SOURCE-CREDITS.json'], after['AUDIT/SOURCE-CREDITS.json'])
        self.assertEqual(json.loads(before[builder.base.PROVENANCE])['limitations'],
                         json.loads(after[builder.base.PROVENANCE])['limitations'])
        manifest = json.loads((self.out / 'proposed-pack-set.json').read_text())
        self.assertEqual('STAGING', manifest['status'])
        self.assertIsNone(manifest['official_source'])
        self.assertIsNone(manifest['geyser_member_review'])
        self.assertEqual({}, manifest['review_evidence'])
        gate = builder.gate
        with self.assertRaisesRegex(ValueError, 'not qualified'):
            gate.metadata.approved_source(manifest, gate.NAMES, gate.REVIEW, gate.LEGACY_GEYSER)
        inventory = json.loads((self.out / 'member-inventory.json').read_text())
        self.assertEqual(36, len(inventory['members']))
        with self.assertRaisesRegex(ValueError, 'Unapproved member'):
            gate.member_review.verify_review(inventory, inventory)
        second = self.tmp / 'second'
        builder.build(review, repaired, second)
        self.assertEqual({p.name: p.read_bytes() for p in self.out.iterdir()},
                         {p.name: p.read_bytes() for p in second.iterdir()})


if __name__ == '__main__':
    unittest.main()
