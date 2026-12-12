"""Review only. Add particle aliases to existing v84 Java model textures, without touching selectors or images."""
import argparse
import copy
import hashlib
import io
import json
import re
import zipfile
from pathlib import Path

# SFL_RP_Official v4.0.0, asset 619311918. Read for comparison only.
HISTORICAL = '5a70f9fa0fcee4523ec8bbbcc0d8201e1e66c00f180d86e6dde3ab07fda593a3'
SOURCE = 'bf19a092f57776296d294a269ba10b67a36fdf04db2ab949ecdf04e0a3b2465b'
CLIENT = '14299f656b8cd21c26192296a43617c345479f7223e7e58b5383c90e3c459bb3'
# One texture per model, including the variants that inherit it.
SINGLE = (
    'bending/firebending', 'broomsticks/broomstick2', 'mobs/dragon/dragon_base', 'other/sortinghat',
    'sabers/lightsaber_blue', 'sabers/lightsaber_green', 'sabers/lightsaber_orange',
    'sabers/lightsaber_purple', 'sabers/lightsaber_red', 'wands/green_wand', 'wands/moon_wand',
    'wands/staff_magicka', 'wands/staff_survival1', 'wands/staff_survival2',
    'wands/staff_survival_colorable', 'wands/survival_wand2', 'wands/wolf_wand',
)
# Vanilla templates provide a texture role for these exact six-face arrangements.
CUBES = {
    'infinityexpansion:item/machines/infinity_workbench': ('cube_column', '#side'),
    'slimetinker:item/materials/seared_tank': ('cube_column', '#side'),
    'slimetinker:item/materials/smeltery_controller': ('orientable_with_bottom', '#front'),
}
SPOUT = 'slimetinker:item/materials/spout'
DEFERRED = ['magic:other/nothing', 'magic:wands/staff_wolf', 'magic:wands/wandb']


def require(ok, reason):
    if not ok:
        raise ValueError(reason)


def checksum(path):
    return hashlib.sha256(path.read_bytes()).hexdigest()


def alias(raw, key):
    """Change just the new particle member, including a comma. Check the parsed result."""
    model = json.loads(raw)
    textures = model['textures']
    require('particle' not in textures and key in textures, 'Missing slot or existing particle')
    value = '#' + key
    fixed, count = re.subn(rb'("textures"\s*:\s*\{)', rb'\g<1>"particle":"' + value.encode() + b'",', raw)
    textures['particle'] = value
    require(count == 1 and json.loads(fixed) == model, 'Unexpected model mutation')
    return fixed


def cube_key(template, role, faces):
    """Use the vanilla particle alias only when its face layout maps consistently."""
    require(template['textures']['particle'] == role, 'Unexpected vanilla particle role')
    slots = {}
    for face in ('north', 'east', 'south', 'west', 'up', 'down'):
        var = template['textures'][face]
        require(slots.setdefault(var, faces[face]) == faces[face], 'Ambiguous face layout')
    require(template['textures']['north'] == role and slots[role] == faces['north'], 'Ambiguous reference')
    return 'north'


def pinned_zip(path, digest):
    content = path.read_bytes()
    require(hashlib.sha256(content).hexdigest() == digest, 'Unexpected input digest: ' + path.name)
    return zipfile.ZipFile(io.BytesIO(content))


def historical_key(prior, current, path, data):
    """Prove the particle slot from the previous pack. Never copy historical artwork."""
    original = path.replace('/models/item/', '/models/')
    old = json.loads(prior.read(original))
    require(old['author'] == data['author'] and old['parent'].removeprefix('minecraft:') ==
            data['parent'].removeprefix('minecraft:') == 'block/cube', 'Cube identity changed')
    faces = old['textures'].copy()
    particle = faces.pop('particle')
    require(particle == faces['north'], 'Historical particle differs from north')
    require(set(faces) == {'north', 'south', 'west', 'east', 'up', 'down'}
            and {side: name.replace(':', ':item/') for side, name in faces.items()} == data['textures'],
            'Historical face mapping differs')
    if path.endswith('/spout.json'):
        # Both older aliases and newer files must agree on front, back and brick.
        require(particle == 'slimetinker:materials/spout_front', 'Wrong spout particle')
        for name in sorted(set(faces.values())):
            before = 'assets/' + name.replace(':', '/textures/') + '.png'
            after = before.replace('/textures/', '/textures/item/')
            require(prior.read(before) == current.read(after), 'Spout texture changed: ' + name)
    return 'north'


def build(source, client, historical, output):
    planned = {'magic:' + path: None for path in SINGLE} | CUBES
    planned[SPOUT] = None
    changes = {}
    with (pinned_zip(source, SOURCE) as java, pinned_zip(client, CLIENT) as vanilla,
          pinned_zip(historical, HISTORICAL) as prior):
        names = java.namelist()
        require(len(set(names)) == len(names) and java.testzip() is None, 'Invalid Java ZIP')
        for model, cube in planned.items():
            path = 'assets/' + model.replace(':', '/models/') + '.json'
            raw = java.read(path)
            data = json.loads(raw)
            textures = data['textures']
            if model == SPOUT:
                key = historical_key(prior, java, path, data)
            elif cube is None:
                require(len(textures) == 1, 'Ambiguous texture: ' + model)
                key = next(iter(textures))
            else:
                name, role = cube
                template = json.loads(vanilla.read('assets/minecraft/models/block/' + name + '.json'))
                require(data['parent'].removeprefix('minecraft:') == 'block/cube', 'Unexpected cube parent')
                key = cube_key(template, role, textures)
                require(key == historical_key(prior, java, path, data), 'Cube particle evidence disagrees')
            texture = 'assets/' + textures[key].replace(':', '/textures/') + '.png'
            require(texture in names or texture in vanilla.namelist(), 'Missing texture: ' + texture)
            changes[path] = alias(raw, key)
        output.mkdir(parents=True, exist_ok=False)
        candidate = output / 'SlimefunLegacyRPv2.zip'
        with zipfile.ZipFile(candidate, 'x') as target:
            target.comment = java.comment
            for entry in java.infolist():
                target.writestr(copy.copy(entry), changes.get(entry.filename, java.read(entry)))
        with zipfile.ZipFile(candidate) as after:
            require(after.namelist() == names and after.testzip() is None, 'Output ZIP layout mismatch')
            for name in names:
                require(after.read(name) == changes.get(name, java.read(name)), 'Unexpected change: ' + name)
    result = {'status': 'REVIEW ONLY', 'source_sha256': SOURCE, 'client_sha256': CLIENT,
              'historical_sha256': HISTORICAL, 'java_sha256': checksum(candidate), 'size': candidate.stat().st_size,
              'added_particle_slots': {name: json.loads(raw)['textures']['particle']
                                       for name, raw in sorted(changes.items())},
              'deferred': DEFERRED}
    (output / 'particle-review.json').write_text(json.dumps(result, indent=2, sort_keys=True) + '\n')
    print(result['java_sha256'], candidate)


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    for opt in ('source', 'client', 'historical', 'output'):
        parser.add_argument('--' + opt, type=Path, required=True)
    args = parser.parse_args()
    build(args.source, args.client, args.historical, args.output)
