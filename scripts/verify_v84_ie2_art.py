"""Bind the reviewed IE2 inventory icons to exact carrier, atlas and PNG bytes.

This is a static regression contract, not proof of Bedrock rendering or armor
attachable parity. Intentional artwork updates require a reviewed new digest.
"""
import hashlib
import json


REVIEWED_COUNT = 458
REVIEWED_DIGEST = '31af512b706b6f2241eb14566eb787a3104432ffe1702a1599bd9211dd3d1b80'


def inventory_digest(ids, pairs, atlas, archive):
    rows = []
    names = set(archive.namelist())
    for (carrier, number), icon in sorted(pairs.items()):
        if number not in ids:
            continue
        target = atlas[icon]['textures']
        if not isinstance(target, str):
            raise ValueError('Expected single IE2 inventory texture: ' + icon)
        path = target if target.endswith('.png') else target + '.png'
        if path not in names:
            raise ValueError('Missing IE2 inventory PNG: ' + path)
        raw = archive.read(path)
        if not raw.startswith(b'\x89PNG\r\n\x1a\n'):
            raise ValueError('Invalid IE2 inventory PNG: ' + path)
        rows.append((carrier, number, ids[number], icon, path, hashlib.sha256(raw).hexdigest()))
    return len(rows), hashlib.sha256(json.dumps(rows, separators=(',', ':')).encode()).hexdigest()


def verify(ids, pairs, atlas, archive):
    count, digest = inventory_digest(ids, pairs, atlas, archive)
    if count != REVIEWED_COUNT or digest != REVIEWED_DIGEST:
        raise ValueError('IE2 inventory artwork differs from reviewed carrier/icon/PNG inventory')
    return {'count': count, 'sha256': digest}
