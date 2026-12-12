#!/usr/bin/env python3
"""Build a review-only Java pack and model companion. Never promote or install."""

import argparse
from collections import Counter
import io
import json
from pathlib import Path
import re
import zipfile

if __package__:
    from . import reconcile_v84_companion_metadata as companion
    from . import verify_v84_pack_set as packs
else:
    import reconcile_v84_companion_metadata as companion
    import verify_v84_pack_set as packs

require = packs.require
sha = packs.sha
JAVA = '144f4d5dabc9fa86803cf7b1cd01a8375d1db89bfb94cf2b459ecef61b90de81'
MODELS = 'd6b7d921ad42a03990b7a1adfe09ca248e43a0505388b32c02b7178b52af1d84'
MAP = '78648fa6e35e4aa02e93d2eaf90179c2649975b08f13324abade4510a54bb30f'
# Local, unmodified Mojang client JARs. No client bytes are packaged or executed.
CLIENTS = {
    '1.21.11': '1473c9489ac50fda3c435049a76a70d61a10b8610db27f5ba9d8756b686cd3bd',
    '26.1': 'bc6194c61566b587f196090d730698f2191170f7580adb143e4ff839939d3840',
    '26.1.2': 'b1b3158572666445eff01e82fad8c7de2e4953db6d354f311730d77a8359d0b0',
    '26.2': '40896ee9f1e2bec3c934daac7e93d41e9e3d9c2f8ae0ca366d52ffbfd1afa290',
    '26.3': '4508d006323f24fa02876310c192d739af56516eb259000ac50f0909a68c9a2d',
    '26.4': '14299f656b8cd21c26192296a43617c345479f7223e7e58b5383c90e3c459bb3',
}
ITEM = 'assets/minecraft/items/'
HEAD = ITEM + 'player_head.json'
COPPER = ITEM + 'copper_chestplate.json'
HEAD_LAYERS = (HEAD, 'sfl_26_1_plus/' + HEAD)


def repair_head(raw):
    # Preserve each layer's renderer and full transform. Only its base is wrong.
    for invalid, count in ((b'"item/player_head"', 31), (b'"minecraft:item/player_head"', 2)):
        require(raw.count(invalid) == count, 'Unexpected player-head reset count')
        raw = raw.replace(invalid, b'"minecraft:item/template_skull"')
    return raw


def repair_copper(raw):
    before = b'"minecraft:item/trims/copper_chestplate_'
    require(raw.count(before) == 93 * 11, 'Unexpected copper trim count')
    return raw.replace(before, b'"minecraft:item/copper_chestplate_')


def effective_paths(archive, major):
    # This migration is restricted to one pinned pack with integral overlay bounds.
    meta = packs.unique_json(archive.read('pack.mcmeta'))
    layers = [''] + [row['directory'] + '/' for row in meta['overlays']['entries']
                     if row['min_format'] <= major <= row['max_format']]
    return {path[len(layer):]: path for layer in layers for path in archive.namelist()
            if path.startswith(layer + 'assets/')}


def model_paths(node):
    for obj in packs.hotbar.walk(node):
        for key in ('base', 'model'):
            value = obj.get(key)
            if isinstance(value, str):
                namespace, path = value.split(':', 1) if ':' in value else ('minecraft', value)
                yield f'assets/{namespace}/models/{path}.json'


def verify_resets(selector, vanilla, expected, path):
    require(selector['fallback'] == vanilla, 'Nonvanilla fallback in ' + path)
    matches = [row for row in selector['entries'] if row['model'] == vanilla]
    require(len(matches) == expected, 'Nonvanilla reset or changed reset count in ' + path)


def verify_pets(selectors, mappings):
    pets = {num: name for name, num in mappings.items() if name.startswith('HOTBAR_PET_')}
    require(len(pets) == 34, 'Unexpected pet roster')
    carriers = {'CREEPER': 'creeper_head', 'DRAGON': 'dragon_head', 'ZOMBIE': 'zombie_head'}
    carriers.update({key.removeprefix('HOTBAR_PET_'): carrier
                     for key, (carrier, _) in packs.hotbar.PETS.items()})
    for number, name in pets.items():
        carrier = carriers.get(name.removeprefix('HOTBAR_PET_'), 'player_head')
        root = selectors[ITEM + carrier + '.json']
        expected = {'type': 'minecraft:model', 'model': 'hotbarpets:item/legacy_additions/' + name.lower()}
        require(list(packs.model_routes(root, number)) == [expected]
                and list(packs.model_routes(root, number + 1)) == [root['fallback']],
                'Wrong or ambiguous pet route or reset: ' + name)
    return len(pets)


def audit(java, client, mappings, *, repaired):
    version = packs.unique_json(client.read('version.json'))['pack_version']
    major = version['resource_major']
    effective = effective_paths(java, major)
    selectors = {name: packs.unique_json(java.read(path))['model'] for name, path in effective.items()
                 if re.fullmatch(r'assets/minecraft/items/[^/]+\.json', name)}
    client_names = set(client.namelist())
    require(len(selectors) == 437 and selectors.keys() <= client_names, 'Carrier inventory changed')
    paths = Counter(path for selector in selectors.values() for path in model_paths(selector))
    missing = {p: count for p, count in paths.items() if p not in effective and p not in client_names}
    if not repaired:
        require(len(missing) == 12 and sum(missing.values()) == 1056, 'Unexpected source reference inventory')
        return missing
    require(not missing, 'Missing selector targets: ' + repr(missing))
    for path, count in ((HEAD, 37), (COPPER, 92)):
        vanilla = packs.unique_json(client.read(path))['model']
        require(all(p not in effective for p in model_paths(vanilla)), 'Shadowed vanilla model in ' + path)
        verify_resets(selectors[path], vanilla, count, path)
    return {'resource_format': [major, version['resource_minor']], 'selectors': len(selectors),
            'selector_references': sum(paths.values()), 'unique_targets': len(paths),
            'unresolved_targets': missing, 'pet_routes_with_resets': verify_pets(selectors, mappings),
            'player_head_vanilla_nodes': 38, 'copper_chestplate_vanilla_nodes': 93}


def review(java, models, source, clients):
    require((sha(java), sha(models), sha(source)) == (JAVA, MODELS, MAP), 'Unexpected v84 input bytes')
    files = companion.members(models)
    require(files[packs.MAP_NAME] == source, 'Model companion differs from core')
    with zipfile.ZipFile(io.BytesIO(java)) as original:
        changes = {name: repair_head(original.read(name)) for name in HEAD_LAYERS}
        changes[COPPER] = repair_copper(original.read(COPPER))
        candidate = companion.rewrite(java, changes)
        assignments = packs.parse_map(source)
        report = {'scope': 'REVIEW ONLY. Static Java selectors, no client rendering or release approval.',
                  'changed_java_members': sorted(changes), 'clients': {}}
        with zipfile.ZipFile(io.BytesIO(candidate)) as proposed:
            names = packs.read_archive(proposed)
            packs.verify_sword_layers(proposed, names)
            packs.hotbar.verify_java(assignments, proposed)
            packs.infernal.verify_java(assignments, proposed)
            pairs = packs.ie2_routes.route_inventory(proposed, packs.ie2_routes.canonical_ids(assignments))
            packs.ie2_routes.targets.verify_targets(proposed)
            report['ie2_pairs_per_layer'] = len(pairs)
            for label, pin in CLIENTS.items():
                raw = (clients / (label + '.jar')).read_bytes()
                require(sha(raw) == pin, 'Unexpected client JAR: ' + label)
                with zipfile.ZipFile(io.BytesIO(raw)) as client:
                    missing = audit(original, client, assignments, repaired=False)
                    result = audit(proposed, client, assignments, repaired=True)
                    report['clients'][label] = {'sha256': pin, 'before': missing, 'after': result}
    new_map = companion.replace_once(source, JAVA.encode(), sha(candidate).encode())
    require(packs.parse_map(new_map) == assignments and len(assignments) == 2596, 'Numeric assignments changed')
    sums = companion.replace_once(files['SHA256SUMS.txt'], JAVA.encode(), sha(candidate).encode())
    sums = companion.replace_once(sums, MAP.encode(), sha(new_map).encode())
    new_models = companion.rewrite(models, {packs.MAP_NAME: new_map, 'SHA256SUMS.txt': sums})
    outputs = {packs.NAMES['java']: candidate, packs.NAMES['models']: new_models, packs.MAP_NAME: new_map}
    report['assignments'] = len(assignments)
    report['sha256'] = {name: sha(raw) for name, raw in outputs.items()}
    return {**outputs, 'static-review.json': (json.dumps(report, indent=2, sort_keys=True) + '\n').encode()}


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    for name in ('java', 'models', 'source-map', 'clients', 'output'):
        parser.add_argument('--' + name, type=Path, required=True)
    args = parser.parse_args()
    results = review(args.java.read_bytes(), args.models.read_bytes(), args.source_map.read_bytes(), args.clients)
    args.output.mkdir(parents=True, exist_ok=False)
    for name, data in results.items():
        with (args.output / name).open('xb') as output:
            output.write(data)


if __name__ == '__main__':
    main()
