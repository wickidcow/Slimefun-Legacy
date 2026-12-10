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


def verify(a, b):
    raw = io.BytesIO()
    with zipfile.ZipFile(raw, 'w') as z:
        for name, rows in ((MAPPING_DIR + 'legacy.json', a), (EXTERNAL, b)):
            z.writestr(name, json.dumps({'format_version': 2, 'items': {'minecraft:stick': rows}}))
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
