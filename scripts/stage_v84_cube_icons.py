"""Add six inventory-only mappings to a fresh, review-only Geyser companion."""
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


def encode(data):
    return (json.dumps(data, indent=2) + '\n').encode()


def extend(archive, evidence):
    files = base.members(archive)
    definitions = gate.unique_json(files[DEFINITIONS])
    gate.require(definitions['format_version'] == 2, 'Unexpected mapping format')
    merged = io.StringIO()
    appended = csv.writer(merged, lineterminator='\n')
    coverage = list(csv.reader(io.StringIO(files[COVERAGE].decode())))
    cases = evidence['cases']
    gate.require(cases.keys() == cubes.CASES.keys(), 'Missing reviewed cube mapping')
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
        appended.writerow([key, number, identifier, icon, '', 'cube_inventory_alias', 'paired Java pack', '', 0])
        matches = [r for r in coverage if r[:3] == [item, str(number), carrier]]
        gate.require(len(matches) == 1 and matches[0][3] == 'missing_or_vanilla_model', 'Coverage drift for ' + item)
        matches[0][3] = 'cube_inventory_alias'
        matches[0][5:] = [row['java'], 'flat inventory icon only, client behavior unverified']
    updated = io.StringIO()
    csv.writer(updated, lineterminator='\n').writerows(coverage)
    audit = gate.unique_json(files[base.PROVENANCE])
    audit['cube_inventory_review'] = evidence
    audit['counts'].update(total_slimefun_mappings=2586, assigned_slimefun_ids_with_mapped_number=2253,
                           cube_inventory_aliases=6)
    guide = base.replace_once(files['README.txt'], b'All 29 Geyser runtime files match the previous 1.0.9 review.',
                              b'Only SlimefunLegacy-v84-additions.json changed in the runtime files. '
                              b'The five original Compressed Cobblestone tiers and Machine Core now use '
                              b'existing flat inventory icons. No new mcpack, block geometry or UUID is required.')
    guide = base.replace_once(guide, b'2580 unique Slimefun carrier/CMD mappings',
                              b'2586 unique Slimefun carrier/CMD mappings with six inventory aliases')
    guide = base.replace_once(guide, b'2,247 have a numeric mapping. The remaining 349 need\nseparate visual checks.',
                              b'2,253 have a numeric mapping. The other 343 lack a matching number.\n'
                              b'Check all five tiers and Machine Core with a Bedrock client.')
    result = base.rewrite(archive, {DEFINITIONS: encode(definitions), MERGED: files[MERGED] + merged.getvalue().encode(),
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
        'model_map_sha256': cubes.YAML, 'mapping_count': 2596, 'geyser_mapping_count': 2586,
        'slimefun_mcpack': {'path': prior.PRIMARY, 'sha256': cubes.MCPACK},
        'official_source': None, 'review_evidence': {}, 'geyser_member_review': None,
        'notes': 'Java head, copper trim and particle repairs unchanged. Six Geyser inventory aliases added. '
                 'All 2596 assignments, 106 migration aliases and mcpack bytes are unchanged. '
                 '343 assignments lack matching Geyser numbers. Official source, rights, per-file distribution, '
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
                 and len(coverage['unrepresented_slimefun_ids']) == 343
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
