"""Companion and release-boundary regression checks for the Java particle candidate."""
import json
import os
import tempfile
import unittest
from pathlib import Path

if __package__:
    from . import stage_v84_particle_review as stage
else:
    import stage_v84_particle_review as stage


class ParticleCompanionsTest(unittest.TestCase):
    def test_existing_review_is_never_replaced(self):
        with tempfile.TemporaryDirectory() as folder:
            root = Path(folder)
            with self.assertRaisesRegex(ValueError, 'Output already exists'):
                stage.build(root, root, root, root)
            self.assertEqual([], list(root.iterdir()))

    def test_unpinned_source_cannot_make_an_archive(self):
        with tempfile.TemporaryDirectory() as folder:
            root = Path(folder)
            (root / stage.gate.NAMES['java']).write_bytes(b'wrong review')
            with self.assertRaisesRegex(ValueError, 'Unexpected input'):
                stage.build(root, root, root, root / 'output')
            self.assertFalse((root / 'output').exists())

    @unittest.skipUnless(all(os.environ.get(name) for name in
                             ('SFL_FALLBACK_SET', 'SFL_PARTICLE_JAVA', 'SFL_CLIENTS')),
                         'Supply the staged fallback ZIPs, Java particle pack and six official clients')
    def test_paired_archives_preserve_runtime_and_reject_release(self):
        source = Path(os.environ['SFL_FALLBACK_SET'])
        java = Path(os.environ['SFL_PARTICLE_JAVA'])
        clients = Path(os.environ['SFL_CLIENTS'])
        gate, base = stage.gate, stage.base
        with tempfile.TemporaryDirectory() as folder:
            out = Path(folder) / 'review'
            report = stage.build(source, java, clients, out)
            self.assertEqual(2596, report['model_ids'])
            self.assertEqual(2580, report['slimefun_geyser_mappings'])
            self.assertEqual(458, report['ie2_exact_pairs_per_layer'])
            self.assertEqual([], report['unresolved_companion_metadata'])
            for key, expected in [('models', {gate.MAP_NAME, 'SHA256SUMS.txt'}), ('geyser', {base.PROVENANCE})]:
                before = base.members((source / gate.NAMES[key]).read_bytes())
                after = base.members((out / gate.NAMES[key]).read_bytes())
                self.assertEqual(before.keys(), after.keys())
                self.assertEqual(expected, {n for n in before if before[n] != after[n]})
            manifest = json.loads((out / 'proposed-pack-set.json').read_bytes())
            self.assertEqual('STAGING', manifest['status'])
            self.assertIsNone(manifest['official_source'])
            with self.assertRaisesRegex(ValueError, 'not qualified'):
                gate.metadata.approved_source(manifest, gate.NAMES, gate.REVIEW, gate.LEGACY_GEYSER)
            inventory = json.loads((out / 'member-inventory.json').read_bytes())
            with self.assertRaisesRegex(ValueError, 'Unapproved member'):
                gate.member_review.verify_review(inventory, inventory)
            with self.assertRaisesRegex(ValueError, 'Unexpected input'):
                stage.build(source, source / gate.NAMES['java'], clients, out / 'mixed')


if __name__ == '__main__':
    unittest.main()
