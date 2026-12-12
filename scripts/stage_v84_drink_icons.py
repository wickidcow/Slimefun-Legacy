#!/usr/bin/env python3
"""Stage six inventory icons in a fresh, review-only Geyser companion.

Requires Pillow. Supply the three unmodified #760 review ZIPs to --review.
No live server, source map, release pins or historical archives are changed.
"""
import argparse
import csv
import io
import json
from pathlib import Path
import zipfile

if __package__:
    from . import rebind_v84_geyser_review as prior
else:
    import rebind_v84_geyser_review as prior

base, gate = prior.base, prior.gate
require = gate.require
PINS = {'java': 'a7cfeb06c4aac8764c34f4db9a522daa5c0a5b111873745c7d967ef00ccbc242',
        'models': 'ba74a44352c49cb22bcf6963b8851294522ff4697b1e9755f6703a7573d6801a',
        'geyser': '8f3b7a894d9bc5fc8a0812a22572ae95ea788f7d20e8cd9d473fbee07921da12'}
MAP = 'f1d7d96e4e8fb60247a956b2114c2444dee4fe8f9e5c241ad008ac868f91485c'
PRIMARY = 'Geyser-Spigot/packs/SlimefunBedrockRP_1.0.10.mcpack'
ATLAS = 'textures/item_texture.json'
DEFINITIONS = 'Geyser-Spigot/custom_mappings/SlimefunLegacy-v84-additions.json'
COVERAGE = 'AUDIT/java-conversion-coverage.csv'
MERGED = 'AUDIT/merged-mappings.csv'
POTION = 'minecraft:potion'
NUMBERS = {2200316: 'CHRISTMAS_MILK', 2200317: 'CHRISTMAS_CHOCOLATE_MILK',
           2200318: 'CHRISTMAS_EGG_NOG', 2200319: 'CHRISTMAS_APPLE_CIDER',
           2200323: 'CHRISTMAS_HOT_CHOCOLATE', 2200550: 'GLOW_BERRY_JUICE'}
VERSION = [1, 0, 10]


def encode(value):
    return (json.dumps(value, indent=2) + '\n').encode()


def repack(raw, changed, added, removed=()):
    previous = base.members(raw)
    require(changed.keys() <= previous.keys() and not added.keys() & previous.keys()
            and set(removed) <= previous.keys() - changed.keys(), 'Unexpected member change')
    out = io.BytesIO()
    with zipfile.ZipFile(io.BytesIO(raw)) as source, zipfile.ZipFile(out, 'w') as target:
        target.comment = source.comment
        for entry in source.infolist():
            key = entry.filename
            if key not in removed:
                target.writestr(entry, changed.get(key, previous[key]))
        for key in sorted(added):
            entry = zipfile.ZipInfo(key, (2026, 12, 12, 0, 0, 0))
            entry.create_system = 3
            entry.external_attr = 0o100644 << 16
            target.writestr(entry, added[key], compress_type=zipfile.ZIP_DEFLATED)
    result = out.getvalue()
    require(base.members(result) == {k: v for k, v in previous.items() if k not in removed} | changed | added,
            'Unexpected payload difference')
    return result


def verify_png(raw):
    from PIL import Image

    with Image.open(io.BytesIO(raw)) as image:
        require(image.format == 'PNG' and image.size == (16, 16) and image.n_frames == 1,
                'Expected single 16x16 PNG')
        require(set(image.convert('RGBA').getchannel('A').tobytes()) == {0, 255}, 'Unexpected alpha')


def review_drinks(java, models):
    # Color + PotionEffect constructors in SlimefunItems use Material.POTION.
    layer_paths, result = {}, {}
    with zipfile.ZipFile(io.BytesIO(java)) as archive:
        for layer in ('', 'sfl_26_1_plus/', 'sfl_26_2_plus/'):
            layer_paths.update({p[len(layer):]: p for p in archive.namelist() if p.startswith(layer + 'assets/')})
            root = gate.unique_json(archive.read(layer_paths['assets/minecraft/items/potion.json']))['model']
            node = root['fallback']
            require(root['type'] == 'minecraft:select' and root['property'] == 'custom_model_data'
                    and root['index'] == 0 and node['type'] == 'range_dispatch'
                    and node['property'] == 'custom_model_data' and node.get('index', 0) == 0
                    and node.get('scale', 1) == 1, 'Wrong numeric potion selector')
            rows = [r for r in node['entries'] if 2200289 < r['threshold'] < 2200830]
            require([r['threshold'] for r in rows] == list(NUMBERS), 'Competing Java potion route')
            for row in rows:
                number = row['threshold']
                item = NUMBERS[number]
                require(models[item] == number and list(models.values()).count(number) == 1, 'Model identity drift')
                holiday = item.startswith('CHRISTMAS_')
                slug = 'item/slimefun/' + ('christmas/' if holiday else 'food/') + item.lower()
                resource = 'slimefun:' + slug
                require(row['model'] == {'type': 'model', 'model': resource}, 'Wrong or tinted drink route')
                definition = gate.unique_json(archive.read(layer_paths['assets/slimefun/models/' + slug + '.json']))
                author = 'Pandicka' if holiday else 'Efina'
                require(definition == {'parent': 'item/generated', 'author': author,
                                       'textures': {'layer0': resource, 'layer1': resource}}, 'Different layers')
                path = 'assets/slimefun/textures/' + slug + '.png'
                require(path + '.mcmeta' not in layer_paths, 'Animated drink')
                raw = archive.read(layer_paths[path])
                verify_png(raw)
                evidence = {'item': item, 'number': number, 'author': author, 'source': path,
                            'resource': resource, 'sha256': gate.sha(raw)}
                require(result.setdefault(number, (evidence, raw)) == (evidence, raw), 'Java layer drift')
    return result


def potion_rows(files):
    result = {}
    for name, raw in files.items():
        if not name.startswith('Geyser-Spigot/custom_mappings/') or not name.endswith('.json'):
            continue
        for row in gate.unique_json(raw).get('items', {}).get(POTION, []):
            require(row['type'] == 'legacy' and row.get('priority', 0) == 0, 'Competing potion rule')
            number = row['custom_model_data']
            require(number not in result, 'Duplicate potion mapping')
            result[number] = row
    return result


def update_guide(raw):
    require(b'STAGING INSTALL' in raw, 'Missing original staging guide')
    return b"""SLIMEFUN LEGACY v84  |  GEYSER 1.0.10  |  TEST ONLY

Use a disposable server copy. This pack has passed file checks only.
Keep it off live servers. Client, server and redistribution review are pending.

UPGRADING FROM THE 2,601-MAPPING REVIEW
1. Stop the test server. Back up plugins/Geyser-Spigot/ outside the server.
2. Move every previous SlimefunBedrockRP*.mcpack out of packs/. The UUIDs
   are unchanged. Leaving two copies can cause Geyser to reject the pack.
3. Copy both files below into the corresponding Geyser-Spigot/ folders.
   Check for local mapping edits before replacing the supplied file.
   packs/SlimefunBedrockRP_1.0.10.mcpack
   custom_mappings/SlimefunLegacy-v84-additions.json
4. Keep only one Slimefun pack active. Restart and reconnect a Bedrock
   client. Accept the pack. Check startup for duplicate or missing icons.

FIRST TEST OR EARLIER REVIEW
Follow steps 1 and 2. Merge this ZIP's Geyser-Spigot/ contents into
plugins/Geyser-Spigot/ on the test copy. Keep unrelated configuration,
packs and mappings. Review any local overrides. Remove older Slimefun
mapping copies, keep gameplay.enable-custom-content enabled and follow
step 4. Use the matching v84 Java pack and item model settings.

WHAT TO CHECK
Compare Glow Berry Juice, Glass of Milk, Chocolate Milk, Egg Nog, Apple
Cider and Hot Chocolate with Golden Apple Juice, Blackberry Juice and
ordinary potions. Geyser uses lower bounds. Local potion numbers from
2200316 through 2200829 may show a different icon.

Check all 34 Hotbar Pets, the purple Ender Piglin Talisman, IE2 cards,
Machine Core, singularities, Supreme and Infinity swords, armor, heads
and Valhalla equipment. Check held items separately from inventory icons.
Some icons use a single frame. Diamond Singularity still needs review.

ROLLBACK
Stop the test server, restore the saved Geyser folder, then restart.
These six icons require no Java model changes or Doctor repair.
See SlimefunRP-item-models-yml.zip for separate model adoption guidance.

STATIC COVERAGE
2,607 Slimefun item mappings cover 2,274 of 2,596 assigned numbers.
322 numbers lack an exact match. The 458 IE2 carrier and model pairs
remain mapped. Client rendering and worn or animated models need testing.

CREDITS
The six drink icons use original Java PNGs credited to Pandicka and Efina.
See AUDIT/SOURCE-CREDITS.json, AUDIT/original-README.txt, the CSV reports
and AUDIT/provenance.json for credits, source hashes and change history.
"""


def extend(raw, reviewed):
    files = base.members(raw)
    old_rows = potion_rows(files)
    require(len(old_rows) == 49 and sorted(n for n in old_rows if 2200289 <= n <= 2200830) == [2200289, 2200830],
            'Potion range occupied')
    require(old_rows[2200289]['bedrock_identifier'] == 'geyser_custom:golden_apple_juice'
            and old_rows[2200830]['bedrock_identifier'] == 'geyser_custom:blackberry_juice', 'Wrong boundaries')
    old_pack = files[prior.PRIMARY]
    require(gate.sha(old_pack) == base.MCPACK, 'Wrong parent mcpack')
    nested = base.members(old_pack)
    manifest = gate.unique_json(nested['manifest.json'])
    for part in [manifest['header'], *manifest['modules']]:
        require(part['version'] == [1, 0, 9], 'Wrong pack version')
        part['version'] = VERSION
    manifest['header']['description'] = 'Slimefun Legacy v84 - six additional drink inventory icons'
    atlas = gate.unique_json(nested[ATLAS])
    definitions = gate.unique_json(files[DEFINITIONS])
    coverage = list(csv.reader(io.StringIO(files[COVERAGE].decode())))
    merged = io.StringIO()
    writer = csv.writer(merged, lineterminator='\n')
    added, audit_rows = {}, []
    require(reviewed.keys() == NUMBERS.keys(), 'Incomplete icon review')
    for number in NUMBERS:
        evidence, png = reviewed[number]
        item, source = evidence['item'], evidence['source']
        require(NUMBERS[number] == item and gate.sha(png) == evidence['sha256'], 'Icon identity drift')
        suffix = 'potion_' + str(number)
        icon, identifier = 'sfl_legacy.' + suffix, 'sfl_legacy:' + suffix
        target = 'textures/items/sfl_legacy/' + suffix
        require(icon not in atlas['texture_data'], 'Atlas collision')
        atlas['texture_data'][icon] = {'textures': target}
        added[target + '.png'] = png
        label = 'Glass of Milk' if item == 'CHRISTMAS_MILK' else item.removeprefix('CHRISTMAS_').replace(
            '_', ' ').title()
        definitions['items'][POTION].append({'bedrock_identifier': identifier, 'bedrock_options': {'icon': icon},
                                            'custom_model_data': number, 'display_name': label, 'type': 'legacy'})
        matches = [r for r in coverage if r[:3] == [item, str(number), 'potion']]
        require(len(matches) == 1 and matches[0][3:5] == ['layered_or_missing_texture', evidence['resource']],
                'Coverage source mismatch')
        matches[0][3] = 'flat_icon'
        matches[0][5:] = [source, 'identical opaque/cutout layers, inventory only, client unverified']
        writer.writerow([POTION, number, identifier, icon, '', 'new_java_icon_mapping', 'paired Java pack', '', 0])
        audit_rows.append(dict(evidence, target=target + '.png', icon=icon, identifier=identifier))
    current = repack(old_pack, {'manifest.json': encode(manifest), ATLAS: encode(atlas)}, added)
    audit = gate.unique_json(files[base.PROVENANCE])
    audit['drink_inventory_review'] = {
        'source_archives_sha256': PINS, 'parent_mcpack_sha256': base.MCPACK, 'previous_status': audit['status'],
        'parent_version': audit['legacy_pack_version'], 'carrier': POTION, 'rows': audit_rows,
        'scope': 'Copied exact Java PNGs for six items with identical cutout layers. Client testing pending.',
        'risk': 'Local potion model numbers 2200316 through 2200829 can select different icons.'}
    audit.update(status='1.0.10 staging only. Runtime, client and redistribution checks pending.',
                 slimefun_mcpack_sha256=gate.sha(current), legacy_pack_version=VERSION)
    for key in ('assigned_slimefun_ids_with_mapped_number', 'total_slimefun_mappings',
                'atlas_entries', 'java_source_icons_added', 'new_java_icon_mapping'):
        audit['counts'][key] += len(added)
    updated = io.StringIO()
    csv.writer(updated, lineterminator='\n').writerows(coverage)
    changed = {DEFINITIONS: encode(definitions), COVERAGE: updated.getvalue().encode(),
               MERGED: files[MERGED] + merged.getvalue().encode(), base.PROVENANCE: encode(audit),
               'README.txt': update_guide(files['README.txt'])}
    result = repack(raw, changed, {PRIMARY: current}, {prior.PRIMARY})
    new_rows = potion_rows(base.members(result))
    require(new_rows.keys() - old_rows.keys() == NUMBERS.keys() and all(new_rows[k] == v for k, v in old_rows.items()),
            'Changed an existing potion mapping')
    return result, gate.sha(current)


def build(review, output):
    require(not output.exists() and not output.is_symlink(), 'Output already exists')
    data = {key: prior.read_pinned(review / gate.NAMES[key], digest) for key, digest in PINS.items()}
    mapping = base.members(data['models'])[gate.MAP_NAME]
    require(gate.sha(mapping) == MAP, 'Wrong model map')
    reviewed = review_drinks(data['java'], gate.parse_map(mapping))
    data['geyser'], digest = extend(data['geyser'], reviewed)
    manifest = {
        'schema': 1, 'release': '4.1.84', 'status': 'STAGING',
        'assets': {k: {'name': gate.NAMES[k], 'size': len(v), 'sha256': gate.sha(v)} for k, v in data.items()},
        'model_map_sha256': MAP, 'mapping_count': 2596, 'geyser_mapping_count': 2607,
        'slimefun_mcpack': {'path': PRIMARY, 'sha256': digest},
        'official_source': None, 'review_evidence': {}, 'geyser_member_review': None,
        'notes': 'Review only. Six drink icons added to the 2601-mapping review. '
                 '322 assignments lack a matching Geyser number. Runtime, client, source and rights review pending.'}
    output.mkdir()
    paths = {k: output / name for k, name in gate.NAMES.items()}
    for key, value in data.items():
        with paths[key].open('xb') as stream:
            stream.write(value)
    report = gate.verify(manifest, mapping, paths)
    coverage = report['bedrock_numeric_coverage']
    require(not report['unresolved_companion_metadata'] and report['ie2_exact_pairs_per_layer'] == 458
            and len(coverage['unrepresented_slimefun_ids']) == 322 and coverage['atlas_entries'] == 3051
            and set(NUMBERS.values()).isdisjoint(coverage['unrepresented_slimefun_ids']), 'Review drift')
    for name, value in [('proposed-pack-set.json', manifest), ('static-review.json', report),
                        ('member-inventory.json', gate.member_review.inventory(data['geyser'], PRIMARY))]:
        (output / name).write_bytes(encode(value))
    return report


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--review', type=Path, required=True)
    parser.add_argument('--output', type=Path, required=True)
    args = parser.parse_args()
    print(json.dumps(build(args.review, args.output)['asset_sha256'], indent=2))
