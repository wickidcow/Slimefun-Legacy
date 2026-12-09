#!/usr/bin/env python3
"""Assemble an exact, non-publishable addon cohort for disposable Albion tests."""
import argparse
import copy
import hashlib
import io
import json
from pathlib import Path
import re
import zipfile

BASE = 'SF_Addons_1.21.11-26.3.zip'
MANIFEST = 'SF_ADDON_MANIFEST.json'
BASE_SOURCE = '27ef24e3c8912c6a57c87ab8fdd8f64ab29242a2'
BASE_SHA = '9cf9b634ef892e275f59b3ae67d2992ffd52040f5c4eb66daba2ea9bf311c2de'
BASE_OUTER = (26773529, '197072eab5b97fa5833138c7556ed47e13a397e55d0b92715570a6a3f7224473')
PINS = {
    'fluffymachines': ('wickidcow/SF_FluffyMachines', 'FluffyMachines', '26.2.27',
                     'afed496d7d86a108bf8ea8d05ee5d69a80b3cc46', 48062582119, 16169468395,
                     417293, '816caf837dcd3c6f28a6897cb624d9cebf24f0c089aac8d6349c304152f346ea'),
    'infinityexpansion2': ('wickidcow/SF_InfinityExpansion2', 'InfinityExpansion2', '2.0.25',
                          '3ebe58322a8813d1bad892e2c608bde4cb0c6509', 48121081230, 16195780941,
                          1822647, 'e2ece51189f8146dc128539bd2dfd28b947192ca26427c88c44c0c2c905200af'),
    'justenoughguide': ('wickidcow/SF_JustEnoughGuide', 'JustEnoughGuide', '2.1.77',
                       '523a29316fd1d73e41b56ead807eb225313f0c34', 48175753264, 16222994774,
                       5402741, 'ec182878654ed512a8aab209f0e09c21c04259ccd24d4f0561461749e0b00b6b'),
}


def require(ok, message):
    if not ok:
        raise ValueError(message)


def sha(data):
    return hashlib.sha256(data).hexdigest()


def archive(data):
    z = zipfile.ZipFile(io.BytesIO(data))
    names = z.namelist()
    require(len(names) == len(set(names)) and z.testzip() is None, 'Duplicate or corrupt archive')
    require(all(not n.startswith('/') and '\\' not in n and '..' not in n.split('/') for n in names),
            'Unsafe archive member')
    return z


def verify_jar(data, plugin, version):
    with archive(data) as jar:
        descriptor = jar.read('plugin.yml').decode()
        for key, expected in (('name', plugin), ('version', version)):
            rows = re.findall(r'(?m)^' + key + r':\s*[\'\"]?([^\s\'\"#]+)[\'\"]?\s*$', descriptor)
            require(rows == [expected], 'Wrong plugin ' + key + ': ' + plugin)
        classes = [n for n in jar.namelist() if n.endswith('.class')]
        require(bool(classes), 'Missing classes: ' + plugin)
        for name in classes:
            raw = jar.read(name)
            require(raw[:4] == b'\xca\xfe\xba\xbe' and len(raw) >= 8 and int.from_bytes(raw[6:8], 'big') <= 65,
                    'Wrong classfile target: ' + name)


def verify_source_receipt(pin, run, artifact):
    repo, plugin, version, head, run_id, artifact_id, size, digest = pin
    require(run.get('id') == run_id and run.get('head_sha') == head
            and run.get('repository', {}).get('full_name') == repo
            and run.get('head_repository', {}).get('full_name') == repo
            and run.get('status') == 'completed' and run.get('conclusion') == 'success'
            and run.get('event') in ('push', 'pull_request') and run.get('run_attempt') == 1,
            'Source workflow receipt mismatch: ' + repo)
    require(artifact.get('id') == artifact_id and artifact.get('expired') is False
            and artifact.get('size_in_bytes') == size and artifact.get('digest') == 'sha256:' + digest
            and artifact.get('workflow_run', {}).get('id') == run_id
            and artifact.get('workflow_run', {}).get('head_sha') == head,
            'Artifact receipt mismatch: ' + repo)


def stage(outer, replacements, core_source):
    require(re.fullmatch('[0-9a-f]{40}', core_source) is not None, 'Missing exact core source')
    require((len(outer), sha(outer)) == BASE_OUTER, 'Original outer artifact mismatch')
    with archive(outer) as wrapper:
        require(wrapper.namelist() == [BASE], 'Unexpected original artifact members')
        inner = wrapper.read(BASE)
    require(sha(inner) == BASE_SHA, 'Original inner bundle mismatch')
    require(set(replacements) == set(PINS), 'Wrong replacement roster')
    with archive(inner) as baseline:
        manifest = json.loads(baseline.read(MANIFEST))
        rows = manifest['addons']
        require(manifest['bundle_revision'] == 160 and manifest['core_source_commit'] == BASE_SOURCE,
                'Wrong baseline bundle revision/source')
        require(len(rows) == len({r['repository'] for r in rows}) == len({r['slug'] for r in rows}) == 45,
                'Expected 45 unique baseline addons')
        names = {r['jar'] for r in rows}
        require(len(names) == 45 and names == {n for n in baseline.namelist() if n.endswith('.jar')},
                'Wrong baseline JAR roster')
        for row in rows:
            require(sha(baseline.read(row['jar'])) == row['sha256'], 'Baseline JAR mismatch: ' + row['jar'])
        output = copy.deepcopy(manifest)
        output.update(bundle='Albion-v84-DIAGNOSTIC-NOT-FOR-PRODUCTION.zip',
                      build_mode='albion-diagnostic-overlay', eligible_for_release=False,
                      core_source_commit=core_source, base_bundle_sha256=BASE_SHA,
                      base_bundle_core_source=BASE_SOURCE)
        data = {}
        receipts = []
        for row in output['addons']:
            original = baseline.read(row['jar'])
            slug = row['slug']
            if slug not in PINS:
                data[row['jar']] = original
                continue
            repo, plugin, version, head, run_id, artifact_id, size, digest = PINS[slug]
            raw = replacements[slug]
            require(row['repository'] == repo and (len(raw), sha(raw)) == (size, digest),
                    'Exact replacement mismatch: ' + slug)
            verify_jar(raw, plugin, version)
            name = f"SF_{row['artifact_base']}{version}.jar"
            receipt = dict(repository=repo, source=head, run_id=run_id, artifact_id=artifact_id,
                           bytes=size, sha256=digest, version=version, old_jar=row['jar'],
                           old_sha256=row['sha256'], jar=name)
            receipts.append(receipt)
            for key in ('published_artifact', 'published_api_version', 'source_build_sha256'):
                row.pop(key, None)
            row.update(jar=name, commit=head, version=version, sha256=digest,
                       source_jar=name, diagnostic_preview=receipt)
            data[name] = raw
        require(len(data) == 45 and len(receipts) == 3, 'Overlay roster mismatch')
        output['diagnostic_replacements'] = receipts
        output['pending_addon_updates'] = list(output.get('pending_addon_updates', [])) + [
            {'repository': 'wickidcow/SF_NetworksExp', 'target_version': '1.0.71',
             'reason': 'Private storage migration not integrated; retained published 1.0.70 only for diagnostic.'}]
        data[MANIFEST] = (json.dumps(output, indent=2) + '\n').encode()
        data['COMPATIBILITY.txt'] = b'DIAGNOSTIC ONLY. Not a release or Albion production install. Three unpublished addon candidates. Networks migration pending.\n'
        data['SHA256SUMS.txt'] = ''.join(f'{sha(raw)}  {name}\n' for name, raw in sorted(data.items())).encode()
        buf = io.BytesIO()
        with zipfile.ZipFile(buf, 'w', zipfile.ZIP_DEFLATED) as z:
            for name, raw in sorted(data.items()):
                info = zipfile.ZipInfo(name, (1980, 1, 1, 0, 0, 0))
                z.writestr(info, raw, compress_type=zipfile.ZIP_DEFLATED)
    return buf.getvalue(), output


def main():
    p = argparse.ArgumentParser(description=__doc__)
    for name in ('original', 'inputs', 'output', 'receipt'):
        p.add_argument('--' + name, type=Path, required=True)
    p.add_argument('--core-source', required=True)
    p.add_argument('--verify-receipts', action='store_true', required=True)
    args = p.parse_args()
    for slug, pin in PINS.items():
        verify_source_receipt(pin, json.loads((args.inputs / (slug + '-run.json')).read_text()),
                              json.loads((args.inputs / (slug + '-artifact.json')).read_text()))
    raw, receipt = stage(args.original.read_bytes(),
                         {slug: (args.inputs / (slug + '.jar')).read_bytes() for slug in PINS},
                         args.core_source)
    with args.output.open('xb') as target:
        target.write(raw)
    with args.receipt.open('x') as target:
        json.dump(receipt, target, indent=2)
        target.write('\n')
    print('DIAGNOSTIC ONLY:', len(receipt['addons']), 'addons,', len(receipt['diagnostic_replacements']),
          'exact replacements, SHA-256', sha(raw))


if __name__ == '__main__':
    main()
