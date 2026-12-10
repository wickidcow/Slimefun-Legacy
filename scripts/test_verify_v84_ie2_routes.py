"""Synthetic route controls; not native or actual-pack evidence."""
import io
import json
import unittest
from unittest.mock import patch
import zipfile

try:
    from . import verify_v84_ie2_routes as gate
except ImportError:
    import verify_v84_ie2_routes as gate


def selector(number):
    return json.dumps({'type': 'minecraft:range_dispatch', 'property': 'minecraft:custom_model_data',
                       'entries': [{'threshold': number, 'model': {'model': 'infinityexpansion2:item/test'}}]})


def archive(entries):
    raw = io.BytesIO()
    with zipfile.ZipFile(raw, 'w') as output:
        for name, value in entries.items():
            output.writestr(name, value)
    return zipfile.ZipFile(raw)


class RoutesTest(unittest.TestCase):
    def test_overlay_only_selector_and_inheritance(self):
        with archive({'assets/minecraft/items/a.json': selector(1),
                      'sfl_26_1_plus/assets/minecraft/items/b.json': selector(2),
                      'sfl_26_2_plus/assets/minecraft/items/a.json': selector(3)}) as java:
            self.assertEqual([('', {('minecraft:a', 1)}),
                              ('sfl_26_1_plus/', {('minecraft:a', 1), ('minecraft:b', 2)}),
                              ('sfl_26_2_plus/', {('minecraft:a', 3), ('minecraft:b', 2)})],
                             list(gate.layer_pairs(java, {1, 2, 3})))

    def test_overlay_only_extra_pair_changes_pinned_inventory(self):
        entries = {f'assets/minecraft/items/c{i}.json': selector(1) for i in range(458)}
        entries['sfl_26_2_plus/assets/minecraft/items/extra.json'] = selector(1)
        with archive(entries) as java:
            base = next(gate.layer_pairs(java, {1}))[1]
            rows = sorted((carrier, number, 'IE_TEST') for carrier, number in base)
            digest = gate.hashlib.sha256(json.dumps(rows, separators=(',', ':')).encode()).hexdigest()
            with patch.object(gate, 'ROUTE_DIGEST', digest):
                with self.assertRaisesRegex(ValueError, 'changed in sfl_26_2_plus/'):
                    gate.route_inventory(java, {1: 'IE_TEST'})

    def test_identity_swap_or_unrepresented_id_refused_with_unchanged_pairs(self):
        fox, horse = 'IE_MOB_DATA_CARD_FOX', 'IE_MOB_DATA_CARD_SKELETON_HORSE'
        ids = {2303076: fox, 2303110: horse}
        rows = [('minecraft:c' + str(i), number, name)
                for number, name in ids.items() for i in range(229)]
        digest = gate.hashlib.sha256(json.dumps(sorted(rows), separators=(',', ':')).encode()).hexdigest()
        pairs = {(carrier, number) for carrier, number, _ in rows}
        with patch.object(gate, 'layer_pairs', return_value=[('', pairs)]), \
                patch.object(gate, 'ROUTE_DIGEST', digest):
            self.assertEqual(pairs, gate.route_inventory(None, ids))
            self.assertEqual(pairs, gate.route_inventory(None, dict(reversed(list(ids.items())))))
            for changed in ({2303076: horse, 2303110: fox}, {**ids, 2303112: 'IE_UNUSED'}):
                with self.subTest(changed=changed), self.assertRaisesRegex(ValueError, 'changed in base'):
                    gate.route_inventory(None, changed)

    def test_duplicate_json_rejected(self):
        with archive({'assets/minecraft/items/a.json': '{"model": {}, "model": {}}'}) as java:
            with self.assertRaisesRegex(ValueError, 'Duplicate JSON key'):
                list(gate.layer_pairs(java, {1}))

    def test_canonical_ids_and_historical_alias(self):
        models = {f'IE_TEST_{i}': i + 1 for i in range(179)}
        models['IE_INFINITY_SWORD'] = 2302210
        self.assertEqual('IE_INFINITY_SWORD', gate.canonical_ids(models)[2305143])
        for replacement in (1, True, 0, 2305143, 2302211):
            with self.subTest(replacement=replacement):
                with self.assertRaises(ValueError):
                    gate.canonical_ids(dict(models, IE_INFINITY_SWORD=replacement))

    def test_missing_exact_carrier_not_satisfied_by_same_number(self):
        expected = {('minecraft:a', 1), ('minecraft:b', 1)}
        with self.assertRaisesRegex(ValueError, 'Missing IE2 Bedrock carrier/model pair'):
            gate.require_bedrock_pairs(expected, {('minecraft:a', 1), ('minecraft:c', 1)})
        gate.require_bedrock_pairs(expected, expected | {('minecraft:c', 1)})

    def test_non_reference_namespace_does_not_count_as_exact_route(self):
        node = json.loads(selector(1))
        node['entries'][0]['model'] = {'comment': 'infinityexpansion2:item/test'}
        self.assertEqual([], list(gate.exact_routes(node, {1})))

    def test_current_gate_calls_all_checks(self):
        with patch.object(gate, 'canonical_ids', return_value={1: 'IE_TEST'}) as ids, \
                patch.object(gate, 'route_inventory', return_value={('minecraft:a', 1)}) as routes, \
                patch.object(gate.targets, 'verify_targets') as targets:
            self.assertEqual(1, gate.verify_current_pairs('java', 'map', {('minecraft:a', 1)}))
            ids.assert_called_once_with('map')
            routes.assert_called_once_with('java', {1: 'IE_TEST'})
            targets.assert_called_once_with('java')
            with self.assertRaisesRegex(ValueError, 'Missing IE2 Bedrock'):
                gate.verify_current_pairs('java', 'map', {('minecraft:b', 1)})


if __name__ == '__main__':
    unittest.main()
