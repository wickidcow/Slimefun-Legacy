"""Read-only v84 Bedrock manifest identity checks, not Geyser admission."""
import io
import json
import re
import uuid
import zipfile
from pathlib import PurePosixPath

PACK_DIR = 'Geyser-Spigot/packs/'
SLIMEFUN_NAME = re.compile(r'SlimefunBedrockRP_(\d+)\.(\d+)\.(\d+)\.mcpack')
SLIMEFUN_COMPANION_NAME = re.compile(r'SlimefunBedrockRP_\d+\.\d+\.\d+\.(?:mcpack|zip)', re.IGNORECASE)


def require(ok, message):
    if not ok:
        raise ValueError(message)


def unique_json(raw):
    def pairs(entries):
        result = {}
        for key, value in entries:
            require(key not in result, 'Duplicate manifest key: ' + key)
            result[key] = value
        return result
    return json.loads(raw, object_pairs_hook=pairs)


def version(value):
    require(isinstance(value, list) and len(value) == 3
            and all(type(n) is int and n >= 0 for n in value), 'Invalid manifest version')
    return tuple(value)


def identity(value):
    require(isinstance(value, str) and re.fullmatch(
        r'[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}', value),
        'Invalid manifest UUID')
    parsed = uuid.UUID(value)
    require(parsed.int != 0, 'Nil manifest UUID')
    return str(parsed)


def verify_pack_identities(archive, expected_slimefun):
    """Reject colliding UUIDs and multiple packaged Slimefun versions.

    Only the supplied archive is covered; pre-existing server packs and
    dynamically registered packs still require runtime admission evidence.
    """
    names = archive.namelist()
    require(len(names) == len(set(names)), 'Duplicate outer ZIP member')
    packs = sorted(n for n in names if n.lower().endswith(('.mcpack', '.zip'))
                   and (n.startswith(PACK_DIR) or n.lower().endswith('.mcpack')))
    require(expected_slimefun in packs, 'Missing expected Slimefun pack')
    require(all(n.startswith(PACK_DIR) and len(PurePosixPath(n).parts) == 3
                and '\\' not in n and '..' not in PurePosixPath(n).parts for n in packs),
            'Unexpected Bedrock pack path')
    require(sum(bool(SLIMEFUN_COMPANION_NAME.fullmatch(PurePosixPath(n).name)) for n in packs) == 1,
            'Expected exactly one versioned Slimefun Bedrock pack')
    match = SLIMEFUN_NAME.fullmatch(PurePosixPath(expected_slimefun).name)
    require(match is not None, 'Unexpected Slimefun pack filename')
    used, result = {}, {}
    for path in packs:
        with zipfile.ZipFile(io.BytesIO(archive.read(path))) as nested:
            members = nested.namelist()
            require(len(members) == len(set(members)) and 'manifest.json' in members,
                    'Missing or duplicate Bedrock manifest/member: ' + path)
            manifest = unique_json(nested.read('manifest.json'))
        require(type(manifest.get('format_version')) is int and manifest['format_version'] == 2,
                'Unsupported Bedrock manifest format: ' + path)
        header = manifest['header']
        header_version = version(header['version'])
        modules = manifest['modules']
        require(isinstance(modules, list) and bool(modules), 'Missing Bedrock modules: ' + path)
        header_id = identity(header['uuid'])
        module_ids = []
        for module in modules:
            require(module['type'] == 'resources', 'Non-resource Bedrock module: ' + path)
            require(version(module['version']) == header_version, 'Module/header version differs: ' + path)
            module_ids.append(identity(module['uuid']))
        for key in [header_id, *module_ids]:
            require(key not in used, 'Duplicate Bedrock UUID: ' + key + ' in ' + path
                    + ' and ' + used.get(key, path))
            used[key] = path
        if path == expected_slimefun:
            require(header_version == tuple(map(int, match.groups())),
                    'Slimefun pack filename/header version differs')
        result[path] = {'header_uuid': header_id, 'module_uuids': module_ids,
                        'version': list(header_version)}
    return result
