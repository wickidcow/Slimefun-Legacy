#!/usr/bin/env python3
"""Static IE2 inventory regression check; not a client or publication gate.

Requires Pillow. Compare the reviewed Java and model ZIPs with the previous
Geyser 1.0.8 candidate and its 1.0.9 successor. No archives are modified.
"""
import argparse
import hashlib
import io
import json
from pathlib import Path
import re
import zipfile

from PIL import Image

LAYERS = ('', 'sfl_26_1_plus/', 'sfl_26_2_plus/')
ROUTE_DIGEST = '795b54036e2e1bd5f5329dbc3e1947be0ab93958fcb030165479c12d9bdec154'


def require(condition, message):
    if not condition:
        raise ValueError(message)


def digest(raw):
    return hashlib.sha256(raw).hexdigest()


def read_json(archive, path):
    def unique(rows):
        result = {}
        for key, value in rows:
            require(key not in result, 'Duplicate JSON key: ' + key)
            result[key] = value
        return result
    return json.loads(archive.read(path), object_pairs_hook=unique)


def check_zip(archive):
    names = archive.namelist()
    require(len(names) == len(set(names)) and archive.testzip() is None, 'Invalid archive')
    return set(names)


def exact_routes(node, ids):
    if isinstance(node, dict):
        if (node.get('type', '').removeprefix('minecraft:') == 'range_dispatch'
                and node.get('property', '').removeprefix('minecraft:') == 'custom_model_data'
                and node.get('index', 0) == 0 and node.get('scale', 1) == 1):
            for row in node['entries']:
                number = row['threshold']
                if number in ids and re.search(r'"infinityexpansion2?:', json.dumps(row['model'])):
                    yield number
        for child in node.values():
            yield from exact_routes(child, ids)
    elif isinstance(node, list):
        for child in node:
            yield from exact_routes(child, ids)


def route_inventory(java, ids):
    names = check_zip(java)
    selectors = sorted(n for n in names if re.fullmatch(r'assets/minecraft/items/[^/]+\.json', n))
    effective = {}
    for layer in LAYERS:
        for path in selectors:
            if layer + path in names:
                effective[path] = layer + path
        pairs = {('minecraft:' + Path(path).stem, number)
                 for path, chosen in effective.items()
                 for number in exact_routes(read_json(java, chosen), ids)}
        require(len(pairs) == 458 and digest(json.dumps(sorted(pairs), separators=(',', ':')).encode())
                == ROUTE_DIGEST, 'IE2 exact carrier inventory changed in ' + (layer or 'base'))
    return pairs


def mappings(archive):
    result = {}
    for name in sorted(check_zip(archive)):
        if not name.startswith('Geyser-Spigot/custom_mappings/') or not name.endswith('.json'):
            continue
        if name.endswith('/albion_valhallammo_mappings.json'):
            continue
        for carrier, rows in read_json(archive, name).get('items', {}).items():
            for row in rows:
                number = row['custom_model_data']
                require(type(number) is int, 'Noninteger Slimefun mapping')
                key = (carrier, number)
                require(key not in result, 'Duplicate Slimefun pair: ' + str(key))
                result[key] = row
    return result


def icon_path(atlas, row):
    target = atlas[row['bedrock_options']['icon']]['textures']
    require(isinstance(target, str) and target.startswith('textures/'), 'Expected flat IE2 icon')
    return target + '.png'


def rgba(archive, path):
    with Image.open(io.BytesIO(archive.read(path))) as image:
        return image.convert('RGBA')


def first_frame(java, path):
    image = rgba(java, path)
    width, height = image.size
    if height > width and height % width == 0:
        image = image.crop((0, 0, width, width))
    return image


def same_visible_pixels(expected, actual):
    if expected.size != actual.size:
        return False
    return all(a == b or (a[3] == 0 and b[3] == 0)
               for a, b in zip(expected.getdata(), actual.getdata()))


def verify(java, models, before, after):
    check_zip(models)
    mapping = models.read('item-models.yml')
    ids = {int(number): name for name, number in re.findall(r'^(IE_[A-Z0-9_]+): (\d+)$', mapping.decode(), re.M)}
    require(len(ids) == 180 and 2305143 not in ids, 'IE2 canonical ID roster changed')
    ids[2305143] = 'IE_INFINITY_SWORD'
    pairs = route_inventory(java, ids)
    old, new = mappings(before), mappings(after)
    require(len(old) == 2531 and len(new) == 2580, 'Geyser mapping count changed')
    require(all(new.get(key) == row for key, row in old.items()), 'Prior mapping modified or removed')
    old_path = 'Geyser-Spigot/packs/SlimefunBedrockRP_1.0.8.mcpack'
    new_path = 'Geyser-Spigot/packs/SlimefunBedrockRP_1.0.9.mcpack'
    mutable = {'AUDIT/java-conversion-coverage.csv', 'AUDIT/merged-mappings.csv',
               'AUDIT/provenance.json', 'README.txt',
               'Geyser-Spigot/custom_mappings/SlimefunLegacy-v84-additions.json'}
    require(set(before.namelist()) - {old_path} == set(after.namelist()) - {new_path},
            'Unexpected outer pack member changes')
    require(all(before.read(n) == after.read(n) for n in set(before.namelist()) - mutable - {old_path}),
            'Unrelated outer pack member modified')
    added = set(new) - set(old)
    require(len(added) == 49 and added == pairs - set(old), 'IE2 additions differ from missing exact pairs')
    require(pairs <= set(new), 'Missing IE2 route')
    pack_path = 'Geyser-Spigot/packs/SlimefunBedrockRP_1.0.'
    with zipfile.ZipFile(io.BytesIO(before.read(pack_path + '8.mcpack'))) as old_pack, \
            zipfile.ZipFile(io.BytesIO(after.read(pack_path + '9.mcpack'))) as new_pack:
        old_names, new_names = check_zip(old_pack), check_zip(new_pack)
        require(old_names <= new_names, 'Prior Bedrock member removed')
        exceptions = {'manifest.json', 'textures/item_texture.json'}
        require(all(old_pack.read(n) == new_pack.read(n) for n in old_names - exceptions),
                'Prior Bedrock texture or other member modified')
        om, nm = (read_json(p, 'manifest.json') for p in (old_pack, new_pack))
        require(om['header']['uuid'] == nm['header']['uuid']
                and [m['uuid'] for m in om['modules']] == [m['uuid'] for m in nm['modules']], 'Pack UUID changed')
        require(nm['header']['version'] == [1, 0, 9], 'Unexpected Bedrock version')
        oa, na = (read_json(p, 'textures/item_texture.json')['texture_data'] for p in (old_pack, new_pack))
        require(len(oa) == 2996 and len(na) == 3045 and all(na.get(k) == v for k, v in oa.items()),
                'Prior atlas changed or new count wrong')
        provenance = read_json(after, 'AUDIT/provenance.json')['ie2_inventory_reconciliation']['added']
        recorded = {(e['carrier'], e['model_number']): e for e in provenance}
        require(len(provenance) == len(recorded) == 49 and set(recorded) == added, 'Addition evidence differs')
        armor = {'IE_INFINITY_' + piece.upper(): piece for piece in ('helmet', 'chestplate', 'leggings', 'boots')}
        checked_armor, checked_singularities = set(), set()
        for key in pairs:
            actual = rgba(new_pack, icon_path(na, new[key]))
            require(actual.getbbox() is not None, 'Empty IE2 icon: ' + str(key))
            item = ids[key[1]]
            if 'SINGULARITY' in item:
                model = 'assets/infinityexpansion2/models/item/singularities/' + item[3:].lower() + '.json'
                textures = read_json(java, model)['textures']
                frames = [first_frame(java, 'assets/' + t.replace(':', '/textures/') + '.png')
                          for _, t in sorted(textures.items())]
                expected = frames[0]
                for frame in frames[1:]:
                    expected = Image.alpha_composite(expected, frame)
                require(same_visible_pixels(expected, actual), 'Singularity layer mismatch: ' + item)
                checked_singularities.add(item)
            if item in armor:
                piece = armor[item]
                expected = first_frame(java, 'assets/infinityexpansion2/textures/item/gear/infinity_' + piece + '.png')
                require(same_visible_pixels(expected, actual), 'Infinity armor icon mismatch: ' + item)
                checked_armor.add(item)
            if key in added:
                row = recorded[key]
                require(row['slimefun_id'] == ids[key[1]], 'Addition ID mismatch')
                layers = [first_frame(java, path) for path in row['source_textures']]
                expected = layers[0]
                for layer in layers[1:]:
                    expected = Image.alpha_composite(expected, layer)
                require(same_visible_pixels(expected, actual), 'New IE2 sprite differs: ' + str(key))
        require(len(checked_singularities) == 21 and checked_armor == set(armor), 'Missing singularity or armor check')
        require(len(new_names - old_names) == 49, 'Unexpected added Bedrock members')
    return {'exact_pairs_per_layer': len(pairs), 'added_icons_compared': len(added),
            'preserved_mappings': len(old), 'preserved_atlas_entries': len(oa),
            'singularity_ids': len(checked_singularities), 'armor_icons': len(checked_armor),
            'scope': 'static inventory only; no client, worn armor or distribution approval'}


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    for name in ('java', 'models', 'before', 'after'):
        parser.add_argument('--' + name, required=True, type=Path)
    args = parser.parse_args()
    with zipfile.ZipFile(args.java) as java, zipfile.ZipFile(args.models) as models, \
            zipfile.ZipFile(args.before) as before, zipfile.ZipFile(args.after) as after:
        print(json.dumps(verify(java, models, before, after), indent=2))


if __name__ == '__main__':
    main()
