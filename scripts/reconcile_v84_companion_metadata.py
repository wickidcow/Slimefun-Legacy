#!/usr/bin/env python3
"""Prepare a review-only successor to the pinned v84 companion archives.

Never changes the Java pack, numeric mappings, or Geyser payloads. The returned
YAML requires separate core integration (including any embedded digest pins).
No release or installation is authorized by this transformation.
"""
import argparse
import hashlib
import io
import json
from pathlib import Path
import re
import zipfile

if __package__:
    from . import verify_v84_geyser_coverage as coverage_gate
    from .verify_v84_mapping_collisions import EXTERNAL, MAPPING_DIR
else:
    import verify_v84_geyser_coverage as coverage_gate
    from verify_v84_mapping_collisions import EXTERNAL, MAPPING_DIR

JAVA = '63dc11366515823a842e8bfa4c15c6d7cd54e35b0b37b0c3566eda52713d3d18'
MODELS = '90b94f1fbe85ff7d0ec2bd7dc64dfa96de36d7898da7e41961f3fe8eeabee1db'
GEYSER = '394f68cabcfa29fbb69696876f8d7af318509f4ec46baf51134896125aeeb63c'
MAP = 'ba69b7f29ddbfd608d5abf62448ecef96efb19735d479f0e5930e630daa49757'
OLD_JAVA = 'bc54fc5a60f9b576e90c4b2ce102344f517aa88717f50dedc1a67b917e9867ee'
MCPACK = '4e5c4fe09b6965386a63d25020b993751f29d5e48d4fc29911089f886c482b2f'
MODEL_NAME = 'SlimefunRP-item-models-yml.zip'
GEYSER_NAME = 'SlimefunLegacyRP_Geyser.zip'
PROVENANCE = 'AUDIT/provenance.json'


def require(ok, message):
    if not ok:
        raise ValueError(message)


def digest(raw):
    return hashlib.sha256(raw).hexdigest()


def blob(raw):
    return hashlib.sha1(b'blob ' + str(len(raw)).encode() + b'\0' + raw).hexdigest()


def replace_once(raw, old, new):
    require(raw.count(old) == 1, 'Expected exactly one metadata occurrence: ' + repr(old))
    return raw.replace(old, new, 1)


def members(raw):
    with zipfile.ZipFile(io.BytesIO(raw)) as archive:
        names = archive.namelist()
        require(len(names) == len(set(names)) and archive.testzip() is None, 'Invalid archive')
        return {name: archive.read(name) for name in names}


def rewrite(raw, changes):
    original = members(raw)
    require(set(changes) <= set(original), 'Unknown archive member')
    output = io.BytesIO()
    with zipfile.ZipFile(io.BytesIO(raw)) as source, zipfile.ZipFile(output, 'w') as target:
        target.comment = source.comment
        for entry in source.infolist():
            target.writestr(entry, changes.get(entry.filename, original[entry.filename]))
    result = output.getvalue()
    expected = original | changes
    require(members(result) == expected, 'Unexpected archive payload change')
    return result


def numeric_rows(raw):
    rows = {}
    for line in raw.decode().splitlines():
        if not line.strip() or line.startswith('#'):
            continue
        match = re.fullmatch(r'([^:#]+):\s*(\d+)\s*', line)
        require(match is not None, 'Unrecognized numeric row')
        key, value = match.groups()
        require(key not in rows and int(value) > 0, 'Invalid numeric row')
        rows[key] = int(value)
    return rows


def upgrade_guide(raw):
    """Replace the outdated always-on behavior in the pinned model companion."""
    start = b'FRESH SERVERS\n'
    end = b'DISPLAY / DELIVERY PROBLEMS\n'
    require(raw.count(start) == raw.count(end) == 1 and raw.index(start) < raw.index(end),
            'Expected exactly one ordered upgrade guide section')
    instructions = b"""FRESH SERVERS
The core assigns supported model numbers to new items. Install the matching
Java pack to see the textures. Leave live repair off. No repair pass is needed.

UPGRADING AN EXISTING SERVER
Keep your original plugins/Slimefun/item-models.yml. Doctor uses it to recognize
old model numbers and preserve custom values. If only artwork changed, merge or
replace the client pack and reconnect first. Unchanged IDs need no item repair.

1. Back up the server and enter maintenance mode. Preview the changes.
    /sf doctor rp status
    /sf doctor rp refresh scan
   Review conflicts, unsupported storage and deferred items before continuing.
2. To adopt the numeric map, prepare the update.
    /sf doctor rp refresh confirm
   Stop normally and restart with the matching core and pack. Doctor runs one
   repair pass after setup. Live repair stays off.
3. Wait for the pass to finish, review the log and scan again.
    /sf doctor rp status
    /sf doctor rp refresh scan
   If more eligible items are now available, repeat the authorized pass on demand.
    /sf doctor rp resume

OPTIONAL LIVE REPAIR DURING AN UPGRADE
After setup, you can also update eligible items as players join and storage
loads. Enable this only while upgrading, for the current server session.
    /sf doctor rp live confirm
Check progress and turn live repair off when you finish.
    /sf doctor rp status
    /sf doctor rp off
Turning it off keeps your backups and completed changes. Live repair starts off
after every restart. A clean scan only covers reachable items. Offline players,
unloaded containers, private addon storage and custom models can remain pending.
Do not force-load the world or repeat confirmation to clear conflicts.

"""
    raw = raw[:raw.index(start)] + instructions + raw[raw.index(end):]
    return replace_once(raw, b'Commands\nchecked against v84 integration source '
                        b'cc6b3c8fd21ecac665c0a7037a75f9851eec349b;\n'
                        b"verify the final release's supported syntax before confirming any operation.",
                        b"Check the commands\nagainst your exact v84 build before confirming any repair.")


def reconcile(java, models, geyser, core_map):
    for name, raw, pin in (('Java', java, JAVA), ('models', models, MODELS),
                           ('Geyser', geyser, GEYSER), ('core map', core_map, MAP)):
        require(digest(raw) == pin, 'Unexpected input bytes: ' + name)
    m, g = members(models), members(geyser)
    require(set(m) == {'item-models.yml', 'README.txt', 'SHA256SUMS.txt'}, 'Unexpected model members')
    require(m['item-models.yml'] == core_map, 'Core and model ZIP mismatch')
    mcpack = 'Geyser-Spigot/packs/SlimefunBedrockRP_1.0.9.mcpack'
    require(digest(g[mcpack]) == MCPACK, 'Unexpected mcpack')
    before = json.loads(g[PROVENANCE])
    for key, pin in (('input_java_sha256', JAVA), ('input_models_yaml_sha256', MAP),
                     ('input_models_zip_sha256', MODELS), ('slimefun_mcpack_sha256', MCPACK)):
        require(before[key] == pin, 'Incorrect incoming provenance: ' + key)
    require(before['legacy_pack_version'] == [1, 0, 9], 'Incorrect pack version')
    updated_map = replace_once(core_map, ('# Java pack SHA-256: ' + OLD_JAVA).encode(),
                               ('# Java pack SHA-256: ' + JAVA).encode())
    rows = numeric_rows(core_map)
    require(len(rows) == 2596 and numeric_rows(updated_map) == rows, 'Numeric assignments changed')
    guide = replace_once(m['README.txt'], b'Bedrock pack version is 1.0.8.', b'Bedrock pack version is 1.0.9.')
    guide = replace_once(guide, b'Keep live players out\n   during any confirmed operation.',
                         b'Keep players out\n   during the initial repair pass.')
    guide = upgrade_guide(guide)
    checks = replace_once(m['SHA256SUMS.txt'], MAP.encode(), digest(updated_map).encode())
    updated_models = rewrite(models, {'item-models.yml': updated_map, 'README.txt': guide,
                                      'SHA256SUMS.txt': checks})
    readme = replace_once(g['README.txt'], b'Install only the 1.0.8 Slimefun pack; keep older version backed up outside active packs.',
                          b'Historical 1.0.8 change; for this candidate install only 1.0.9, as directed above.')
    readme = replace_once(
        readme,
        b'Only documentation and provenance changed from the 1.0.8 candidate; all\n'
        b'mcpack and mapping bytes are unchanged. Qualification still outstanding.',
        b'Version 1.0.9 adds 49 IE2 mappings and matching inventory icons to 1.0.8.\n'
        b'Replace both the Slimefun pack and its mappings. Keep only one Slimefun pack active.\n'
        b'Of 2,596 assigned IDs, 2,247 have a numeric mapping. The remaining 349 need\n'
        b'separate visual checks. Client testing and release review are pending.')
    # The pinned 1.0.9 provenance retained the pre-IE2 coverage count.
    # Count assigned IDs with at least one mapping, independent of carrier multiplicity.
    pairs = {(carrier, entry['custom_model_data'])
             for name, raw in g.items()
             if name.startswith(MAPPING_DIR) and name.endswith('.json') and name != EXTERNAL
             for carrier, entries in json.loads(raw).get('items', {}).items()
             for entry in entries}
    with zipfile.ZipFile(io.BytesIO(g[mcpack])) as pack:
        atlas = json.loads(pack.read('textures/item_texture.json'))['texture_data']
    measured = coverage_gate.measure(rows, pairs, len(atlas))
    field = 'assigned_slimefun_ids_with_mapped_number'
    require(coverage_gate.problems(before, measured) == ['Geyser provenance coverage differs: ' + field]
            and before['counts'][field] == 2198 and measured[field] == 2247,
            'Unexpected pinned numeric coverage')
    provenance = dict(before)
    provenance['counts'] = {**before['counts'], field: measured[field]}
    provenance['input_models_yaml_sha256'] = digest(updated_map)
    provenance['input_models_zip_sha256'] = digest(updated_models)
    provenance['v84_companion_metadata_proposal'] = {
        'prior_geyser_sha256': GEYSER,
        'prior_models_zip_sha256': MODELS,
        'prior_models_yaml_sha256': MAP,
        'proposed_core_map_git_blob': blob(updated_map),
        'note': 'Guide, checksums and numeric coverage metadata updated. All release gates remain pending.',
    }
    updated_geyser = rewrite(geyser, {'README.txt': readme, PROVENANCE: (json.dumps(provenance, indent=2) + '\n').encode()})
    return updated_map, updated_models, updated_geyser


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    for name in ('java', 'models', 'geyser', 'core-map', 'output'):
        parser.add_argument('--' + name, required=True, type=Path)
    args = parser.parse_args()
    outputs = reconcile(*(p.read_bytes() for p in (args.java, args.models, args.geyser, args.core_map)))
    args.output.mkdir(parents=True, exist_ok=True)
    names = ('item-models.yml', MODEL_NAME, GEYSER_NAME)
    require(not any((args.output / name).exists() for name in names), 'Refusing to overwrite existing output')
    for name, raw in zip(names, outputs):
        with (args.output / name).open('xb') as target:
            target.write(raw)
        print(name, len(raw), digest(raw))
    print('Proposed core YAML blob:', blob(outputs[0]))
    print('REVIEW ONLY: not a qualified pack set or an approved core map.')


if __name__ == '__main__':
    main()
