"""Tests for review-only particle changes. No client installation needed."""

import json
import tempfile
import unittest
from pathlib import Path

if __package__:
    from . import repair_v84_particles as repair
else:
    import repair_v84_particles as repair


class ParticleReviewTests(unittest.TestCase):
    def test_inserts_only_alias_preserving_all_other_bytes(self):
        raw = b'{"parent":"x:y","textures" : { "1":"magic:item/wand"}, "display": {"gui": {"scale":[1,1,2]}}}'
        result = repair.alias(raw, '1')
        self.assertEqual(raw, result.replace(b'"particle":"#1",', b''))
        self.assertEqual(json.loads(result)['textures']['particle'], '#1')

    def test_rejects_missing_slot_and_existing_alias(self):
        for raw in (b'{"textures":{}}', b'{"textures":{"x":"magic:x","particle":"#x"}}'):
            with self.assertRaisesRegex(ValueError, 'Missing slot'):
                repair.alias(raw, 'x')

    def test_rejects_conflicting_cube_faces(self):
        slots = dict.fromkeys(['north', 'south', 'east', 'west'], '#side')
        template = {'textures': dict(slots, particle='#side', up='#end', down='#end')}
        faces = dict.fromkeys(slots, 'example:side')
        faces.update(up='example:end', down='example:end')
        self.assertEqual('north', repair.cube_key(template, '#side', faces))
        with self.assertRaisesRegex(ValueError, 'Ambiguous'):
            repair.cube_key(template, '#side', dict(faces, west='example:other'))
        with self.assertRaisesRegex(ValueError, 'Unexpected'):
            repair.cube_key(template, '#front', faces)

    def test_digest_is_checked_before_archive_read(self):
        with tempfile.TemporaryDirectory() as folder:
            path = Path(folder) / 'old.zip'
            path.write_bytes(b'incorrect input')
            with self.assertRaisesRegex(ValueError, 'Unexpected input digest'):
                repair.pinned_zip(path, repair.HISTORICAL)

    def test_spout_requires_matching_faces_and_png_bytes(self):
        old = 'assets/slimetinker/models/materials/spout.json'
        path = old.replace('/models/', '/models/item/')
        faces = {'up': 'brick', 'down': 'brick', 'north': 'spout_front', 'south': 'spout_back',
                 'west': 'spout_back', 'east': 'spout_front'}
        historical = {k: 'slimetinker:materials/' + name for k, name in faces.items()}
        new = {k: 'slimetinker:item/materials/' + name for k, name in faces.items()}
        data = {'author': 'fixture', 'parent': 'minecraft:block/cube', 'textures': new}
        source = {**data, 'textures': dict(historical, particle=historical['north'])}
        prior = {'assets/slimetinker/textures/materials/' + name + '.png': name.encode()
                 for name in faces.values()}
        current = {name.replace('/textures/', '/textures/item/'): image for name, image in prior.items()}

        class Files(dict):
            read = dict.__getitem__

        def check():
            return repair.historical_key(Files(prior, **{old: json.dumps(source)}), Files(current), path, data)

        self.assertEqual(check(), 'north')
        source['textures']['particle'] = historical['south']
        with self.assertRaisesRegex(ValueError, 'Historical particle'):
            check()
        source['textures']['particle'] = historical['north']
        new['west'] = new['east']
        with self.assertRaisesRegex(ValueError, 'face mapping'):
            check()
        new['west'] = new['south']
        current['assets/slimetinker/textures/item/materials/spout_front.png'] = b'changed'
        with self.assertRaisesRegex(ValueError, 'Spout texture changed'):
            check()

    def test_no_unresolved_model_is_in_target_roster(self):
        paths = {'magic:' + p for p in repair.SINGLE} | set(repair.CUBES) | {repair.SPOUT}
        self.assertFalse(paths.intersection(repair.DEFERRED))
        self.assertEqual(len(paths), 21)


if __name__ == '__main__':
    unittest.main()
