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

    def test_lower_bound_must_not_capture_higher_java_routes(self):
        numbers = {2200631, 2201532}
        other = {2200638, 2200640, 2200642}
        with self.assertRaisesRegex(ValueError, 'would shadow'):
            stage.cubes.range_stop('iron_block', 2200631, numbers, other)
        self.assertEqual(2200638, stage.cubes.range_stop('iron_block', 2200631, numbers | other, other))
        with self.assertRaisesRegex(ValueError, '2200681'):
            stage.cubes.range_stop('diamond_block', 2200623, {2302028}, {2200681})
        with self.assertRaisesRegex(ValueError, 'would shadow'):
            stage.cubes.range_stop('example', 1, set(), {2})

    @unittest.skipUnless(os.environ.get('SFL_PARTICLE_SET'), 'Supply the exact three 444f5e74 review archives')
    def test_only_reviewed_inventory_aliases_are_added(self):
        root = Path(os.environ['SFL_PARTICLE_SET'])
        base, gate = stage.base, stage.gate
        with tempfile.TemporaryDirectory() as tmp:
            out = Path(tmp) / 'candidate'
            report = stage.build(root, out)
            self.assertEqual(2601, report['slimefun_geyser_mappings'])
            self.assertEqual(2268, report['bedrock_numeric_coverage']['assigned_slimefun_ids_with_mapped_number'])
            for key in ('java', 'models'):
                self.assertEqual(stage.PINS[key], gate.sha((out / gate.NAMES[key]).read_bytes()))
            old = base.members((root / gate.NAMES['geyser']).read_bytes())
            new = base.members((out / gate.NAMES['geyser']).read_bytes())
            self.assertEqual(old.keys(), new.keys())
            files = {stage.DIRECTORY + s + '.json' for s in (
                'SF-Gui', 'SF-Items', 'SF-Magical_Gadgets', 'SF-Magical_Items', 'SF-Technical_Components',
                'SlimefunItems', 'SlimefunLegacy-v84-additions')}
            self.assertEqual(files | {stage.MERGED, stage.COVERAGE, 'README.txt', base.PROVENANCE},
                             {k for k in old if old[k] != new[k]})

            def rows(archive):
                return {(carrier, row['custom_model_data']): row for name in files
                        for carrier, values in gate.unique_json(archive[name])['items'].items()
                        for row in values}

            before, after = rows(old), rows(new)
            edited = {key for key in before if before[key] != after[key]}
            self.assertEqual(64, len(edited))
            self.assertTrue({('minecraft:diamond', 2302062), ('minecraft:iron_ingot', 2302058),
                             ('minecraft:netherite_chestplate', 2302048)} <= edited)
            for key in edited:
                self.assertNotIn('priority', after[key])
                self.assertEqual(before[key], {**after[key], 'priority': 10})
            bad = gate.unique_json(old[stage.DEFINITIONS])
            target = next(x for x in bad['items']['minecraft:diamond'] if x['custom_model_data'] == 2302062)
            target['priority'] = 5
            with self.assertRaisesRegex(ValueError, 'Wrong priority target'):
                stage.normalize_priorities({**old, stage.DEFINITIONS: stage.encode(bad)})
            added = {k: v['bedrock_options']['icon'] for k, v in after.items() if k not in before}
            self.assertEqual({('minecraft:' + carrier, cmd): f'sfl_legacy.{source}_{other}'
                              for carrier, cmd, source, other in stage.cubes.CASES.values()}, added)
            self.assertNotIn(('minecraft:quartz_block', 2200636), after)
            self.assertNotIn(('minecraft:diamond_block', 2200623), added)
            self.assertNotIn(('minecraft:smooth_quartz', 2200627), added)
            self.assertEqual(21, len(added))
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
