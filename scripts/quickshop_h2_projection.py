"""Validate a detached H2 census projection; never open a database.

A digest binds bytes, not their provenance or the runtime capture epoch.
The caller must independently qualify the producer, store and isolation.
This module cannot authorize migration or establish combined coverage.
"""
import hashlib
import json
import re
from collections import Counter

MAX_BYTES = 32 * 1024 * 1024
MAX_ROWS = 100_000
MAX_ID = (1 << 63) - 1


def _object(pairs):
    result = dict(pairs)
    if len(result) != len(pairs):
        raise ValueError("duplicate projection key")
    return result


def _id(value):
    if not isinstance(value, str) or not re.fullmatch(r"[1-9][0-9]{0,18}", value):
        raise ValueError("invalid decimal ID")
    number = int(value)
    if number > MAX_ID:
        raise ValueError("ID exceeds Java long")
    return number


def _key(value):
    if not isinstance(value, str) or not 0 < len(value) <= 255:
        raise ValueError("invalid world/provider key")
    if any(0xD800 <= ord(c) <= 0xDFFF or ord(c) == 0 for c in value):
        raise ValueError("invalid world/provider encoding")
    return value


def _rows(value, width):
    if not isinstance(value, list) or len(value) > MAX_ROWS:
        raise ValueError("missing or oversized projection")
    for row in value:
        if not isinstance(row, list) or len(row) != width:
            raise ValueError("invalid projection row")
        yield row


def validate_projection(raw, expected_sha256):
    """Return the existing census tuple from an independently pinned projection.

    Protocol: parents = [[shop_id, data_pointer], ...]; mapped =
    [[shop_id, world, joined_parent_id|null, joined_data_id|null,
      provider|null], ...]. IDs must be decimal strings, not JSON numbers.
    The producer must refuse truncated results rather than emit a projection.
    No implicit runtime comparison is performed here.
    """
    if (not isinstance(raw, bytes) or len(raw) > MAX_BYTES
            or not isinstance(expected_sha256, str)
            or not re.fullmatch(r"[0-9a-f]{64}", expected_sha256)
            or hashlib.sha256(raw).hexdigest() != expected_sha256):
        raise ValueError("projection identity or byte bound refused")
    try:
        doc = json.loads(raw.decode("utf-8"), object_pairs_hook=_object)
    except (UnicodeError, RecursionError) as exc:
        raise ValueError("invalid projection encoding") from exc
    if (not isinstance(doc, dict) or set(doc) != {"format", "parents", "mapped"}
            or doc["format"] != "hikari-6.3.0.4-h2-schema21-projection-v1"):
        raise ValueError("unsupported projection format")
    parents = {}
    for sid, pointer in _rows(doc["parents"], 2):
        sid, pointer = _id(sid), _id(pointer)
        if sid in parents:
            raise ValueError("duplicate parent ID")
        parents[sid] = pointer
    mapped = {}
    observations = {}
    for sid, world, parent, data, provider in _rows(doc["mapped"], 5):
        sid, world = _id(sid), _key(world)
        if sid in mapped:
            raise ValueError("duplicate mapped ID")
        pointer = parents.get(sid)
        if pointer is None:
            if parent is not None or data is not None or provider is not None:
                raise ValueError("join contradicts absent parent")
        else:
            if _id(parent) != sid:
                raise ValueError("join contradicts parent ID")
            if data is None:
                if provider is not None:
                    raise ValueError("provider without data row")
            else:
                if _id(data) != pointer:
                    raise ValueError("join contradicts parent pointer")
                provider = _key(provider)
            observation = (data is not None, provider)
            if pointer in observations and observations[pointer] != observation:
                raise ValueError("contradictory shared data-row observations")
            observations[pointer] = observation
        mapped[sid] = (world, parent is not None, data is not None, provider)
    frequencies = Counter(parents.values())
    shared = {sid for sid, pointer in parents.items() if frequencies[pointer] > 1}
    return mapped, parents.keys() - mapped.keys(), shared
