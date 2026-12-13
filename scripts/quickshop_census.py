"""Reconcile private, read-only QuickShop ID snapshots; never connect to a database.

Input must be collected from the isolated server and its actual storage provider.
A complete declaration is an operator assertion, not authenticated persistence.
Only aggregate counts are emitted. This is not a repair or trade qualification.
"""
import argparse
import json
from pathlib import Path

MAX_BYTES = 16 * 1024 * 1024
MAX_IDS = 200_000
REASONS = ("unavailable_world", "unavailable_provider", "unknown")
FIELDS = {"persisted_ids", "registered_ids", "loaded_ids", "persisted_complete",
          "registered_complete", "loaded_complete", "coherent_capture", "unrepresented_reasons"}


def unique_object(pairs):
    result = {}
    for key, value in pairs:
        if key in result:
            raise ValueError("Duplicate JSON field")
        result[key] = value
    return result


def ids(values):
    if not isinstance(values, list) or len(values) > MAX_IDS:
        raise ValueError("Missing or oversized ID list")
    result = set()
    for value in values:
        if (not isinstance(value, str) or not value or len(value) > 128
                or any(c.isspace() or not c.isprintable() for c in value)):
            raise ValueError("Invalid stable ID; use exact string identifiers")
        if value in result:
            raise ValueError("Duplicate stable ID")
        result.add(value)
    return result


def reconcile(snapshot):
    if not isinstance(snapshot, dict) or set(snapshot) != FIELDS:
        raise ValueError("Unexpected census fields")
    flags = ("persisted_complete", "registered_complete", "loaded_complete", "coherent_capture")
    if any(type(snapshot[key]) is not bool for key in flags):
        raise ValueError("Completeness flags must be booleans")
    registered = ids(snapshot["registered_ids"])
    loaded = ids(snapshot["loaded_ids"])
    if loaded - registered:
        raise ValueError("Loaded IDs are not a subset of registered IDs; recapture")
    raw = snapshot["persisted_ids"]
    if raw is None and snapshot["persisted_complete"]:
        raise ValueError("Absent persisted denominator cannot be complete")
    persisted = None if raw is None else ids(raw)
    reasons = snapshot["unrepresented_reasons"]
    if not isinstance(reasons, dict) or len(reasons) > MAX_IDS:
        raise ValueError("Invalid unrepresented reason map")
    missing = set() if persisted is None else persisted - registered
    if any(key not in missing or value not in REASONS for key, value in reasons.items()):
        raise ValueError("Reason must describe an observed unrepresented persisted ID")
    count_by_reason = {reason: 0 for reason in REASONS}
    for key in missing:
        count_by_reason[reasons.get(key, "unknown")] += 1
    complete = persisted is not None and all(snapshot[key] for key in flags)
    registration_known = snapshot["registered_complete"] and snapshot["coherent_capture"]
    loaded_known = snapshot["loaded_complete"] and snapshot["coherent_capture"]
    return {
        "coverage": "operator_declared_complete_snapshot" if complete else "unverified_total_coverage",
        "persisted_observed": None if persisted is None else len(persisted),
        "registered_observed": len(registered),
        "loaded_observed": len(loaded),
        "registered_not_in_loaded_sample": len(registered - loaded),
        "registered_not_loaded_observed": len(registered - loaded) if loaded_known else None,
        "persisted_not_in_registered_sample": None if persisted is None else len(missing),
        "persisted_not_registered_observed": count_by_reason if persisted is not None and registration_known else None,
        "registered_not_in_persisted_sample": None if persisted is None else len(registered - persisted),
        "migration_verified": False,
        "persistence_authenticated": False,
    }


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("snapshot", type=Path, help="Private JSON capture; do not publish it")
    args = parser.parse_args()
    try:
        with args.snapshot.open("rb") as stream:
            data = stream.read(MAX_BYTES + 1)
        if len(data) > MAX_BYTES:
            raise ValueError("Census exceeds byte budget; no full coverage inferred")
        result = reconcile(json.loads(data, object_pairs_hook=unique_object))
    except (OSError, ValueError, TypeError, RecursionError):
        parser.exit(2, "Invalid or unreadable census; no coverage inferred.\n")
    print(json.dumps(result, indent=2, sort_keys=True))


if __name__ == "__main__":
    main()
