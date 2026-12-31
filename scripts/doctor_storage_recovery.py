#!/usr/bin/env python3
"""Prepare an isolated SQLite recovery candidate. Never open a server database for writing."""
import argparse
import base64
import contextlib
import hashlib
import json
import os
from pathlib import Path
import sqlite3
import tempfile
import uuid
from collections import defaultdict

from doctor_saved_items import backpack_links, require, stock_item

# RecordSet.getInt reads both b_num columns with Integer.parseInt. SQLite also accepts wider integers.
MAX_BACKPACK_NUMBER = 2**31 - 1

# Indexed by persisted ID, not the Networks registration order.
QUANTUM = (64, 4096, 32768, 262144, 2097152, 16777216, 134217728, 1073741824,
           2147483647, 256, 1024, 2147483647 * 16, 2147483647 * 256, 2147483647 * 4096, 2147483647 * 65536)
IE2 = (1024, 6400, 25600, 102400, 409600, 1600000000)
TIERS = {f"NTW_QUANTUM_STORAGE_{i}": (4, (1, 7), n) for i, n in enumerate(QUANTUM)}
TIERS.update({f"IE_STORAGE_UNIT_{i}": (13, (10, 16), n) for i, n in enumerate(IE2, 1)})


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


PROFILE = "SELECT b_id,p_uuid,b_num,b_name,b_size FROM player_backpack WHERE b_id=?"


def checked_profile(current, backup, key):
    require(str(uuid.UUID(key)) == key, "Use the exact canonical backpack UUID")
    profile = one(backup, PROFILE, key)
    identity, owner, number, _, size = profile
    require(identity == key and isinstance(owner, str) and str(uuid.UUID(owner)) == owner
            and isinstance(size, int) and size in range(9, 55, 9),
            "Invalid checkpoint profile")
    require(isinstance(number, int) and 0 <= number <= MAX_BACKPACK_NUMBER,
            "Invalid checkpoint backpack number")
    for db in (current, backup):
        player, counter = one(db, "SELECT p_uuid,b_num FROM player_profile WHERE p_uuid=? COLLATE NOCASE", owner)
        require(player == owner and isinstance(counter, int) and number <= counter <= MAX_BACKPACK_NUMBER,
                "Invalid or stale backpack owner counter")
        require(not db.execute("SELECT 1 FROM player_backpack WHERE b_id=? COLLATE NOCASE AND b_id<>? COLLATE BINARY",
                               (key, key)).fetchone(), "Noncanonical backpack UUID alias")
        require(not db.execute("SELECT 1 FROM player_backpack WHERE p_uuid=? COLLATE NOCASE AND b_num=? AND b_id<>?",
                               (owner, number, key)).fetchone(), "Backpack number has another owner")
    return profile


def links(db, *, blocks=False):
    incoming, children, legacy = defaultdict(list), defaultdict(set), set()
    table, key = ("block_inventory", "loc") if blocks else ("backpack_inventory", "b_id")
    rows = db.execute(f"SELECT {key},i_slot,CASE WHEN length(i_item) BETWEEN 1 AND 1048576 THEN i_item END "
                      f"FROM {table}")
    for parent, slot, blob in rows:
        require(isinstance(parent, str) and parent and (blocks or str(uuid.UUID(parent)) == parent)
                and isinstance(slot, int) and 0 <= slot < 54, "Invalid stored link source")
        try:
            references, aliases = backpack_links(blob)
        except (TypeError, ValueError) as error:
            raise ValueError(f"Cannot verify backpack links in {table} at {parent} slot {slot}: {error}") from error
        legacy.update(aliases)
        for child, owner, hold in references:
            incoming[child].append((parent, slot, owner, item_digest(blob), hold))
            children[parent].add(child)
    return incoming, children, legacy


def verify_link_slot(databases, parent, slot, *, block=False):
    # The reference scan can see one bag even when a second ordinary stack shadows it.
    # Check only the selected parent slots. Healthy snapshots index both columns.
    table, column = ("block_inventory", "loc") if block else ("backpack_inventory", "b_id")
    for db in databases:
        rows = db.execute(f"SELECT 1 FROM {table} WHERE {column}=? AND i_slot=? LIMIT 2", (parent, slot))
        require(len(rows.fetchall()) == 1, "Ambiguous backpack link slot")


def check_block_links(databases, profiles, parents):
    """An unchanged outer reference is evidence only. Never change a block or count a template as a bag."""
    (current, _, current_aliases), (before, _, old_aliases) = [links(db, blocks=True) for db in databases]
    aliases = current_aliases | old_aliases
    roots = []
    for key, profile in sorted(profiles.items()):
        require((profile[1], profile[2]) not in aliases, "Legacy block reference needs manual review")
        require(len(current[key]) <= 1 and len(before[key]) <= 1, "Duplicate block reference")
        require(current[key] == before[key], "Block reference, parent slot or item changed")
        if not current[key]:
            continue
        require(not parents[key], "Nested backpack also referenced in block storage")
        location, slot, owner, sha, hold = current[key][0]
        verify_link_slot(databases, location, slot, block=True)
        require(not hold, f"Block reference inside {hold} needs separate review")
        require(owner == profile[1], "Backpack owner mismatch in block storage")
        records = [one(db, "SELECT loc,chunk,sf_id FROM block_record WHERE loc=?", location) for db in databases]
        loc, chunk, item_id = records[0]
        require(records[0] == records[1] and loc == location and chunk and item_id, "Block identity changed")
        require(item_id not in TIERS, "Backpack in Quantum or IE2 storage needs separate review")
        roots.append({"backpack": key, "location": location, "slot": slot, "item_sha256": sha})
    return roots


def plan_backpacks(current, backup, keys, expand, block_databases):
    # A new incoming reference can be in any saved backpack, including one outside the requested tree.
    current_in, current_out, current_aliases = links(current)
    old_in, old_out, old_aliases = links(backup)
    aliases = current_aliases | old_aliases
    profiles, missing = {}, set()
    pending = list(keys)
    while pending:
        key = pending.pop()
        if key in profiles:
            continue
        profile = checked_profile(current, backup, key)
        profiles[key] = profile
        present = current.execute(PROFILE, (key,)).fetchmany(2)
        if present:
            require(expand or key not in keys, "An existing profile must never be replaced")
            require(len(present) == 1 and present[0][:3] == profile[:3] and present[0][4] == profile[4],
                    "Linked backpack identity or size changed")
        else:
            missing.add(key)
        require((profile[1], profile[2]) not in aliases,
                "Legacy owner-number reference needs manual review")
        require(len(current_in[key]) <= 1 and len(old_in[key]) <= 1, "Duplicate backpack reference")
        require(current_in[key] == old_in[key] and current_out[key] == old_out[key],
                "Nested backpack link or parent slot changed")
        if old_in[key]:
            parent, slot, owner, _, hold = old_in[key][0]
            verify_link_slot((current, backup), parent, slot)
            require(not hold, f"Backpack link inside {hold} needs separate review")
            require(owner == profile[1], "Nested backpack owner mismatch")
            pending.append(parent)
        pending.extend(old_out[key])

    require(missing, "No missing backpack profile")
    require(expand or missing == set(keys), "Select all missing profiles in the tree or use --chain")
    levels = {}
    for key in profiles:
        path, node = {key}, key
        while old_in[node]:
            parent, slot, _, _, _ = old_in[node][0]
            require(slot < profiles[parent][4], "Link outside parent inventory")
            require(parent not in path, "Backpack cycle requires manual review")
            path.add(parent)
            require(len(path) <= 4, "More than four backpack layers")
            node = parent
        levels[key] = len(path)
    inserts, summaries = [], []
    for key in sorted(missing, key=lambda k: (levels[k], k)):
        profile = profiles[key]
        original = slots(current, "backpack_inventory", "b_id", key)
        require(original == slots(backup, "backpack_inventory", "b_id", key)
                and max(original, default=-1) < profile[4], "Orphan inventory must match every checkpoint slot byte for byte")
        require(original or old_in[key], "Empty backpack has no surviving parent link")
        inserts.append(("INSERT INTO player_backpack(b_id,p_uuid,b_num,b_name,b_size) VALUES (?,?,?,?,?)", profile))
        summaries.append({"backpack": key, "owner": profile[1], "number": profile[2],
                          "unchanged_slots": len(original), "layer": levels[key],
                          "parent": old_in[key][0][0] if old_in[key] else None,
                          "parent_slot": old_in[key][0][1] if old_in[key] else None,
                          "parent_item_sha256": old_in[key][0][3] if old_in[key] else None,
                          "action": "restore missing profile only"})
    roots = check_block_links(block_databases, profiles, old_in) if block_databases else None
    return inserts, {"backpacks": summaries, "profiles_checked": len(profiles), "layers": max(levels.values()),
                     "block_snapshots_checked": bool(block_databases), "saved_block_references": roots}


def unit(db, location):
    record = one(db, "SELECT loc,chunk,sf_id FROM block_record WHERE loc=?", location)
    require(record[0] == location and record[2] in TIERS, "Unknown or ambiguous storage unit")
    data = {}
    for owner, key, value in db.execute("SELECT loc,data_key,data_val FROM block_data WHERE loc=?", (location,)):
        require(owner == location and key not in data, "Ambiguous storage field")
        data[key] = value
    return record, data, slots(db, "block_inventory", "loc", location)


def setting(raw, plain):
    require(isinstance(raw, str) and len(raw) <= 64, "Missing or oversized setting")
    if plain:
        return raw
    # Java's Base64.getDecoder() accepts a final group of two or three characters
    # with no padding. A readable balance must never look like a damaged setting.
    if "=" in raw:
        require(len(raw) % 4 == 0 and not raw.endswith("==="), "Invalid storage setting padding")
    elif len(raw) % 4 in (2, 3):
        raw += "=" * (-len(raw) % 4)
    return base64.b64decode(raw, validate=True).decode("utf-8")


def check_damaged_reserve(raw, before):
    # Even over-capacity stock could be real. Do not discard a readable balance
    # just because its formatting or encoding no longer matches the checkpoint.
    require(isinstance(raw, str) and len(raw) <= 64, "Unsupported damaged reserve")
    for plain in (True, False):
        try:
            # Partial or excessive trailing padding is invalid for a checkpoint,
            # but still leaves evidence of the current quantity.
            amount = int(setting(raw if plain else raw.rstrip("="), plain))
        except ValueError:
            continue
        require(amount < 0 or amount == before, "Readable reserve differs from checkpoint")


def validate(checkpoint, plain):
    record, data, inventory = checkpoint
    display, _, capacity = TIERS[record[2]]

    def field(name):
        return setting(data.get(name), plain)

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
    return reserve, capacity, field("void_excess") == "true", display == 4 and "custom_max_amount" in data


def buffer_delta(previous, current, template):
    before = stock_item(previous) if previous is not None else None
    after = stock_item(current) if current is not None else None
    for item in (before, after):
        require(item is None or item[2] == template, "Buffer metadata does not match both storage templates")
    return (after[1] if after else 0) - (before[1] if before else 0)


def item_digest(blob):
    if blob is None:
        return None
    return hashlib.sha256(blob if isinstance(blob, bytes) else blob.encode()).hexdigest()


def plan_units(current, backup, locations, plain):
    paired = len(locations) == 2
    changes, details = [], []
    changed = 0
    expected = None
    for index, key in enumerate(locations):
        old = unit(backup, key)
        live = unit(current, key)
        record, data, items = old
        display, buffers, _ = TIERS[record[2]]
        require(record == live[0], "Location, chunk or storage tier changed")
        if paired:
            require(display == (4, 13)[index], "Supply Quantum first and IE2 second")
        settings = validate(old, plain)
        before = settings[0]
        identity, _, template = stock_item(items[display], display, settings)
        require(expected is None or expected == template, "Storage templates disagree on material or metadata")
        expected = template
        delta = None
        proof = {}
        altered = {k for k in data.keys() | live[1].keys() if k not in data or k not in live[1] or data[k] != live[1][k]}
        different = {k for k in items.keys() | live[2].keys() if items.get(k) != live[2].get(k)}
        pending, output = buffers
        if pending in items and pending not in different:
            # An unrelated pending deposit may be valid. Read it without treating it as
            # a template witness or letting a private display pass as physical stock.
            stock_item(items[pending])
        if output in items and output not in different:
            require(stock_item(items[output])[2] == template, "Physical output disagrees with checkpoint template")
        if paired:
            observed = validate(live, plain)
            now = observed[0]
            if display in different:
                require(display == 4 and altered == {"stored_amount"}
                        and stock_item(live[2][display], display, observed)[2] == template,
                        "Different display template, check item identity manually")
            moved = different - {display}
            require(altered <= {"stored_amount"} and moved <= set(buffers), "Non-transfer fields changed")
            require(len(altered) + len(moved) <= 1, "Multiple transfer changes on one side require manual review")
            delta = now - before
            for slot in moved:
                delta = buffer_delta(items.get(slot), live[2].get(slot), template)
            require(not (altered or moved) or delta != 0, "No physical quantity change to recover")
        elif not altered and different == {display} and display not in live[2]:
            # Private display slots are not physical inventory. Never replace an occupied slot,
            # and never infer a template from a balance or from a pending deposit.
            require(before > 0 and output in items, "Missing display requires positive reserve and matching output")
            now, delta = before, 0
            proof = {"action": "restore missing display only", "unchanged_output_slot": output,
                     "unchanged_output_sha256": item_digest(items[output])}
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
            if "stored_amount" in altered and "stored_amount" in live[1]:
                check_damaged_reserve(live[1]["stored_amount"], before)
        if altered or different:
            changed += 1
        details.append({**proof, "location": key, "id": record[2], "current_reserve": now,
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
            if slot in live[2] and slot in items:
                changes.append(("UPDATE block_inventory SET i_item=? WHERE loc=? AND i_slot=?",
                                (items[slot], key, slot)))
            elif slot in live[2]:
                changes.append(("DELETE FROM block_inventory WHERE loc=? AND i_slot=?", (key, slot)))
            else:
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
            initial = db.total_changes
            for query, values in changes:
                require(db.execute(query, values).rowcount == 1, "Affected row count changed")
            require(db.total_changes - initial == len(changes), "Unexpected cascading change in candidate")
            require(not db.execute("PRAGMA foreign_key_check").fetchone(), "Unresolved foreign keys in candidate")
            check(db, backup)
            db.commit()
        with snapshot(candidate) as reopened:
            check(reopened, backup)
        os.link(candidate, destination)


def recover(current_path, checkpoint_path, action, keys, plain=False, confirm=None, output=None, blocks=None):
    backpacks = action in {"backpack", "chain"}
    require(blocks is None or (backpacks and len(blocks) == 2), "Use two block snapshots with backpack recovery")
    paths = [Path(p).resolve(strict=True) for p in (current_path, checkpoint_path, *(blocks or ()))]
    for i, path in enumerate(paths):
        require(not any(path.samefile(other) for other in paths[:i]), "Snapshots must be distinct")
    require((backpacks and keys and len(set(keys)) == len(keys))
            or (action == "pair" and len(keys) == 2) or (action == "unit" and len(keys) == 1), "Invalid scope")
    hashes = [digest(p) for p in paths]
    token = hashlib.sha256(json.dumps(["doctor-v4", hashes, action, keys, plain]).encode()).hexdigest()
    with contextlib.ExitStack() as stack:
        current, backup, *block_databases = [stack.enter_context(snapshot(path)) for path in paths]
        if backpacks:
            changes, plan = plan_backpacks(current, backup, keys, action == "chain", block_databases)
            resolved = [entry["backpack"] for entry in plan["backpacks"]]
        else:
            changes, plan = plan_units(current, backup, keys, plain)
        require((confirm is None) == (output is None), "Supply both --confirm and --output for a new candidate")
        if output is not None:
            require(confirm == token, "Inputs or recovery scope changed. Preview again")

            def check(db, reference):
                if backpacks:
                    for key in resolved:
                        require(one(db, PROFILE, key) == one(reference, PROFILE, key), "Backpack profile mismatch")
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
    scope.add_argument("--chain", nargs="+", metavar="BACKPACK_UUID",
                       help="Find and verify missing profiles in the connected saved backpack tree")
    parser.add_argument("--blocks", nargs=2, type=Path, metavar=("CURRENT_BLOCKS", "CHECKPOINT_BLOCKS"),
                        help="Cross-check saved block inventories for competing backpack references")
    parser.add_argument("--plain", action="store_true", help="Both block databases use unencoded settings")
    parser.add_argument("--confirm")
    parser.add_argument("--output", type=Path)
    args = parser.parse_args()
    action = next(name for name in ("pair", "unit", "backpack", "chain") if getattr(args, name))
    try:
        print(json.dumps(recover(args.current, args.checkpoint, action, getattr(args, action),
                                 args.plain, args.confirm, args.output, args.blocks), indent=2))
    except (OSError, sqlite3.Error, ValueError, TypeError) as error:
        parser.error(str(error))


if __name__ == "__main__":
    main()
