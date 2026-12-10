"""Validate shared Geyser item identities, including non-Slimefun definitions.

This is a conservative exact-selector audit, not a Geyser predicate emulator.
"""
import json
import math
import re

MAPPING_DIR = 'Geyser-Spigot/custom_mappings/'
EXTERNAL = MAPPING_DIR + 'albion_valhallammo_mappings.json'
IDENTIFIER = re.compile(r'[a-z0-9_.-]+:[a-z0-9_./-]+')


def require(ok, message):
    if not ok:
        raise ValueError(message)


def unique_json(raw):
    def pairs(entries):
        result = {}
        for key, value in entries:
            require(key not in result, 'Duplicate mapping JSON key: ' + key)
            result[key] = value
        return result
    return json.loads(raw, object_pairs_hook=pairs)


def identifier(value):
    return isinstance(value, str) and IDENTIFIER.fullmatch(value) is not None


def external_selector(row):
    predicates = row.get('predicate')
    require(isinstance(predicates, list) and all(isinstance(p, dict) for p in predicates),
            'Invalid external definition predicates')
    numeric = [p for p in predicates if p.get('type') == 'range_dispatch']
    require(len(numeric) == 1 and all(p.get('type') in ('range_dispatch', 'match') for p in predicates),
            'Unsupported external definition predicate shape')
    p = numeric[0]
    threshold = p.get('threshold')
    require(p.get('property') == 'custom_model_data' and type(p.get('index')) is int
            and p['index'] == 0 and type(p.get('scale')) in (int, float) and p['scale'] == 1
            and type(threshold) in (int, float) and math.isfinite(threshold)
            and 0 < threshold < 2**24 and threshold == int(threshold),
            'Unsupported external numeric selector')
    return int(threshold)


def verify_mapping_collisions(archive):
    names = archive.namelist()
    require(len(names) == len(set(names)), 'Duplicate mapping archive member')
    identifiers, legacy, external = set(), set(), set()
    external_rows = 0
    for name in sorted(names):
        if not name.startswith(MAPPING_DIR) or not name.endswith('.json'):
            continue
        mapping = unique_json(archive.read(name))
        items = mapping.get('items', {})
        require(isinstance(items, dict), 'Invalid Geyser items object')
        if items:
            require(type(mapping.get('format_version')) is int and mapping['format_version'] == 2,
                    'Unsupported item mapping format')
        for carrier, rows in items.items():
            require(identifier(carrier) and isinstance(rows, list), 'Invalid Geyser carrier or rows')
            for row in rows:
                require(isinstance(row, dict), 'Invalid Geyser item row')
                bedrock = row.get('bedrock_identifier')
                require(identifier(bedrock) and bedrock not in identifiers,
                        'Invalid or duplicate global Bedrock item identifier: ' + repr(bedrock))
                identifiers.add(bedrock)
                if name == EXTERNAL:
                    require(row.get('type') == 'definition', 'Unexpected external mapping type')
                    external.add((carrier, external_selector(row)))
                    external_rows += 1
                else:
                    number = row.get('custom_model_data')
                    require(row.get('type') == 'legacy' and type(number) is int and 0 < number < 2**24,
                            'Invalid legacy numeric selector')
                    pair = (carrier, number)
                    require(pair not in legacy, 'Duplicate legacy carrier/model pair: ' + repr(pair))
                    legacy.add(pair)
    overlap = legacy & external
    require(not overlap, 'External definition competes with legacy exact selector: ' + repr(sorted(overlap)[:5]))
    return {'legacy_pairs': len(legacy), 'external_definition_rows': external_rows,
            'unique_item_identifiers': len(identifiers)}
