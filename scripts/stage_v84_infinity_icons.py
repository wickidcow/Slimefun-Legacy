"""Stage six original InfinityExpansion inventory icons using existing IE2 artwork.

Requires Pillow and the three exact #760 review archives. No mcpack changes.
"""
import argparse
import csv
import io
import json
from pathlib import Path
from zipfile import ZipFile

if __package__:
    from . import stage_v84_cube_icons as stage
else:
    import stage_v84_cube_icons as stage

cubes, base, gate, require = stage.cubes, stage.base, stage.gate, stage.gate.require
PINS = {**stage.PINS, 'geyser': '8f3b7a894d9bc5fc8a0812a22572ae95ea788f7d20e8cd9d473fbee07921da12'}
# Carrier, original number, IE2 number, priority. Only two carriers have lower
# external definitions. Their existing Slimefun rows all have priority ten.
CASES = {
    'INFINITE_INGOT': ('iron_ingot', 2200606, 2302058, 0),
    'INFINITY_MATRIX': ('nether_star', 2200607, 2302066, 10),
    'VOID_INGOT': ('netherite_ingot', 2200619, 2302204, 0),
    'INFINITY_SHOVEL': ('netherite_shovel', 2200651, 2305128, 10),
    'INFINITE_MACHINE_CIRCUIT': ('diamond', 2200680, 2302062, 0),
    'VOID_CAPACITOR': ('player_head', 2200682, 2302198, 0),
}


def check_range(number, priority, rows, external, thresholds):
    """A lower bound must end by the next Java entry, even a vanilla reset."""
    levels = {}
    for row in rows:
        value = row['custom_model_data']
        require(row['type'] == 'legacy' and value not in levels, 'Unexpected legacy row')
        levels[value] = row.get('priority', 0)
    for row in external:
        rules = row['predicate']
        require(row['type'] == 'definition' and len(rules) == 1 and rules[0] == {
            'type': 'range_dispatch', 'property': 'custom_model_data', 'index': 0,
            'scale': 1, 'threshold': rules[0]['threshold']}, 'Unexpected external rule')
        value = rules[0]['threshold']
        require(value not in levels, 'External collision')
        levels[value] = row.get('priority', 0)
    require(number not in levels, 'Number already occupied')
    for value, level in levels.items():
        require(level <= priority if value < number else level >= priority, 'Priority would shadow a selector')
    stop = min((value for value in levels if value > number), default=None)
    require(stop is not None, 'Unbounded Geyser selector')
    require(stop == min((value for value in thresholds if value > number), default=None),
            'Would shadow Java route or reset, or stop early')
    return stop


def java_strip(java, paths, entry, namespace):
    from PIL import Image
    resource = entry['model']
    require(set(entry) == {'type', 'model'} and entry['type'].removeprefix('minecraft:') == 'model'
            and resource.startswith(namespace + ':item/'), 'Unexpected Java route')
    model = gate.unique_json(java.read(paths['assets/' + resource.replace(':', '/models/') + '.json']))
    model.pop('author', None)
    parent = model.get('parent')
    require(parent in ('item/generated', 'item/handheld')
            and model == {'parent': parent, 'textures': {'layer0': resource}}, 'Unexpected model shape')
    path = 'assets/' + resource.replace(':', '/textures/') + '.png'
    animation = gate.unique_json(java.read(paths[path + '.mcmeta']))['animation']
    require(set(animation) <= {'interpolate', 'frametime', 'frames'}
            and animation.get('frames', [0])[:1] == [0], 'Unexpected frame selection')
    with Image.open(io.BytesIO(java.read(paths[path]))) as image:
        require(image.format == 'PNG' and image.width == 16 and image.height % 16 == 0
                and image.n_frames == 1, 'Unexpected image format')
        rgba = image.convert('RGBA').tobytes()
    return path, parent, animation, visible(rgba)


def visible(rgba):
    return bytes(value if rgba[i | 3] else 0 for i, value in enumerate(rgba))


def verify_art(source, donor, atlas):
    require(source[1:] == donor[1:], 'Different Java animation or model shape')
    require(source[3][:1024] == visible(atlas) and any(atlas[3::4]), 'Wrong Bedrock default frame')


def audit(java, files, primary, models):
    atlas = gate.unique_json(primary.read('textures/item_texture.json'))['texture_data']
    external = gate.unique_json(files[stage.EXTERNAL])['items']
    rows = {}
    for name, raw in files.items():
        if name.startswith(stage.DIRECTORY) and name.endswith('.json') and name != stage.EXTERNAL:
            for carrier, entries in gate.unique_json(raw).get('items', {}).items():
                rows.setdefault(carrier, []).extend(entries)
    layers = [''] + [v['directory'] + '/' for v in gate.unique_json(java.read('pack.mcmeta'))['overlays']['entries']]
    require(tuple(layers) == gate.ie2_routes.LAYERS, 'Unexpected Java layers')
    paths, cases = {}, {}
    for layer in layers:
        paths.update({p[len(layer):]: p for p in java.namelist() if p.startswith(layer + 'assets/')})
        for item, (material, number, other, priority) in CASES.items():
            donor_id = 'IE_' + item.replace('INFINITE_', 'INFINITY_')
            require((models[item], models[donor_id]) == (number, other), 'Unexpected assignment')
            carrier = 'minecraft:' + material
            node = gate.unique_json(java.read(paths['assets/minecraft/items/' + material + '.json']))['model']
            if node['type'] == 'minecraft:select':
                require(node['property'] == 'custom_model_data' and node.get('index', 0) == 0, 'Unexpected select')
                node = node['fallback']
            require(node['type'].removeprefix('minecraft:') == 'range_dispatch'
                    and node['property'].removeprefix('minecraft:') == 'custom_model_data'
                    and node.get('index', 0) == 0 and node.get('scale', 1) == 1, 'Unexpected selector')
            selectors = {entry['threshold']: entry['model'] for entry in node['entries']}
            require(len(selectors) == len(node['entries']), 'Ambiguous Java selector')
            stop = check_range(number, priority, rows[carrier], external.get(carrier, []), selectors)
            source = java_strip(java, paths, selectors[number], 'infinityexpansion')
            donor = java_strip(java, paths, selectors[other], 'infinityexpansion2')
            icon = f'sfl_legacy.{material}_{other}'
            require([r['bedrock_options']['icon'] for r in rows[carrier] if r['custom_model_data'] == other]
                    == [icon], 'Unexpected donor icon')
            bedrock = atlas[icon]['textures'] + '.png'
            pixels = cubes.rgba(primary.read(bedrock))
            verify_art(source, donor, pixels)
            row = dict(carrier=carrier, number=number, donor=other, priority=priority, icon=icon,
                       next_threshold=stop, java=source[0], donor_java=donor[0], bedrock=bedrock,
                       visible_strip_sha256=gate.sha(source[3]), atlas_rgba_sha256=gate.sha(pixels))
            require(cases.setdefault(item, row) == row, 'Java overlay drift')
    return dict(previous_geyser_sha256=PINS['geyser'], layers=layers, cases=cases)


def extend(java, archive, mapping):
    files = base.members(archive)
    with ZipFile(io.BytesIO(java)) as java_zip, ZipFile(io.BytesIO(files[stage.prior.PRIMARY])) as primary:
        evidence = audit(java_zip, files, primary, gate.parse_map(mapping))
    additions = gate.unique_json(files[stage.DEFINITIONS])
    merged = io.StringIO()
    writer = csv.writer(merged, lineterminator='\n')
    coverage = list(csv.reader(io.StringIO(files[stage.COVERAGE].decode())))
    for item, row in evidence['cases'].items():
        carrier, number, icon = row['carrier'], row['number'], row['icon']
        material = carrier.removeprefix('minecraft:')
        identifier = f'sfl_legacy:{material}_{number}'
        definition = dict(bedrock_identifier=identifier, bedrock_options={'icon': icon},
                          custom_model_data=number, display_name=item.replace('_', ' ').title(), type='legacy')
        if row['priority']:
            definition['priority'] = row['priority']
        additions['items'][carrier].append(definition)
        writer.writerow([carrier, number, identifier, icon, '', 'animated_default_frame', 'paired Java pack',
                         '', row['priority']])
        matches = [r for r in coverage if r[:3] == [item, str(number), material]]
        require(len(matches) == 1 and matches[0][3] == 'animated_texture', 'Coverage drift')
        matches[0][3] = 'animated_default_frame'
        matches[0][5:] = [row['java'], 'flat inventory icon only, client behavior unverified']
    updated = io.StringIO()
    csv.writer(updated, lineterminator='\n').writerows(coverage)
    provenance = gate.unique_json(files[base.PROVENANCE])
    provenance['infinity_default_frame_review'] = evidence
    provenance['counts'].update(total_slimefun_mappings=2607, assigned_slimefun_ids_with_mapped_number=2274,
                                animated_default_frames=6, additional_priority_overrides=2)
    guide = base.replace_once(files['README.txt'],
                              b'2601 unique Slimefun carrier/CMD mappings with 21 inventory aliases '
                              b'(including 49 IE2 reconciliation mappings)',
                              b'2607 unique Slimefun carrier/CMD mappings including 27 inventory aliases '
                              b'and 49 IE2 reconciliation mappings')
    guide = base.replace_once(guide,
                              b'Existing overlapping Valhalla ranges are flagged and Slimefun exact matches '
                              b'assigned higher priority.',
                              b'106 Slimefun definitions use priority 10. Test custom numbers on shared carriers.')
    guide = base.replace_once(guide, b'Seven Slimefun mapping files changed. Update all seven as a set.',
                              b'See the upgrade instructions below for your starting version.')
    guide = base.replace_once(guide, b'For upgrades from the preceding 1.0.9 review',
                              b'For upgrades from review 31a19d5a')
    guide = base.replace_once(guide, b'2,268 have a numeric mapping. The other 328',
                              b'2,274 have a numeric mapping. The other 322')
    guide += b"""
SIX ADDITIONAL INVENTORY ICONS
If upgrading from review 8f3b7a89, stop the test server and back up your
mapping files. Replace only SlimefunLegacy-v84-additions.json and keep the
same 1.0.9 mcpack. For other builds follow the instructions above.
Check Infinite Ingot, Infinity Matrix, Void Ingot, Infinity Shovel,
Infinite Machine Circuit and Void Capacitor. These inventory icons show
the first frame. Check held items and custom model numbers separately.
To undo, stop the test server and restore your previous mapping file.
"""
    result = base.rewrite(archive, {stage.DEFINITIONS: stage.encode(additions),
                                   stage.MERGED: files[stage.MERGED] + merged.getvalue().encode(),
                                   stage.COVERAGE: updated.getvalue().encode(),
                                   base.PROVENANCE: stage.encode(provenance), 'README.txt': guide})
    return result, evidence


def build(review, output):
    require(not output.exists() and not output.is_symlink(), 'Output already exists')
    data = {key: stage.prior.read_pinned(review / gate.NAMES[key], digest) for key, digest in PINS.items()}
    mapping = cubes.pinned(base.members(data['models'])[gate.MAP_NAME], cubes.YAML)
    data['geyser'], evidence = extend(data['java'], data['geyser'], mapping)
    manifest = dict(schema=1, release='4.1.84', status='STAGING',
                    assets={k: dict(name=gate.NAMES[k], size=len(v), sha256=gate.sha(v)) for k, v in data.items()},
                    model_map_sha256=cubes.YAML, mapping_count=2596, geyser_mapping_count=2607,
                    slimefun_mcpack=dict(path=stage.prior.PRIMARY, sha256=cubes.MCPACK),
                    official_source=None, review_evidence={}, geyser_member_review=None,
                    notes='Six additional static inventory icons. Java, YAML, mcpack and Valhalla files unchanged. '
                          '322 assignments lack matching Geyser numbers. Official source, rights, per-file '
                          'distribution, runtime, gameplay, storage and coordinated shop migration reviews remain open.')
    output.mkdir()
    paths = {k: output / name for k, name in gate.NAMES.items()}
    for key, value in data.items():
        with paths[key].open('xb') as target:
            target.write(value)
    report = gate.verify(manifest, mapping, paths)
    coverage = report['bedrock_numeric_coverage']
    require(not report['unresolved_companion_metadata'] and report['ie2_exact_pairs_per_layer'] == 458
            and len(coverage['unrepresented_slimefun_ids']) == 322
            and CASES.keys().isdisjoint(coverage['unrepresented_slimefun_ids']), 'Review drift')
    for name, value in [('infinity-icons.json', evidence), ('proposed-pack-set.json', manifest),
                        ('static-review.json', report),
                        ('member-inventory.json', gate.member_review.inventory(data['geyser'], stage.prior.PRIMARY))]:
        with (output / name).open('xb') as target:
            target.write(stage.encode(value))
    return report


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--review', type=Path, required=True)
    parser.add_argument('--output', type=Path, required=True)
    args = parser.parse_args()
    print(json.dumps(build(args.review, args.output)['asset_sha256'], indent=2))
