"""Guard the six inventory additions and unchanged #760 review files."""
import os
import tempfile
import unittest
from pathlib import Path

if __package__:
    from . import stage_v84_infinity_icons as icons
else:
    import stage_v84_infinity_icons as icons


def legacy(number, priority=0):
    return {'type': 'legacy', 'custom_model_data': number, 'priority': priority}


class InfinityIconTest(unittest.TestCase):
    def test_require_new_destination_and_exact_archives(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            with self.assertRaisesRegex(ValueError, 'Output already exists'):
                icons.build(root, root)
            (root / icons.gate.NAMES['java']).write_bytes(b'substitute')
            with self.assertRaisesRegex(ValueError, 'Unexpected input'):
                icons.build(root, root / 'new')
            self.assertFalse((root / 'new').exists())

    def test_diamond_block_would_cover_machine_core_or_its_vanilla_reset(self):
        thresholds = [2200623, 2200681, 2200682, 2302028]
        for number in (2200623, 2200681):
            with self.assertRaisesRegex(ValueError, 'shadow Java'):
                icons.check_range(number, 0, [legacy(2302028)], [], thresholds)
        self.assertEqual(2200681, icons.check_range(2200623, 0, [legacy(2200681)], [], thresholds))

    def test_check_competition_in_both_directions(self):
        external = [{'type': 'definition', 'predicate': [
            dict(type='range_dispatch', property='custom_model_data', index=0, scale=1, threshold=15)]}]
        with self.assertRaisesRegex(ValueError, 'Priority'):
            icons.check_range(12, 10, [], external, [12, 15])
        with self.assertRaisesRegex(ValueError, 'Priority'):
            icons.check_range(16, 0, [legacy(14, 10), legacy(20, 10)], external, [16, 20])
        self.assertEqual(20, icons.check_range(16, 10, [legacy(20, 10)], external, [16, 20]))
        with self.assertRaisesRegex(ValueError, 'occupied'):
            icons.check_range(15, 0, [legacy(20)], external, [15, 20])

    def test_first_frame_match_is_insufficient(self):
        first, second = b'\xff' * 1024, b'\x80' * 1024
        source = ('original', 'item/generated', {'frametime': 2}, first + second)
        for timing, strip in [(2, first + first), (1, first + second)]:
            with self.assertRaisesRegex(ValueError, 'Different Java'):
                icons.verify_art(source, ('donor', source[1], {'frametime': timing}, strip), first)
        for wrong in (second, bytes(1024)):
            with self.assertRaisesRegex(ValueError, 'Wrong Bedrock'):
                icons.verify_art(source, source, wrong)
        icons.verify_art(source, source, first)

    @unittest.skipUnless(os.environ.get('SFL_CUBE_SET'), 'Supply the three #760 review archives')
    def test_preserve_existing_definitions_and_all_other_runtime_files(self):
        stage, gate, base = icons.stage, icons.gate, icons.base
        root = Path(os.environ['SFL_CUBE_SET'])
        with tempfile.TemporaryDirectory() as tmp:
            out = Path(tmp) / 'review'
            report = icons.build(root, out)
            self.assertEqual(2607, report['slimefun_geyser_mappings'])
            self.assertEqual(2274, report['bedrock_numeric_coverage']['assigned_slimefun_ids_with_mapped_number'])
            for key in ('java', 'models'):
                self.assertEqual(icons.PINS[key], gate.sha((out / gate.NAMES[key]).read_bytes()))
            old = base.members((root / gate.NAMES['geyser']).read_bytes())
            new = base.members((out / gate.NAMES['geyser']).read_bytes())
            self.assertEqual(old.keys(), new.keys())
            self.assertEqual({stage.DEFINITIONS, stage.COVERAGE, stage.MERGED, base.PROVENANCE, 'README.txt'},
                             {name for name in old if old[name] != new[name]})
            before = gate.unique_json(old[stage.DEFINITIONS])
            after = gate.unique_json(new[stage.DEFINITIONS])
            for carrier, number, other, priority in icons.CASES.values():
                added = after['items']['minecraft:' + carrier].pop()
                self.assertEqual((number, priority, f'sfl_legacy.{carrier}_{other}'),
                                 (added['custom_model_data'], added.get('priority', 0), added['bedrock_options']['icon']))
            self.assertEqual(before, after)
            manifest = gate.unique_json((out / 'proposed-pack-set.json').read_bytes())
            self.assertEqual('STAGING', manifest['status'])
            with self.assertRaisesRegex(ValueError, 'not qualified'):
                gate.metadata.approved_source(manifest, gate.NAMES, gate.REVIEW, gate.LEGACY_GEYSER)


if __name__ == '__main__':
    unittest.main()
