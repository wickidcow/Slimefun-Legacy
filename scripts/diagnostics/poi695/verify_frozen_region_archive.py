#!/usr/bin/env python3
"""Read-only structural audit of preserved POI695 stopped-world evidence.

A structurally readable region is NOT proof of semantic NBT/POI integrity,
successful restart, or a cleared native shutdown failure. Never modify or
extract the captured archive, and never accept this report as a release gate.
"""
from __future__ import annotations

import argparse
from collections import Counter
import hashlib
import io
import json
from pathlib import Path, PurePosixPath
import re
import stat
import zipfile
import zlib

if __package__:
    from .paper_only_ab import single_nbt_status
else:
    from paper_only_ab import single_nbt_status

MAX_ARCHIVE = 512 * 1024 * 1024
MAX_FILE = 128 * 1024 * 1024
MAX_CHUNK = 16 * 1024 * 1024
MAX_MEMBERS = 8192
SECTOR = 4096
REGION_NAME = re.compile(r"r\.(-?\d+)\.(-?\d+)\.mca\Z")
FAULT = re.compile(r"Accessing poi chunk off-main[^\r\n]*chunk_pos=\[(-?\d+),\s*(-?\d+)\]")


def require(ok, message):
    if not ok:
        raise ValueError(message)


def sha(data):
    return hashlib.sha256(data).hexdigest()


def validated_members(archive):
    members = {}
    size = 0
    for info in archive.infolist():
        name = info.filename
        path = PurePosixPath(name)
        require(not path.is_absolute() and not info.is_dir()
                and all(p not in ("", ".", "..") for p in name.split("/"))
                and "\\" not in name and "\x00" not in name,
                "Unsafe archive member: " + name)
        mode = (info.external_attr >> 16) & 0o170000
        require(mode in (0, stat.S_IFREG), "Nonregular archive member: " + name)
        require(name not in members, "Duplicate archive member: " + name)
        size += info.file_size
        require(info.file_size <= MAX_FILE and size <= MAX_ARCHIVE
                and len(members) < MAX_MEMBERS, "Archive bounds exceeded")
        members[name] = info
    return members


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


def audit_capture(inner):
    with zipfile.ZipFile(io.BytesIO(inner)) as archive:
        members = validated_members(archive)
        manifest = json.loads(archive.read("capture-inventory.json"))
        require(manifest.get("format") == "poi695-minimal-stopped-v1",
                "Unexpected capture inventory format")
        records = manifest["files"]
        names = [record["name"] for record in records]
        require(len(set(names)) == len(names)
                and set(names) == set(members) - {"capture-inventory.json"},
                "Inventory/member mismatch")
        logs = [name for name in names if name.endswith(".console.log")]
        require(len(logs) == 1, "Expected one completed native console")
        console = archive.read(logs[0]).decode("utf-8", errors="strict")
        faults = set((int(x), int(z)) for x, z in FAULT.findall(console))
        require(faults, "No recorded POI failure; not the expected negative control")
        statuses = {f"{x},{z}": "NOT_SAVED" for x, z in sorted(faults)}
        counts = Counter()
        methods = Counter()
        kinds = Counter()
        for record in records:
            name = record["name"]
            data = archive.read(name)  # ZIP reader checks CRC
            require(len(data) == record["size"] and sha(data) == record["sha256"],
                    "Captured file identity differs: " + name)
            counts["inventoried_files"] += 1
            if name.endswith(".mcc"):
                raise ValueError("External chunk files require a separate format-aware audit")
            if not name.endswith(".mca"):
                continue
            kind = PurePosixPath(name).parent.name
            wanted = faults if name.startswith("poi695-world/dimensions/minecraft/overworld/region/") else set()
            count, comp, found = scan_region(name, data, wanted)
            counts["region_files"] += 1
            counts["chunk_records"] += count
            kinds[kind] += 1
            methods.update(comp)
            statuses.update(found)
        require(counts["region_files"] > 0, "No region files in capture")
        return {
            "classification": "STRUCTURAL_AUDIT_ONLY_NATIVE_FAILURE_RETAINED",
            "inner_sha256": sha(inner),
            "counts": dict(counts),
            "region_files_by_kind": dict(kinds),
            "compression_methods": dict(methods),
            "recorded_fault_chunk_statuses": statuses,
            "semantic_poi_integrity": "NOT_ESTABLISHED",
            "restart_integrity": "NOT_TESTED",
        }


def audit_outer(path, expected_sha):
    require(re.fullmatch(r"[0-9a-f]{64}", expected_sha) is not None,
            "Expected exact outer SHA256")
    require(path.is_file() and not path.is_symlink()
            and path.stat().st_size <= MAX_ARCHIVE, "Invalid outer archive")
    data = path.read_bytes()
    require(sha(data) == expected_sha, "Outer archive digest differs")
    with zipfile.ZipFile(io.BytesIO(data)) as outer:
        members = validated_members(outer)
        require(set(members) == {"on_demand-stopped-failure.zip"},
                "Unexpected outer archive contents")
        result = audit_capture(outer.read("on_demand-stopped-failure.zip"))
    result["outer_sha256"] = expected_sha
    return result


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("archive", type=Path)
    parser.add_argument("--sha256", required=True)
    args = parser.parse_args()
    print(json.dumps(audit_outer(args.archive, args.sha256), indent=2, sort_keys=True))


if __name__ == "__main__":
    main()
