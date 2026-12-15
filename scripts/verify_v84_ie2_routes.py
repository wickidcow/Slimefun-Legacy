"""Read-only IE2 exact carrier roster validation (no image dependencies)."""
from collections import Counter
import hashlib
import json
import re

if __package__:
    from . import verify_v84_ie2_targets as targets
else:
    import verify_v84_ie2_targets as targets

LAYERS = ('', 'sfl_26_1_plus/', 'sfl_26_2_plus/')
# Sorted (carrier, CMD, Slimefun ID) triples from the reviewed v2 pack and
# 2,596-entry core map, including the historical Infinity Sword alias. A
# carrier/number digest alone also accepts swapped mob-card identities.
ROUTE_DIGEST = '15c8e361a942678863428ddac037994bb1419aa8c24e823465902af45193fa9a'
SELECTOR = re.compile(r'assets/minecraft/items/([^/]+)\.json')


def require(condition, message):
    if not condition:
        raise ValueError(message)


def unique_json(raw):
    def unique(rows):
        result = {}
        for key, value in rows:
            require(key not in result, 'Duplicate JSON key: ' + key)
            result[key] = value
        return result
    return json.loads(raw, object_pairs_hook=unique)


def candidate_routes(node, ids):
    if isinstance(node, dict):
        if (node.get('type', '').removeprefix('minecraft:') == 'range_dispatch'
                and node.get('property', '').removeprefix('minecraft:') == 'custom_model_data'
                and node.get('index', 0) == 0 and node.get('scale', 1) == 1):
            for row in node['entries']:
                number = row['threshold']
                if number in ids:
                    yield number, any(targets.references(row['model']))
        for child in node.values():
            yield from candidate_routes(child, ids)
    elif isinstance(node, list):
        for child in node:
            yield from candidate_routes(child, ids)


def exact_routes(node, ids):
    """Reject multiple exact selectors even when one uses a non-IE2 model."""
    candidates = list(candidate_routes(node, ids))
    counts = Counter(number for number, _ in candidates)
    for number, is_ie2 in candidates:
        if is_ie2:
            require(counts[number] == 1, 'Ambiguous IE2 exact model route: ' + str(number))
            yield number


def layer_pairs(java, ids):
    """Include selectors introduced in an overlay as well as replacements."""
    names = java.namelist()
    require(len(names) == len(set(names)), 'Duplicate Java archive member')
    effective = {}
    for layer in LAYERS:
        for name in names:
            if name.startswith(layer):
                match = SELECTOR.fullmatch(name[len(layer):])
                if match:
                    effective[match.group(1)] = name
        pairs = {('minecraft:' + carrier, number)
                 for carrier, chosen in effective.items()
                 for number in exact_routes(unique_json(java.read(chosen)), ids)}
        yield layer, pairs


def route_inventory(java, ids):
    for layer, pairs in layer_pairs(java, ids):
        routes = sorted((carrier, number, ids[number]) for carrier, number in pairs)
        digest = hashlib.sha256(json.dumps(routes, separators=(',', ':')).encode()).hexdigest()
        require(len(pairs) == 458 and {number for _, number in pairs} == set(ids) and digest == ROUTE_DIGEST,
                'IE2 exact carrier inventory changed in ' + (layer or 'base'))
    return pairs


def canonical_ids(models):
    ids = {}
    for name, number in models.items():
        if re.fullmatch(r'IE_[A-Z0-9_]+', name):
            require(type(number) is int and number > 0 and number not in ids,
                    'Invalid or duplicate IE2 model number: ' + name)
            ids[number] = name
    require(len(ids) == 180 and 2305143 not in ids and ids.get(2302210) == 'IE_INFINITY_SWORD',
            'IE2 canonical ID roster changed')
    ids[2305143] = 'IE_INFINITY_SWORD'
    for name, number in models.items():
        if number in ids:
            require(ids[number] == name and number != 2305143,
                    'IE2 model number assigned outside its canonical ID: ' + name)
    return ids


def require_bedrock_pairs(expected, actual):
    missing = expected - set(actual)
    require(not missing, 'Missing IE2 Bedrock carrier/model pair: ' + repr(sorted(missing)[:5]))


def verify_current_pairs(java, models, bedrock_pairs):
    pairs = route_inventory(java, canonical_ids(models))
    require_bedrock_pairs(pairs, bedrock_pairs)
    targets.verify_targets(java)
    return len(pairs)
