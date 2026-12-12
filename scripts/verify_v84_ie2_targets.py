"""Verify pack-local IE2 model targets across inherited Java overlays.

This is a structural check, not a renderer or a vanilla asset inventory.
"""
import json
import re

LAYERS = ('', 'sfl_26_1_plus/', 'sfl_26_2_plus/')
RESOURCE = re.compile(r'(infinityexpansion2?):([a-z0-9_./-]+)')
SELECTOR = re.compile(r'assets/minecraft/items/[^/]+\.json')
MODEL_FILE = re.compile(r'(?:[^/]+/)*assets/[^/]+/models/.+\.json')


def require(ok, message):
    if not ok:
        raise ValueError(message)


def unique_json(raw):
    def unique(rows):
        result = {}
        for key, value in rows:
            require(key not in result, 'Duplicate JSON key: ' + key)
            result[key] = value
        return result
    return json.loads(raw, object_pairs_hook=unique)


def references(node):
    if isinstance(node, dict):
        for key, value in node.items():
            if key in ('model', 'base') and isinstance(value, str):
                if value.startswith(('infinityexpansion:', 'infinityexpansion2:')):
                    yield value
            elif isinstance(value, (dict, list)):
                yield from references(value)
    elif isinstance(node, list):
        for child in node:
            yield from references(child)


def local_path(resource, kind, suffix):
    match = RESOURCE.fullmatch(resource)
    require(match is not None, 'Invalid IE2 resource: ' + resource)
    namespace, name = match.groups()
    require(all(part not in ('', '.', '..') for part in name.split('/')),
            'Invalid IE2 resource: ' + resource)
    return f'assets/{namespace}/{kind}/{name}{suffix}'


def verify_gui_light(java):
    """Reject misplaced GUI light metadata in every packaged Java model."""
    for name in java.namelist():
        if not MODEL_FILE.fullmatch(name):
            continue
        data = unique_json(java.read(name))
        if isinstance(data, dict):
            textures = data.get('textures')
            require(not isinstance(textures, dict) or 'gui_light' not in textures,
                    'GUI light nested inside textures: ' + name)


def verify_targets(java):
    """Resolve IE2 selector model/base references and their IE2 parents/textures.

    Resolve each logical path using the latest applicable overlay. External
    namespaces, implicit vanilla assets and texture variables are not proven.
    """
    names = java.namelist()
    require(len(names) == len(set(names)), 'Duplicate Java archive member')
    verify_gui_light(java)
    effective = {}
    for layer in LAYERS:
        for name in names:
            if name.startswith(layer + 'assets/'):
                effective[name[len(layer):]] = name
        done, active = set(), set()

        def model(resource):
            logical = local_path(resource, 'models', '.json')
            require(logical in effective, 'Missing IE2 model target: ' + resource + ' in ' + (layer or 'base'))
            require(logical not in active, 'Cyclic IE2 model parent: ' + resource)
            if logical in done:
                return
            active.add(logical)
            data = unique_json(java.read(effective[logical]))
            require(isinstance(data, dict), 'Invalid IE2 model target: ' + resource)
            parent = data.get('parent')
            if isinstance(parent, str) and parent.startswith(('infinityexpansion:', 'infinityexpansion2:')):
                model(parent)
            textures = data.get('textures', {})
            require(isinstance(textures, dict), 'Invalid IE2 model textures: ' + resource)
            for target in textures.values():
                if isinstance(target, str) and target.startswith(('infinityexpansion:', 'infinityexpansion2:')):
                    path = local_path(target, 'textures', '.png')
                    require(path in effective, 'Missing IE2 texture target: ' + target + ' in ' + (layer or 'base'))
            active.remove(logical)
            done.add(logical)

        for logical, actual in sorted(effective.items()):
            if SELECTOR.fullmatch(logical):
                for resource in references(unique_json(java.read(actual))):
                    model(resource)
        require(bool(done), 'No IE2 model targets in ' + (layer or 'base'))
