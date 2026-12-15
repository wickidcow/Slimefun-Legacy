"""Bind distribution review to every exact outer Geyser archive member."""
import hashlib
import io
import re
import stat
from zipfile import ZipFile


def require(ok, message):
    if not ok:
        raise ValueError(message)


def digest(raw):
    return hashlib.sha256(raw).hexdigest()


def role(name, primary):
    parts = name.split('/')
    if name == primary:
        return 'primary-pack'
    # Only these exact root files are emitted by the official v84 finalizer.
    # They still need their own distribution decisions and evidence.
    if name == 'SHA256SUMS.txt':
        return 'checksum-manifest'
    if name == 'LICENSE.txt':
        return 'distribution-license'
    if len(parts) == 3 and parts[:2] == ['Geyser-Spigot', 'packs']:
        return 'companion-pack' if name.lower().endswith(('.mcpack', '.zip')) else 'unknown'
    if len(parts) == 3 and parts[:2] == ['Geyser-Spigot', 'custom_mappings']:
        return 'mapping' if name.endswith('.json') else 'unknown'
    if parts[0] == 'AUDIT' or name in ('README.txt', 'INSTALL.md'):
        return 'documentation'
    return 'unknown'


def check_root_documents(members):
    if 'LICENSE.txt' in members:
        require(members['LICENSE.txt']['size'] > 0, 'Empty distribution license')
    if 'SHA256SUMS.txt' in members:
        # The outer manifest covers every other file, including evidence and
        # license. Verify the identical ordered bytes even during preflight.
        expected = ''.join(row['sha256'] + '  ' + name + '\n'
                           for name, row in sorted(members.items())
                           if name != 'SHA256SUMS.txt').encode('utf-8')
        actual = members['SHA256SUMS.txt']
        require(actual['size'] == len(expected) and actual['sha256'] == digest(expected),
                'Geyser member checksum manifest does not cover the exact archive')


def inventory(raw, primary):
    """Use the same immutable bytes already validated by the pack-set verifier."""
    members, seen = {}, set()
    with ZipFile(io.BytesIO(raw)) as archive:
        for entry in archive.infolist():
            name = entry.filename.rstrip('/')
            require(name and '\\' not in name and ':' not in name
                    and all(p not in ('', '.', '..') for p in name.split('/')),
                    'Unsafe member: ' + name)
            require(name.casefold() not in seen, 'Duplicate/case-colliding member: ' + name)
            seen.add(name.casefold())
            require(not stat.S_ISLNK(entry.external_attr >> 16) and not entry.flag_bits & 1,
                    'Unsupported ZIP member: ' + name)
            if not entry.is_dir():
                members[name] = {'sha256': digest(archive.read(entry)), 'size': entry.file_size,
                                 'role': role(name, primary)}
    require(isinstance(primary, str) and primary in members and re.fullmatch(
        r'Geyser-Spigot/packs/SlimefunBedrockRP_\d+\.\d+\.\d+\.mcpack', primary),
        'Missing or invalid primary pack')
    check_root_documents(members)
    return {'schema': 1, 'archive_sha256': digest(raw), 'primary': primary, 'members': members}


def valid_digest(value):
    return isinstance(value, str) and re.fullmatch(r'[0-9a-f]{64}', value) is not None


def preflight_review(receipt, archive_sha256, primary, primary_sha256):
    """Reject incomplete committed reviews before builds/downloads; not a byte census."""
    require(isinstance(receipt, dict) and type(receipt.get('schema')) is int
            and receipt['schema'] == 1, 'Missing or invalid Geyser member review')
    require(valid_digest(archive_sha256) and receipt.get('archive_sha256') == archive_sha256
            and receipt.get('primary') == primary, 'Geyser review refers to another archive')
    require(isinstance(primary, str) and re.fullmatch(
        r'Geyser-Spigot/packs/SlimefunBedrockRP_\d+\.\d+\.\d+\.mcpack', primary),
        'Missing or invalid primary pack')
    reviewed = receipt.get('members')
    require(isinstance(reviewed, dict) and primary in reviewed,
            'Geyser review must include the primary pack')
    seen = set()
    for name, row in reviewed.items():
        require(isinstance(name, str) and name and '\\' not in name and ':' not in name
                and all(p not in ('', '.', '..') for p in name.split('/')),
                'Unsafe reviewed member: ' + repr(name))
        require(name.casefold() not in seen, 'Duplicate/case-colliding reviewed member: ' + name)
        seen.add(name.casefold())
        expected_role = role(name, primary)
        require(expected_role != 'unknown', 'Unrecognized distribution member: ' + name)
        require(isinstance(row, dict) and type(row.get('size')) is int and row['size'] >= 0
                and valid_digest(row.get('sha256')) and row.get('role') == expected_role,
                'Member identity differs: ' + name)
        require(row.get('decision') == 'approved-for-general-distribution', 'Unapproved member: ' + name)
        evidence = row.get('evidence')
        require(isinstance(evidence, str) and re.fullmatch(r'https://[^\s/]+/\S+', evidence),
                'Missing review evidence reference: ' + name)
    check_root_documents(reviewed)
    require(valid_digest(primary_sha256) and reviewed[primary]['sha256'] == primary_sha256,
            'Reviewed primary pack digest differs from pinned mcpack')
    return len(reviewed)


def verify_review(actual, receipt):
    primary = actual['primary']
    preflight_review(receipt, actual['archive_sha256'], primary, actual['members'][primary]['sha256'])
    reviewed = receipt['members']
    require(set(reviewed) == set(actual['members']),
            'Geyser review must cover exactly every packaged file')
    for name, identity in actual['members'].items():
        require(all(reviewed[name].get(k) == v for k, v in identity.items()),
                'Member identity differs: ' + name)
    return len(reviewed)
