"""Validate the command reports in addition to the probe's native item assertions."""
from base64 import b64decode
import gzip
from pathlib import Path
import sys


def require(log, fragment, count=1):
    if log.count(fragment) != count:
        raise SystemExit(f"Expected {count} copies of {fragment!r}, saw {log.count(fragment)}")


def check_journals(root):
    barrel = "SMALL_FLUFFY_BARREL@drawer-doctor-disposable;4096:112:4096"
    drawer = "BC_DRAWER_1@drawer-doctor-disposable;4098:112:4096"
    expected = {
        barrel: ("100", {"template", "slot:24", "slot:25", "slot:31"}),
        drawer: ("37", {"template", "slot:1"}),
    }
    for path in root.glob("*/storage.tsv"):
        key, balance, ledger = path.read_text(encoding="utf-8").rstrip("\r\n").split("\t")
        owner = b64decode(key, validate=True).decode()
        if owner not in expected or balance != expected[owner][0]:
            raise SystemExit(f"Unexpected owner or balance in {path}")
        _, slots = expected.pop(owner)
        for line in path.with_name("items.tsv").read_text(encoding="utf-8").splitlines():
            key, encoding, payload = line.split("\t")
            identity = b64decode(key, validate=True).decode()
            slot = identity.removeprefix(owner + ":")
            if not identity.startswith(owner + ":") or slot not in slots:
                raise SystemExit(f"Unexpected or duplicate backup key {identity}")
            slots.remove(slot)
            raw = b64decode(payload, validate=True)
            if encoding != "B" or not raw.startswith(b"SF2\0"):
                raise SystemExit(f"Unexpected item encoding for {identity}")
            original = gzip.decompress(raw[4:])
            if b"STEEL_INGOT" not in original or b"minecraft:custom_model_data" in original:
                raise SystemExit(f"Expected original ingot for {identity}")
            if owner == drawer and slot == "template" and b64decode(ledger, validate=True) != raw[4:]:
                raise SystemExit("Drawer ledger and original template differ")
        if slots or (owner == barrel and ledger):
            raise SystemExit(f"Incomplete or inconsistent storage backup in {path}")
    if expected:
        raise SystemExit(f"Missing storage journals for {sorted(expected)}")
    print("Both balances and six original item records passed.")


def main():
    if len(sys.argv) not in (4, 5):
        raise SystemExit("Supply full.log verify.log legacy.log and optionally the full run’s backup directory")
    full, restart, legacy = (Path(name).read_text(encoding="utf-8") for name in sys.argv[1:4])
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
    start = "[StorageProbe] Quantum chunk unloaded before confirmation"
    end = "[StorageProbe] No chunk load during confirmation"
    require(full, start)
    require(full, end)
    unloaded, _, reloaded = full.split(start)[1].partition(end)
    require(unloaded, " | Chunk is not loaded.")
    require(unloaded, "Quantum bulk complete: 0 verified, 1 skipped.")
    require(unloaded, "Item update repair | scanned 0 | candidates 0 | updated 0 | protected 0 | failures 0")
    require(unloaded, "saved stack updates 0 | rows saved 0")
    require(full, "Quantum bulk preview: 1 eligible, 0 skipped, 0 over byte budget.", 3)
    require(full, "Quantum skipped: STEEL_INGOT x43 at drawer-doctor-disposable 4100 112 4096", 2)
    require(reloaded, " | Storage changed.")
    require(reloaded, "Quantum bulk complete: 0 verified, 1 skipped.")
    require(reloaded, "Quantum preview missing, expired or already used. Preview again.", 2)
    require(reloaded, "Quantum bulk complete: 1 verified, 0 skipped.")
    require(full, "STEEL_INGOT x201 (review)", 6)
    require(full, "STEEL_INGOT x37 (review)", 4)
    require(full, "deferred (unreviewed or changed stock)", 3)
    require(full, "candidates 1 | updated 1 | protected 0 | failures 0", 2)
    require(restart, "templates 1 | empty 0 | different 0 | eligible 0 | saved 0 | deferred 0", 2)
    require(restart, "candidates 0 | updated 0 | protected 0 | failures 0")
    require(legacy, "deferred (owner adapter or idle buffers required)", 2)
    require(legacy, "candidates 1 | updated 1 | protected 0 | failures 0")
    if len(sys.argv) == 5:
        check_journals(Path(sys.argv[4]))
    print("Managed storage scan, confirmation, restart and old-addon checks passed.")


if __name__ == "__main__":
    main()
