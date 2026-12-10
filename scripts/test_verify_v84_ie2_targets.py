"""Synthetic Java model-target resolution controls."""
import io
import json
import unittest
import zipfile

try:
    from . import verify_v84_ie2_targets as gate
except ImportError:
    import verify_v84_ie2_targets as gate

ROOT = 'assets/infinityexpansion2/'
SELECTOR = 'assets/minecraft/items/test.json'
MODEL = ROOT + 'models/item/test.json'
PARENT = ROOT + 'models/item/parent.json'
TEXTURE = ROOT + 'textures/item/texture.png'
OVERLAY = 'sfl_26_1_plus/'
LATER = 'sfl_26_2_plus/'


def fixture():
    return {
        SELECTOR: {'model': {'type': 'minecraft:model', 'model': 'infinityexpansion2:item/test'}},
        MODEL: {'parent': 'infinityexpansion2:item/parent', 'textures': {'layer0': '#inherited'}},
        PARENT: {'parent': 'minecraft:item/generated', 'textures': {'inherited': 'infinityexpansion2:item/texture'}},
        TEXTURE: b'placeholder',
    }


def archive(entries):
    raw = io.BytesIO()
    with zipfile.ZipFile(raw, 'w') as output:
        for path, data in entries.items():
            output.writestr(path, data if isinstance(data, bytes) else json.dumps(data))
    return zipfile.ZipFile(raw)


class TargetsTest(unittest.TestCase):
    def test_inherited_base_and_overlay_parent(self):
        entries = fixture()
        entries[OVERLAY + PARENT] = {'textures': {'layer0': 'infinityexpansion2:item/alternate'}}
        entries[OVERLAY + ROOT + 'textures/item/alternate.png'] = b'placeholder'
        with archive(entries) as java:
            gate.verify_targets(java)

    def test_missing_model(self):
        entries = fixture()
        del entries[MODEL]
        with archive(entries) as java, self.assertRaisesRegex(ValueError, 'Missing IE2 model target'):
            gate.verify_targets(java)

    def test_missing_parent(self):
        entries = fixture()
        del entries[PARENT]
        with archive(entries) as java, self.assertRaisesRegex(ValueError, 'Missing IE2 model target'):
            gate.verify_targets(java)

    def test_later_overlay_does_not_rescue_earlier_missing_texture(self):
        entries = fixture()
        entries[OVERLAY + PARENT] = {'textures': {'layer0': 'infinityexpansion2:item/alternate'}}
        entries[LATER + ROOT + 'textures/item/alternate.png'] = b'placeholder'
        with archive(entries) as java, self.assertRaisesRegex(ValueError, 'sfl_26_1_plus/'):
            gate.verify_targets(java)

    def test_cycle(self):
        entries = fixture()
        entries[PARENT] = {'parent': 'infinityexpansion2:item/test'}
        with archive(entries) as java, self.assertRaisesRegex(ValueError, 'Cyclic IE2 model parent'):
            gate.verify_targets(java)

    def test_unrelated_string_does_not_prove_reference(self):
        entries = fixture()
        entries[SELECTOR] = {'comment': 'infinityexpansion2:item/test'}
        with archive(entries) as java, self.assertRaisesRegex(ValueError, 'No IE2 model targets'):
            gate.verify_targets(java)

    def test_unsafe_resource(self):
        entries = fixture()
        entries[SELECTOR] = {'base': 'infinityexpansion2:item/../test'}
        with archive(entries) as java, self.assertRaisesRegex(ValueError, 'Invalid IE2 resource'):
            gate.verify_targets(java)

    def test_later_overlay_special_base(self):
        entries = fixture()
        entries[LATER + SELECTOR] = {'model': {'type': 'minecraft:special', 'base': 'infinityexpansion2:item/test'}}
        with archive(entries) as java:
            gate.verify_targets(java)


if __name__ == '__main__':
    unittest.main()
