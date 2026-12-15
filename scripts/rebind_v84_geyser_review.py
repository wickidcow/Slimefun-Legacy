#!/usr/bin/env python3
"""Pair the Java fallback repair with the review-only 1.0.9 Geyser companion.

Use the original three archives from the December 11 review as --review, the
outputs of repair_v84_java_fallbacks.py as --repaired and a new --output directory.
No server, release manifest or distribution decisions are modified.
"""
import argparse
import json
from pathlib import Path

if __package__:
    from . import reconcile_v84_companion_metadata as base
    from . import verify_v84_pack_set as gate
else:
    import reconcile_v84_companion_metadata as base
    import verify_v84_pack_set as gate

REVIEW = {
    'java': '144f4d5dabc9fa86803cf7b1cd01a8375d1db89bfb94cf2b459ecef61b90de81',
    'models': 'd6b7d921ad42a03990b7a1adfe09ca248e43a0505388b32c02b7178b52af1d84',
    'geyser': '696bef7b0a2a1f8e6ea08fb20fce2d33ab8ec10058cd08f0ac7641f2f714c96c',
}
REPAIRED = {
    'java': 'bf19a092f57776296d294a269ba10b67a36fdf04db2ab949ecdf04e0a3b2465b',
    'models': '37a18da7c25788bbc8350474f74761e7e96c9d1c7cbcd7cd9b5d8c8d1c80f574',
}
MAP = 'cf392988d127240cb9dd8a2c72ec87f8c7f8a04523b44ce189f8ba2d1a164805'
PRIMARY = 'Geyser-Spigot/packs/SlimefunBedrockRP_1.0.9.mcpack'
GEYSER = 'b9942f4bc8b2fc1415b192f5926d6bbf45fa69a3d3d0dcd141aa484802b62690'


def read_pinned(path, sha):
    gate.require(path.is_file() and not path.is_symlink(), 'Expected ordinary file ' + path.name)
    data = path.read_bytes()
    gate.require(gate.sha(data) == sha, 'Unexpected input ' + path.name)
    return data


def updated_companion(previous, mapping):
    files = base.members(previous)
    audit = gate.unique_json(files[base.PROVENANCE])
    audit['java_fallback_review'] = {
        'previous_archives_sha256': REVIEW,
        'previous_map_sha256': audit['input_models_yaml_sha256'],
        'core_map_git_blob': base.blob(mapping),
        'note': 'Java player head and copper chestplate fallbacks corrected. '
                'No numeric assignment or Geyser runtime file changed. '
                'Client, runtime and distribution review remains open.',
    }
    audit.update(input_java_sha256=REPAIRED['java'], input_models_zip_sha256=REPAIRED['models'],
                 input_models_yaml_sha256=gate.sha(mapping))
    guide = base.replace_once(
        files['README.txt'],
        'Uses your exact original v4.1.78–v4.1.83 release ZIP and the owner-reviewed SlimefunLegacyRPv2 Java pack '
        'plus paired item-models.yml. Java files are unchanged.'.encode(),
        b'This review pairs the Java player head and copper chestplate fixes with the matching item-models.yml. '
        b'All 29 Geyser runtime files match the previous 1.0.9 review. '
        b'Client, runtime and distribution review remains open.')
    guide = base.replace_once(
        guide,
        b'The manifest header/module versions are now 1.0.8, with original UUIDs retained.\n'
        b'If already using the 1.0.7 mapping files, only replace the Slimefun mcpack; do not\n'
        b'keep both versions in the active packs directory.',
        b'The 1.0.8 update retained the original UUIDs. For this 1.0.9 test, replace both\n'
        b'the pack and its matching mappings. Keep only one Slimefun pack active.')
    candidate = base.rewrite(previous, {
        base.PROVENANCE: (json.dumps(audit, indent=2) + '\n').encode(),
        'README.txt': guide,
    })
    updated = base.members(candidate)
    gate.require(updated.keys() == files.keys() and len(files) == 36
                 and sum(name.startswith('Geyser-Spigot/') for name in files) == 29
                 and {name for name in files if files[name] != updated[name]} == {base.PROVENANCE, 'README.txt'},
                 'Unexpected Geyser member change')
    gate.require(gate.sha(updated[PRIMARY]) == base.MCPACK, 'Unexpected primary mcpack')
    return candidate


def build(review, repaired, output):
    gate.require(not output.exists() and not output.is_symlink(), 'Output already exists')
    prior = {key: read_pinned(review / gate.NAMES[key], digest) for key, digest in REVIEW.items()}
    current = {key: read_pinned(repaired / gate.NAMES[key], digest) for key, digest in REPAIRED.items()}
    mapping = read_pinned(repaired / gate.MAP_NAME, MAP)
    old = base.members(prior['models'])[gate.MAP_NAME]
    gate.require(mapping == base.replace_once(old, REVIEW['java'].encode(), REPAIRED['java'].encode())
                 and base.members(current['models'])[gate.MAP_NAME] == mapping, 'Unexpected model map change')
    current['geyser'] = updated_companion(prior['geyser'], mapping)
    gate.require(gate.sha(current['geyser']) == GEYSER, 'Geyser review archive drift')
    manifest = {
        'schema': 1, 'release': '4.1.84', 'status': 'STAGING',
        'assets': {k: {'name': gate.NAMES[k], 'size': len(v), 'sha256': gate.sha(v)} for k, v in current.items()},
        'model_map_sha256': MAP, 'mapping_count': 2596, 'geyser_mapping_count': 2580,
        'slimefun_mcpack': {'path': PRIMARY, 'sha256': base.MCPACK},
        'official_source': None, 'review_evidence': {}, 'geyser_member_review': None,
        'notes': 'Java player head and copper chestplate fallback review. '
                 'All 29 Geyser runtime files match the 1.0.9 review archive 696bef7b. '
                 'Official source, rights, per-file distribution, runtime and client review remain pending.'
    }
    output.mkdir()
    paths = {k: output / name for k, name in gate.NAMES.items()}
    for key, data in current.items():
        with paths[key].open('xb') as target:
            target.write(data)
    report = gate.verify(manifest, mapping, paths)
    gate.require(not report['unresolved_companion_metadata'] and report['unresolved_operator_directions']
                 == ['Operator guide still lacks final release qualification status'], 'Review status drift')
    with (output / gate.MAP_NAME).open('xb') as target:
        target.write(mapping)
    for name, data in [('proposed-pack-set.json', manifest), ('static-review.json', report),
                       ('member-inventory.json', gate.member_review.inventory(current['geyser'], PRIMARY))]:
        with (output / name).open('x', encoding='utf-8') as target:
            target.write(json.dumps(data, indent=2, sort_keys=True) + '\n')
    return report


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    for name in ('review', 'repaired', 'output'):
        parser.add_argument('--' + name, type=Path, required=True)
    args = parser.parse_args()
    print(json.dumps(build(args.review, args.repaired, args.output)['asset_sha256'], indent=2))
