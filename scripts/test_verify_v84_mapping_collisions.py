import io
import json
import unittest
import zipfile

if __package__:
    from .verify_v84_mapping_collisions import EXTERNAL, MAPPING_DIR, verify_mapping_collisions
else:
    from verify_v84_mapping_collisions import EXTERNAL, MAPPING_DIR, verify_mapping_collisions


def legacy(number=2200001, bedrock='sfl:one'):
    return {'type': 'legacy', 'custom_model_data': number, 'bedrock_identifier': bedrock}


def definition(number=3500001, bedrock='other:one', **kwargs):
    predicate = {'type': 'range_dispatch', 'property': 'custom_model_data',
                 'index': 0, 'scale': 1.0, 'threshold': number}
    predicate.update(kwargs)
    return {'type': 'definition', 'bedrock_identifier': bedrock, 'predicate': [predicate]}


def verify(a, b, carrier='minecraft:stick'):
    raw = io.BytesIO()
    with zipfile.ZipFile(raw, 'w') as z:
        for name, rows in ((MAPPING_DIR + 'legacy.json', a), (EXTERNAL, b)):
            z.writestr(name, json.dumps({'format_version': 2, 'items': {carrier: rows}}))
    with zipfile.ZipFile(raw) as z:
        return verify_mapping_collisions(z)


class MappingCollisionTest(unittest.TestCase):
    def test_valid_and_conditional_external_duplicates(self):
        second = definition(bedrock='other:two')
        second['predicate'].append({'type': 'match'})
        self.assertEqual(verify([legacy()], [definition(), second]),
                         {'legacy_pairs': 1, 'external_definition_rows': 2, 'unique_item_identifiers': 3})

    def test_exact_external_collision(self):
        with self.assertRaisesRegex(ValueError, 'competes'):
            verify([legacy()], [definition(2200001.0)])

    def test_global_identifier_collision(self):
        with self.assertRaisesRegex(ValueError, 'duplicate global'):
            verify([legacy()], [definition(bedrock='sfl:one')])

    def test_duplicate_legacy_pair(self):
        with self.assertRaisesRegex(ValueError, 'Duplicate legacy'):
            verify([legacy(), legacy(bedrock='sfl:two')], [])

    def test_higher_priority_at_a_lower_threshold_shadows_later_items(self):
        lower = dict(legacy(), priority=10)
        higher = legacy(2200002, 'sfl:two')
        with self.assertRaisesRegex(ValueError, 'priority.*minecraft:stick.*2200001.*2200002'):
            verify([higher, lower], [])
        with self.assertRaisesRegex(ValueError, 'priority.*minecraft:stick.*2200001.*3500001'):
            verify([lower], [definition()])
        with self.assertRaisesRegex(ValueError, 'priority.*minecraft:stick.*1800000.*2200001'):
            verify([legacy()], [dict(definition(1800000), priority=10)])

    def test_priorities_can_increase_or_stay_equal_as_thresholds_rise(self):
        low, high = dict(legacy(), priority=10), dict(legacy(2200002, 'sfl:two'), priority=10)
        self.assertEqual(verify([high, low], [definition(1800000)])['legacy_pairs'], 2)

    def test_unknown_legacy_fields_cannot_disable_priority_checks(self):
        for field, value in [('metadata', 'test'), ('predicate', []), ('prioritiy', 10)]:
            lower = {**legacy(), 'priority': 10, field: value}
            with self.subTest(field=field), self.assertRaisesRegex(ValueError, 'Unsupported legacy.*' + field):
                verify([lower, legacy(2200002, 'sfl:two')], [])

    def test_legacy_display_fields_do_not_make_a_selector_conditional(self):
        lower = dict(legacy(), priority=10, display_name='One', bedrock_options={'icon': 'one'})
        with self.assertRaisesRegex(ValueError, 'priority.*2200001.*3500001'):
            verify([lower], [definition()])

    def test_staged_crossbow_conditions_can_share_a_threshold(self):
        rows = []
        for charge in ('arrow', 'rocket'):
            row = dict(definition(1981900, 'other:' + charge), priority=10)
            row['predicate'].append({'type': 'match', 'property': 'charge_type', 'value': charge})
            rows.append(row)
        self.assertEqual(verify([legacy()], rows, 'minecraft:crossbow')['external_definition_rows'], 2)

    def test_conditional_lower_definition_is_not_a_blanket_override(self):
        conditional = dict(definition(1800000), priority=10)
        conditional['predicate'].append({'type': 'match', 'property': 'charge_type', 'value': 'rocket'})
        self.assertEqual(verify([legacy()], [conditional])['legacy_pairs'], 1)
        result = verify([legacy()], [conditional, definition(1800000, 'other:two')])
        self.assertEqual(result['external_definition_rows'], 2)

    def test_priority_conflicts_cross_files_but_not_carriers(self):
        def split(carrier):
            raw = io.BytesIO()
            with zipfile.ZipFile(raw, 'w') as z:
                for name, material, row in (
                        ('a.json', carrier, legacy(2302144, 'sfl:two')),
                        ('b.json', 'minecraft:iron_ingot', dict(legacy(2302058), priority=10))):
                    z.writestr(MAPPING_DIR + name, json.dumps({'format_version': 2, 'items': {material: [row]}}))
            with zipfile.ZipFile(raw) as z:
                return verify_mapping_collisions(z)
        self.assertEqual(split('minecraft:diamond')['legacy_pairs'], 2)
        with self.assertRaisesRegex(ValueError, 'priority.*minecraft:iron_ingot.*2302058.*2302144'):
            split('minecraft:iron_ingot')

    def test_invalid_priority(self):
        for priority in (None, True, 10.5, '10'):
            with self.subTest(priority=priority), self.assertRaisesRegex(ValueError, 'Invalid mapping priority'):
                verify([dict(legacy(), priority=priority)], [])
            with self.subTest(priority=priority), self.assertRaisesRegex(ValueError, 'Invalid mapping priority'):
                verify([], [dict(definition(), priority=priority)])

    def test_invalid_legacy_numbers(self):
        for number in (True, 2200001.0, 0, 2**24, '2200001'):
            with self.subTest(number=number), self.assertRaisesRegex(ValueError, 'Invalid legacy'):
                verify([legacy(number)], [])

    def test_unsupported_external_selector(self):
        for kwargs in ({'scale': 2}, {'index': 1}, {'index': False}, {'threshold': float('nan')},
                       {'threshold': 3500001.5}, {'property': 'damage'}):
            with self.subTest(kwargs=kwargs), self.assertRaisesRegex(ValueError, 'Unsupported external'):
                verify([legacy()], [definition(**kwargs)])


if __name__ == '__main__':
    unittest.main()
