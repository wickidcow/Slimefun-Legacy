#!/usr/bin/env python3
"""Prepare an isolated SQLite recovery candidate. Never open a server database for writing."""
import argparse
import base64
import contextlib
import hashlib
import json
import os
from pathlib import Path
import re
import sqlite3
import tempfile
import uuid
import zlib

# Indexed by persisted ID, not the Networks registration order.
QUANTUM = (64, 4096, 32768, 262144, 2097152, 16777216, 134217728, 1073741824,
           2147483647, 256, 1024, 2147483647 * 16, 2147483647 * 256, 2147483647 * 4096, 2147483647 * 65536)
IE2 = (1024, 6400, 25600, 102400, 409600, 1600000000)
TIERS = {f"NTW_QUANTUM_STORAGE_{i}": (4, (1, 7), n) for i, n in enumerate(QUANTUM)}
TIERS.update({f"IE_STORAGE_UNIT_{i}": (13, (10, 16), n) for i, n in enumerate(IE2, 1)})


def require(condition, reason):
    if not condition:
        raise ValueError(reason)


def digest(path):
    require(path.is_file(), "Supply a stopped SQLite snapshot")
    for extension in ("-wal", "-journal"):
        extra = Path(str(path) + extension)
        require(not extra.exists() or extra.stat().st_size == 0, "Take a consistent SQLite backup first")
    with path.open("rb") as stream:
        checksum = hashlib.sha256()
        for chunk in iter(lambda: stream.read(1024 * 1024), b""):
            checksum.update(chunk)
        return checksum.hexdigest()


@contextlib.contextmanager
def snapshot(path):
    with contextlib.closing(sqlite3.connect(path.as_uri() + "?mode=ro&immutable=1", uri=True)) as db:
        db.execute("PRAGMA trusted_schema=OFF")
        db.execute("PRAGMA query_only=ON")
        require(db.execute("PRAGMA quick_check").fetchall() == [("ok",)], "SQLite integrity check failed")
        require(not db.execute("SELECT 1 FROM sqlite_master WHERE type IN ('trigger','view')").fetchone(),
                "Custom triggers or views need manual review")
        yield db


def one(db, sql, key):
    rows = db.execute(sql, (key,)).fetchmany(2)
    require(len(rows) == 1, "Missing or ambiguous owner")
    return rows[0]


def slots(db, table, key, identity):
    rows = db.execute(f"SELECT {key},i_slot,i_item FROM {table} WHERE {key}=?", (identity,))
    result = {}
    for owner, slot, item in rows:
        require(owner == identity and isinstance(slot, int) and slot not in result and 0 <= slot < 54,
                "Ambiguous inventory slot")
        require(isinstance(item, (bytes, str)) and item, "Unreadable or empty item row requires review")
        result[slot] = item
    return result


def backpack(current, backup, key):
    require(str(uuid.UUID(key)) == key, "Use the exact canonical backpack UUID")
    require(not current.execute("SELECT 1 FROM player_backpack WHERE b_id=?", (key,)).fetchone(),
            "An existing profile must never be replaced")
    profile = one(backup, "SELECT b_id,p_uuid,b_num,b_name,b_size FROM player_backpack WHERE b_id=?", key)
    identity, owner, number, _, size = profile
    require(identity == key and str(uuid.UUID(owner)) == owner and isinstance(number, int) and number >= 0
            and isinstance(size, int) and size in range(9, 55, 9), "Invalid checkpoint profile")
    for db in (current, backup):
        player, counter = one(db, "SELECT p_uuid,b_num FROM player_profile WHERE p_uuid=?", owner)
        require(player == owner and isinstance(counter, int) and counter >= number, "Missing or stale owner profile")
        require(not db.execute("SELECT 1 FROM player_backpack WHERE p_uuid=? AND b_num=? AND b_id<>?",
                               (owner, number, key)).fetchone(), "Backpack number has another owner")
    original = slots(current, "backpack_inventory", "b_id", key)
    require(original and max(original) < size and original == slots(backup, "backpack_inventory", "b_id", key),
            "Orphan inventory must match every checkpoint slot byte for byte")
    return [("INSERT INTO player_backpack(b_id,p_uuid,b_num,b_name,b_size) VALUES (?,?,?,?,?)", profile)], {
        "backpack": key, "unchanged_slots": len(original), "action": "restore missing profile only"}


def unit(db, location):
    record = one(db, "SELECT loc,chunk,sf_id FROM block_record WHERE loc=?", location)
    require(record[0] == location and record[2] in TIERS, "Unknown or ambiguous storage unit")
    data = {}
    for owner, key, value in db.execute("SELECT loc,data_key,data_val FROM block_data WHERE loc=?", (location,)):
        require(owner == location and key not in data, "Ambiguous storage field")
        data[key] = value
    return record, data, slots(db, "block_inventory", "loc", location)


def validate(checkpoint, plain):
    record, data, inventory = checkpoint
    display, _, capacity = TIERS[record[2]]

    def field(name):
        raw = data.get(name)
        require(isinstance(raw, str) and len(raw) <= 64, "Missing or oversized setting")
        return raw if plain else base64.b64decode(raw, validate=True).decode("ascii")

    def number(name):
        value = field(name)
        require(value.isascii() and value.isdecimal() and str(int(value)) == value, "Malformed amount")
        return int(value)

    if display == 4 and "custom_max_amount" in data:
        custom = number("custom_max_amount")
        require(0 < custom <= capacity, "Invalid Quantum limit")
        capacity = custom
    reserve = number("stored_amount")
    require(reserve <= capacity and field("void_excess") in ("true", "false"), "Invalid balance or void flag")
    require(display in inventory, "No typed display for this checkpoint")
    return reserve, capacity


def unpack(blob):
    require(isinstance(blob, bytes) and blob.startswith(b"SF2\0") and len(blob) <= 1048576,
            "Unknown storage item or display template format")
    decoder = zlib.decompressobj(31)
    try:
        raw = decoder.decompress(blob[4:], 1048577)
    except zlib.error as error:
        raise ValueError("Unreadable storage item") from error
    require(decoder.eof and not decoder.unused_data and len(raw) <= 1048576, "Invalid storage item")
    return raw


def stock_item(blob):
    """Read only the known Paper native header. Never search nested data for the root id or count."""
    raw = unpack(blob)
    head = b"\x0a\0\0\x03\0\x0bDataVersion"
    key = b"\x08\0\x02id"
    offset = len(head) + 4
    require(raw.startswith(head) and raw.startswith(key, offset), "Unrecognized native item header")
    offset += len(key)
    length = int.from_bytes(raw[offset:offset + 2], "big")
    material = raw[offset + 2:offset + 2 + length]
    offset += 2 + length
    counter = b"\x03\0\x05count"
    require(re.fullmatch(rb"minecraft:[a-z0-9_./-]+", material) and raw.startswith(counter, offset),
            "Unrecognized native material or count")
    offset += len(counter)
    amount = int.from_bytes(raw[offset:offset + 4], "big")
    require(1 <= amount <= 99 and len(raw) > offset + 4 and raw.endswith(b"\0"), "Invalid physical stack count")
    # A reference or nested inventory can outlive both units. Never add or remove it on a stock-only rollback.
    for marker in (b"slimefun:b_uuid", b"slimefun:owner_uuid", b"BACKPACK", b"minecraft:bundle_contents",
                   b"minecraft:container", b"minecraft:block_entity_data"):
        require(marker not in raw, "Backpack or container identity requires separate recovery")
    sf_key = b"slimefun:slimefun_item"
    sf_id = None
    if sf_key in raw:
        field = b"\x08" + len(sf_key).to_bytes(2, "big") + sf_key
        require(raw.count(sf_key) == 1 and field in raw, "Ambiguous Slimefun item identity")
        value = raw.split(field, 1)[1]
        size = int.from_bytes(value[:2], "big")
        sf_id = value[2:2 + size]
        require(len(sf_id) == size and re.fullmatch(rb"[A-Za-z0-9_.:-]{1,128}", sf_id), "Invalid Slimefun ID")
    return (material, sf_id), amount, raw[:offset] + raw[offset + 4:]


def buffer_delta(previous, current, identity):
    before = stock_item(previous) if previous is not None else None
    after = stock_item(current) if current is not None else None
    for item in (before, after):
        require(item is None or item[0] == identity, "Buffer item does not match the storage templates")
    require(not before or not after or before[2] == after[2], "Buffer metadata changed beyond its count")
    return (after[1] if after else 0) - (before[1] if before else 0)


def quantum_display_matches(old, current, before, now, capacity):
    """Compare the exact SF2 payloads, allowing only Networks' generated Stored counter to differ."""
    # Match the complete Paper NBT component, including colours, capacity, and separator.
    # Never deserialize, edit or re-encode the player's item. Other encodings need review.
    def label(amount):
        def string(text):
            raw = text.encode("ascii")
            return len(raw).to_bytes(2, "big") + raw

        def field(name, value):
            return b"\x08" + string(name) + string(value)

        def component(color, text):
            return field("color", color) + field("text", text) + b"\0"

        return (field("color", "gray") + b"\x09" + string("extra") + b"\x0a\0\0\0\x03"
                + component("yellow", f"{amount:,}") + component("gray", " / ")
                + component("gold", f"{capacity:,}") + field("text", "Stored: ") + b"\0")

    prior, latest = unpack(old), unpack(current)
    previous_label, current_label = label(before), label(now)
    return (before != now and prior.count(previous_label) == latest.count(current_label) == 1
            and prior.split(previous_label) == latest.split(current_label))


def item_digest(blob):
    if blob is None:
        return None
    return hashlib.sha256(blob if isinstance(blob, bytes) else blob.encode()).hexdigest()


def plan_units(current, backup, locations, plain):
    paired = len(locations) == 2
    changes, details = [], []
    changed = 0
    identity = None
    for index, key in enumerate(locations):
        old = unit(backup, key)
        live = unit(current, key)
        record, data, items = old
        display, buffers, _ = TIERS[record[2]]
        require(record == live[0], "Location, chunk or storage tier changed")
        if paired:
            require(display == (4, 13)[index], "Supply Quantum first and IE2 second")
        before, capacity = validate(old, plain)
        template, count, payload = stock_item(items[display])
        require(count == 1, "Expected exactly one display item")
        if display == 13:
            require(b"\x01\0\x1finfinityexpansion2:display_item" in payload, "Missing typed IE2 display marker")
        require(identity is None or identity == template, "Storage templates disagree on material or Slimefun ID")
        identity = template
        delta = None
        altered = {k for k in data.keys() | live[1].keys() if k not in data or k not in live[1] or data[k] != live[1][k]}
        different = {k for k in items.keys() | live[2].keys() if items.get(k) != live[2].get(k)}
        if paired:
            now, _ = validate(live, plain)
            if display in different:
                require(display == 4 and altered == {"stored_amount"}
                        and quantum_display_matches(items[display], live[2][display], before, now, capacity),
                        "Different display template, check item identity manually")
            moved = different - {display}
            require(altered <= {"stored_amount"} and moved <= set(buffers), "Non-transfer fields changed")
            require(len(altered) + len(moved) <= 1, "Multiple transfer changes on one side require manual review")
            delta = now - before
            for slot in moved:
                delta = buffer_delta(items.get(slot), live[2].get(slot), identity)
            require(not (altered or moved) or delta != 0, "No physical quantity change to recover")
        else:
            try:
                validate(live, plain)
            except (ValueError, UnicodeError):
                now = "invalid"
            else:
                raise ValueError("The current ledger is structurally valid. Refusing a single-sided rollback")
            allowed = {"stored_amount", "void_excess"}
            if display == 4:
                allowed.add("custom_max_amount")
            require(not different and len(altered) == 1 and altered <= allowed and altered <= data.keys(),
                    "Only one damaged setting with identical inventory can be restored")
        if altered or different:
            changed += 1
        details.append({"location": key, "id": record[2], "current_reserve": now,
                        "material": identity[0].decode(), "slimefun_id": identity[1].decode() if identity[1] else None,
                        "current_minus_checkpoint": delta,
                        "checkpoint_reserve": before, "fields": sorted(altered),
                        "slots": [{"slot": slot, "current_sha256": item_digest(live[2].get(slot)),
                                   "checkpoint_sha256": item_digest(items.get(slot))} for slot in sorted(different)]})
        for name in sorted(altered):
            if name in live[1]:
                changes.append(("UPDATE block_data SET data_val=? WHERE loc=? AND data_key=?", (data[name], key, name)))
            else:
                changes.append(("INSERT INTO block_data(loc,data_key,data_val) VALUES (?,?,?)", (key, name, data[name])))
        for slot in sorted(different):
            if slot in live[2]:
                changes.append(("DELETE FROM block_inventory WHERE loc=? AND i_slot=?", (key, slot)))
            if slot in items:
                changes.append(("INSERT INTO block_inventory(loc,i_slot,i_item) VALUES (?,?,?)", (key, slot, items[slot])))
    require(changed == 1, "Expected exactly one changed side. No replay or guessed refund")
    return changes, {"action": "stage checkpoint state", "units": details}


def stage(current, backup, changes, destination, check):
    require(not os.path.lexists(destination), "Output must be a new file")
    for suffix in ("-journal", "-shm", "-wal"):
        require(not os.path.lexists(str(destination) + suffix), "Output has existing database sidecars")
    with tempfile.TemporaryDirectory(dir=destination.parent) as directory:
        candidate = Path(directory) / "candidate.db"
        candidate.touch(mode=0o600)
        with contextlib.closing(sqlite3.connect(candidate)) as db:
            current.backup(db)
            db.execute("PRAGMA trusted_schema=OFF")
            db.execute("PRAGMA foreign_keys=ON")
            db.execute("PRAGMA journal_mode=DELETE")
            db.execute("BEGIN IMMEDIATE")
            for query, values in changes:
                require(db.execute(query, values).rowcount == 1, "Affected row count changed")
            require(not db.execute("PRAGMA foreign_key_check").fetchone(), "Unresolved foreign keys in candidate")
            check(db, backup)
            db.commit()
        with snapshot(candidate) as reopened:
            check(reopened, backup)
        os.link(candidate, destination)


def recover(current_path, checkpoint_path, action, keys, plain=False, confirm=None, output=None):
    paths = [Path(p).resolve(strict=True) for p in (current_path, checkpoint_path)]
    require(not paths[0].samefile(paths[1]), "Snapshots must be distinct")
    require((action == "backpack" and keys and len(set(keys)) == len(keys))
            or (action == "pair" and len(keys) == 2) or (action == "unit" and len(keys) == 1), "Invalid scope")
    hashes = [digest(p) for p in paths]
    token = hashlib.sha256(json.dumps(["doctor-v2", hashes, action, keys, plain]).encode()).hexdigest()
    with snapshot(paths[0]) as current, snapshot(paths[1]) as backup:
        if action == "backpack":
            changes, plan = [], {"backpacks": []}
            for key in keys:
                inserts, summary = backpack(current, backup, key)
                changes.extend(inserts)
                plan["backpacks"].append(summary)
        else:
            changes, plan = plan_units(current, backup, keys, plain)
        require((confirm is None) == (output is None), "Supply both --confirm and --output for a new candidate")
        if output is not None:
            require(confirm == token, "Inputs or recovery scope changed. Preview again")

            def check(db, reference):
                if action == "backpack":
                    sql = "SELECT b_id,p_uuid,b_num,b_name,b_size FROM player_backpack WHERE b_id=?"
                    for key in keys:
                        require(one(db, sql, key) == one(reference, sql, key), "Backpack profile mismatch")
                        require(slots(db, "backpack_inventory", "b_id", key)
                                == slots(reference, "backpack_inventory", "b_id", key), "Backpack contents changed")
                else:
                    for location in keys:
                        require(unit(db, location) == unit(reference, location), "Checkpoint readback failed")
                require([digest(p) for p in paths] == hashes, "Snapshot changed during recovery")

            stage(current, backup, changes, Path(output), check)
        return {**plan, "preview": output is None, "fingerprint": token, "output": str(output) if output else None}


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("current", type=Path)
    parser.add_argument("checkpoint", type=Path)
    scope = parser.add_mutually_exclusive_group(required=True)
    scope.add_argument("--pair", nargs=2, metavar=("QUANTUM_LOCATION", "IE2_LOCATION"))
    scope.add_argument("--unit", nargs=1, metavar="DAMAGED_LOCATION")
    scope.add_argument("--backpack", nargs="+", metavar="ORPHAN_UUID")
    parser.add_argument("--plain", action="store_true", help="Both block databases use unencoded settings")
    parser.add_argument("--confirm")
    parser.add_argument("--output", type=Path)
    args = parser.parse_args()
    action = "pair" if args.pair else "unit" if args.unit else "backpack"
    try:
        print(json.dumps(recover(args.current, args.checkpoint, action, getattr(args, action),
                                 args.plain, args.confirm, args.output), indent=2))
    except (OSError, sqlite3.Error, ValueError, TypeError) as error:
        parser.error(str(error))


if __name__ == "__main__":
    main()
