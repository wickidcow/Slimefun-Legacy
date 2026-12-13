"""Bind the pinned Java particle update to its review companions, preserving every runtime Geyser byte."""
import argparse
import io
import json
import zipfile
from pathlib import Path

if __package__:
    from . import rebind_v84_geyser_review as prior
    from . import repair_v84_java_fallbacks as selectors
else:
    import rebind_v84_geyser_review as prior
    import repair_v84_java_fallbacks as selectors

base, gate = prior.base, prior.gate
JAVA = 'a7cfeb06c4aac8764c34f4db9a522daa5c0a5b111873745c7d967ef00ccbc242'
PREVIOUS = {**prior.REPAIRED, 'geyser': prior.GEYSER}


def rebind_models(models):
    files = base.members(models)
    source = files[gate.MAP_NAME]
    gate.require(gate.sha(source) == prior.MAP, 'Unexpected source map')
    mapping = base.replace_once(source, PREVIOUS['java'].encode(), JAVA.encode())
    numbers = gate.parse_map(mapping)
    gate.require(numbers == gate.parse_map(source) and len(numbers) == 2596, 'Changed numeric assignments')
    sums = base.replace_once(files['SHA256SUMS.txt'], PREVIOUS['java'].encode(), JAVA.encode())
    sums = base.replace_once(sums, prior.MAP.encode(), gate.sha(mapping).encode())
    return mapping, base.rewrite(models, {gate.MAP_NAME: mapping, 'SHA256SUMS.txt': sums})


def rebind_geyser(archive, mapping, models):
    files = base.members(archive)
    audit = gate.unique_json(files[base.PROVENANCE])
    audit['java_particle_review'] = {
        'previous_archives_sha256': PREVIOUS,
        'previous_map_sha256': prior.MAP,
        'core_map_git_blob': base.blob(mapping),
        'note': 'Only Java model particle aliases changed. Numeric assignments and Geyser payloads are unchanged.',
    }
    audit.update(input_java_sha256=JAVA, input_models_yaml_sha256=gate.sha(mapping),
                 input_models_zip_sha256=gate.sha(models))
    result = base.rewrite(archive, {base.PROVENANCE: (json.dumps(audit, indent=2) + '\n').encode()})
    updated = base.members(result)
    gate.require(files.keys() == updated.keys() and len(files) == 36
                 and sum(name.startswith('Geyser-Spigot/') for name in files) == 29
                 and {name for name in files if files[name] != updated[name]} == {base.PROVENANCE}
                 and gate.sha(updated[prior.PRIMARY]) == base.MCPACK, 'Geyser payload drift')
    return result


def build(review, java, clients, output):
    gate.require(not output.exists() and not output.is_symlink(), 'Output already exists')
    previous = {k: prior.read_pinned(review / gate.NAMES[k], pin) for k, pin in PREVIOUS.items()}
    current = {'java': prior.read_pinned(java, JAVA)}
    mapping, current['models'] = rebind_models(previous['models'])
    current['geyser'] = rebind_geyser(previous['geyser'], mapping, current['models'])
    checks = {}
    with zipfile.ZipFile(io.BytesIO(current['java'])) as pack:
        for label, pin in selectors.CLIENTS.items():
            raw = prior.read_pinned(clients / (label + '.jar'), pin)
            with zipfile.ZipFile(io.BytesIO(raw)) as client:
                checks[label] = selectors.audit(pack, client, gate.parse_map(mapping), repaired=True)
    manifest = {
        'schema': 1, 'release': '4.1.84', 'status': 'STAGING',
        'assets': {k: {'name': gate.NAMES[k], 'size': len(data), 'sha256': gate.sha(data)}
                   for k, data in current.items()},
        'model_map_sha256': gate.sha(mapping), 'mapping_count': 2596, 'geyser_mapping_count': 2580,
        'slimefun_mcpack': {'path': prior.PRIMARY, 'sha256': base.MCPACK},
        'official_source': None, 'review_evidence': {}, 'geyser_member_review': None,
        'notes': 'Java head and copper trim fallbacks plus 21 model particle aliases. '
                 'All 2596 assignments, 106 migration aliases and 29 Geyser runtime files are unchanged. '
                 '349 assignments lack matching Geyser numbers. Official source, rights, per-file distribution, '
                 'runtime, gameplay, storage and coordinated shop migration reviews remain open.'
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
    for name, result in [('proposed-pack-set.json', manifest), ('static-review.json', report),
                         ('selector-review.json', checks),
                         ('member-inventory.json', gate.member_review.inventory(current['geyser'], prior.PRIMARY))]:
        with (output / name).open('x', encoding='utf-8') as target:
            target.write(json.dumps(result, indent=2) + '\n')
    return report


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    for name in ('review', 'java', 'clients', 'output'):
        parser.add_argument('--' + name, type=Path, required=True)
    args = parser.parse_args()
    print(json.dumps(build(args.review, args.java, args.clients, args.output)['asset_sha256'], indent=2))
