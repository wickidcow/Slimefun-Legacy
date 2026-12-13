#!/usr/bin/env python3
"""Read-only offline audit of v84 cube and singularity inventory icons. Requires Pillow."""
import argparse
import hashlib
import io
import json
import re
import zipfile
from pathlib import Path

JAVA = 'a7cfeb06c4aac8764c34f4db9a522daa5c0a5b111873745c7d967ef00ccbc242'
GEYSER = '31a19d5a5554b9a9b194754133662c5b0593c9df25749221758ca2af66a05ae4'
YAML = 'f1d7d96e4e8fb60247a956b2114c2444dee4fe8f9e5c241ad008ac868f91485c'
MCPACK = '4e5c4fe09b6965386a63d25020b993751f29d5e48d4fc29911089f886c482b2f'
CASES = {
    'COMPRESSED_COBBLESTONE_1': ('andesite', 2200639, 'andesite', 2302014),
    'COMPRESSED_COBBLESTONE_2': ('andesite', 2200624, 'andesite', 2302016),
    'COMPRESSED_COBBLESTONE_3': ('stone', 2200641, 'andesite', 2302018),
    'COMPRESSED_COBBLESTONE_4': ('stone', 2200634, 'stone', 2302020),
    'COMPRESSED_COBBLESTONE_5': ('polished_andesite', 2200636, 'stone', 2302022),
    'ALUMINUM_SINGULARITY': ('iron_block', 2200620, 'iron_block', 2302010),
    'COAL_SINGULARITY': ('coal_block', 2200621, 'coal_block', 2302012),
    'COPPER_SINGULARITY': ('bricks', 2200622, 'copper_block', 2302024),
    'EMERALD_SINGULARITY': ('emerald_block', 2200625, 'emerald_block', 2302032),
    'GOLD_SINGULARITY': ('gold_block', 2200626, 'gold_block', 2302040),
    'IRON_SINGULARITY': ('iron_block', 2200628, 'iron_block', 2302076),
    'LAPIS_SINGULARITY': ('lapis_block', 2200629, 'lapis_block', 2302078),
    'LEAD_SINGULARITY': ('iron_block', 2200630, 'iron_block', 2302080),
    'MAGNESIUM_SINGULARITY': ('nether_bricks', 2200632, 'iron_block', 2302090),
    'NETHERITE_SINGULARITY': ('netherite_block', 2200633, 'netherite_block', 2302146),
    'QUARTZ_SINGULARITY': ('quartz_block', 2200635, 'quartz_block', 2302164),
    'REDSTONE_SINGULARITY': ('redstone_block', 2200637, 'redstone_block', 2302166),
    'SILVER_SINGULARITY': ('iron_block', 2200638, 'iron_block', 2302168),
    'TIN_SINGULARITY': ('iron_block', 2200640, 'iron_block', 2302184),
    'ZINC_SINGULARITY': ('iron_block', 2200642, 'iron_block', 2302208),
    'MACHINE_CORE': ('iron_block', 2200631, 'iron_block', 2302084),
}


def require(ok, why):
    if not ok:
        raise ValueError(why)


def sha(data):
    return hashlib.sha256(data).hexdigest()


def pinned(raw, digest):
    require(sha(raw) == digest, 'Unexpected input SHA-256, expected ' + digest)
    return raw


def walk(data):
    if isinstance(data, dict):
        yield data
        for value in data.values():
            yield from walk(value)
    if isinstance(data, list):
        for value in data:
            yield from walk(value)


def routes(java, paths):
    wanted = {n for _, cmd, _, donor in CASES.values() for n in (cmd, donor)}
    found = {n: [] for n in wanted}
    resets = {n: [] for n in wanted}
    active = {}
    for name, path in paths.items():
        match = re.fullmatch('assets/minecraft/items/([^/]+)[.]json', name)
        if not match:
            continue
        selector = json.loads(java.read(path))['model']
        for node in walk(selector):
            if (node.get('type', '').removeprefix('minecraft:') != 'range_dispatch'
                    or node.get('property', '').removeprefix('minecraft:') != 'custom_model_data'):
                continue
            for entry in node['entries']:
                num = entry['threshold']
                if entry['model'] != node.get('fallback'):
                    active.setdefault(match[1], set()).add(num)
                if num not in found:
                    continue
                require(node.get('index', 0) == 0 and node.get('scale', 1) == 1, 'Wrong CMD channel')
                if entry['model'] == node.get('fallback'):
                    resets[num].append(match[1])
                    continue
                require(node is selector or (selector.get('type') == 'minecraft:select'
                        and selector.get('property') == 'custom_model_data'
                        and selector.get('index') == 0 and node is selector['fallback']), 'Unexpected route')
                require(set(entry['model']) == {'type', 'model'}
                        and entry['model']['type'].removeprefix('minecraft:') == 'model', 'Non-flat selector')
                found[num].append((match[1], entry['model']['model']))
    return found, resets, active


def texture(java, paths, model):
    path = 'assets/' + model.replace(':', '/models/') + '.json'
    item = json.loads(java.read(paths[path]))
    item.pop('author', None)
    require(item == {'parent': 'block/cube_all', 'textures': {'all': model}}, 'Nonuniform model: ' + model)
    path = 'assets/' + model.replace(':', '/textures/') + '.png'
    require(path + '.mcmeta' not in paths, 'Animated texture: ' + path)
    return paths[path], java.read(paths[path])


def rgba(raw):
    from PIL import Image

    with Image.open(io.BytesIO(raw)) as image:
        require(image.format == 'PNG' and image.size == (16, 16) and image.n_frames == 1, 'Unexpected image')
        return image.convert('RGBA').tobytes()


def singularity(java, paths, model):
    """Read both animation strips. Ignore RGB only under fully transparent pixels."""
    from PIL import Image
    entry = json.loads(java.read(paths['assets/' + model.replace(':', '/models/') + '.json']))
    layers = {'layer' + str(i): model + '_' + str(i) for i in range(2)}
    entry.pop('author', None)
    require(entry == {'parent': 'item/generated', 'textures': layers}, 'Wrong layer stack for ' + model)
    strips = []
    for name in layers.values():
        path = 'assets/' + name.replace(':', '/textures/') + '.png'
        metadata = json.loads(java.read(paths[path + '.mcmeta']))
        require(set(metadata) == {'animation'} and set(metadata['animation']) == {'frametime'}, 'Frame order')
        with Image.open(io.BytesIO(java.read(paths[path]))) as image:
            require(image.format == 'PNG' and image.width == 16 and image.height % 16 == 0, 'Frame size')
            raw = image.convert('RGBA').tobytes()
        visible = bytes(b if raw[i | 3] else 0 for i, b in enumerate(raw))
        strips.append((paths[path], metadata, visible))
    return strips


def verify_layers(java, paths, source, target, icon):
    before, donor = singularity(java, paths, source), singularity(java, paths, target)
    require([x[1:] for x in before] == [x[1:] for x in donor], 'Different animation: ' + source)
    lower, upper = [strip[:1024] for _, _, strip in before]
    for i in range(0, 1024, 4):
        require(upper[i + 3] in (0, 255), 'Translucent overlay')
        expected = (upper if upper[i + 3] else lower)[i:i + 4]
        actual = icon[i:i + 4] if icon[i + 3] else bytes(4)
        require(expected == actual, 'Different default frame: ' + source)
    return {'java': [x[0] for x in before], 'donor_java': [x[0] for x in donor],
            'visible_strip_sha256': [sha(x[2]) for x in before], 'atlas_rgba_sha256': sha(icon)}


def range_stop(carrier, number, mapped, active):
    # Geyser 2.12.2 legacy selectors are lower bounds. A missing higher selector
    # must not let this entry replace a different Java item on the same carrier.
    stop = min((n for n in mapped if n > number), default=None)
    collisions = sorted(n for n in active if n > number and (stop is None or n < stop))
    require(not collisions, f'{carrier} {number} would shadow {collisions}')
    return stop


def audit(java, geyser, bedrock, mapping):
    numbers = {name: int(num) for name, num in re.findall(r'^([^#:\n]+): (\d+)$', mapping.decode(), re.M)}
    pairs, external, identifiers = {}, set(), set()
    for path in geyser.namelist():
        if not path.startswith('Geyser-Spigot/custom_mappings/') or not path.endswith('.json'):
            continue
        for carrier, rows in json.loads(geyser.read(path)).get('items', {}).items():
            if path.endswith('/albion_valhallammo_mappings.json'):
                external.add(carrier)
            for row in rows:
                identifiers.add(row['bedrock_identifier'])
                if row['type'] == 'legacy':
                    key = (carrier, row['custom_model_data'])
                    require(key not in pairs, 'Duplicate Slimefun mapping')
                    pairs[key] = row['bedrock_options']['icon']
    occupied = {n for carrier, n in pairs}
    require(len(numbers) == 2596 and len(pairs) == 2580
            and sum(n not in occupied for n in numbers.values()) == 349, 'Unexpected baseline')
    atlas = json.loads(bedrock.read('textures/item_texture.json'))['texture_data']
    thresholds = {}
    for (carrier, num) in pairs:
        thresholds.setdefault(carrier.removeprefix('minecraft:'), set()).add(num)
    for carrier, num, _, _ in CASES.values():
        thresholds.setdefault(carrier, set()).add(num)
    layers = [''] + [r['directory'] + '/' for r in json.loads(java.read('pack.mcmeta'))['overlays']['entries']]
    paths, results = {}, {}
    for layer in layers:
        paths.update({p[len(layer):]: p for p in java.namelist() if p.startswith(layer + 'assets/')})
        found, resets, active = routes(java, paths)
        for item, (carrier, cmd, donor, other) in CASES.items():
            require((numbers[item], numbers['IE_' + item]) == (cmd, other), 'Wrong assignments')
            layered = item.endswith('_SINGULARITY')
            folder = 'singularities' if layered else 'materials'
            source = f'infinityexpansion:item/{folder}/' + item.lower()
            target = source.replace('infinityexpansion:', 'infinityexpansion2:')
            require(found[cmd] == [(carrier, source)] and found[other] == [(donor, target)], 'Ambiguous ' + item)
            require(cmd not in occupied and 'sfl_legacy:' + carrier + '_' + str(cmd) not in identifiers, 'In use')
            require({'minecraft:' + carrier, 'minecraft:' + donor}.isdisjoint(external), 'Valhalla carrier conflict')
            icon = pairs['minecraft:' + donor, other]
            require(icon == 'sfl_legacy.' + donor + '_' + str(other), 'Unexpected donor icon')
            bed_path = atlas[icon]['textures'] + '.png'
            icon_pixels = rgba(bedrock.read(bed_path))
            if layered:
                art = verify_layers(java, paths, source, target, icon_pixels)
            else:
                java_path, raw = texture(java, paths, source)
                donor_path, original = texture(java, paths, target)
                pixels = rgba(raw)
                require(pixels == rgba(original) == icon_pixels, 'Different RGBA: ' + item)
                art = dict(java=java_path, donor_java=donor_path, rgba_sha256=sha(pixels))
            row = dict(carrier='minecraft:' + carrier, model_number=cmd, donor_carrier='minecraft:' + donor,
                       donor_number=other, icon=icon, reset_only_carriers=resets[cmd], bedrock=bed_path,
                       next_threshold=range_stop(carrier, cmd, thresholds[carrier], active[carrier]), **art)
            require(results.setdefault(item, row) == row, 'Layer changed: ' + item)
    return dict(scope='Static inventory texture comparison only', source_java_sha256=JAVA,
                source_geyser_sha256=GEYSER, effective_layers=[p or 'base' for p in layers],
                competing_valhalla_carriers=[], cases=results)


def check(java: bytes, geyser: bytes, mapping: bytes) -> dict:
    """Check pinned Java ZIP, source Geyser ZIP and item-models.yml bytes."""
    pinned(mapping, YAML)
    with zipfile.ZipFile(io.BytesIO(pinned(java, JAVA))) as j, zipfile.ZipFile(io.BytesIO(pinned(geyser, GEYSER))) as g:
        data = pinned(g.read('Geyser-Spigot/packs/SlimefunBedrockRP_1.0.9.mcpack'), MCPACK)
        with zipfile.ZipFile(io.BytesIO(data)) as b:
            return audit(j, g, b, mapping)


def main():
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument('stage', type=Path)
    p.add_argument('mapping', type=Path)
    args = p.parse_args()
    report = check((args.stage / 'SlimefunLegacyRPv2.zip').read_bytes(),
                   (args.stage / 'SlimefunLegacyRP_Geyser.zip').read_bytes(), args.mapping.read_bytes())
    print(json.dumps(report, indent=2))


if __name__ == '__main__':
    main()
