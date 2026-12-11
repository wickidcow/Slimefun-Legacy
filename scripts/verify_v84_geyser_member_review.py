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
    if len(parts) == 3 and parts[:2] == ['Geyser-Spigot', 'packs']:
        return 'companion-pack' if name.lower().endswith(('.mcpack', '.zip')) else 'unknown'
    if len(parts) == 3 and parts[:2] == ['Geyser-Spigot', 'custom_mappings']:
        return 'mapping' if name.endswith('.json') else 'unknown'
    if parts[0] == 'AUDIT' or name in ('README.txt', 'INSTALL.md'):
        return 'documentation'
    return 'unknown'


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
    return {'schema': 1, 'archive_sha256': digest(raw), 'primary': primary, 'members': members}


def verify_review(actual, receipt):
    require(isinstance(receipt, dict) and type(receipt.get('schema')) is int
            and receipt['schema'] == 1, 'Missing or invalid Geyser member review')
    require(receipt.get('archive_sha256') == actual['archive_sha256']
            and receipt.get('primary') == actual['primary'], 'Geyser review refers to another archive')
    reviewed = receipt.get('members')
    require(isinstance(reviewed, dict) and set(reviewed) == set(actual['members']),
            'Geyser review must cover exactly every packaged file')
    for name, identity in actual['members'].items():
        row = reviewed[name]
        require(isinstance(row, dict) and type(row.get('size')) is int
                and all(row.get(k) == v for k, v in identity.items()), 'Member identity differs: ' + name)
        require(identity['role'] != 'unknown', 'Unrecognized distribution member: ' + name)
        require(row.get('decision') == 'approved-for-general-distribution', 'Unapproved member: ' + name)
        evidence = row.get('evidence')
        require(isinstance(evidence, str) and re.fullmatch(r'https://[^\s/]+/\S+', evidence),
                'Missing review evidence reference: ' + name)
    return len(reviewed)
