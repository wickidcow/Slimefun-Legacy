#!/usr/bin/env python3
"""Read-only QuickShop-Hikari 6.3.0.4 runtime census with optional verified SQLite comparison.

Official local H2 and optional MySQL stores have no persisted-store adapter here;
without a compatible SQLite snapshot, total coverage remains UNVERIFIED.
"""
import argparse
import json
import re
import sqlite3
from collections import Counter
from contextlib import closing
from pathlib import Path

MAX_ROWS = 100_000
MAX_JSON = 8 * 1024 * 1024
MAX_ID = (1 << 63) - 1


def shop_id(value):
    # Decimal strings preserve Java long precision in external JSON tooling.
    if type(value) is int:
        number = value
    elif isinstance(value, str) and re.fullmatch(r"[1-9][0-9]{0,18}", value):
        number = int(value)
    else:
        raise ValueError("invalid stable shop ID")
    if not 0 < number <= MAX_ID:
        raise ValueError("invalid stable shop ID")
    return number


def unique_ids(values):
    if not isinstance(values, list) or len(values) > MAX_ROWS:
        raise ValueError("missing or oversized complete ID list")
    ids = {shop_id(value) for value in values}
    if len(ids) != len(values):
        raise ValueError("duplicate stable shop ID")
    return ids


def availability(snapshot, key):
    values = snapshot.get(key)
    if values is None:
        return None
    if (not isinstance(values, list) or len(values) > MAX_ROWS
            or any(not isinstance(v, str) or not v or len(v) > 255 for v in values)):
        raise ValueError("invalid availability list")
    return set(values)


def read_persisted(path, prefix):
    if not re.fullmatch(r"[A-Za-z0-9_]{0,64}", prefix):
        raise ValueError("unsupported table prefix")
    path = Path(path).resolve(strict=True)
    if not path.is_file() or any(Path(str(path) + suffix).exists()
                                 for suffix in ("-wal", "-shm", "-journal")):
        raise ValueError("requires a stopped, standalone SQLite snapshot without sidecars")
    # The caller must guarantee a stopped snapshot. immutable avoids creating
    # SQLite sidecars; never use this option against a running server database.
    with closing(sqlite3.connect(path.as_uri() + "?mode=ro&immutable=1", uri=True)) as db:
        db.execute("PRAGMA query_only=ON")
        db.execute("PRAGMA trusted_schema=OFF")
        budget = 20_000

        def progress():
            nonlocal budget
            budget -= 1
            return int(budget <= 0)

        db.set_progress_handler(progress, 1000)
        names = [prefix + name for name in ("shop_map", "shops", "data")]
        for name in names:
            if db.execute("SELECT type FROM sqlite_master WHERE name=?", (name,)).fetchone() != ("table",):
                raise ValueError("required Hikari 6.3.0.4 table missing")
        mapped, shops, data = ('"' + name + '"' for name in names)
        rows = db.execute(f"""SELECT m.shop, substr(m.world,1,256), s.id, d.id, substr(d.inv_wrapper,1,256)
            FROM {mapped} m LEFT JOIN {shops} s ON s.id=m.shop
            LEFT JOIN {data} d ON d.id=s.data LIMIT ?""", (MAX_ROWS + 1,)).fetchall()
        if len(rows) > MAX_ROWS:
            raise ValueError("persisted census exceeded row limit")
        parents = db.execute(f"SELECT id, data FROM {shops} LIMIT ?", (MAX_ROWS + 1,)).fetchall()
        parent_ids = unique_ids([row[0] for row in parents])
        # Count references from ALL parents, not only mapped or registered shops.
        pointers = {shop_id(sid): shop_id(pointer) for sid, pointer in parents}
        frequencies = Counter(pointers.values())
        shared = {sid for sid, pointer in pointers.items() if frequencies[pointer] > 1}
    result = {}
    for raw_id, world, parent, record, provider in rows:
        sid = shop_id(raw_id)
        if sid in result:
            raise ValueError("multiple mapped rows for one shop ID")
        if not isinstance(world, str) or not 0 < len(world) <= 255:
            raise ValueError("invalid mapped world")
        if record is not None and (not isinstance(provider, str) or not 0 < len(provider) <= 255):
            raise ValueError("invalid persisted provider")
        result[sid] = (world, parent is not None, record is not None, provider)
    return result, parent_ids - result.keys(), shared


def census(snapshot, persisted=None):
    if not isinstance(snapshot, dict) or snapshot.get("version") != "6.3.0.4":
        raise ValueError("requires exact Hikari 6.3.0.4 runtime evidence")
    registered = unique_ids(snapshot.get("registered"))
    loaded = unique_ids(snapshot.get("loaded"))
    if not loaded <= registered:
        raise ValueError("loaded IDs are not a subset of registered IDs")
    worlds = availability(snapshot, "available_worlds")
    providers = availability(snapshot, "available_providers")
    out = {"registered": len(registered), "loaded": len(loaded),
           "registered_not_loaded": len(registered - loaded),
           "total_coverage": "UNVERIFIED", "migration_verified": False}
    if persisted is None:
        return out
    rows, unmapped, shared = persisted
    persisted_ids = rows.keys() | unmapped
    missing = rows.keys() - registered
    world_missing, provider_missing, orphan, unknown = set(), set(), set(), set()
    for sid in missing:
        world, parent, record, provider = rows[sid]
        if not parent or not record:
            orphan.add(sid)
        elif worlds is not None and world not in worlds:
            world_missing.add(sid)
        elif providers is not None and provider not in providers:
            provider_missing.add(sid)
        else:
            unknown.add(sid)
    incomplete_rows = sum(not row[1] or not row[2] for row in rows.values())
    out.update(persisted_mapped=len(rows), persisted_unmapped_parents=len(unmapped),
               persisted_incomplete_rows=incomplete_rows,
               persisted_registered=len(rows.keys() & registered),
               persisted_loaded=len(rows.keys() & loaded),
               persisted_unrepresented=len(missing),
               persisted_id_union=len(persisted_ids),
               persisted_total_unrepresented=len(persisted_ids - registered),
               persisted_unmapped_registered=len(unmapped & registered),
               persisted_unmapped_unrepresented=len(unmapped - registered),
               registered_not_persisted=len(registered - persisted_ids),
               persisted_shared_pointer_parents=len(shared),
               persisted_shared_pointer_registered=len(shared & registered),
               persisted_shared_pointer_unmapped=len(shared & unmapped),
               unrepresented_world_unavailable=len(world_missing),
               unrepresented_provider_unavailable=len(provider_missing),
               unrepresented_missing_record=len(orphan), unrepresented_unknown=len(unknown),
               total_coverage="CENSUS_ONLY")
    return out


def unique_object(pairs):
    result = dict(pairs)
    if len(result) != len(pairs):
        raise ValueError("duplicate JSON key")
    return result


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("runtime_json", type=Path)
    parser.add_argument("--stopped-sqlite-copy", type=Path)
    parser.add_argument("--table-prefix", default="quickshop_")
    args = parser.parse_args()
    try:
        with args.runtime_json.open("rb") as source:
            raw = source.read(MAX_JSON + 1)
        if len(raw) > MAX_JSON:
            raise ValueError("runtime evidence exceeds byte limit")
        persisted = (read_persisted(args.stopped_sqlite_copy, args.table_prefix)
                     if args.stopped_sqlite_copy else None)
        print(json.dumps(census(json.loads(raw, object_pairs_hook=unique_object), persisted), sort_keys=True, indent=2))
        return 0
    except (ValueError, OSError, sqlite3.Error):
        # Never print private paths, raw IDs, SQL rows or item data.
        print('{"total_coverage":"UNVERIFIED","migration_verified":false,"error":"census refused"}')
        return 2


if __name__ == "__main__":
    raise SystemExit(main())
