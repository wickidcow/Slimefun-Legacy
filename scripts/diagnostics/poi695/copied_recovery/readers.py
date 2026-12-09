"""Bounded read-only functions extracted from the reviewed frozen readers.

Function bodies and their original bounds are unchanged; see reader-provenance.json.
No server, archive extraction, database, repair or world-write operation is present.
"""
from __future__ import annotations

from collections import Counter
import hashlib
import importlib.util
from pathlib import Path, PurePosixPath
import re
import zlib

MAX_CHUNK = 16 * 1024 * 1024
SECTOR = 4096
REGION_NAME = re.compile(r"r\.(-?\d+)\.(-?\d+)\.mca\Z")
MASK64 = (1 << 64) - 1
ID = re.compile(r"[a-z0-9_.-]+:[a-z0-9_./-]+\Z")
NBT_SHA256 = "36b8370521f02a5db8f053d57f479fc75e8a0ea0832af88354860833ebd423c6"


def require(ok, message):
    if not ok:
        raise ValueError(message)


def load_typed_decoder():
    path = Path(__file__).resolve().parents[3] / "runtime/energy_location_capacity/compare_native_nbt.py"
    require(hashlib.sha256(path.read_bytes()).hexdigest() == NBT_SHA256,
            "Pinned complete typed NBT reader changed")
    spec = importlib.util.spec_from_file_location("poi695_pinned_typed_nbt", path)
    module = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(module)
    return module.decode


def single_nbt_status(data: bytes) -> str:
    """Read one top-level Minecraft chunk Status with bounded standard NBT."""
    limit = len(data)
    pos = 0

    def read(n: int) -> bytes:
        nonlocal pos
        require(0 <= n <= limit - pos, "truncated chunk NBT")
        out = data[pos:pos + n]
        pos += n
        return out

    def i16() -> int:
        return int.from_bytes(read(2), "big")

    def i32() -> int:
        return int.from_bytes(read(4), "big", signed=True)

    def string() -> str:
        n = i16()
        require(n < 16384, "invalid NBT string")
        return read(n).decode("utf-8")

    def skip(tag: int, depth: int) -> None:
        require(depth <= 64, "NBT nesting too deep")
        if tag in (1, 2, 3, 4, 5, 6):
            read({1: 1, 2: 2, 3: 4, 4: 8, 5: 4, 6: 8}[tag])
        elif tag in (7, 11, 12):
            n = i32()
            require(n >= 0, "invalid NBT array length")
            read(n * {7: 1, 11: 4, 12: 8}[tag])
        elif tag == 8:
            string()
        elif tag == 9:
            element = read(1)[0]
            n = i32()
            require(0 <= n <= 1000000 and (element != 0 or n == 0),
                    "invalid NBT list")
            for _ in range(n):
                skip(element, depth + 1)
        elif tag == 10:
            while True:
                typ = read(1)[0]
                if typ == 0:
                    break
                string()
                skip(typ, depth + 1)
        else:
            raise RuntimeError(f"unsupported chunk NBT tag {tag}")

    require(read(1) == b"\x0a", "NBT root not a compound")
    string()
    statuses = []
    while True:
        typ = read(1)[0]
        if typ == 0:
            break
        name = string()
        if name == "Status":
            require(typ == 8, "non-string Minecraft chunk Status")
            statuses.append(string())
        else:
            skip(typ, 0)
    require(len(statuses) == 1,
            "missing/duplicate top-level Minecraft chunk Status")
    require(re.fullmatch(r"minecraft:[a-z0-9_]+", statuses[0]) is not None,
            "invalid chunk generation status")
    return statuses[0]


def decode_chunk(method, raw):
    require(method in (1, 2, 3), "Unsupported or external region compression: " + str(method))
    if method == 3:
        result = raw
    else:
        reader = zlib.decompressobj(31 if method == 1 else 15)
        result = reader.decompress(raw, MAX_CHUNK + 1)
        require(len(result) <= MAX_CHUNK and reader.eof
                and not reader.unconsumed_tail and not reader.unused_data,
                "Invalid, trailing, or oversized compressed chunk")
    require(3 <= len(result) <= MAX_CHUNK and result[0] == 10,
            "Chunk does not begin with a bounded named NBT compound")
    name_size = int.from_bytes(result[1:3], "big")
    require(3 + name_size < len(result), "Truncated NBT root name")
    return result


def scan_region(name, raw, wanted):
    """Check allocation and payload structure; decode Status only when requested."""
    match = REGION_NAME.fullmatch(PurePosixPath(name).name)
    require(match is not None, "Unexpected region filename")
    rx, rz = map(int, match.groups())
    require(len(raw) >= 2 * SECTOR and len(raw) % SECTOR == 0,
            "Invalid region size: " + name)
    sector_count = len(raw) // SECTOR
    occupied = {0, 1}
    count = 0
    methods = Counter()
    observed = {}
    for slot in range(1024):
        entry = int.from_bytes(raw[slot * 4:slot * 4 + 4], "big")
        if entry == 0:
            continue
        first, amount = entry >> 8, entry & 255
        require(first >= 2 and amount > 0 and first + amount <= sector_count,
                f"Invalid sector allocation: {name} slot {slot}")
        allocation = set(range(first, first + amount))
        require(not occupied.intersection(allocation),
                f"Overlapping sector allocation: {name} slot {slot}")
        occupied.update(allocation)
        start = first * SECTOR
        length = int.from_bytes(raw[start:start + 4], "big")
        require(1 < length <= amount * SECTOR - 4,
                f"Invalid chunk record length: {name} slot {slot}")
        method = raw[start + 4]
        try:
            decoded = decode_chunk(method, raw[start + 5:start + 4 + length])
        except (ValueError, zlib.error) as exc:
            raise ValueError(f"Unreadable chunk: {name} slot {slot}: {exc}") from exc
        count += 1
        methods[str(method)] += 1
        x, z = rx * 32 + slot % 32, rz * 32 + slot // 32
        if (x, z) in wanted:
            observed[f"{x},{z}"] = single_nbt_status(decoded)
    return count, methods, observed


def tag_value(tag, kind):
    require(isinstance(tag, dict) and tag.get('type') == kind, 'unexpected NBT type, expected ' + kind)
    return tag['value']


def entries(tag):
    require(isinstance(tag, dict) and tag.get('type') == 'COMPOUND', 'expected compound')
    return tag['entries']


def state_from_raw(raw):
    """Apply the exact ListTag wrapper and BlockState codec shapes; keep raw form."""
    item = raw
    wrapped = item.get('type') == 'COMPOUND' and set(item['entries']) == {''}
    if wrapped:
        item = item['entries']['']  # ListTag.tryUnwrap: one empty-name member only.
    if item.get('type') == 'STRING':
        name = tag_value(item, 'STRING')
        props = {}
        default = True
    else:
        fields = entries(item)
        require('id' in fields and set(fields) <= {'id', 'properties'}, 'unsupported block-state codec shape')
        name = tag_value(fields['id'], 'STRING')
        default = 'properties' not in fields
        props = {} if default else {k: tag_value(v, 'STRING') for k, v in entries(fields['properties']).items()}
        require(len(props) <= 32 and all(len(k) <= 64 and len(v) <= 128 for k, v in props.items()),
                'property bounds exceeded')
    require(isinstance(name, str) and len(name) <= 256 and ID.fullmatch(name), 'invalid block identifier')
    return {'block_id': name, 'explicit_properties': props, 'default_state_encoded': default,
            'empty_key_list_wrapper': wrapped, 'raw_palette_entry': raw}


def decode_indices(palette_size, data):
    require(type(palette_size) is int and 1 <= palette_size <= 256, 'unsupported palette size')
    if palette_size == 1:
        require(data is None or data == [], 'unexpected storage for singleton palette')
        return [0] * 4096, 0
    bits = max(4, (palette_size - 1).bit_length())
    per_word = 64 // bits
    needed = (4096 + per_word - 1) // per_word
    require(isinstance(data, list) and len(data) == needed, 'packed array length differs')
    require(all(type(v) is int and -(1 << 63) <= v < (1 << 63) for v in data), 'invalid signed NBT long')
    mask = (1 << bits) - 1
    values = [((data[i // per_word] & MASK64) >> ((i % per_word) * bits)) & mask for i in range(4096)]
    require(all(v < palette_size for v in values), 'palette index outside stored palette')
    return values, bits
