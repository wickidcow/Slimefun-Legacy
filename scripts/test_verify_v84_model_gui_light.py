"""Synthetic controls for the GUI-lighting regression; not client evidence."""
import io
import json
import unittest
import zipfile

try:
    from .verify_v84_model_gui_light import verify_model_gui_light
except ImportError:
    from verify_v84_model_gui_light import verify_model_gui_light


BASE = 'assets/infinityexpansion2/models/item/materials/oscillator_frame.json'
LEGACY = 'assets/infinityexpansion2/models/materials/oscillator_frame.json'
OVERLAY = 'sfl_26_2_plus/' + BASE
OTHER = 'assets/slimefun/models/item/example.json'
CORRECT = {'textures': {'layer0': 'infinityexpansion2:item/frame'}, 'gui_light': 'front'}


def check(entries):
    data = io.BytesIO()
    with zipfile.ZipFile(data, 'w') as output:
        for path, value in entries.items():
            output.writestr(path, value if isinstance(value, str) else json.dumps(value))
    with zipfile.ZipFile(data) as archive:
        return verify_model_gui_light(archive)


class ModelGuiLightTests(unittest.TestCase):
    def test_correct_base_legacy_and_overlay(self):
        self.assertEqual(3, check(dict.fromkeys((BASE, LEGACY, OVERLAY), CORRECT)))

    def test_nested_light_rejected_in_each_layer_even_if_top_level_exists(self):
        for path in (BASE, LEGACY, OVERLAY, OTHER):
            with self.subTest(path=path), self.assertRaisesRegex(ValueError, 'gui_light is a texture target'):
                check({path: {'textures': {'layer0': 'test:item/frame', 'gui_light': 'front'},
                              'gui_light': 'front'}})

    def test_oscillator_requires_front_even_without_nested_key(self):
        for value in ({}, {'gui_light': 'side'}):
            with self.subTest(value=value), self.assertRaisesRegex(ValueError, 'requires top-level'):
                check({BASE: value})

    def test_ordinary_model_allows_side_and_ignores_unrelated_documents(self):
        self.assertEqual(1, check({OTHER: {'gui_light': 'side'}, 'audit.json': {'textures': {'gui_light': 'front'}}}))

    def test_bad_top_level_rejected(self):
        with self.assertRaisesRegex(ValueError, 'Invalid top-level'):
            check({OTHER: {'gui_light': 'minecraft:front'}})

    def test_escaped_texture_key_cannot_hide_malformed_light(self):
        with self.assertRaisesRegex(ValueError, 'gui_light is a texture target'):
            check({OTHER: r'{"textures":{"gui_\u006cight":"front"}}'})

    def test_duplicate_keys_cannot_hide_malformed_texture(self):
        with self.assertRaisesRegex(ValueError, 'Duplicate model key'):
            check({OTHER: '{"textures":{"gui_light":"front"},"textures":{},"gui_light":"front"}'})


if __name__ == '__main__':
    unittest.main()
