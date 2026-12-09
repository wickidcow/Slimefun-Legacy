#!/usr/bin/env python3
"""Observe four persisted block/POI pairs only after the copied server stops."""
from __future__ import annotations

import hashlib
import json
from pathlib import Path

import readers

HERE = Path(__file__).resolve().parent
MAX_REGION = 128 * 1024 * 1024


def require(ok, message):
    if not ok:
        raise ValueError(message)


def sha(data):
    return hashlib.sha256(data).hexdigest()


def fixture():
    path = HERE / "four-positions.json"
    require(path.stat().st_size <= 16 * 1024, "Four-position fixture exceeds bound")
    result = json.loads(path.read_text(encoding="utf-8"))
    require(result["schema"] == 1 and len(result["positions"]) == 4,
            "Unexpected four-position fixture")
    return result


def read_region(path):
    require(path.is_file() and not path.is_symlink(), f"Missing regular region file: {path}")
    require(8192 <= path.stat().st_size <= MAX_REGION, "Region size outside bound")
    raw = path.read_bytes()
    count, methods, _ = readers.scan_region(path.name, raw, set())
    return raw, {"path": str(path), "bytes": len(raw), "sha256": sha(raw),
                 "structurally_readable_records": count, "compression_methods": dict(methods)}


def chunk_tree(raw, x, z, decode):
    slot = (x & 31) + 32 * (z & 31)
    location = int.from_bytes(raw[slot * 4:slot * 4 + 4], "big")
    require(location != 0, f"Missing saved chunk entry at {x},{z}")
    first, sectors = location >> 8, location & 255
    require(first >= 2 and sectors > 0 and (first + sectors) * 4096 <= len(raw), "Invalid allocation")
    start = first * 4096
    length = int.from_bytes(raw[start:start + 4], "big")
    require(1 < length <= sectors * 4096 - 4, "Invalid chunk record length")
    nbt = readers.decode_chunk(raw[start + 4], raw[start + 5:start + 4 + length])
    _, _, typed = decode(nbt)
    return readers.entries(typed["value"]), {"location_entry": location,
        "timestamp_unix": int.from_bytes(raw[4096 + slot * 4:4100 + slot * 4], "big"),
        "decoded_nbt_sha256": sha(nbt)}


def inspect(runtime):
    expected = fixture()
    decode = readers.load_typed_decoder()
    entries, value = readers.entries, readers.tag_value
    world = runtime / expected["world_name"] / "dimensions/minecraft/overworld"
    blocks, block_identity = read_region(world / "region/r.8.8.mca")
    pois, poi_identity = read_region(world / "poi/r.8.8.mca")
    result = []
    for target in expected["positions"]:
        x, z = target["chunk"]["x"], target["chunk"]["z"]
        pos = target["world"]
        chunk, chunk_record = chunk_tree(blocks, x, z, decode)
        require(value(chunk["DataVersion"], "INT") == 5023, "Unexpected block DataVersion")
        require(value(chunk["xPos"], "INT") == x and value(chunk["zPos"], "INT") == z,
                "Stored block chunk coordinates differ")
        status = value(chunk["Status"], "STRING")
        require(status == "minecraft:full", f"Target chunk did not persist FULL: {x},{z}: {status}")
        sections = chunk["sections"]
        require(sections["type"] == "LIST" and sections["element_tag"] == 10, "Unexpected section list")
        selected = [entries(s) for s in sections["values"] if value(entries(s)["Y"], "BYTE") == 4]
        require(len(selected) == 1, "Missing or duplicate target block section")
        block_states = entries(selected[0]["block_states"])
        palette = block_states["palette"]
        require(palette["type"] == "LIST" and palette["element_tag"] in (8, 10), "Unexpected palette type")
        states = [readers.state_from_raw(s) for s in palette["values"]]
        packed = block_states.get("data")
        if packed is not None:
            require(packed["type"] == "LONG_ARRAY", "Unexpected packed array type")
        indices, _ = readers.decode_indices(len(states), None if packed is None else packed["values"])
        index = ((pos["y"] & 15) << 8) | ((pos["z"] & 15) << 4) | (pos["x"] & 15)
        state = states[indices[index]]
        require(state["block_id"] == target["block_id"], "Target block identifier changed")
        require(state["explicit_properties"] == target["explicit_properties"], "Target block properties changed")

        poi, poi_record = chunk_tree(pois, x, z, decode)
        require(value(poi["DataVersion"], "INT") == 5023, "Unexpected POI DataVersion")
        section = entries(entries(poi["Sections"])["4"])
        require(value(section["Valid"], "BYTE") == 1, "Target POI section is not valid")
        records = section["Records"]
        require(records["type"] == "LIST" and records["element_tag"] == 10, "Unexpected POI Records list")
        positions, matches = set(), []
        for raw_record in records["values"]:
            record = entries(raw_record)
            stored = record["pos"]
            require(stored["type"] == "INT_ARRAY" and len(stored["values"]) == 3, "Invalid POI position")
            coordinate = tuple(stored["values"])
            require(coordinate not in positions, "Duplicate persisted POI position in section")
            positions.add(coordinate)
            require(coordinate[0] >> 4 == x and coordinate[2] >> 4 == z and coordinate[1] >> 4 == 4,
                    "Persisted POI is outside its chunk section")
            kind = value(record["type"], "STRING")
            if coordinate == (pos["x"], pos["y"], pos["z"]):
                matches.append({"position": list(coordinate), "type": kind,
                                "free_tickets_tag": record.get("free_tickets")})
        require(len(matches) == 1 and matches[0]["type"] == target["poi_type"], "Missing or wrong target POI")
        result.append({"chunk": [x, z], "persisted_status": status,
            "position": pos, "block_id": state["block_id"], "block_properties": state["explicit_properties"],
            "poi_type": matches[0]["type"], "poi_section_valid": True,
            "target_record_count": 1, "total_section_records": len(records["values"]),
            "block_record": chunk_record, "poi_record": poi_record})
    return {"result": "PASS", "classification": "FOUR_PERSISTED_PAIRS_ONLY",
        "block_region": block_identity, "poi_region": poi_identity, "targets": result,
        "does_not_clear_original_failure": True, "world_writes_by_inspector": False}


def record_inspection(runtime, phase, run_id, output):
    """Caller must first have waited for the child process and closed its log."""
    require(not output.exists(), "Refusing an existing disk receipt")
    try:
        result = inspect(runtime)
    except Exception as exc:
        result = {"result": "FAIL", "error_type": type(exc).__name__, "error": str(exc),
                  "does_not_clear_original_failure": True, "world_writes_by_inspector": False}
    result.update(phase=phase, run_id=run_id,
                  baseline_report_sha256=fixture()["source_report_sha256"],
                  inspector_sha256=sha(Path(__file__).read_bytes()),
                  fixture_sha256=sha((HERE / "four-positions.json").read_bytes()),
                  readers_sha256=sha((HERE / "readers.py").read_bytes()))
    with output.open("x", encoding="utf-8") as stream:
        json.dump(result, stream, indent=2)
        stream.write("\n")
    return result
