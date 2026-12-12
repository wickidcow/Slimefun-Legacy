"""Reject nested GUI-light keys even in unreferenced models and overlays."""
import io
import json
import unittest
import zipfile

try:
    from . import verify_v84_ie2_targets as gate
except ImportError:
    import verify_v84_ie2_targets as gate


class GuiLightTest(unittest.TestCase):
    def check(self, path, model):
        raw = io.BytesIO()
        with zipfile.ZipFile(raw, 'w') as output:
            output.writestr(path, json.dumps(model))
        with zipfile.ZipFile(raw) as java:
            gate.verify_gui_light(java)

    def test_top_level_metadata_allowed(self):
        self.check('assets/infinityexpansion2/models/item/frame.json',
                   {'gui_light': 'front', 'textures': {'layer0': 'example:frame'}})

    def test_nested_metadata_rejected(self):
        for layer in ('', 'sfl_26_1_plus/', 'sfl_26_2_plus/'):
            for namespace in ('infinityexpansion2', 'other'):
                for value in ('front', 'minecraft:front', None):
                    with self.subTest(layer=layer, namespace=namespace, value=value):
                        with self.assertRaisesRegex(ValueError, 'GUI light nested inside textures'):
                            self.check(layer + 'assets/' + namespace + '/models/item/frame.json',
                                       {'textures': {'gui_light': value}})

    def test_unrelated_json_not_a_model(self):
        self.check('assets/example/items/frame.json', {'textures': {'gui_light': 'front'}})


if __name__ == '__main__':
    unittest.main()
