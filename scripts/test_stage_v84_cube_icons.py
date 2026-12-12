"""Verify inventory icon reuse without promoting the pack to release status."""
import json
import os
import tempfile
import unittest
from pathlib import Path

if __package__:
    from . import stage_v84_cube_icons as stage
else:
    import stage_v84_cube_icons as stage


class CubeIconTest(unittest.TestCase):
    def test_no_overwrite_or_unverified_input(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            with self.assertRaisesRegex(ValueError, 'Output already exists'):
                stage.build(root, root)
            (root / stage.gate.NAMES['java']).write_bytes(b'substitute')
            with self.assertRaisesRegex(ValueError, 'Unexpected input'):
                stage.build(root, root / 'new')
            self.assertFalse((root / 'new').exists())

    def test_nonuniform_or_animated_texture_is_ineligible(self):
        from unittest.mock import Mock
        pack = Mock()
        asset = 'infinityexpansion:item/test'
        model = 'assets/infinityexpansion/models/item/test.json'
        meta = 'assets/infinityexpansion/textures/item/test.png.mcmeta'
        for parent, reason in [('block/cube_column', 'Nonuniform'), ('block/cube_all', 'Animated')]:
            pack.read.return_value = json.dumps({'parent': parent, 'textures': {'all': asset}})
            with self.assertRaisesRegex(ValueError, reason):
                stage.cubes.texture(pack, {model: model, meta: meta}, asset)

    @unittest.skipUnless(os.environ.get('SFL_PARTICLE_SET'), 'Supply the exact three 444f5e74 review archives')
    def test_only_six_inventory_aliases_are_added(self):
        root = Path(os.environ['SFL_PARTICLE_SET'])
        base, gate = stage.base, stage.gate
        with tempfile.TemporaryDirectory() as tmp:
            out = Path(tmp) / 'candidate'
            report = stage.build(root, out)
            self.assertEqual(2586, report['slimefun_geyser_mappings'])
            self.assertEqual(2253, report['bedrock_numeric_coverage']['assigned_slimefun_ids_with_mapped_number'])
            for key in ('java', 'models'):
                self.assertEqual(stage.PINS[key], gate.sha((out / gate.NAMES[key]).read_bytes()))
            old = base.members((root / gate.NAMES['geyser']).read_bytes())
            new = base.members((out / gate.NAMES['geyser']).read_bytes())
            self.assertEqual(old.keys(), new.keys())
            self.assertEqual({stage.DEFINITIONS, stage.MERGED, stage.COVERAGE, 'README.txt', base.PROVENANCE},
                             {k for k in old if old[k] != new[k]})
            def rows(files):
                return {(carrier, row['custom_model_data']): row
                        for carrier, values in gate.unique_json(files[stage.DEFINITIONS])['items'].items()
                        for row in values}

            before, after = rows(old), rows(new)
            self.assertEqual(before, {k: after[k] for k in before})
            added = {k: v['bedrock_options']['icon'] for k, v in after.items() if k not in before}
            self.assertEqual({('minecraft:' + carrier, cmd): f'sfl_legacy.{source}_{other}'
                              for carrier, cmd, source, other in stage.cubes.CASES.values()}, added)
            self.assertNotIn(('minecraft:quartz_block', 2200636), after)
            manifest = gate.unique_json((out / 'proposed-pack-set.json').read_bytes())
            self.assertEqual('STAGING', manifest['status'])
            self.assertIsNone(manifest['official_source'])
            self.assertIsNone(manifest['geyser_member_review'])
            with self.assertRaisesRegex(ValueError, 'not qualified'):
                gate.metadata.approved_source(manifest, gate.NAMES, gate.REVIEW, gate.LEGACY_GEYSER)
            proof = gate.unique_json((out / 'cube-icons.json').read_bytes())
            proof['cases']['COMPRESSED_COBBLESTONE_3']['carrier'] = 'minecraft:andesite'
            with self.assertRaisesRegex(ValueError, 'Wrong route'):
                stage.extend((root / gate.NAMES['geyser']).read_bytes(), proof)


if __name__ == '__main__':
    unittest.main()
