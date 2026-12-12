"""Add 21 inventory-only mappings to a fresh, review-only Geyser companion."""
import argparse
import csv
import io
import json
from pathlib import Path

if __package__:
    from . import rebind_v84_geyser_review as prior
    from . import verify_v84_cube_icons as cubes
else:
    import rebind_v84_geyser_review as prior
    import verify_v84_cube_icons as cubes

base, gate = prior.base, prior.gate
PINS = {'java': cubes.JAVA, 'models': 'ba74a44352c49cb22bcf6963b8851294522ff4697b1e9755f6703a7573d6801a',
        'geyser': cubes.GEYSER}
DEFINITIONS = 'Geyser-Spigot/custom_mappings/SlimefunLegacy-v84-additions.json'
MERGED = 'AUDIT/merged-mappings.csv'
COVERAGE = 'AUDIT/java-conversion-coverage.csv'
DIRECTORY = 'Geyser-Spigot/custom_mappings/'
EXTERNAL = DIRECTORY + 'albion_valhallammo_mappings.json'
REVIEWED = {'diamond': 1, 'iron_ingot': 1, 'netherite_chestplate': 1, 'enchanted_book': 6, 'paper': 19,
            'iron_hoe': 5, 'iron_sword': 27, 'lime_dye': 1, 'orange_dye': 1, 'netherite_ingot': 1,
            'netherite_leggings': 1}


def encode(data):
    return (json.dumps(data, indent=2) + '\n').encode()


def normalize_priorities(files):
    # A priority-10 lower bound outranks higher thresholds independent of their
    # distance. Restore normal sorting only where a reviewed higher row exists.
    external = gate.unique_json(files[EXTERNAL])['items']
    merged = files[MERGED]
    changes, corrections, counts = {}, [], {}
    for name, raw in files.items():
        if not name.startswith(DIRECTORY) or name == EXTERNAL or not name.endswith('.json'):
            continue
        doc = gate.unique_json(raw)
        edited = False
        for carrier, rows in doc.get('items', {}).items():
            material = carrier.removeprefix('minecraft:')
            if material not in REVIEWED:
                continue
            limits = []
            for item in external[carrier]:
                predicates = item['predicate']
                gate.require(len(predicates) == 1 and item.get('priority', 0) == 0 and item['model'] == carrier
                             and item.get('type') == 'definition', 'Unexpected competing definition')
                rule = predicates[0]
                limit = rule['threshold']
                gate.require(rule == {'type': 'range_dispatch', 'property': 'custom_model_data', 'threshold': limit,
                                      'scale': 1, 'index': 0} and 0 < limit < 2**24 and limit == int(limit),
                             'Unexpected competing threshold')
                limits.append(int(limit))
            for row in rows:
                number = row['custom_model_data']
                if row.get('priority', 0) == 0 or number >= max(limits):
                    continue
                gate.require(row.get('type') == 'legacy' and row.pop('priority') == 10, 'Wrong priority target')
                counts[material] = counts.get(material, 0) + 1
                corrections.append({'file': name, 'carrier': carrier, 'threshold': number,
                                    'previous_priority': 10, 'priority': 0})
                prefix = f'{carrier},{number},'.encode()
                matches = [line for line in merged.splitlines() if line.startswith(prefix)]
                gate.require(len(matches) == 1 and matches[0].endswith(b',10'), 'Priority audit drift')
                merged = base.replace_once(merged, matches[0] + b'\n', matches[0][:-2] + b'0\n')
                edited = True
        if edited:
            changes[name] = encode(doc)
    gate.require(counts == REVIEWED and len(changes) == 7, 'Unexpected priority corrections')
    return changes, merged, corrections


def extend(archive, evidence):
    files = base.members(archive)
    changes, original_rows, corrections = normalize_priorities(files)
    definitions = gate.unique_json(changes[DEFINITIONS])
    gate.require(definitions['format_version'] == 2, 'Unexpected mapping format')
    merged = io.StringIO()
    appended = csv.writer(merged, lineterminator='\n')
    coverage = list(csv.reader(io.StringIO(files[COVERAGE].decode())))
    cases = evidence['cases']
    gate.require(cases.keys() == cubes.CASES.keys(), 'Missing reviewed mapping')
    for item, (carrier, number, donor, other) in cubes.CASES.items():
        row = cases[item]
        key = 'minecraft:' + carrier
        icon = f'sfl_legacy.{donor}_{other}'
        gate.require((row['carrier'], row['model_number'], row['icon']) == (key, number, icon),
                     'Wrong route for ' + item)
        identifier = f'sfl_legacy:{carrier}_{number}'
        definition = dict(bedrock_identifier=identifier, bedrock_options={'icon': icon},
                          custom_model_data=number, display_name=item.replace('_', ' ').title(), type='legacy')
        definitions['items'].setdefault(key, []).append(definition)
        layered = item.endswith('_SINGULARITY')
        status = 'singularity_default_frame' if layered else 'cube_inventory_alias'
        previous = 'layered_or_missing_texture' if layered else 'missing_or_vanilla_model'
        appended.writerow([key, number, identifier, icon, '', status, 'paired Java pack', '', 0])
        matches = [r for r in coverage if r[:3] == [item, str(number), carrier]]
        gate.require(len(matches) == 1 and matches[0][3] == previous, 'Coverage drift for ' + item)
        matches[0][3] = status
        source = '|'.join(row['java']) if layered else row['java']
        matches[0][5:] = [source, 'flat inventory icon only, client behavior unverified']
    updated = io.StringIO()
    csv.writer(updated, lineterminator='\n').writerows(coverage)
    audit = gate.unique_json(files[base.PROVENANCE])
    audit['cube_inventory_review'] = evidence
    audit['priority_corrections'] = corrections
    audit['counts']['retained_priority_overrides'] = 104
    audit['counts'].update(total_slimefun_mappings=2601, assigned_slimefun_ids_with_mapped_number=2268,
                           cube_inventory_aliases=6, singularity_default_frames=15)
    guide = base.replace_once(files['README.txt'], b'All 29 Geyser runtime files match the previous 1.0.9 review.',
                              b'Seven Slimefun mapping files changed. Update all seven as a set. '
                              b'Five original Compressed Cobblestone tiers, Machine Core and 15 singularities now use '
                              b'existing flat inventory icons. No new mcpack, block geometry or UUID is required.')
    guide = base.replace_once(guide, b'2580 unique Slimefun carrier/CMD mappings',
                              b'2601 unique Slimefun carrier/CMD mappings with 21 inventory aliases')
    guide = base.replace_once(guide, b'2,247 have a numeric mapping. The remaining 349 need\nseparate visual checks.',
                              b'2,268 have a numeric mapping. The other 328 lack a matching number.\n'
                              b'Check all five tiers, Machine Core and the 15 singularities with a Bedrock client.')
    guide = base.replace_once(guide, b'(exact first float)',
                              b'(first float as a lower bound in Geyser 2.12.2)')
    guide += (b'\nINVENTORY REVIEW\nThese singularity icons show a static first frame. Diamond Singularity is '
              b'deferred to avoid hiding Infinite Machine Core. Infinity Singularity has different art. '
              b'Removing 64 priority overrides restores 96 Slimefun and 174 Valhalla selectors. '
              b'For upgrades from the preceding 1.0.9 review replace these seven mapping files only.\n'
              + ('\n'.join(sorted(x.removeprefix(DIRECTORY) for x in changes)) + '\n').encode() +
              b'Nonstandard model numbers and Java fallback resets can select a lower mapping. '
              b'Test any other packs and custom values on these carriers before deployment.\n')
    result = base.rewrite(archive, {**changes, DEFINITIONS: encode(definitions), MERGED: original_rows + merged.getvalue().encode(),
                                    COVERAGE: updated.getvalue().encode(), base.PROVENANCE: encode(audit),
                                    'README.txt': guide})
    updated_files = base.members(result)
    gate.require(gate.sha(updated_files[prior.PRIMARY]) == cubes.MCPACK, 'Unexpected mcpack change')
    return result


def build(review, output):
    gate.require(not output.exists() and not output.is_symlink(), 'Output already exists')
    data = {key: prior.read_pinned(review / gate.NAMES[key], digest) for key, digest in PINS.items()}
    mapping = cubes.pinned(base.members(data['models'])[gate.MAP_NAME], cubes.YAML)
    evidence = cubes.check(data['java'], data['geyser'], mapping)
    data['geyser'] = extend(data['geyser'], evidence)
    manifest = {
        'schema': 1, 'release': '4.1.84', 'status': 'STAGING',
        'assets': {k: {'name': gate.NAMES[k], 'size': len(v), 'sha256': gate.sha(v)} for k, v in data.items()},
        'model_map_sha256': cubes.YAML, 'mapping_count': 2596, 'geyser_mapping_count': 2601,
        'slimefun_mcpack': {'path': prior.PRIMARY, 'sha256': cubes.MCPACK},
        'official_source': None, 'review_evidence': {}, 'geyser_member_review': None,
        'notes': 'Java head, copper trim and particle repairs unchanged. 21 inventory mappings and 64 priority fixes. '
                 'All 2596 assignments, 106 migration aliases and mcpack bytes are unchanged. '
                 '328 assignments lack matching Geyser numbers. Official source, rights, per-file distribution, '
                 'runtime, gameplay, storage and coordinated shop migration reviews remain open.'
    }
    output.mkdir()
    paths = {k: output / name for k, name in gate.NAMES.items()}
    for key, value in data.items():
        with paths[key].open('xb') as target:
            target.write(value)
    report = gate.verify(manifest, mapping, paths)
    coverage = report['bedrock_numeric_coverage']
    gate.require(not report['unresolved_companion_metadata'] and report['ie2_exact_pairs_per_layer'] == 458
                 and len(coverage['unrepresented_slimefun_ids']) == 328
                 and cubes.CASES.keys().isdisjoint(coverage['unrepresented_slimefun_ids']), 'Review drift')
    for name, value in [('cube-icons.json', evidence), ('proposed-pack-set.json', manifest),
                        ('static-review.json', report),
                        ('member-inventory.json', gate.member_review.inventory(data['geyser'], prior.PRIMARY))]:
        (output / name).write_bytes(encode(value))
    return report


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--review', type=Path, required=True)
    parser.add_argument('--output', type=Path, required=True)
    args = parser.parse_args()
    print(json.dumps(build(args.review, args.output)['asset_sha256'], indent=2))
