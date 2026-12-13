"""Synthetic checks for the pinned Java-only repair. No client JAR needed."""

import io
import json
import unittest
import zipfile

if __package__:
    from . import repair_v84_java_fallbacks as repair
else:
    import repair_v84_java_fallbacks as repair


class FallbackTest(unittest.TestCase):
    def test_wrong_inputs_rejected_before_opening_archives(self):
        with self.assertRaisesRegex(ValueError, 'input bytes'):
            repair.review(b'wrong', b'wrong', b'wrong', None)

    def test_preserve_player_renderer_transform_and_custom_models(self):
        for extra in ({}, {'transformation': {'translation': [0.5, 0, 0.5]}}):
            vanilla = {'type': 'minecraft:special', 'base': 'minecraft:item/template_skull',
                       'model': {'type': 'minecraft:player_head'}, **extra}
            custom = {'model': 'hotbarpets:item/legacy_additions/hotbar_pet_pig'}
            entries = [{'threshold': i, 'model': dict(vanilla, base=base)}
                       for i, base in enumerate(['item/player_head'] * 31 + ['minecraft:item/player_head'] * 2)]
            original = {'fallback': vanilla, 'entries': entries + [{'threshold': 42, 'model': custom}]}
            with self.assertRaisesRegex(ValueError, 'reset'):
                repair.verify_resets(original, vanilla, 33, 'player_head')
            raw = repair.repair_head(json.dumps(original).encode())
            fixed = json.loads(raw)
            repair.verify_resets(fixed, vanilla, 33, 'player_head')
            self.assertEqual(fixed['entries'][-1], original['entries'][-1])
            with self.assertRaisesRegex(ValueError, 'reset count'):
                repair.repair_head(raw)
            fixed['entries'][0]['model']['model'] = {'type': 'minecraft:head'}
            with self.assertRaisesRegex(ValueError, 'reset'):
                repair.verify_resets(fixed, vanilla, 33, 'player_head')

    def test_copper_trim_only_rewrites_vanilla_location(self):
        item = 'minecraft:item/trims/copper_chestplate_diamond_trim'
        other = ['extra_gear:item/armor/copper/trims/copper_chestplate_diamond_trim',
                 'infinityexpansion2:item/mob_simulation/bee_data_card']
        raw = json.dumps([item] * 1023 + other).encode()
        self.assertEqual(json.loads(repair.repair_copper(raw)),
                         [item.replace('/trims/', '/')] * 1023 + other)
        with self.assertRaisesRegex(ValueError, 'trim count'):
            repair.repair_copper(json.dumps([item] * 1022).encode())

    def test_effective_selector_inherits_earlier_layer(self):
        head = repair.HEAD
        meta = {'overlays': {'entries': [{'directory': 'a', 'min_format': 84, 'max_format': 9999},
                                         {'directory': 'b', 'min_format': 88, 'max_format': 9999}]}}
        archive = io.BytesIO()
        with zipfile.ZipFile(archive, 'w') as z:
            z.writestr('pack.mcmeta', json.dumps(meta))
            for name in (head, 'a/' + head, repair.COPPER, 'b/' + repair.COPPER):
                z.writestr(name, '{}')
        with zipfile.ZipFile(archive) as z:
            self.assertEqual(repair.effective_paths(z, 75)[head], head)
            self.assertEqual(repair.effective_paths(z, 84)[repair.COPPER], repair.COPPER)
            self.assertEqual(repair.effective_paths(z, 104)[head], 'a/' + head)
            self.assertEqual(repair.effective_paths(z, 104)[repair.COPPER], 'b/' + repair.COPPER)

    def test_resolve_model_and_base_but_not_renderer_type(self):
        selector = {'fallback': {'base': 'item/player_head', 'model': {'type': 'minecraft:player_head'}},
                    'entries': [{'model': {'model': 'hotbarpets:item/legacy_additions/hotbar_pet_pig'}}]}
        self.assertEqual(list(repair.model_paths(selector)),
                         ['assets/minecraft/models/item/player_head.json',
                          'assets/hotbarpets/models/item/legacy_additions/hotbar_pet_pig.json'])


if __name__ == '__main__':
    unittest.main()
