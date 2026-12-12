"""Negative controls for exact IE2 route ambiguity and cross-family collisions."""
import io
import json
import unittest
import zipfile

try:
    from . import verify_v84_ie2_routes as gate
except ImportError:
    import verify_v84_ie2_routes as gate


def selector(*models):
    return {'type': 'minecraft:range_dispatch', 'property': 'minecraft:custom_model_data',
            'entries': [{'threshold': number, 'model': {'model': model}} for number, model in models]}


def archive(entries):
    raw = io.BytesIO()
    with zipfile.ZipFile(raw, 'w') as output:
        for name, value in entries.items():
            output.writestr(name, json.dumps(value))
    return zipfile.ZipFile(raw)


class AmbiguityTest(unittest.TestCase):
    def test_repeated_identical_entry_rejected(self):
        entry = (1, 'infinityexpansion2:item/test')
        with self.assertRaisesRegex(ValueError, 'Ambiguous IE2'):
            list(gate.exact_routes(selector(entry, entry), {1}))

    def test_competing_non_ie2_entry_rejected(self):
        for namespace in ('minecraft', 'supreme'):
            with self.subTest(namespace=namespace):
                node = selector((1, 'infinityexpansion2:item/test'), (1, namespace + ':item/test'))
                with self.assertRaisesRegex(ValueError, 'Ambiguous IE2'):
                    list(gate.exact_routes(node, {1}))

    def test_competing_nested_selector_rejected_in_overlay(self):
        base = selector((1, 'infinityexpansion2:item/test'))
        nested = {'type': 'minecraft:composite', 'models': [base, selector((1, 'minecraft:item/test'))]}
        with archive({'assets/minecraft/items/a.json': base,
                      'sfl_26_2_plus/assets/minecraft/items/a.json': nested}) as java:
            layers = gate.layer_pairs(java, {1})
            self.assertEqual(('', {('minecraft:a', 1)}), next(layers))
            self.assertEqual(('sfl_26_1_plus/', {('minecraft:a', 1)}), next(layers))
            with self.assertRaisesRegex(ValueError, 'Ambiguous IE2'):
                next(layers)

    def test_distinct_thresholds_and_carriers_remain_valid(self):
        a = selector((1, 'infinityexpansion2:item/test'), (2, 'minecraft:item/test'))
        b = selector((1, 'infinityexpansion2:item/test'))
        with archive({'assets/minecraft/items/a.json': a, 'assets/minecraft/items/b.json': b}) as java:
            for _, pairs in gate.layer_pairs(java, {1, 2}):
                self.assertEqual({('minecraft:a', 1), ('minecraft:b', 1)}, pairs)

    def test_cross_family_assignment_and_historical_alias_rejected(self):
        models = {f'IE_TEST_{i}': i + 1 for i in range(179)}
        models['IE_INFINITY_SWORD'] = 2302210
        for number in (1, 2302210, 2305143):
            with self.subTest(number=number):
                with self.assertRaisesRegex(ValueError, 'outside its canonical ID'):
                    gate.canonical_ids(dict(models, OTHER_ADDON_ITEM=number))
        self.assertEqual(181, len(gate.canonical_ids(dict(models, OTHER_ADDON_ITEM=900))))


if __name__ == '__main__':
    unittest.main()
