#!/usr/bin/env python3
"""Disposable Paper/Purpur/Folia/Leaf migration probe; never reuse an existing world."""
from __future__ import annotations

import argparse
import hashlib
import json
from pathlib import Path
import re
import shutil
import socket
import subprocess
import sys
import zipfile
import time


# Leaf 39's first --version writes configuration and exits without installing libraries.
LEAF_39 = "97e9325e3e0ce0c81d476db4020d52ce7490a4bb1a8280940fa0ac0c1ce0bbe2"
LEAF_CONFIG = "afe37cbb121ddfc050c9c2f8eeba67e0740fd65e2404f4f726d980d5b077a56d"
LEAF_FILES = {
    "versions/26.3/leaf-26.3.jar": "1a28f6d174e10b2bb1c6d022792863c9de355ba5ed071c76a724874502e84e36",
    "libraries/cn/dreeam/leaf/leaf-api/26.3.build.39-alpha/leaf-api-26.3.build.39-alpha.jar":
        "2e08479f36653615fc900c6a3eca54128ef548c9d4a3a098b3d6d7bfacb459fc",
}


def require_leaf_file(path: Path, digest: str) -> None:
    if path.is_symlink() or not path.is_file() or hashlib.sha256(path.read_bytes()).hexdigest() != digest:
        raise ValueError(f"Unexpected Leaf 39 file: {path.name}")


def bootstrap_runtime(root: Path, runtime_java: Path, template: Path | None) -> None:
    leaf = hashlib.sha256((root / "server.jar").read_bytes()).hexdigest() == LEAF_39
    if template is None:
        with (root / "bootstrap.log").open("w", encoding="utf-8") as log:
            def version():
                subprocess.run([str(runtime_java), "-jar", "server.jar", "--version"],
                               cwd=root, stdout=log, stderr=subprocess.STDOUT, check=True, timeout=240)
            version()
            if leaf:
                require_leaf_file(root / "config/leaf-loader.yml", LEAF_CONFIG)
                version()
    elif leaf:
        config = template / "config/leaf-loader.yml"
        require_leaf_file(config, LEAF_CONFIG)
        (root / "config").mkdir()
        shutil.copy2(config, root / "config/leaf-loader.yml")
    if leaf:
        require_leaf_file(root / "config/leaf-loader.yml", LEAF_CONFIG)
        for name, digest in LEAF_FILES.items():
            require_leaf_file(root / name, digest)


def write_disposable_server_properties(path: Path, port: int) -> None:
    """Give every disposable flat world valid layers before its first boot."""
    # Empty flat-world generator settings produce a real MapLike/layers ERROR.
    generator = {
        "biome": "minecraft:plains", "features": False, "lakes": False,
        "layers": [
            {"block": "minecraft:bedrock", "height": 1},
            {"block": "minecraft:dirt", "height": 2},
            {"block": "minecraft:grass_block", "height": 1},
        ],
    }
    path.write_text(
        f"online-mode=false\nserver-ip=127.0.0.1\nserver-port={port}\nlevel-name=rp-doctor-world\n"
        "level-type=minecraft:flat\ngenerate-structures=false\nmax-players=2\nview-distance=2\n"
        "simulation-distance=2\nspawn-protection=0\npause-when-empty-seconds=-1\n"
        "enable-query=false\nenable-rcon=false\n"
        + "generator-settings=" + json.dumps(generator, separators=(",", ":")) + "\n", encoding="utf-8")


def require_clean_completed_log(output: str, label: str) -> None:
    """A phase marker cannot excuse an error anywhere in the completed boot."""
    match = re.search(r"Accessing poi chunk off-main|\[.*(?:ERROR|FATAL)\]:|Watchdog", output)
    if match:
        number = output.count("\n", 0, match.start()) + 1
        line = output[match.start():match.start() + 320].splitlines()[0]
        raise RuntimeError(f"{label} has a completed-log error at line {number}: {line!r}")


def require_completed_probe_log(output: str, label: str, *, strict: bool = False) -> None:
    """Reject task failures and fatal runtime diagnostics in every completed boot.

    Ordinary identity probes intentionally exercise malformed crafting-policy
    retention. Their existing general ERROR policy is unchanged; no record is
    removed or forgiven before checking watchdog, off-main POI and FATAL output.
    Numeric and fresh-model probes retain the stricter all-ERROR check.
    """
    for failure in ("RESOURCE_PACK_DOCTOR_PROBE_FAIL", "Thread failed main thread check",
                    "Thread failed region check", "Region task for Slimefun",
                    "Entity task for Slimefun"):
        if failure in output:
            raise RuntimeError("Native probe reported a task/ownership failure; inspect " + label)
    if re.search(r"Accessing poi chunk off-main|\[[^\r\n]*FATAL\]:|watchdog", output, re.IGNORECASE):
        raise RuntimeError(label + " has a completed-log watchdog, off-main POI or FATAL failure")
    if strict:
        require_clean_completed_log(output, "Native probe " + label)


def require_native_probe_running(process, log: Path) -> None:
    """An observed marker cannot make a stopped or failed process successful."""
    if process.poll() is not None or "RESOURCE_PACK_DOCTOR_PROBE_FAIL" in log.read_text(encoding="utf-8"):
        raise RuntimeError("Native probe failed; inspect " + str(log))


def wait_for_native_probe(predicate, process, log: Path, timeout: float = 120) -> None:
    deadline = time.monotonic() + timeout
    while True:
        require_native_probe_running(process, log)
        if predicate():
            # The predicate can observe a marker at the same time as a failure
            # or process exit. Recheck before allowing the driver to advance.
            require_native_probe_running(process, log)
            if time.monotonic() >= deadline:
                raise TimeoutError("Native probe timed out; inspect " + str(log))
            return
        if time.monotonic() >= deadline:
            raise TimeoutError("Native probe timed out; inspect " + str(log))
        time.sleep(0.25)


def wait_for_player_probe(predicate, server, client, log: Path, *, retirement: bool = False,
                          timeout: float = 120) -> None:
    """Keep the server alive while allowing an intentionally retired client to exit.

    The server writes connection readiness before kicking the retirement client,
    then publishes retirement proof from a later server callback. Both observations
    can therefore occur after that client exits. Its exit status is still checked
    by disconnect_player, including the exact server-confirmed reset rule.
    """
    observed_process = server if retirement else client

    def completed():
        require_native_probe_running(server, log)
        return predicate()

    wait_for_native_probe(completed, observed_process, log, timeout)
    require_native_probe_running(server, log)


def require_phase_proof(proof_text: str, action: str) -> str:
    lines = proof_text.splitlines()
    prefix = "RESOURCE_PACK_DOCTOR_PROBE_PASS " + action + " | "
    if len(lines) != 1 or not lines[0].startswith(prefix) or not lines[0][len(prefix):].strip():
        raise RuntimeError("Malformed native phase proof: " + action)
    return lines[0]


SHOP_TYPES = {"SELLING": 0, "BUYING": 1}
def require_manual_pass_count(output, expected):
    """A saved numeric checkpoint must never add extra sweeps after restart."""
    actual = output.count("Resource-pack Doctor pass:")
    if actual != expected:
        raise RuntimeError(f"Expected {expected} manual Doctor passes after restart, saw {actual}")


SHOP_NUMERIC_BOOTS = (("prepare", "preview", "checkpoint"), ("active", "resume"), ("restart", "idempotent"))
SHOP_NUMERIC_PHASES = tuple(phase for boot in SHOP_NUMERIC_BOOTS for phase in boot)
SHOP_PAIR_BOOTS = (("prepare",), ("before", "veto", "apply"), ("reopen", "rollback"),
                   ("restored", "partial"), ("mixed", "recover"), ("recovered",))
SHOP_PAIR_PHASES = tuple(phase for boot in SHOP_PAIR_BOOTS for phase in boot)


def read_quickshop_snapshot(proof: Path, phase: str, *, numeric: bool = False, paired: bool = False,
                            side: str = "SELLING") -> dict:
    """Validate every physical slot and the observed database and runtime identities."""
    phases = SHOP_PAIR_PHASES if paired else SHOP_NUMERIC_PHASES if numeric else ("prepare", "restart")
    if side not in SHOP_TYPES or (paired and numeric) or phase not in phases:
        raise ValueError("Invalid QuickShop phase")

    def unique_fields(pairs):
        fields = dict(pairs)
        if len(fields) != len(pairs):
            raise ValueError("Duplicate QuickShop field")
        return fields

    prefix = "quickshop-pair-" if paired else "quickshop-numeric-" if numeric else "quickshop-db-"
    path = proof / (prefix + phase + ".json")
    if not path.is_file() or path.is_symlink():
        raise RuntimeError("Missing QuickShop snapshot for " + phase)
    try:
        data = json.loads(path.read_text(encoding="utf-8"), object_pairs_hook=unique_fields)
    except (OSError, ValueError) as error:
        raise RuntimeError("Unreadable QuickShop snapshot for " + phase) from error
    ids = {"loaded_id", "sql_id"}
    if phase == "prepare":
        ids.add("registered_id")
    fields = ids | {"phase", "slots", "total_items"}
    if paired or numeric:
        fields.update(("loaded_type", "sql_type", "owner_offline"))
    if numeric:
        fields.add("numeric")
    if paired:
        fields.add("pair")
        if phase in ("before", "reopen", "restored", "recovered"):
            fields.add("transfer")
    if (not isinstance(data, dict) or set(data) != fields
            or data["phase"] != phase
            or any(type(data[key]) is not int or not 0 < data[key] < 2**63 for key in ids)
            or any(data[key] != data["sql_id"] for key in ids)):
        raise RuntimeError("Inconsistent QuickShop identity for " + phase)
    if (paired or numeric) and (
            data["owner_offline"] is not True
            or any(type(data[k]) is not int or data[k] != SHOP_TYPES[side] for k in ("sql_type", "loaded_type"))):
        raise RuntimeError("Unexpected QuickShop listing type or online owner for " + phase)
    expected = {0: 23, 8: 7, 13: 11, 18: 5, 26: 13}
    slots = data["slots"]
    if (not isinstance(slots, list) or len(slots) != 27 or type(data["total_items"]) is not int
            or data["total_items"] != sum(expected.values())):
        raise RuntimeError("Incorrect QuickShop inventory size or count for " + phase)
    hashes = set()
    for index, slot in enumerate(slots):
        if (not isinstance(slot, dict) or set(slot) != {"amount", "sha256"}
                or type(slot["amount"]) is not int or slot["amount"] != expected.get(index, 0)
                or not isinstance(slot["sha256"], str)):
            raise RuntimeError(f"Incorrect QuickShop slot {index} for {phase}")
        digest = slot["sha256"]
        if index in expected:
            if not re.fullmatch("[0-9a-f]{64}", digest) or digest in hashes:
                raise RuntimeError(f"Invalid or duplicate QuickShop stack at {index} for {phase}")
            hashes.add(digest)
        elif digest:
            raise RuntimeError(f"Unexpected QuickShop stack at {index} for {phase}")
    if numeric:
        control = data["numeric"]
        counts = {"control_before_images", "managed_deferrals", "steel_candidates", "repairs"}
        active = phase not in SHOP_NUMERIC_BOOTS[0]
        if (not isinstance(control, dict) or set(control) != counts | {"control_sha256"}
                or any(type(control[k]) is not int or control[k] < 0 for k in counts)
                or not isinstance(control["control_sha256"], str)
                or not re.fullmatch("[0-9a-f]{64}", control["control_sha256"])
                or (control["control_sha256"] != slots[0]["sha256"]) != active
                or control["control_before_images"] != int(active)
                or (control["managed_deferrals"] > 0) != (phase != "prepare")
                # Only the ordinary control chest is eligible. The checkpoint retains
                # the preview report, and the one-time restart sweep repairs it once.
                or control["steel_candidates"] != int(phase in ("preview", "checkpoint", "active"))
                or control["repairs"] != int(phase == "active")):
            raise RuntimeError("Invalid QuickShop numeric control for " + phase)
    if paired:
        pair = data["pair"]
        digests = {"before_sha256", "sale_sha256", "settings_sha256"}
        split = phase in ("partial", "mixed")
        expected_model = 2200080 if split or phase in ("apply", "reopen") else 0
        matching = [0] if split else [0, 18]
        if (not isinstance(pair, dict) or set(pair) != digests | {"matching_slots", "model"}
                or any(not isinstance(pair[k], str) or not re.fullmatch("[0-9a-f]{64}", pair[k]) for k in digests)
                or type(pair["model"]) is not int or pair["model"] != expected_model
                or pair["matching_slots"] != matching or any(type(i) is not int for i in pair["matching_slots"])):
            raise RuntimeError("Malformed paired QuickShop evidence for " + phase)
        if "transfer" in fields:
            # Matching quantities observed before commit, after commit and after provider rollback.
            expected_counts = ({"shop": [28, 4, 28], "counterparty": [0, 24, 0]} if side == "SELLING" else
                               {"shop": [28, 52, 28], "counterparty": [28, 4, 28]})
            transfer = data["transfer"]
            if (transfer != expected_counts
                    or any(type(count) is not int for counts in transfer.values() for count in counts)):
                raise RuntimeError("Incorrect Hikari inventory transfer or rollback for " + phase)
    return data


def require_quickshop_pair(proof: Path, captured: dict, *, through: str = "recovered",
                           side: str = "SELLING") -> None:
    """Stop before the next mutation if even one checked image has changed."""
    if through not in SHOP_PAIR_PHASES or tuple(captured) != SHOP_PAIR_PHASES[:SHOP_PAIR_PHASES.index(through) + 1]:
        raise RuntimeError("Out-of-order paired shop observations")
    before = proof / "quickshop-pair-before.bin"
    prepared = captured["prepare"]
    if (not before.is_file() or before.is_symlink() or not 0 < before.stat().st_size <= 131072
            or hashlib.sha256(before.read_bytes()).hexdigest() != prepared["pair"]["before_sha256"]):
        raise RuntimeError("Missing or altered private shop before-image")
    for phase, original in captured.items():
        data = read_quickshop_snapshot(proof, phase, paired=True, side=side)
        if (data != original or data["sql_id"] != prepared["registered_id"]
                or any(data["pair"][k] != prepared["pair"][k] for k in ("settings_sha256", "before_sha256"))):
            raise RuntimeError("Paired listing identity, settings or evidence changed during " + phase)
        changed = [i for i, slot in enumerate(data["slots"]) if slot != prepared["slots"][i]]
        split = phase in ("partial", "mixed")
        forward = split or phase in ("apply", "reopen")
        expected_changes = [0] if split else [0, 18] if forward else []
        if (changed != expected_changes
                or (data["pair"]["sale_sha256"] != prepared["pair"]["sale_sha256"]) != forward):
            raise RuntimeError("Template and exact matched stocks diverged during " + phase)
        # Reproduce only a known interrupted state. Neither an unrelated change nor
        # a different partial update is sufficient authority to restore the listing.
        if split and (data["slots"][0] != captured["apply"]["slots"][0]
                      or data["pair"]["sale_sha256"] != captured["apply"]["pair"]["sale_sha256"]):
            raise RuntimeError("Unrecognized half-written shop state during " + phase)
        if phase == "reopen" and (data["slots"] != captured["apply"]["slots"]
                                  or data["pair"] != captured["apply"]["pair"]):
            raise RuntimeError("Forward state did not survive a clean restart")


QUICKSHOP_ECONOMY = {
    "VaultUnlocked.jar": "4e9fcae67e4fc8253d8025fe82a31ae847b27fff680dcbb29c5af1f7ec9410d3",
    "banco.jar": "d4cbef102f5bb04f3bbfa4f7c339bf9220fad008f36e57c54bd06fce4eee12d2",
}

QUICKSHOP_26_4_ECONOMY = {
    "VaultUnlocked.jar": QUICKSHOP_ECONOMY["VaultUnlocked.jar"],
    "MeowEco.jar": "f7609aeb705d4a1477a8979e9c19991679f59a32e6ebbf95da89190011c5929b",
}
HIKARI_RELEASE = "ce1e36d4bd6081b1258a9943ed28416b3e26c3bf0bbca6ec69cf0a397e320b5d"
HIKARI_26_4_CI = "388f5a78ddd561943584b14e9e19c1537050311c373f974d8a6437f2907332bc"
PAPER_26_4_CI = "0836f9303b8a4e5b251c6029965f81447105d6123247a9e53ed9c212a47a6bea"
COMMERCE_SERVER = "2279e4e07120679c8847eee24565b37494b8189b7fd9f33767a3757f2f041364"


def require_quickshop_ci_inputs(root: Path) -> None:
    """Verify the active branch, including a cold-copied commerce baseline, before each boot."""
    pins = {"server.jar": PAPER_26_4_CI, "plugins/QuickShop-Hikari.jar": HIKARI_26_4_CI}
    pins.update({"plugins/" + name: pin for name, pin in QUICKSHOP_26_4_ECONOMY.items()})
    for name, expected in pins.items():
        source = root / name
        if source.is_symlink() or not source.is_file() or hashlib.sha256(source.read_bytes()).hexdigest() != expected:
            raise RuntimeError("Pinned Hikari 26.4 input changed before boot: " + name)


def require_quickshop_provider(log: Path, *, ci_26_4: bool) -> None:
    output = log.read_text(encoding="utf-8")
    expected = {"Using economy system": "MeowEco" if ci_26_4 else "banco",
                "Selected economy bridge": "BuiltIn-VaultUnlocked"}
    for key, value in expected.items():
        prefix = "[QuickShop-Hikari] " + key + ": "
        if prefix + value not in output:
            raise RuntimeError("Missing pinned Hikari economy initialization")
        if ci_26_4 and [line.partition(prefix)[2] for line in output.splitlines() if prefix in line] != [value]:
            raise RuntimeError("Ambiguous Hikari 26.4 economy initialization: " + key)


def configure_quickshop_commerce(plugins: Path, *, ci_26_4: bool = False) -> None:
    if ci_26_4:
        with zipfile.ZipFile(plugins / "MeowEco.jar") as jar:
            config = jar.read("config.yml").decode("utf-8").replace("\r\n", "\n")
        lines = config.splitlines(keepends=True)
        default = "    initial-balance: 100.0\n"
        if lines.count(default) != 1:
            raise RuntimeError("Unexpected MeowEco starting balance")
        folder = plugins / "MeowEco"
        folder.mkdir()
        lines[lines.index(default)] = "    initial-balance: 0.0\n"
        (folder / "config.yml").write_text("".join(lines), encoding="utf-8")
    with zipfile.ZipFile(plugins / "QuickShop-Hikari.jar") as jar:
        config = jar.read("config.yml").decode("utf-8").replace("\r\n", "\n")
    for original, replacement in (("  account: tax", '  account: ""'), ("    rate: 0.05", "    rate: 0.0"),
                                  ("use-crowdin-ota: true", "use-crowdin-ota: false")):
        line = "\n" + original + "\n"
        if config.count(line) != 1:
            raise RuntimeError("Unexpected Hikari tax defaults")
        config = config.replace(line, "\n" + replacement + "\n")
    folder = plugins / "QuickShop-Hikari"
    folder.mkdir()
    (folder / "config.yml").write_text(config, encoding="utf-8")


def read_commerce_counts(proof: Path, trade: str, reference: dict) -> dict:
    if __package__:
        from .quickshop_trade_conservation import fields, integer, snapshot, unique_object
    else:
        from quickshop_trade_conservation import fields, integer, snapshot, unique_object
    stage = "quickshop-trade-" + trade
    path = proof / (stage + ".json")
    if path.is_symlink() or not path.is_file() or path.stat().st_size > 8192:
        raise ValueError("Missing or invalid connected trade receipt")
    data = fields(json.loads(path.read_text(encoding="utf-8"), object_pairs_hook=unique_object),
                  ("stage", "sql_id", "pair", "counts"))
    if (data["stage"] != stage or integer(data["sql_id"], 1) != reference["sql_id"]
            or json.dumps(data["pair"], sort_keys=True) != json.dumps(reference["pair"], sort_keys=True)):
        raise ValueError("Connected trade identity, model or listing terms changed")
    keys = (("pre_migration",) if trade == "seed" else
            ("restart", "nonmatch_after") if trade.endswith("-restart") else ("before", "after"))
    return {k: snapshot(v) for k, v in fields(data["counts"], keys).items()}


def verify_commerce_counts(receipts: dict, side: str) -> None:
    if __package__:
        from .quickshop_trade_conservation import check_case, fields
    else:
        from quickshop_trade_conservation import check_case, fields
    fields(receipts, ("seed", "baseline", "baseline-restart", "candidate", "candidate-restart"))
    case = dict(quantity=24, unit_price={"SELLING": 2725, "BUYING": 1475}[side], buyer_fee=0, seller_fee=0,
                pre_migration=receipts["seed"]["pre_migration"])
    for branch in ("baseline", "candidate"):
        case[branch] = {**receipts[branch], **receipts[branch + "-restart"]}
    check_case(case, player_buys=side == "SELLING")


def install_quickshop_economy(source: Path, plugins: Path, *, ci_26_4: bool = False) -> dict:
    """Load only the pinned economy dependencies for this disposable stock test."""
    pins = QUICKSHOP_26_4_ECONOMY if ci_26_4 else QUICKSHOP_ECONOMY
    if not source.is_dir() or source.is_symlink():
        raise RuntimeError("Missing QuickShop economy input directory")
    for name, expected in pins.items():
        jar = source / name
        target = plugins / name
        if (not jar.is_file() or jar.is_symlink() or target.exists() or target.is_symlink()
                or hashlib.sha256(jar.read_bytes()).hexdigest() != expected):
            raise RuntimeError("Missing, stale or unverified QuickShop dependency " + name)
    for name, expected in pins.items():
        dest = plugins / name
        with dest.open("xb") as dst, (source / name).open("rb") as origin:
            shutil.copyfileobj(origin, dst)
        if hashlib.sha256(dest.read_bytes()).hexdigest() != expected:
            raise RuntimeError("QuickShop dependency changed during installation")
    return dict(pins)


def require_quickshop_numeric(proof: Path, captured: dict, *, side: str = "SELLING") -> None:
    """Re-open the seven distinct, immutable snapshots after the final clean stop."""
    if tuple(captured) != SHOP_NUMERIC_PHASES:
        raise RuntimeError("Missing or out-of-order QuickShop numeric observations")
    prepared = captured["prepare"]
    for phase, original in captured.items():
        data = read_quickshop_snapshot(proof, phase, numeric=True, side=side)
        if (data != original or data["sql_id"] != prepared["registered_id"]
                or data["slots"] != prepared["slots"]):
            raise RuntimeError("Changed QuickShop stock, identity or observation for " + phase)
        if (phase not in SHOP_NUMERIC_BOOTS[0] and
                data["numeric"]["control_sha256"] != captured["active"]["numeric"]["control_sha256"]):
            raise RuntimeError("QuickShop control changed after its first refresh")


def require_quickshop_sql(proof: Path) -> None:
    observation = proof / "quickshop-db-observed.txt"
    if not observation.is_file() or observation.is_symlink() or observation.read_text(encoding="utf-8") != (
            "synthetic-only=true;isolated-sql-row=true;shop-loaded=true;"
            "native-sale-bytes-identical=true;stock-count-preserved=true;"
            "stock-metadata-identical=true;real-owner-uuid-stable=true;price-stable=true\\n"):
        raise RuntimeError("Disposable persisted QuickShop SQL observation is malformed")


def require_quickshop_restart(proof: Path, prepared: dict) -> None:
    if read_quickshop_snapshot(proof, "prepare") != prepared:
        raise RuntimeError("First QuickShop snapshot changed during restart")
    restarted = read_quickshop_snapshot(proof, "restart")
    if restarted["sql_id"] != prepared["registered_id"] or restarted["slots"] != prepared["slots"]:
        raise RuntimeError("QuickShop identity or stock changed across JVMs")


def require_identity_timing(path: Path, action: str) -> dict:
    """Require complete measured work in addition to the terminal phase proof."""
    try:
        data = json.loads(path.read_text(encoding="utf-8"))
    except (OSError, ValueError) as error:
        raise RuntimeError("Missing or unreadable native identity timing: " + action) from error
    if (not isinstance(data, dict) or type(data.get("schema")) is not int or data["schema"] != 1
            or data.get("action") != action or data.get("status") != "COMPLETE"
            or not isinstance(data.get("run_id"), str)
            or not re.fullmatch(r"[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}", data["run_id"])):
        raise RuntimeError("Malformed native identity timing identity: " + action)
    for singular, plural in (("slice", "slices"), ("unit", "units"), ("operation", "operations")):
        count = data.get(singular + "_count")
        maximum = data.get("max_" + singular + "_nanos")
        rows = data.get(plural)
        minimum = 0 if singular == "operation" else 1
        if (type(count) is not int or count < minimum or not isinstance(rows, list) or len(rows) != count
                or type(maximum) is not int or maximum < 0):
            raise RuntimeError("Malformed native identity timing counts: " + action)
        durations = []
        for row in rows:
            # A measured native operation can deliberately fail inside a
            # passing negative control. Only completed slices and assertion
            # units must be successful; operation outcomes are diagnostics.
            if (not isinstance(row, dict) or type(row.get("successful")) is not bool
                    or (singular != "operation" and not row["successful"])
                    or any(type(row.get(key)) is not int for key in ("start_nanos", "end_nanos", "elapsed_nanos"))
                    or row["elapsed_nanos"] < 0
                    or row["end_nanos"] - row["start_nanos"] != row["elapsed_nanos"]):
                raise RuntimeError("Incomplete or inconsistent native identity timing row: " + action)
            durations.append(row["elapsed_nanos"])
        if maximum != max(durations, default=0):
            raise RuntimeError("Native identity timing maximum disagrees with measured work: " + action)
    return data


def execute_probe_phase(process, number: int, action: str, proof: Path, log: Path,
                        submitted: set[tuple[int, str]], command) -> str:
    """Accept one fresh phase per boot, including its exact console proof."""
    key = (number, action)
    marker = proof / (action + ".pass")
    if key in submitted:
        raise RuntimeError("Duplicate native phase invocation: " + action)
    if marker.exists() or marker.is_symlink():
        raise RuntimeError("Existing native phase proof before submission: " + action)
    timing = proof / (action + "-timings.json") if action in ("identity", "identity-restart") else None
    if timing is not None and (timing.exists() or timing.is_symlink()):
        raise RuntimeError("Existing native identity timing before submission: " + action)
    require_native_probe_running(process, log)
    # A submission failure cannot authorize silently retrying the same phase.
    submitted.add(key)
    command(process, "rpdoctorprobe " + action)
    accepted = None

    def completed():
        nonlocal accepted
        if not marker.is_file():
            return False
        line = require_phase_proof(marker.read_text(encoding="utf-8"), action)
        if accepted is not None and line != accepted:
            raise RuntimeError("Native phase proof changed during acceptance: " + action)
        header = r"(?:\[[^\]\r\n]+ INFO\]|\[[^\]\r\n]+\] \[[^\]\r\n]+/INFO\]): "
        pattern = r"^" + header + r"\[ResourcePackDoctorProbe\] " + re.escape(line) + r"$"
        matches = len(re.findall(pattern, log.read_text(encoding="utf-8"), re.MULTILINE))
        if matches > 1:
            raise RuntimeError("Duplicate native phase console proof: " + action)
        accepted = line
        # Existing fixture writers create the file before logging the marker.
        # Wait for that log write instead of treating its short delay as failure.
        return matches == 1

    wait_for_native_probe(completed, process, log)
    final = require_phase_proof(marker.read_text(encoding="utf-8"), action)
    if final != accepted or not completed():
        raise RuntimeError("Native phase proof changed after acceptance: " + action)
    if timing is not None:
        require_identity_timing(timing, action)
    require_native_probe_running(process, log)
    return final


def require_container_attempt_marker(output: str, phase: str) -> None:
    """Require native single-use execution proof from the actual server boot log."""
    if phase not in ("SEED", "RESTART"):
        raise ValueError("Unsupported single-use container proof phase")
    marker = "SFL_PHYSICAL_CHEST_SINGLE_USE_" + phase + "_PASS"
    pattern = r"^\[[^\]\r\n]+ INFO\]: " + re.escape(marker) + r"$"
    if len(re.findall(pattern, output, re.MULTILINE)) != 1:
        raise RuntimeError("Missing or duplicate native single-use container proof: " + phase)



def require_container_loot_guard_marker(output: str, phase: str) -> None:
    """Require one native attached-loot guard proof in the correct boot."""
    if phase not in ("SEED", "RESTART"):
        raise ValueError("Unsupported native loot guard proof phase")
    marker = "SFL_PHYSICAL_CONTAINER_LOOT_GUARD_" + phase + "_PASS"
    other = "SFL_PHYSICAL_CONTAINER_LOOT_GUARD_" + ("RESTART" if phase == "SEED" else "SEED") + "_PASS"
    pattern = r"^\[[^\]\r\n]+ INFO\]: " + re.escape(marker) + r"$"
    other_pattern = r"^\[[^\]\r\n]+ INFO\]: " + re.escape(other) + r"$"
    if len(re.findall(pattern, output, re.MULTILINE)) != 1 or re.search(other_pattern, output, re.MULTILINE):
        raise RuntimeError("Missing, duplicate or wrong-boot native loot guard proof: " + phase)


def require_entity_loot_guard_marker(output: str, phase: str) -> None:
    """Require native storage minecart proof from the correct independent boot."""
    if phase not in ("SEED", "RESTART"):
        raise ValueError("Unsupported native entity loot proof phase")
    marker = "SFL_ENTITY_LOOT_GUARD_" + phase + "_PASS"
    other = "SFL_ENTITY_LOOT_GUARD_" + ("RESTART" if phase == "SEED" else "SEED") + "_PASS"
    pattern = r"^\[[^\]\r\n]+ INFO\]: " + re.escape(marker) + r"$"
    other_pattern = r"^\[[^\]\r\n]+ INFO\]: " + re.escape(other) + r"$"
    if len(re.findall(pattern, output, re.MULTILINE)) != 1 or re.search(other_pattern, output, re.MULTILINE):
        raise RuntimeError("Missing, duplicate or wrong-boot native entity loot proof: " + phase)


def require_adjacent_hopper_guard_marker(output: str, phase: str) -> None:
    """Require one native adjacent-hopper proof from the correct boot."""
    if phase not in ("SEED", "RESTART"):
        raise ValueError("Unsupported native hopper proof phase")
    marker = "SFL_ADJACENT_HOPPER_GUARD_" + phase + "_PASS"
    other = "SFL_ADJACENT_HOPPER_GUARD_" + ("RESTART" if phase == "SEED" else "SEED") + "_PASS"
    pattern = r"^\[[^\]\r\n]+ INFO\]: " + re.escape(marker) + r"$"
    other_pattern = r"^\[[^\]\r\n]+ INFO\]: " + re.escape(other) + r"$"
    if len(re.findall(pattern, output, re.MULTILINE)) != 1 or re.search(other_pattern, output, re.MULTILINE):
        raise RuntimeError("Missing, duplicate or wrong-boot native hopper proof: " + phase)


def confirmed_retirement_reset(exit_code: int, client_output: str, server_output: str, proof_text: str) -> bool:
    """Only accept a TCP reset when a specific server-side Doctor retirement is proven.

    During an intentional kick the pinned client can observe the reset on a
    read or on its next tick write. The write case needs a Node socket trace.
    Never forgive a failed login, unknown kick, other client error, or missing proof.
    """
    if exit_code != 1:
        return False
    login = "Doctor client reached play: SFLDoctorBot 015cac31-2c45-3f43-86e1-6e94914a0e79"
    lines = client_output.splitlines()
    if len(lines) < 2 or lines[0] != login:
        return False
    if lines[1] not in ("Error: read ECONNRESET", "Error: write ECONNRESET"):
        return False
    if any(not line.startswith("    at ") for line in lines[2:]):
        return False
    if lines[1] == "Error: write ECONNRESET":
        if len(lines) < 3 or not re.fullmatch(
                r"    at afterWriteDispatched \(node:internal/stream_base_commons:\d+:\d+\)", lines[2]):
            return False
        if not any(line.startswith("    at Socket._writeGeneric (node:net:") for line in lines[3:]):
            return False
    kick = "SFLDoctorBot lost connection: Doctor retirement probe"
    retired = "RESOURCE_PACK_DOCTOR_PROBE_PASS player-retire | "
    if "RESOURCE_PACK_DOCTOR_PROBE_FAIL" in server_output:
        return False
    proof_lines = proof_text.splitlines()
    if len(proof_lines) != 1 or not proof_lines[0].startswith(retired):
        return False
    proof_line = proof_lines[0]
    if not proof_line[len(retired):].strip():
        return False
    server_lines = server_output.splitlines()
    matches = [index for index, line in enumerate(server_lines) if line.endswith(proof_line)]
    if len(matches) != 1:
        return False
    # The next connection is started only after this check. A mixed session
    # or an unrelated disconnect must not satisfy the retirement proof.
    joins = [i for i, line in enumerate(server_lines) if line.endswith("SFLDoctorBot joined the game")]
    kicks = [i for i, line in enumerate(server_lines) if "SFLDoctorBot lost connection:" in line]
    leaves = [i for i, line in enumerate(server_lines) if line.endswith("SFLDoctorBot left the game")]
    return (len(joins) == len(kicks) == len(leaves) == 1
            and server_lines[kicks[0]].endswith(kick)
            and joins[0] < kicks[0] < leaves[0] < matches[0])


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__)
    for name in ("core", "work-dir", "java-home"):
        parser.add_argument("--" + name, type=Path, required=True)
    source = parser.add_mutually_exclusive_group(required=True)
    source.add_argument("--server-template", type=Path)
    source.add_argument("--server-jar", type=Path)
    parser.add_argument("--server-cache", type=Path,
                        help="Optional Paperclip download cache for --server-jar")
    parser.add_argument("--runtime-java-home", type=Path,
                        help="Server JVM; defaults to the Java home used to compile the fixture")
    parser.add_argument("--expect-folia", action="store_true",
                        help="Require Folia and test live-inventory ownership deferrals")
    parser.add_argument("--protocol-module", type=Path,
                        help="Pinned Minecraft 26.2 client module; enables real connected-player checks")
    parser.add_argument("--verify-paxel-player", action="store_true")
    parser.add_argument("--fresh-model-defaults-only", action="store_true",
                        help="Four disposable boots: fresh, restart, explicit overrides, missing file")
    parser.add_argument("--numeric-refresh-only", action="store_true",
                        help="Four-boot numeric migration, frame and configured inventory sync fixture")
    parser.add_argument("--quickshop-jar", type=Path,
                        help="Verified official QuickShop-Hikari binary in disposable server")
    parser.add_argument("--quickshop-api-only", action="store_true",
                        help="Two-boot Hikari API, synthetic shop row and physical stock check")
    parser.add_argument("--quickshop-numeric-only", action="store_true",
                        help="Three-boot Hikari stock deferral and unowned chest numeric refresh")
    parser.add_argument("--quickshop-transaction-only", action="store_true",
                        help="Four fresh JVMs for one synthetic Hikari sale and stock round trip")
    parser.add_argument("--quickshop-commerce-only", action="store_true",
                        help="Compare connected Hikari trades on original and migrated copies of one shop")
    parser.add_argument("--quickshop-26-4-ci", action="store_true",
                        help="Use only Paper 26.4-64, upstream Hikari 164ae744, VaultUnlocked and MeowEco")
    parser.add_argument("--quickshop-side", choices=tuple(SHOP_TYPES),
                        help="Listing to create in the isolated numeric or paired Hikari fixture (default SELLING)")
    parser.add_argument("--quickshop-economy-dir", type=Path,
                        help="Pinned economy dependencies for the disposable numeric shop fixture")
    args = parser.parse_args()
    modes = sum((args.quickshop_numeric_only, args.quickshop_transaction_only, args.quickshop_commerce_only))
    shop_mode = modes == 1
    if modes > 1:
        parser.error("Choose only one isolated Hikari shop fixture")
    if args.quickshop_26_4_ci and not shop_mode:
        parser.error("--quickshop-26-4-ci requires a numeric, paired or commerce Hikari fixture")
    if args.quickshop_side and not shop_mode:
        parser.error("--quickshop-side requires a numeric or paired Hikari fixture")
    side = args.quickshop_side or "SELLING"
    if shop_mode != (args.quickshop_economy_dir is not None):
        parser.error("QuickShop numeric or paired fixture requires --quickshop-economy-dir exclusively")
    if shop_mode and (not args.quickshop_jar or args.quickshop_api_only or args.expect_folia
                      or args.protocol_module or args.verify_paxel_player
                      or args.fresh_model_defaults_only or args.numeric_refresh_only):
        parser.error("Choose one QuickShop fixture with --quickshop-jar and its own disposable Paper runtime")
    expected_hikari = HIKARI_26_4_CI if args.quickshop_26_4_ci else HIKARI_RELEASE
    if shop_mode and (args.quickshop_jar.is_symlink() or not args.quickshop_jar.is_file()
            or hashlib.sha256(args.quickshop_jar.read_bytes()).hexdigest() != expected_hikari):
        if args.quickshop_26_4_ci:
            parser.error("Paper 26.4 requires the pinned QuickShop-Hikari 164ae744 CI artifact")
        parser.error("Numeric and paired tests require the approved QuickShop-Hikari 6.3.0.4 JAR")
    profile = {}
    if args.quickshop_26_4_ci:
        source = args.server_template / "server.jar" if args.server_template else args.server_jar
        if source.is_symlink() or not source.is_file() or hashlib.sha256(source.read_bytes()).hexdigest() != PAPER_26_4_CI:
            parser.error("Hikari 26.4 CI requires the pinned Paper 26.4-64 build")
        profile = {"quickshop_ci_commit": "164ae744ce692387f49d97057bdec1fdd253e611"}
    numeric_mode = args.numeric_refresh_only or args.quickshop_numeric_only
    if args.fresh_model_defaults_only and (args.numeric_refresh_only or args.expect_folia
                                            or args.protocol_module or args.verify_paxel_player
                                            or args.quickshop_jar or args.quickshop_api_only):
        parser.error("fresh defaults requires its own disposable core-only Paper runtime")
    if args.numeric_refresh_only and (args.quickshop_jar or args.quickshop_api_only
                                      or args.protocol_module or args.verify_paxel_player):
        parser.error("Numeric fixture must use its own disposable, core-only runtime")
    if args.verify_paxel_player and not args.protocol_module:
        parser.error("--verify-paxel-player requires --protocol-module")
    if args.server_cache and not args.server_jar:
        parser.error("--server-cache requires --server-jar")
    if args.quickshop_api_only and not args.quickshop_jar:
        parser.error("--quickshop-api-only requires --quickshop-jar")
    if args.quickshop_api_only and (args.protocol_module or args.verify_paxel_player):
        parser.error("--quickshop-api-only cannot run with player producer fixtures")
    runtime_java = (args.runtime_java_home or args.java_home).resolve() / "bin/java"
    root = args.work_dir.resolve()
    root.mkdir(parents=True, exist_ok=False)  # Never replace an existing world.
    work = root
    if args.quickshop_commerce_only:
        root = work / "candidate"
        root.mkdir()
        source = args.server_template / "server.jar" if args.server_template else args.server_jar
        if not args.quickshop_26_4_ci and hashlib.sha256(source.read_bytes()).hexdigest() != COMMERCE_SERVER:
            parser.error("Connected Hikari commerce requires the pinned Paper 26.3-273 build")
    repo = Path(__file__).resolve().parent.parent
    if args.server_template:
        template = args.server_template.resolve()
        for name in ("libraries", "cache", "versions"):
            shutil.copytree(template / name, root / name)
        shutil.copy2(template / "server.jar", root / "server.jar")
    else:
        shutil.copy2(args.server_jar.resolve(), root / "server.jar")
        if args.server_cache:
            shutil.copytree(args.server_cache.resolve(), root / "cache")
    bootstrap_runtime(root, runtime_java, args.server_template)
    (root / "eula.txt").write_text("eula=true\n", encoding="utf-8")
    if args.expect_folia:
        (root / "config").mkdir(exist_ok=True)
        (root / "config/paper-global.yml").write_text(
            "threaded-regions:\n  threads: 2\n", encoding="utf-8")
    (root / "plugins/Slimefun").mkdir(parents=True)
    proof = root / "plugins/ResourcePackDoctorProbe"
    if args.protocol_module:
        proof.mkdir()
        (proof / "players.enabled").touch()
    if args.verify_paxel_player:
        # Only this freshly created disposable fixture opts into Curios; production defaults stay off.
        (root / "plugins/Slimefun/configSFLAddons.yml").write_text("enabled: true\n", encoding="utf-8")
    core = root / "plugins/Slimefun.jar"
    shutil.copy2(args.core.resolve(), core)
    if args.quickshop_jar:
        shutil.copy2(args.quickshop_jar.resolve(), root / "plugins/QuickShop-Hikari.jar")
    if shop_mode:
        economy_hashes = install_quickshop_economy(
            args.quickshop_economy_dir, root / "plugins", ci_26_4=args.quickshop_26_4_ci)
        proof.mkdir()
        (proof / "disposable-shop-side.txt").write_text(side + "\n", encoding="utf-8")
    if args.quickshop_transaction_only or args.quickshop_commerce_only:
        (proof / "disposable-pair.enabled").write_text("single-synthetic-shop-v1\n", encoding="utf-8")
    if args.quickshop_transaction_only:
        (proof / "disposable-recovery.enabled").write_text("one-partial-write-v1\n", encoding="utf-8")
    if args.quickshop_commerce_only:
        (proof / "disposable-trade.enabled").write_text("loopback-commerce-v1\n", encoding="utf-8")
        configure_quickshop_commerce(root / "plugins", ci_26_4=args.quickshop_26_4_ci)
    port = 0
    if args.protocol_module or args.quickshop_commerce_only:
        with socket.socket() as reservation:
            reservation.bind(("127.0.0.1", 0))
            port = reservation.getsockname()[1]
    write_disposable_server_properties(root / "server.properties", port)
    if args.quickshop_commerce_only:
        with (root / "server.properties").open("a", encoding="utf-8") as props:
            props.write("white-list=true\n")
        (root / "whitelist.json").write_text(
            '[{"name":"SFLShopBot","uuid":"d447f2c9-cf79-3b6a-963e-22de4f71fe2e"}]\n', encoding="utf-8")
    (root / "bukkit.yml").write_text("settings:\n  allow-end: false\n", encoding="utf-8")
    if not args.fresh_model_defaults_only:
        (root / "plugins/Slimefun/config.yml").write_text(
            "options:\n  auto-update: false\nstability:\n  item-doctor:\n    enabled: false\n", encoding="utf-8")
        if numeric_mode:
            (root / "plugins/Slimefun/configSFLAddons.yml").write_text(
                "resource-pack:\n  enabled: false\n  ownership-mode: external\n", encoding="utf-8")
        (root / "plugins/Slimefun/item-models.yml").write_text(
            "STEEL_INGOT: 0\nSLIMEFUN_GUIDE: 0\nBRONZE_INGOT: 99123\n" if numeric_mode
            else "STEEL_INGOT: 2200080\nSLIMEFUN_GUIDE: 2200001\n", encoding="utf-8")
    classes = root / "probe-classes"
    classes.mkdir()
    classpath = [str(core)] + [str(p) for p in (root / "libraries").rglob("*.jar")]
    subprocess.run([str(args.java_home / "bin/javac"), "--release", "21", "-cp", ":".join(classpath),
                    "-d", str(classes), *map(str, sorted((repo / "scripts/resource-pack-fixture").glob("*.java")))], check=True)
    shutil.copy2(repo / "scripts/resource-pack-fixture/plugin.yml", classes / "plugin.yml")
    subprocess.run([str(args.java_home / "bin/jar"), "cf", str(root / "plugins/ResourcePackDoctorProbe.jar"),
                    "-C", str(classes), "."], check=True)
    processes = []
    clients = []
    submitted_phases = set()

    def command(process, text):
        process.stdin.write(text + "\n")
        process.stdin.flush()

    def wait(predicate, process, log, timeout=120):
        wait_for_native_probe(predicate, process, log, timeout)

    def boot(number):
        if args.quickshop_26_4_ci:
            require_quickshop_ci_inputs(root)
        path = root / f"console-{number}.log"
        log = path.open("w", encoding="utf-8")
        process = subprocess.Popen([str(runtime_java), "-Xms256M", "-Xmx768M",
            "-Dterminal.jline=false", "-Dterminal.ansi=false", "-jar", "server.jar", "--nogui"],
            cwd=root, stdin=subprocess.PIPE, stdout=log, stderr=subprocess.STDOUT, text=True)
        processes.append(process)
        wait(lambda: "Done (" in path.read_text(), process, path)
        time.sleep(4)
        print(f"Server boot {number} ready", flush=True)
        return process, log

    def probe(process, number, action):
        print(execute_probe_phase(process, number, action, proof, root / f"console-{number}.log",
                                  submitted_phases, command), flush=True)

    def connect_player(process, number, stage):
        for name in ("player-connected.ready", "player-disconnected.ready"):
            (proof / name).unlink(missing_ok=True)
        (proof / "player-stage.txt").write_text(stage, encoding="utf-8")
        path = root / f"console-{number}.log"
        client_log = (root / f"client-{number}-{stage}.log").open("w", encoding="utf-8")
        client = subprocess.Popen(["node", str(repo / "scripts/resource_pack_doctor_client.js"),
            str(args.protocol_module.resolve()), str(port), "retire" if stage == "retire" else "client"], stdin=subprocess.PIPE,
            stdout=client_log, stderr=subprocess.STDOUT, text=True)
        clients.append(client)
        wait_for_player_probe(lambda: (proof / "player-connected.ready").is_file(),
                              process, client, path, retirement=stage == "retire")
        if stage != "seed":
            wait_for_player_probe(lambda: (proof / f"player-{stage}.pass").is_file(),
                                  process, client, path, retirement=stage == "retire")
            print((proof / f"player-{stage}.pass").read_text().strip(), flush=True)
        return client, client_log

    def disconnect_player(client, client_log, process, number, retired=False):
        if not retired:
            command(client, "quit")
        client.wait(timeout=15)
        client_log.close()
        if client.returncode != 0:
            output = Path(client_log.name).read_text(encoding="utf-8", errors="replace")
            server = (root / f"console-{number}.log").read_text(encoding="utf-8", errors="replace")
            marker = proof / "player-retire.pass"
            retirement_proof = marker.read_text(encoding="utf-8") if retired and marker.is_file() else ""
            if not retired or not confirmed_retirement_reset(client.returncode, output, server, retirement_proof):
                raise RuntimeError("Connected-player client failed; inspect client and server logs")
            print("Server-confirmed Doctor retirement closed the connected client with ECONNRESET", flush=True)
        wait(lambda: (proof / "player-disconnected.ready").is_file(), process, root / f"console-{number}.log")

    def stop(process, log):
        command(process, "stop")
        process.wait(timeout=60)
        log.close()
        if process.returncode != 0:
            raise RuntimeError(f"Server exited with {process.returncode}")
        output = Path(log.name).read_text()
        if (args.numeric_refresh_only or args.quickshop_numeric_only) and Path(log.name).name == "console-3.log":
            # Two refresh passes, plus scan, confirm and resume in the inventory sync fixture.
            require_manual_pass_count(output, 5 if args.numeric_refresh_only else 2)
        if args.numeric_refresh_only and Path(log.name).name == "console-4.log":
            require_manual_pass_count(output, 1)
        require_completed_probe_log(
            output, log.name, strict=args.numeric_refresh_only or args.quickshop_numeric_only
            or args.quickshop_transaction_only or args.quickshop_commerce_only or args.fresh_model_defaults_only)

    try:
        if args.fresh_model_defaults_only:
            data = root / "plugins/Slimefun"
            mappings = data / "item-models.yml"
            if any(data.iterdir()) or (root / "data-storage/Slimefun").exists():
                raise RuntimeError("Fresh model probe found existing Slimefun state")
            phases = ("fresh-defaults-first", "fresh-defaults-restart",
                      "fresh-defaults-custom", "fresh-defaults-missing")
            snapshots = {}
            for number, phase in enumerate(phases, 1):
                if number == 3:
                    # Explicit operator-style edits only in the stopped, disposable server.
                    original = mappings.read_text(encoding="utf-8")
                    for key, old, new in (("STEEL_INGOT", 2200080, 0),
                                          ("_UI_BACK", 2200003, 73421)):
                        original, count = re.subn(
                            rf"(?m)^{re.escape(key)}: {old}[ \t]*$",
                            f"{key}: {new}", original)
                        if count != 1:
                            raise RuntimeError("Expected exactly one saved mapping: " + key)
                    mappings.write_text(original, encoding="utf-8")
                elif number == 4:
                    # Delete only the model file in a known existing test installation.
                    if not (data / "config.yml").is_file():
                        raise RuntimeError("Missing existing installation evidence")
                    mappings.unlink()
                process, log = boot(number)
                probe(process, number, phase)
                stop(process, log)
                snapshot = root / (phase + ".yml")
                if mappings.is_file():
                    shutil.copy2(mappings, snapshot)
                complete = Path(log.name).read_text(encoding="utf-8", errors="replace")
                require_clean_completed_log(complete, "Fresh-model probe " + log.name)
                marker = (proof / (phase + ".pass")).read_text(encoding="utf-8").strip()
                if not marker.startswith("RESOURCE_PACK_DOCTOR_PROBE_PASS " + phase + " | ") or complete.count(marker) != 1:
                    raise RuntimeError("Missing unique native model proof: " + phase)
                if not mappings.is_file():
                    raise RuntimeError("Expected persisted model mapping file: " + phase)
                snapshots[phase] = {
                    "mapping_sha256": hashlib.sha256(snapshot.read_bytes()).hexdigest(),
                    "console_sha256": hashlib.sha256(Path(log.name).read_bytes()).hexdigest(),
                    "native_marker": marker,
                }
            evidence = {
                "result": "PASS", "boots": 4, "initial_slimefun_state": "absent_or_empty",
                "core_sha256": hashlib.sha256(core.read_bytes()).hexdigest(),
                "server_sha256": hashlib.sha256((root / "server.jar").read_bytes()).hexdigest(),
                "phases": snapshots,
            }
            (root / "evidence.json").write_text(json.dumps(evidence, indent=2) + "\n", encoding="utf-8")
            (root / "PASS.txt").write_text("Native fresh model defaults and restart/upgrade protection PASS\n",
                                          encoding="utf-8")
            return
        if args.quickshop_transaction_only or args.quickshop_commerce_only:
            captured = {}
            receipts = {}
            if args.quickshop_commerce_only:
                # All mutation phases run with zero players. Only the trade cases connect the client.
                schedule = (("candidate", ("prepare",), "seed"),
                            ("baseline", (), "baseline"),
                            ("baseline", (), "baseline-restart"),
                            ("candidate", ("before", "veto", "apply"), None),
                            ("candidate", ("reopen",), "candidate"),
                            ("candidate", (), "candidate-restart"))
            else:
                schedule = tuple(("", phases, None) for phases in SHOP_PAIR_BOOTS)
            for number, (branch, phases, trade) in enumerate(schedule, start=1):
                root = work / branch
                proof = root / "plugins/ResourcePackDoctorProbe"
                process, log = boot(number)
                for phase in phases:
                    action = "quickshop-pair-" + phase
                    if (proof / (action + ".json")).exists():
                        raise RuntimeError("Stale paired shop receipt for " + phase)
                    (proof / "quickshop-db-observed.txt").unlink(missing_ok=True)
                    probe(process, number, action)
                    require_quickshop_sql(proof)
                    captured[phase] = read_quickshop_snapshot(proof, phase, paired=True, side=side)
                    require_quickshop_pair(proof, captured, side=side, through=phase)
                if trade:
                    stage = "quickshop-trade-" + trade
                    path = root / f"client-{number}.log"
                    with path.open("x", encoding="utf-8") as client_log:
                        client = subprocess.Popen([sys.executable, "-u", str(repo / "scripts/quickshop_client.py"),
                                                   str(port), "--protocol", "778" if args.quickshop_26_4_ci else "777"],
                                                  stdin=subprocess.PIPE, stdout=client_log,
                                                  stderr=subprocess.STDOUT, text=True)
                        clients.append(client)
                        wait_for_player_probe(lambda: "CONNECTED" in path.read_text().splitlines()
                                              and "POSITION " in path.read_text()
                                              and "SFLShopBot joined the game" in Path(log.name).read_text(),
                                              process, client, Path(log.name))
                        probe(process, number, stage)
                        command(client, "quit")
                        if client.wait(timeout=15) != 0:
                            raise RuntimeError("Connected Hikari test client exited unexpectedly")
                    wait(lambda: "SFLShopBot left the game" in Path(log.name).read_text(), process, Path(log.name))
                stop(process, log)
                require_quickshop_provider(Path(log.name), ci_26_4=args.quickshop_26_4_ci)
                require_quickshop_pair(proof, captured, side=side, through=next(reversed(captured)))
                if trade:
                    reference = captured["reopen" if branch == "candidate" and trade != "seed" else "prepare"]
                    receipts[trade] = read_commerce_counts(proof, trade, reference)
                    if trade == "seed":
                        # Cold copy only after a clean shutdown. Never reuse an existing server or account.
                        shutil.copytree(root, work / "baseline")
            if args.quickshop_commerce_only:
                verify_commerce_counts(receipts, side)
                evidence = {
                    "result": "PASS", "mode": "quickshop-connected-commerce", "boots": len(schedule),
                    "side": side, "quantity": 24, "zero_tax": True, "minor_unit_scale": 2,
                    "trade_stages": list(receipts), "paired_stages": list(captured),
                    "scope": "Synthetic shop, Hikari manager, connected non-op. No GUI or crash recovery test.",
                    "core_sha256": hashlib.sha256(core.read_bytes()).hexdigest(),
                    "server_sha256": hashlib.sha256((root / "server.jar").read_bytes()).hexdigest(),
                    "quickshop_sha256": hashlib.sha256((root / "plugins/QuickShop-Hikari.jar").read_bytes()).hexdigest(),
                    **profile, "economy_inputs": economy_hashes,
                }
                (work / "evidence.json").write_text(json.dumps(evidence, indent=2) + "\n", encoding="utf-8")
                print("PASS connected Hikari commerce and restart: " + side, flush=True)
                return
            require_quickshop_pair(proof, captured, side=side)
            evidence = {
                "result": "PASS", "mode": "quickshop-paired-round-trip", "boots": len(SHOP_PAIR_BOOTS),
                "side": side,
                "scope": ("One isolated shop with reversible transfers and a controlled partial write across "
                          "clean restarts. No connected trades, concurrent writers or process crash."),
                "core_sha256": hashlib.sha256(core.read_bytes()).hexdigest(),
                "server_sha256": hashlib.sha256((root / "server.jar").read_bytes()).hexdigest(),
                "quickshop_sha256": hashlib.sha256((root / "plugins/QuickShop-Hikari.jar").read_bytes()).hexdigest(),
                **profile, "economy_inputs": economy_hashes, "phases": captured,
            }
            (root / "evidence.json").write_text(json.dumps(evidence, indent=2) + "\n", encoding="utf-8")
            result = "PASS: paired restart, partial-write recovery and reversible 24-item transfers verified."
            (root / "PASS.txt").write_text(result + "\n", encoding="utf-8")
            print(result, flush=True)
            return
        if numeric_mode:
            def sweep(process, number, action):
                path = root / f"console-{number}.log"
                prior = path.read_text().count("Resource-pack Doctor pass:")
                command(process, "sf doctor resource-pack " + action)
                wait(lambda: path.read_text().count("Resource-pack Doctor pass:") > prior,
                     process, path, timeout=180)

            def await_refresh(process, number):
                path = root / f"console-{number}.log"
                if number == 3:
                    # The previous boot finished its sweep. Even an explicitly enabled
                    # live window must not reopen, or trigger another scan, on restart.
                    wait(lambda: "Numeric upgrade is idle. Live repair is OFF." in path.read_text(), process, path)
                    require_manual_pass_count(path.read_text(), 0)
                    probe(process, number, "upgrade-restarted")
                    require_manual_pass_count(path.read_text(), 0)
                    sweep(process, number, "resume")
                    return
                wait(lambda: ("Resource-pack Doctor pass:" in path.read_text()
                              or "Resource-pack Doctor is waiting for item registration" in path.read_text()),
                     process, path, timeout=180)
                if "Resource-pack Doctor pass:" not in path.read_text():
                    sweep(process, number, "resume")

            if args.quickshop_numeric_only:
                captured = {}
                for number, phases in enumerate(SHOP_NUMERIC_BOOTS, start=1):
                    process, log = boot(number)
                    if number > 1:
                        await_refresh(process, number)
                    for phase in phases:
                        if phase == "preview":
                            sweep(process, number, "refresh scan")
                        elif phase == "checkpoint":
                            command(process, "sf doctor resource-pack refresh confirm")
                            path = root / "console-1.log"
                            wait(lambda: "numeric model mappings." in path.read_text(), process, path)
                        elif phase in ("resume", "idempotent"):
                            sweep(process, number, "resume")
                        action = "quickshop-numeric-" + phase
                        if (proof / (action + ".json")).exists():
                            raise RuntimeError("Unexpected prior QuickShop numeric snapshot for " + phase)
                        (proof / "quickshop-db-observed.txt").unlink(missing_ok=True)
                        probe(process, number, action)
                        require_quickshop_sql(proof)
                        captured[phase] = read_quickshop_snapshot(proof, phase, numeric=True, side=side)
                    stop(process, log)
                    if args.quickshop_26_4_ci:
                        require_quickshop_provider(Path(log.name), ci_26_4=True)
                require_quickshop_numeric(proof, captured, side=side)
                evidence = {
                    "result": "PASS", "mode": "quickshop-numeric-deferral", "boots": len(SHOP_NUMERIC_BOOTS),
                    "side": side,
                    "scope": "One synthetic listing, stock deferral and plain control only. No trades.",
                    "core_sha256": hashlib.sha256(core.read_bytes()).hexdigest(),
                    "server_sha256": hashlib.sha256((root / "server.jar").read_bytes()).hexdigest(),
                    "quickshop_sha256": hashlib.sha256((root / "plugins/QuickShop-Hikari.jar").read_bytes()).hexdigest(),
                    **profile, "economy_inputs": economy_hashes, "phases": captured,
                }
                (root / "evidence.json").write_text(json.dumps(evidence, indent=2) + "\n", encoding="utf-8")
                result = "PASS: managed Hikari stock deferred, unowned control refreshed once across three boots."
                (root / "PASS.txt").write_text(result + "\n", encoding="utf-8")
                print(result, flush=True)
                return

            process, log = boot(1)
            probe(process, 1, "numeric-seed")
            sweep(process, 1, "refresh scan")
            probe(process, 1, "numeric-preview")
            command(process, "sf doctor resource-pack refresh confirm")
            path = root / "console-1.log"
            wait(lambda: "numeric model mappings." in path.read_text(), process, path)
            probe(process, 1, "numeric-checkpoint")
            stop(process, log)

            process, log = boot(2)
            await_refresh(process, 2)
            probe(process, 2, "upgrade-once")
            probe(process, 2, "numeric-verified")
            command(process, "sf doctor rp live confirm")
            probe(process, 2, "upgrade-live")
            probe(process, 2, "numeric-deferred")
            probe(process, 2, "numeric-lazy")
            probe(process, 2, "numeric-cargo")
            sweep(process, 2, "resume")
            probe(process, 2, "numeric-idempotent")
            stop(process, log)

            process, log = boot(3)
            await_refresh(process, 3)
            for phase in ("numeric-verified", "numeric-deferred", "numeric-idempotent"):
                (proof / f"{phase}.pass").unlink()
            probe(process, 3, "numeric-verified")
            probe(process, 3, "numeric-deferred")
            probe(process, 3, "numeric-lazy-restart")
            probe(process, 3, "numeric-cargo-restart")
            sweep(process, 3, "resume")
            probe(process, 3, "numeric-idempotent")
            command(process, "sf doctor rp live confirm")
            (proof / "upgrade-live.pass").unlink()
            probe(process, 3, "upgrade-live")
            command(process, "sf doctor rp off")
            probe(process, 3, "upgrade-off")
            mappings = root / "plugins/Slimefun/item-models.yml"
            original_mappings = mappings.read_bytes()
            probe(process, 3, "sync-seed")
            sweep(process, 3, "sync scan")
            probe(process, 3, "sync-preview")
            sweep(process, 3, "sync confirm")
            probe(process, 3, "sync-applied")
            sweep(process, 3, "resume")
            probe(process, 3, "sync-repeated")
            command(process, "sf doctor rp live confirm")
            probe(process, 3, "sync-live")
            command(process, "sf doctor rp off")
            probe(process, 3, "sync-off")
            # Trigger one real chunk-load repair and stop with the live window still open.
            command(process, "sf doctor rp live confirm")
            probe(process, 3, "sync-armed")
            if mappings.read_bytes() != original_mappings:
                raise RuntimeError("Configured inventory sync rewrote item-models.yml")
            stop(process, log)
            process, log = boot(4)
            path = root / "console-4.log"
            wait(lambda: "Numeric upgrade is idle. Live repair is OFF." in path.read_text(), process, path)
            require_manual_pass_count(path.read_text(), 0)
            probe(process, 4, "sync-reopened")
            require_manual_pass_count(path.read_text(), 0)
            reopened_mappings = mappings.read_bytes()
            sweep(process, 4, "resume")
            probe(process, 4, "sync-verified")
            if mappings.read_bytes() != reopened_mappings:
                raise RuntimeError("Resuming configured inventory sync rewrote item-models.yml")
            stop(process, log)
            evidence = {
                "configured_sync": {p.stem: p.read_text().strip() for p in sorted(proof.glob("sync-*.pass"))},
                "result": "PASS", "mode": "numeric-refresh", "boots": 4,
                "core_sha256": hashlib.sha256(core.read_bytes()).hexdigest(),
                "server_sha256": hashlib.sha256((root / "server.jar").read_bytes()).hexdigest(),
                "folia_ownership_checks": args.expect_folia,
                "upgrade_window": {p.stem: p.read_text().strip() for p in sorted(proof.glob("upgrade-*.pass"))},
                "phases": {p.stem: p.read_text().strip() for p in sorted(proof.glob("numeric-*.pass"))},
            }
            (root / "evidence.json").write_text(json.dumps(evidence, indent=2) + "\n", encoding="utf-8")
            (root / "PASS.txt").write_text("Native numeric refresh and frame persistence PASS\n", encoding="utf-8")
            print(json.dumps(evidence, indent=2), flush=True)
            return
        if args.quickshop_api_only:
            # This entire server and its QuickShop local store were created in
            # a new disposable work directory. Native in-memory projection
            # is read-only; a separate synthetic persisted row test writes
            # ONLY to this throwaway database, never a production server.
            matcher_receipts = []
            projection_receipts = []
            for boot_number in (1, 2):
                (proof / "quickshop-api.pass").unlink(missing_ok=True)
                (proof / "quickshop-matcher-observed.txt").unlink(missing_ok=True)
                (proof / "quickshop-prospective-observed.txt").unlink(missing_ok=True)
                process, log = boot(boot_number)
                probe(process, boot_number, "quickshop-api")
                receipt = proof / "quickshop-matcher-observed.txt"
                if not receipt.is_file():
                    raise RuntimeError("Real QuickShop matcher did not emit a native observation")
                observed = receipt.read_text(encoding="utf-8")
                if not re.fullmatch(
                        r"work-type=-?[0-9]+;same=true;old-current=(true|false);"
                        r"different-slimefun-id=(true|false);"
                        r"different-owner-pdc-type=(true|false)\\n", observed):
                    raise RuntimeError("Real QuickShop matcher observation is malformed")
                matcher_receipts.append(observed)
                projection = proof / "quickshop-prospective-observed.txt"
                if not projection.is_file():
                    raise RuntimeError("Real QuickShop in-memory projection not recorded")
                projected = projection.read_text(encoding="utf-8")
                if projected != (
                        "in-memory-only=true;unregistered=true;encoding-stable=true;"
                        "owner-price-stable=true;style-distinct=true;slimefun-id-distinct=true;"
                        "typed-pdc-distinct=true;source-unchanged=true;"
                        "saved-native-bytes-identical=true\\n"):
                    raise RuntimeError("QuickShop projected-save result malformed")
                projection_receipts.append(projected)
                # First boot persists a synthetic shop in this disposable
                # database; second boot must reopen it and conserve the
                # exact legacy item, stock, owner and price from actual SQL.
                phase = "prepare" if boot_number == 1 else "restart"
                stage = "quickshop-db-" + phase
                if (proof / (stage + ".json")).exists():
                    raise RuntimeError("Unexpected prior QuickShop snapshot for " + phase)
                (proof / "quickshop-db-observed.txt").unlink(missing_ok=True)
                probe(process, boot_number, stage)
                require_quickshop_sql(proof)
                stop(process, log)
                if boot_number == 1:
                    prepared = read_quickshop_snapshot(proof, "prepare")
                else:
                    require_quickshop_restart(proof, prepared)
            if projection_receipts[0] != projection_receipts[1]:
                raise RuntimeError("QuickShop in-memory save projection changed across JVM boots")
            if matcher_receipts[0] != matcher_receipts[1]:
                raise RuntimeError("Real QuickShop matcher outcome changed across native JVM boots")
            result = ("Native QuickShop-Hikari public API and matcher activation PASS\\n"
                      "synthetic matcher observation (NOT repair authorization): "
                      + matcher_receipts[0]
                      + f"stable synthetic shop ID {prepared['registered_id']}, "
                      + f"{prepared['total_items']} items in {len(prepared['slots'])} checked slots after restart\n"
                      + "quickshop SHA-256: "
                      + hashlib.sha256((root / "plugins/QuickShop-Hikari.jar").read_bytes()).hexdigest()
                      + "\\ncore SHA-256: " + hashlib.sha256(core.read_bytes()).hexdigest()
                      + "\\nserver SHA-256: " + hashlib.sha256((root / "server.jar").read_bytes()).hexdigest()
                      + "\\n")
            (root / "PASS.txt").write_text(result, encoding="utf-8")
            print(result, flush=True)
            return
        process, log = boot(1)
        probe(process, 1, "identity")
        # This registry-wide reconstructed historical setter contract is
        # separate from the genuine published v55 world-chest handoff.
        def require_registry_style_audit(number, boot):
            name = "identity-registry-style-audit-" + boot + ".json"
            artifact = proof / name
            if not artifact.is_file():
                raise RuntimeError("Missing native all-registered style audit: " + name)
            data = json.loads(artifact.read_text(encoding="utf-8"))
            count = data.get("registered_count")
            counters = (
                data.get("already_matching"),
                data.get("strict_style_repairable"),
                data.get("refused"),
                data.get("unsupported"),
            )
            if (data.get("schema") != 1
                    or data.get("boot") != boot
                    or data.get("scope") != "reconstructed_legacy_text_from_current_registered_templates"
                    or data.get("real_historical_addon_acceptance") != "UNTESTED"
                    or type(count) is not int or not (26 <= count <= 8192)
                    or any(type(n) is not int or n < 0 for n in counters)
                    or sum(counters) != count
                    or not isinstance(data.get("items"), list)
                    or len(data["items"]) != count
                    or not isinstance(data.get("addons"), list)
                    or not data["addons"]):
                raise RuntimeError("Native all-registered style counts invalid: " + name)
            marker = "SFL_REGISTERED_STYLE_AUDIT_" + boot.upper() + "_PASS"
            output = (root / f"console-{number}.log").read_text(
                encoding="utf-8", errors="replace")
            if output.count(marker) != 1:
                raise RuntimeError("Missing native all-registered Doctor pass marker " + marker)
            # Per-addon partition must cover the exact public ID list. No
            # private owner/item bytes are retained or printed in this report.
            if sum(group["registered"] for group in data["addons"]) != count:
                raise RuntimeError("Registered audit per-addon partition lost items")
            return data
        audit_seed = require_registry_style_audit(1, "seed")
        def require_translation_component_marker(number, suffix):
            marker = "IDENTITY_TRANSLATION_COMPONENTS_" + suffix + "_PASS"
            output = (root / f"console-{number}.log").read_text(encoding="utf-8", errors="replace")
            if output.count(marker) != 1:
                raise RuntimeError(f"Missing or duplicate native translation component marker: {marker}")

        require_translation_component_marker(1, "SEED")
        # An overall native identity PASS is not enough: explicitly require
        # this physical-chest preservation fixture on each runtime and boot.
        # Keep these redacted PASS markers independent of private item receipts.
        def require_chest_migration_marker(number, suffix):
            marker = "SFL_PHYSICAL_CHEST_STYLE_MIGRATION_" + suffix + "_PASS"
            log = (root / f"console-{number}.log").read_text(encoding="utf-8", errors="replace")
            if log.count(marker) != 1:
                raise RuntimeError(
                    f"Missing or duplicate native physical chest migration {suffix} PASS marker "
                    f"in console-{number}.log"
                )

        require_chest_migration_marker(1, "SEED")
        if (root / "console-1.log").read_text(encoding="utf-8", errors="replace").count(
                "SFL_PHYSICAL_CHEST_FULL_ENVELOPE_SEED_PASS") != 1:
            raise RuntimeError("Native private all-slot world chest envelope did not pass on seed boot")
        if (root / "console-1.log").read_text(encoding="utf-8", errors="replace").count(
                "SFL_PHYSICAL_CHEST_PROPOSED_JOURNAL_SEED_PASS") != 1:
            raise RuntimeError("Native disposable proposed-world-chest journal did not pass seed boot")
        if (root / "console-1.log").read_text(encoding="utf-8", errors="replace").count(
                "SFL_PHYSICAL_CHEST_PARTIAL_JOURNAL_SEED_PASS") != 1:
            raise RuntimeError("Native disposable interrupted two-stack chest did not pass seed boot")
        require_container_attempt_marker(
            (root / "console-1.log").read_text(encoding="utf-8", errors="replace"), "SEED")
        require_container_loot_guard_marker(
            (root / "console-1.log").read_text(encoding="utf-8", errors="replace"), "SEED")
        require_entity_loot_guard_marker(
            (root / "console-1.log").read_text(encoding="utf-8", errors="replace"), "SEED")
        require_adjacent_hopper_guard_marker(
            (root / "console-1.log").read_text(encoding="utf-8", errors="replace"), "SEED")
        subprocess.run(["python3", str(repo / "scripts/identity_coverage.py"),
                        "--registry", str(proof / "identity-registry.json"), "--core", str(core),
                        "--server", str(root / "server.jar"),
                        "--output", str(root / "identity-coverage.json")], check=True)
        probe(process, 1, "prepare")
        if args.protocol_module:
            client, client_log = connect_player(process, 1, "seed")
            probe(process, 1, "player-identity-give")
            probe(process, 1, "player-identity-repair")
            probe(process, 1, "player-identity-craft")
            if args.verify_paxel_player:
                probe(process, 1, "player-paxel-craft")
                probe(process, 1, "player-paxel-guide")
            probe(process, 1, "player-identity-compressor-rejected")
            probe(process, 1, "player-identity-compressor")
            probe(process, 1, "player-identity-compressor-chain")
            probe(process, 1, "player-seed")
            disconnect_player(client, client_log, process, 1)
        command(process, "sf doctor resource-pack install scan")
        time.sleep(3)
        probe(process, 1, "preview")
        command(process, "sf doctor resource-pack install confirm")
        time.sleep(2)
        probe(process, 1, "checkpoint")
        stop(process, log)
        process, log = boot(2)
        probe(process, 2, "identity-restart")
        audit_restart = require_registry_style_audit(2, "restart")
        require_translation_component_marker(2, "RESTART")
        if (audit_seed["registered_count"] != audit_restart["registered_count"]
                or [(row["item_id"], row["addon"]) for row in audit_seed["items"]]
                != [(row["item_id"], row["addon"]) for row in audit_restart["items"]]):
            raise RuntimeError("Registered IDs/addon provenance changed across identical runtime restarts")
        require_chest_migration_marker(2, "RESTART")
        if (root / "console-2.log").read_text(encoding="utf-8", errors="replace").count(
                "SFL_PHYSICAL_CHEST_FULL_ENVELOPE_RESTART_PASS") != 1:
            raise RuntimeError("Native private all-slot world chest envelope did not pass after JVM restart")
        if (root / "console-2.log").read_text(encoding="utf-8", errors="replace").count(
                "SFL_PHYSICAL_CHEST_PROPOSED_JOURNAL_RESTART_PASS") != 1:
            raise RuntimeError("Native disposable proposed-world-chest journal did not pass after JVM restart")
        if (root / "console-2.log").read_text(encoding="utf-8", errors="replace").count(
                "SFL_PHYSICAL_CHEST_PARTIAL_JOURNAL_RESTART_PASS") != 1:
            raise RuntimeError("Native disposable interrupted two-stack chest did not pass after JVM restart")
        require_container_attempt_marker(
            (root / "console-2.log").read_text(encoding="utf-8", errors="replace"), "RESTART")
        require_container_loot_guard_marker(
            (root / "console-2.log").read_text(encoding="utf-8", errors="replace"), "RESTART")
        require_entity_loot_guard_marker(
            (root / "console-2.log").read_text(encoding="utf-8", errors="replace"), "RESTART")
        require_adjacent_hopper_guard_marker(
            (root / "console-2.log").read_text(encoding="utf-8", errors="replace"), "RESTART")
        if args.protocol_module:
            probe(process, 2, "identity-output-restart")
        time.sleep(4)
        probe(process, 2, "installed")
        probe(process, 2, "deferred")
        probe(process, 2, "menus-prepare")
        command(process, "sf doctor resource-pack resume")
        time.sleep(3)
        probe(process, 2, "menus-verified")
        if args.expect_folia:
            probe(process, 2, "ownership-prepare")
        command(process, "sf doctor resource-pack resume")
        time.sleep(3)
        if args.expect_folia:
            probe(process, 2, "ownership-deferred")
        if args.protocol_module:
            client, client_log = connect_player(process, 2, "retire")
            disconnect_player(client, client_log, process, 2, retired=True)
            client, client_log = connect_player(process, 2, "join")
            # The native listener must have executed actual player Doctor
            # verify + rollback commands against the previous boot's receipt.
            marker = proof / "player-identity-repair-postrestart.pass"
            if not marker.is_file():
                raise RuntimeError("Postrestart owner-scoped Doctor receipt test did not complete")
            print(marker.read_text().strip(), flush=True)
            batch_marker = proof / "player-identity-batch.pass"
            if not batch_marker.is_file():
                raise RuntimeError("Native player batch and receipt conservation test did not complete")
            print(batch_marker.read_text().strip(), flush=True)
            probe(process, 2, "player-cancel-open")
            probe(process, 2, "player-open")
            probe(process, 2, "player-cancel-pickup")
            probe(process, 2, "player-pickup")
            disconnect_player(client, client_log, process, 2)
        command(process, "sf doctor resource-pack uninstall confirm")
        time.sleep(3)
        probe(process, 2, "uninstalled")
        stop(process, log)
        config_file = root / "plugins/Slimefun/configSFLAddons.yml"
        config_file.write_text(config_file.read_text().replace("ownership-mode: none", "ownership-mode: external"))
        process, log = boot(3)
        time.sleep(4)
        command(process, "sf doctor resource-pack status")
        time.sleep(1)
        if "ownership-mode: external" not in config_file.read_text():
            raise RuntimeError("Cleanup checkpoint overwrote a later ownership choice")
        probe(process, 3, "restarted")
        if args.protocol_module:
            client, client_log = connect_player(process, 3, "restart")
            batch_marker = proof / "player-identity-batch-restart.pass"
            if not batch_marker.is_file():
                raise RuntimeError("Native player batch receipt recovery did not pass after JVM restart")
            print(batch_marker.read_text().strip(), flush=True)
            disconnect_player(client, client_log, process, 3)
        stop(process, log)
        result = "Native resource-pack Doctor probe PASS\ncore SHA-256: " + hashlib.sha256(core.read_bytes()).hexdigest()
        result += "\nserver SHA-256: " + hashlib.sha256((root / "server.jar").read_bytes()).hexdigest() + "\n"
        evidence = {
            "result": "PASS", "boots": 3, "folia_ownership_checks": args.expect_folia,
            "connected_player_checks": bool(args.protocol_module),
            "container_single_use_attempt_restart": "PASS",
            "doctor_owner_receipt_postrestart": "PASS" if args.protocol_module else "NOT_TESTED",
            "doctor_batch_unrelated_native_bytes": "PASS" if args.protocol_module else "NOT_TESTED",
            "doctor_batch_receipt_postrestart": "PASS" if args.protocol_module else "NOT_TESTED",
            "core_paxel_player_craft": "PASS" if args.verify_paxel_player else "NOT_TESTED",
            "core_paxel_survival_guide": "PASS" if args.verify_paxel_player else "NOT_TESTED",
            "core_sha256": hashlib.sha256(core.read_bytes()).hexdigest(),
            "server_sha256": hashlib.sha256((root / "server.jar").read_bytes()).hexdigest(),
            "java": subprocess.run([str(runtime_java), "-version"], capture_output=True,
                                   text=True, check=True).stderr.strip(),
            "phases": {p.stem: p.read_text().strip() for p in sorted(proof.glob("*.pass"))},
        }
        if args.protocol_module:
            # Native bytes are output by the connected-player producer fixture.
            # The coverage reader must verify these same-run hashes before PASS.
            evidence["captures_sha256"] = {
                name: hashlib.sha256((proof / name).read_bytes()).hexdigest()
                for name in ("identity-crafted-wire.bin", "identity-given-wire.bin",
                             "identity-produced-carbon.bin", "identity-produced-compressed-carbon.bin")
            }
            # Export only this fixture's synthetic batch receipts, never the
            # entire recovery folder or unrelated private inventory captures.
            batch_captures = {}
            batch_receipts = []
            for slot in (4, 17):
                names = [f"doctor-batch-original-{slot}.bin", f"doctor-batch-updated-{slot}.bin",
                         f"doctor-batch-original-receipt-{slot}.bin", f"doctor-batch-receipt-{slot}.txt"]
                for phase in ("join", "restart"):
                    names.extend([f"doctor-batch-after-receipt-{phase}-{slot}.bin",
                                  f"doctor-batch-after-receipt-{phase}-{slot}.txt"])
                captures = {name: (proof / name).read_bytes() for name in names}
                original = captures[f"doctor-batch-original-{slot}.bin"]
                updated = captures[f"doctor-batch-updated-{slot}.bin"]
                if (original != captures[f"doctor-batch-original-receipt-{slot}.bin"]
                        or any(updated != captures[f"doctor-batch-after-receipt-{phase}-{slot}.bin"]
                               for phase in ("join", "restart"))):
                    raise RuntimeError("Synthetic batch receipt bytes differ from the captured stack")
                batch_captures.update({name: hashlib.sha256(data).hexdigest() for name, data in captures.items()})
                batch_receipts.extend(data.decode("utf-8").strip()
                                      for name, data in captures.items() if name.endswith(".txt"))
            if len(set(batch_receipts)) != 6 or any(not re.fullmatch(
                    r"[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}", receipt) for receipt in batch_receipts):
                raise RuntimeError("Synthetic batch operations did not retain six distinct receipt identifiers")
            evidence["doctor_batch_captures_sha256"] = batch_captures
        (root / "evidence.json").write_text(json.dumps(evidence, indent=2) + "\n", encoding="utf-8")
        subprocess.run(["python3", str(repo / "scripts/identity_coverage.py"),
                        "--registry", str(proof / "identity-registry.json"), "--core", str(core),
                        "--server", str(root / "server.jar"), "--output", str(root / "identity-coverage.json"),
                        "--native-evidence", str(root / "evidence.json"), "--captures-dir", str(proof)], check=True)
        (root / "PASS.txt").write_text(result)
        print(result, flush=True)
    finally:
        for client in clients:
            if client.poll() is None:
                client.terminate()
                client.wait(timeout=15)
        for process in processes:
            if process.poll() is None:
                command(process, "stop")
                try:
                    process.wait(timeout=60)
                except subprocess.TimeoutExpired:
                    process.terminate()
                    process.wait(timeout=15)


if __name__ == "__main__":
    main()
