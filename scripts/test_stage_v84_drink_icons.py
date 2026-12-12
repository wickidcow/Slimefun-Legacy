"""Regression checks plus optional replay against the unmodified #760 ZIP set."""
import csv
import io
import json
import os
from pathlib import Path
import tempfile
import unittest
import zipfile

if __package__:
    from . import stage_v84_drink_icons as stage
else:
    import stage_v84_drink_icons as stage


def raw_zip(files):
    raw = io.BytesIO()
    with zipfile.ZipFile(raw, 'w') as archive:
        for key, data in files.items():
            archive.writestr(key, data)
    return raw.getvalue()


def fixture(number, **kwargs):
    return {'type': 'legacy', 'custom_model_data': number, **kwargs}


def mappings(*sets):
    return {f'Geyser-Spigot/custom_mappings/{i}.json': stage.encode({'items': {stage.POTION: rows}})
            for i, rows in enumerate(sets)}


class DrinkGuardTest(unittest.TestCase):
    def test_output_guard_and_exact_source_checks(self):
        with tempfile.TemporaryDirectory() as root:
            source = Path(root)
            with self.assertRaisesRegex(ValueError, 'Output already exists'):
                stage.build(source, source)
            (source / stage.gate.NAMES['java']).write_bytes(b'wrong')
            with self.assertRaisesRegex(ValueError, 'Unexpected input'):
                stage.build(source, source / 'out')
            self.assertFalse((source / 'out').exists())

    def test_existing_name_cannot_be_reused(self):
        raw = raw_zip({'a': b'old'})
        for changed, added, removed in [({}, {'a': b'new'}, ()), ({'b': b'new'}, {}, ()),
                                        ({'a': b'new'}, {}, ('a',)), ({}, {}, ('wrong',))]:
            with self.subTest(removed=removed), self.assertRaisesRegex(ValueError, 'member change'):
                stage.repack(raw, changed, added, removed)

    def test_deterministic_additions_preserve_unrelated_bytes(self):
        raw = raw_zip({'a': b'old', 'b': b'kept'})
        first = stage.repack(raw, {}, {'d': b'data', 'c': b'new'}, {'a'})
        self.assertEqual(first, stage.repack(raw, {}, {'c': b'new', 'd': b'data'}, {'a'}))
        self.assertEqual(stage.base.members(first), {'b': b'kept', 'c': b'new', 'd': b'data'})

    def test_cross_file_collision(self):
        with self.assertRaisesRegex(ValueError, 'Duplicate potion'):
            stage.potion_rows(mappings([fixture(2200316)], [fixture(2200316)]))

    def test_no_special_potion_rule(self):
        for row in [fixture(2200316, priority=10), fixture(2200316, type='definition')]:
            with self.subTest(row=row), self.assertRaisesRegex(ValueError, 'Competing potion'):
                stage.potion_rows(mappings([row]))


@unittest.skipUnless(os.getenv('SFL_V84_DRINK_REVIEW'), 'Supply the original three #760 archives')
class DrinkReplayTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.source = Path(os.environ['SFL_V84_DRINK_REVIEW'])
        temp = tempfile.TemporaryDirectory()
        cls.addClassCleanup(temp.cleanup)
        cls.out = Path(temp.name) / 'generated'
        cls.report = stage.build(cls.source, cls.out)
        cls.new = stage.base.members((cls.out / stage.gate.NAMES['geyser']).read_bytes())
        cls.old = stage.base.members((cls.source / stage.gate.NAMES['geyser']).read_bytes())
        cls.before = stage.base.members(cls.old[stage.prior.PRIMARY])
        cls.after = stage.base.members(cls.new[stage.PRIMARY])

    def test_stage_only(self):
        manifest = json.loads((self.out / 'proposed-pack-set.json').read_bytes())
        self.assertEqual(manifest['status'], 'STAGING')
        self.assertIsNone(manifest['official_source'])
        self.assertIsNone(manifest['geyser_member_review'])
        self.assertEqual(manifest['review_evidence'], {})
        self.assertEqual(self.report['ie2_exact_pairs_per_layer'], 458)
        for key in ['java', 'models']:
            name = stage.gate.NAMES[key]
            self.assertEqual((self.out / name).read_bytes(), (self.source / name).read_bytes())

    def test_only_selected_members_changed(self):
        self.assertEqual(self.old.keys() - self.new.keys(), {stage.prior.PRIMARY})
        self.assertEqual(self.new.keys() - self.old.keys(), {stage.PRIMARY})
        self.assertEqual({p for p in self.old.keys() & self.new.keys() if self.old[p] != self.new[p]},
                         {'README.txt', stage.DEFINITIONS, stage.MERGED, stage.COVERAGE, stage.base.PROVENANCE})
        self.assertEqual(self.before.keys() - self.after.keys(), set())
        self.assertEqual({p for p in self.before if self.before[p] != self.after[p]}, {'manifest.json', stage.ATLAS})
        self.assertEqual(self.after.keys() - self.before.keys(),
                         {f'textures/items/sfl_legacy/potion_{n}.png' for n in stage.NUMBERS})
        self.assertNotIn(b'install only 1.0.9', self.new['README.txt'])
        self.assertNotIn(b'SlimefunBedrockRP_1.0.9.mcpack', self.new['README.txt'])

    def test_operator_notes_match_the_actual_files_and_counts(self):
        text = self.new['README.txt'].decode()
        for value in [stage.PRIMARY, stage.DEFINITIONS]:
            self.assertIn(value.removeprefix('Geyser-Spigot/'), text)
            self.assertIn(value, self.new)
        for required in ('TEST ONLY', 'UUIDs', 'only one Slimefun pack', '2,607', '2,274', '322 numbers',
                         '2200316 through 2200829', 'ROLLBACK', 'Pandicka and Efina', 'AUDIT/SOURCE-CREDITS.json'):
            self.assertIn(required, text)
        self.assertNotIn('All mcpack bytes', text)
        self.assertNotIn('1.0.9.mcpack', text)

    def test_version_and_uuids(self):
        old, new = [json.loads(contents['manifest.json']) for contents in (self.before, self.after)]
        for entry in [old['header'], *old['modules']]:
            entry['version'] = [1, 0, 10]
        old['header']['description'] = new['header']['description']
        self.assertEqual(old, new)

    def test_existing_mappings_and_lower_bound_behavior(self):
        original, updated = [json.loads(files[stage.DEFINITIONS]) for files in (self.old, self.new)]
        extra = updated['items'][stage.POTION][-6:]
        self.assertEqual([r['custom_model_data'] for r in extra], list(stage.NUMBERS))
        del updated['items'][stage.POTION][-6:]
        self.assertEqual(original, updated)
        initial, current = map(stage.potion_rows, (self.old, self.new))
        self.assertEqual((len(initial), len(current)), (49, 55))
        for value in initial:
            self.assertEqual(initial[value], current[value])

        def select(items, value):
            return max((i for i in items if i <= value), default=None)

        for number in stage.NUMBERS:
            self.assertEqual(select(initial, number), 2200289)
            self.assertEqual(select(current, number), number)
        for control in [0, 2200289, 2200315, 2200830, 2200831, *initial]:
            self.assertEqual(select(current, control), select(initial, control))
        self.assertEqual(select(current, 2200320), 2200319)
        self.assertEqual(select(current, 2200829), 2200550)

    def test_exact_icon_paths_art_and_attribution(self):
        old, new = [json.loads(contents[stage.ATLAS]) for contents in (self.before, self.after)]
        rows = stage.potion_rows(self.new)
        audit = json.loads(self.new[stage.base.PROVENANCE])['drink_inventory_review']
        self.assertEqual(audit['source_archives_sha256'], stage.PINS)
        self.assertEqual(audit['parent_mcpack_sha256'], stage.gate.sha(self.old[stage.prior.PRIMARY]))
        self.assertEqual(len(audit['rows']), 6)
        with zipfile.ZipFile(self.source / stage.gate.NAMES['java']) as java:
            for row in audit['rows']:
                number = row['number']
                self.assertEqual(row['item'], stage.NUMBERS[number])
                self.assertEqual(row['author'], 'Efina' if number == 2200550 else 'Pandicka')
                item = rows[number]
                self.assertEqual(item['bedrock_identifier'], f'sfl_legacy:potion_{number}')
                key = item['bedrock_options']['icon']
                self.assertEqual(key, f'sfl_legacy.potion_{number}')
                texture = new['texture_data'].pop(key)['textures'] + '.png'
                self.assertEqual(texture, row['target'])
                self.assertEqual(self.after[texture], java.read(row['source']))
                self.assertEqual(stage.gate.sha(self.after[texture]), row['sha256'])
        self.assertEqual(old, new)

    def test_csv_differences(self):
        before, after = [list(csv.reader(io.StringIO(x[stage.COVERAGE].decode()))) for x in (self.old, self.new)]
        self.assertEqual(len(before), len(after))
        updates = [n for o, n in zip(before, after) if n != o]
        self.assertEqual(len(updates), 6)
        self.assertEqual({r[0] for r in updates}, set(stage.NUMBERS.values()))
        self.assertTrue(self.new[stage.MERGED].startswith(self.old[stage.MERGED]))
        rows = list(csv.reader(io.StringIO(self.new[stage.MERGED][len(self.old[stage.MERGED]):].decode())))
        self.assertEqual([int(r[1]) for r in rows], list(stage.NUMBERS))

    def test_reject_swapped_art(self):
        java = (self.source / stage.gate.NAMES['java']).read_bytes()
        models = stage.base.members((self.source / stage.gate.NAMES['models']).read_bytes())
        verified = stage.review_drinks(java, stage.gate.parse_map(models[stage.gate.MAP_NAME]))
        verified[2200316] = (verified[2200316][0], verified[2200317][1])
        with self.assertRaisesRegex(ValueError, 'Icon identity'):
            stage.extend((self.source / stage.gate.NAMES['geyser']).read_bytes(), verified)


if __name__ == '__main__':
    unittest.main()
