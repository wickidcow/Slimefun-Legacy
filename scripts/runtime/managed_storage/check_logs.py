"""Validate the command reports in addition to the probe's native item assertions."""
from pathlib import Path
import sys


def require(log, fragment, count=1):
    if log.count(fragment) != count:
        raise SystemExit(f"Expected {count} copies of {fragment!r}, saw {log.count(fragment)}")


def main():
    if len(sys.argv) != 4:
        raise SystemExit("Supply full.log verify.log legacy.log in order")
    full, restart, legacy = (Path(name).read_text(encoding="utf-8") for name in sys.argv[1:])
    for log in (full, restart, legacy):
        require(log, "[StorageProbe] PROBE PASS")
        require(log, "AssertionError", 0)
        require(log, "Error occurred while enabling", 0)
        require(log, "Quantum batch stopped", 0)
        require(log, "Quantum state uncertain", 0)
        require(log, "Networks storage scan incomplete", 0)
    require(full, "Networks storage scan finished. No writes.", 3)
    require(full, "Quantum caches | match 0 | presentation 0 | other 1", 2)
    require(full, "Quantum caches | match 1 | presentation 0 | other 0")
    require(full, "Quantum bulk preview: 1 eligible, 0 skipped, 0 over byte budget.", 2)
    require(full, "Quantum skipped: STEEL_INGOT x43 at drawer-doctor-disposable 4100 112 4096")
    require(full, " | Storage changed.")
    require(full, "Quantum bulk complete: 0 verified, 1 skipped.")
    require(full, "Quantum preview missing, expired or already used. Preview again.")
    require(full, "Quantum bulk complete: 1 verified, 0 skipped.")
    require(full, "STEEL_INGOT x201 (review)", 5)
    require(full, "STEEL_INGOT x37 (review)", 3)
    require(full, "deferred (unreviewed or changed stock)", 3)
    require(full, "candidates 1 | updated 1 | protected 0 | failures 0", 2)
    require(restart, "templates 1 | empty 0 | different 0 | eligible 0 | saved 0 | deferred 0", 2)
    require(restart, "candidates 0 | updated 0 | protected 0 | failures 0")
    require(legacy, "deferred (owner adapter or idle buffers required)", 2)
    require(legacy, "candidates 1 | updated 1 | protected 0 | failures 0")
    print("Managed storage scan, confirmation, restart and old-addon checks passed.")


if __name__ == "__main__":
    main()
