#!/usr/bin/env python3
"""Run source-pinned Slimefun regulator allocation witnesses in a fresh disposable Paper directory.

Supplied JARs are never rebuilt or rewritten. The probe invokes an actual registered regulator and charging-bench tickers.
Seven scenarios distinguish wrong mixed-tier allocation from historical balances.
Baseline mode requires three exact failures; fixed mode requires per-location addon
adoption and all seven scenarios to pass. Both preserve seven passive restart
checks, seven active replays, complete typed items and raw energy accounting.
"""

from __future__ import annotations

import argparse
import atexit
import copy
import hashlib
import importlib.util
import json
import os
from pathlib import Path
import shutil
import re
import secrets
import signal
import socket
import subprocess
import struct
import sys
import time
from urllib.parse import urlparse
import zipfile


SCENARIOS = {"mixed-last-low", "mixed-last-high", "uniform-low", "uniform-high", "legacy-consumer-overcapacity", "legacy-source-overcapacity-demand", "legacy-source-overcapacity-no-demand"}
BASE_ASSERTIONS = {"allocation_inventory", "location_budget", "energy_total_after_allocation", "local_operation_debit", "local_operation_items", "energy_total_after_debit", "source_not_consumed_by_machine", "world_state", "tier_identity"}
PASSIVE_ASSERTIONS = {"fresh_jvm", "node_data", "world_state", "inventory_layout", "native_inventory"}
NEGATIVE_ASSERTIONS = {"mixed-last-low": {"location_budget"}, "mixed-last-high": {"location_budget"}, "legacy-source-overcapacity-demand": {"energy_total_after_allocation", "energy_total_after_debit"}}
NEGATIVE_CONTROLS = set(NEGATIVE_ASSERTIONS)
REPLAY_CONTROLS = {"replay-" + name for name in SCENARIOS}
FIXED_ASSERTIONS = {"location_capacity", "location_capacity_after_operations"}
BENCH_CLASS = "io.ncbpfluffybear.fluffymachines.machines.AdvancedChargingBench"
CLASS_INPUTS = {
    "core": ("core", "io.github.thebusybiscuit.slimefun4.implementation.Slimefun"),
    "network": ("core", "io.github.thebusybiscuit.slimefun4.core.networks.energy.EnergyNet"),
    "component": ("core", "io.github.thebusybiscuit.slimefun4.core.attributes.EnergyNetComponent"),
    "bench": ("addon", BENCH_CLASS),
    "probe": ("helper", "audit.NetworkAllocationProbe"),
}
INSTALLED = {
    "core": "plugins/Slimefun-Legacy.jar",
    "addon": "plugins/FluffyMachines.jar",
    "helper": "plugins/FluffyNetworkProbe.jar",
    "paper": "server.jar",
}
PROBE_SOURCES = ("run_probe.py", "review_export.py", "compare_native_nbt.py", "plugin.yml",
                 "src/audit/NetworkAllocationProbe.java")
# Explicit scenario oracles, independent of the network implementation.
# Values are: low tier, high tier, last warmed, initial source/low/high,
# desired allocation, and the retained old-core allocation.
ACCOUNTING = {
    "mixed-last-low": (0, 1, "low", (512, 0, 0), (128, 128, 256), (256, 128, 128)),
    "mixed-last-high": (0, 1, "high", (512, 0, 0), (128, 128, 256), (0, 256, 256)),
    "uniform-low": (0, 0, "low", (512, 0, 0), (256, 128, 128), (256, 128, 128)),
    "uniform-high": (1, 1, "high", (512, 0, 0), (0, 256, 256), (0, 256, 256)),
    "legacy-consumer-overcapacity": (0, 0, "low", (512, 2000, 0), (384, 2000, 128), (384, 2000, 128)),
    "legacy-source-overcapacity-demand": (0, 0, "low", (1024, 0, 0), (768, 128, 128), (256, 128, 128)),
    "legacy-source-overcapacity-no-demand": (0, 0, "low", (1024, 128, 128), (1024, 128, 128), (1024, 128, 128)),
}


def require(condition: bool, message: str) -> None:
    if not condition:
        raise ValueError(message)


def expected_cases(mode: str) -> set[str]:
    if mode not in {"baseline", "fixed"}:
        raise ValueError("Unknown network witness expectation")
    return set(SCENARIOS)


def expected_restart_cases(mode: str) -> set[str]:
    return {"restart-" + name for name in expected_cases(mode)} | REPLAY_CONTROLS


def assertion_ids(name: str, mode: str = "baseline") -> set[str]:
    if not isinstance(name, str):
        return set()
    if name.startswith("restart-"):
        return PASSIVE_ASSERTIONS
    plain = name.removeprefix("replay-")
    ids = set(BASE_ASSERTIONS)
    if mode == "fixed":
        ids.update(FIXED_ASSERTIONS)
    if plain == "legacy-consumer-overcapacity":
        ids.add("legacy_consumer_no_write")
    if plain == "legacy-source-overcapacity-no-demand":
        ids.add("legacy_source_no_write")
    return ids


def validate_reports(seed: dict, restart: dict, expected: str, plugin_failures: list) -> dict:
    """A baseline requires the exact allocation failures and every independent safety assertion."""
    seed_rows = seed.get("cases", [])
    restart_rows = restart.get("cases", [])
    if not isinstance(seed_rows, list) or not isinstance(restart_rows, list):
        return {"accepted": False, "complete_case_sets": False, "assertions_consistent": False, "failed_cases": []}
    cases = {row.get("name"): row for row in seed_rows if isinstance(row, dict)}
    reread = {row.get("name"): row for row in restart_rows if isinstance(row, dict)}
    complete = (set(cases) == expected_cases(expected) and len(cases) == len(seed_rows)
                and set(reread) == expected_restart_cases(expected) and len(reread) == len(restart_rows))
    def valid_row(row):
        if not isinstance(row, dict): return False
        assertions = row.get("assertions", [])
        if not isinstance(assertions, list) or not all(isinstance(a, dict) for a in assertions): return False
        names = [a.get("id") for a in assertions]
        return (set(names) == assertion_ids(row.get("name", ""), expected) and len(set(names)) == len(names)
                and all(type(a.get("passed")) is bool for a in assertions)
                and type(row.get("passed")) is bool and row["passed"] == all(a["passed"] for a in assertions))
    consistent = all(valid_row(row) for row in [*seed_rows, *restart_rows])
    failures = {name for name, row in cases.items() if row.get("passed") is not True}
    restart_failures = {name for name, row in reread.items() if row.get("passed") is not True}
    expected_failures = NEGATIVE_CONTROLS if expected == "baseline" else set()
    expected_restart_failures = {"replay-" + name for name in expected_failures}
    exact_assertions = True
    for name, row in {**cases, **reread}.items():
        if not valid_row(row):
            exact_assertions = False
            continue
        actual = {a.get("id") for a in row.get("assertions", []) if a.get("passed") is not True}
        required = NEGATIVE_ASSERTIONS.get(name.removeprefix("replay-"), set()) if expected == "baseline" else set()
        if name.startswith("restart-"): required = set()
        exact_assertions = exact_assertions and actual == required
    runtime_ok = (not seed.get("fatal") and not restart.get("fatal") and not plugin_failures
                  and type(seed.get("pid")) is int and type(restart.get("pid")) is int
                  and seed["pid"] > 0 and restart["pid"] > 0 and seed["pid"] != restart["pid"]
                  and seed.get("phase") == "run" and restart.get("phase") == "read"
                  and seed.get("mode") == restart.get("mode") == expected
                  and isinstance(seed.get("run_token"), str)
                  and re.fullmatch(r"[0-9a-f]{64}", seed["run_token"]) is not None
                  and seed["run_token"] == restart.get("run_token")
                  and isinstance(seed.get("boot_id"), str) and isinstance(restart.get("boot_id"), str)
                  and re.fullmatch(r"[0-9a-f-]{36}", seed["boot_id"]) is not None
                  and re.fullmatch(r"[0-9a-f-]{36}", restart["boot_id"]) is not None
                  and seed["boot_id"] != restart["boot_id"]
                  and seed.get("passed") is (expected == "fixed") and restart.get("passed") is (expected == "fixed")
                  and seed.get("registered_synchronized_tickers") == {"ENERGY_REGULATOR": True, "ADVANCED_CHARGING_BENCH": False}
                  and restart.get("registered_synchronized_tickers") == seed.get("registered_synchronized_tickers"))
    behavior_ok = failures == expected_failures and restart_failures == expected_restart_failures and exact_assertions
    return {"accepted": bool(complete and consistent and runtime_ok and behavior_ok),
            "complete_case_sets": complete, "assertions_consistent": consistent,
            "exact_failure_assertions": exact_assertions, "failed_cases": sorted(failures),
            "failed_restart_cases": sorted(restart_failures)}


def validate_context(report: dict, manifest: dict) -> None:
    require(report.get("mode") == manifest["expected_mode"]
            and report.get("run_token") == manifest["run_token"], "Native mode/run binding differs")
    require(report.get("core_source") == report.get("core_source_field") == manifest["core_source"],
            "Loaded core source fields differ from the reviewed input")
    runtime = manifest["runtime"]
    require(report.get("software") == "Paper" and report.get("minecraft") == runtime["minecraft"]
            and isinstance(report.get("server_version"), str)
            and report["server_version"].startswith(f"{runtime['minecraft']}-{runtime['build']}-"),
            "Native Paper version/build differs from the pinned runtime")
    require(isinstance(report.get("loaded_binaries"), dict)
            and set(report["loaded_binaries"]) == set(CLASS_INPUTS), "Actual loaded classes are incomplete")


def read_balances(value: object) -> tuple[int, int, int]:
    require(isinstance(value, list) and len(value) == 3, "Incomplete raw energy triple")
    require(all(item is None or isinstance(item, str) and re.fullmatch(r"[0-9]+", item) for item in value),
            "Raw energy must be a nonnegative decimal string or absent")
    return tuple(0 if item is None else int(item) for item in value)


def validate_accounting(seed: dict, restart: dict, mode: str) -> list[dict]:
    """Recompute physical budgets and costs from raw values, independently of boolean assertions."""
    expected_cases(mode)
    checked = []
    for report in (seed, restart):
        for row in report["cases"]:
            if row["name"].startswith("restart-"):
                continue
            plain = row["name"].removeprefix("replay-")
            require(plain in ACCOUNTING, "Unknown accounting scenario")
            low, high, warm, initial, desired, old = ACCOUNTING[plain]
            observed = row.get("observation")
            require(isinstance(observed, dict), "Missing raw accounting observations")
            before = read_balances(observed.get("balances_before"))
            allocated = read_balances(observed.get("balances_after_allocation"))
            final = read_balances(observed.get("balances_after_operations"))
            required = desired if mode == "fixed" else old
            costs = [10 * (1 + low), 10 * (1 + high)]
            require(before == initial and allocated == required, "Raw allocation differs from the explicit scenario oracle")
            require(final == (required[0], required[1] - costs[0], required[2] - costs[1]),
                    "Actual machine debit or source remainder differs")
            for key, values in (("total_before", before), ("total_after_allocation", allocated), ("total_after_operations", final)):
                require(type(observed.get(key)) is int and observed[key] == sum(values), "Raw energy totals disagree")
            require(observed.get("expected_operation_costs") == costs
                    and observed.get("expected_consumer_balances") == list(desired[1:])
                    and observed.get("expected_remainder_if_allocated") == desired[0], "Local cost/budget oracle differs")
            require(observed.get("low_tier") == low and observed.get("high_tier") == high
                    and observed.get("warm_last") == warm, "Physical tiers or tick order differ")
            historical = plain.startswith("legacy-source-")
            require(observed.get("source_is_historical_raw_fixture") is historical,
                    "Constructed historical fixture classification differs")
            require(observed["balances_before"][0] == ("001024" if historical else "512"),
                    "Raw initial source was normalized or changed")
            if plain == "legacy-source-overcapacity-no-demand":
                require(observed["balances_after_allocation"][0] == observed["balances_after_operations"][0] == "001024",
                        "No-demand source string was rewritten")
            if plain == "legacy-consumer-overcapacity":
                require(observed["balances_before"][1] == observed["balances_after_allocation"][1] == "2000",
                        "Existing over-capacity consumer was rewritten by allocation")
            local = [128 * (1 + low), 128 * (1 + high)]
            if mode == "fixed":
                require(observed.get("location_capacities") == local
                        and observed.get("warmup_location_capacities") == [local, local, local]
                        and observed.get("location_capacities_after_operations") == local
                        and observed.get("capacity_method_owner") == BENCH_CLASS,
                        "Paired physical capacity override or tick-order proof is missing")
            else:
                shared = 128 * (1 + (low if warm == "low" else high))
                require(observed.get("shared_capacity_at_allocation") == shared
                        and observed.get("location_capacities") == [shared, shared]
                        and observed.get("warmup_location_capacities") == []
                        and observed.get("location_capacities_after_operations") == []
                        and observed.get("capacity_method_owner") == "legacy-no-argument",
                        "Baseline no-argument capacity prerequisite differs")
            require(observed.get("inventory_lengths") == [45, 45, 27], "Physical menu/chest boundaries differ")
            blocks = observed.get("blocks_before")
            expected_blocks = observed.get("blocks_expected")
            require(isinstance(blocks, dict) and len(blocks) == 5 and isinstance(expected_blocks, dict)
                    and set(blocks) == set(expected_blocks) and expected_blocks == observed.get("blocks_after"),
                    "Complete physical block-state evidence differs")
            require(sum(value.startswith("minecraft:player_head[") for value in blocks.values()) == 2,
                    "Registered regulator/capacitor block identities differ")
            x = 3080 + list(ACCOUNTING).index(plain) * 64
            regulator, source = f"{x},64,3080", f"{x + 2},64,3080"
            require(set(blocks) == {regulator, source, f"{x - 2},64,3080", f"{x},64,3082", f"{x + 2},64,3082"},
                    "Physical scenario coordinates or topology differ")
            capacity = local if mode == "fixed" else [shared, shared]
            demand = initial[1] < capacity[0] or initial[2] < capacity[1]
            for location, powered in ((regulator, demand), (source, True)):
                require(blocks[location].startswith("minecraft:player_head[")
                        and len(re.findall(r"powered=(true|false)", blocks[location])) == 1,
                        "Native power-indicator state is unavailable")
                require(expected_blocks[location] == re.sub(r"powered=(true|false)",
                        "powered=" + str(powered).lower(), blocks[location]), "Native demand/power oracle differs")
            for location, value in blocks.items():
                expected_value = expected_blocks[location]
                if value.startswith("minecraft:player_head["):
                    require(re.sub(r"powered=(true|false)", "powered=VALUE", value)
                            == re.sub(r"powered=(true|false)", "powered=VALUE", expected_value),
                            "A player-head property other than legitimate power state changed")
                else:
                    require(value == expected_value, "An unrelated physical block changed")
            checked.append({"name": row["name"], "before": list(before), "allocated": list(allocated), "final": list(final),
                            "costs": costs, "allocation_loss": sum(before) - sum(allocated)})
    require({row["name"] for row in checked} == SCENARIOS | REPLAY_CONTROLS and len(checked) == 14,
            "Incomplete independent accounting trajectories")
    return checked


def verify_item_streams(seed: dict, restart: dict, captured: dict) -> dict:
    """Recompute complete typed item data, preserving every physical slot boundary."""
    spec = importlib.util.spec_from_file_location("energy_capacity_nbt", Path(__file__).with_name("compare_native_nbt.py"))
    observer = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(observer)
    compare = observer.compare

    def pairs(left, right, size, label):
        require(isinstance(left, list) and isinstance(right, list) and len(left) == len(right) == size
                and all(isinstance(value, str) for value in [*left, *right]), "Incomplete native stream: " + label)
        rows = []
        for slot, (before, after) in enumerate(zip(left, right)):
            if not before and not after:
                continue
            require(bool(before) and bool(after), "Physical item appeared/disappeared: " + label)
            result = compare(before, after)
            require(result["typed_tree_equal_ignoring_compound_order_only"], "Complete typed item changed: " + label)
            rows.append({"slot": slot, **result})
        return rows

    checked = {"allocation": [], "operation": [], "charged_targets": [], "passive_restart": [], "active_replay": []}
    observations = {}
    for report in (seed, restart):
        for row in report["cases"]:
            if row["name"].startswith("restart-"):
                continue
            observation = row["observation"]
            size = sum(observation["inventory_lengths"])
            observations[row["name"]] = observation
            checked["allocation"].extend({"name": row["name"], **item} for item in pairs(
                    observation.get("menu_before"), observation.get("menu_after_allocation"), size, row["name"] + "/allocation"))
            checked["operation"].extend({"name": row["name"], **item} for item in pairs(
                    observation.get("menu_expected"), observation.get("menu_after"), size, row["name"] + "/operation"))
            charged = observation.get("charged_slots")
            require(isinstance(charged, list) and len(charged) == 2 and all(type(slot) is int for slot in charged)
                    and 0 <= charged[0] < 45 and charged[1] == charged[0] + 45, "Rechargeable target slots differ")
            require(all(before == after for slot, (before, after) in enumerate(zip(
                    observation["menu_before"], observation["menu_expected"])) if slot not in charged),
                    "Expected paid operation modifies an unrelated slot")
            require(all(observation["menu_before"][slot] and observation["menu_expected"][slot] for slot in charged),
                    "Physical rechargeable target is missing")
            for offset, slot in enumerate(charged):
                tier = observation["low_tier"] if offset == 0 else observation["high_tier"]
                owner = row["name"] + ("-low" if offset == 0 else "-high")
                before = observation["menu_before"][slot]
                after = observation["menu_expected"][slot]
                validate_charged_target(observer, before, after, owner, 5 * (1 + tier))
                checked["charged_targets"].append({"name": row["name"], "slot": slot,
                    "owner": owner, "expected_item_charge": 5 * (1 + tier), **compare(before, after)})
    require(set(captured) == {"fixtures", "passive", "active"}, "Incomplete native capture categories")
    fixtures = captured["fixtures"]
    passive = captured["passive"]
    active = captured["active"]
    for rows, names in ((fixtures, SCENARIOS), (passive, SCENARIOS), (active, REPLAY_CONTROLS)):
        require(isinstance(rows, list) and len(rows) == len(names) and all(isinstance(row, dict) for row in rows)
                and {row.get("name") for row in rows} == names, "Incomplete or duplicate native inventory case set")
    fixture_by_name = {row["name"]: row for row in fixtures}
    passive_cases = {row["name"].removeprefix("restart-"): row["observation"]
                     for row in restart["cases"] if row["name"].startswith("restart-")}
    for row in passive:
        name = row["name"]
        fixture = fixture_by_name[name]
        observed = observations[name]
        require(fixture.get("mode") == seed["mode"] and fixture.get("run_token") == seed["run_token"]
                and fixture.get("seed_pid") == seed["pid"] and fixture.get("seed_boot_id") == seed["boot_id"],
                "Saved fixture belongs to another mode/run/JVM")
        require(fixture.get("inventory_lengths") == [45, 45, 27]
                and fixture.get("menu") == observed["menu_after"] == row.get("seed")
                and fixture.get("blocks") == observed["blocks_after"], "Seed after-image is not the captured saved fixture")
        x = 3080 + list(ACCOUNTING).index(name) * 64
        require((fixture.get("x"), fixture.get("y"), fixture.get("z")) == (x, 64, 3080),
                "Saved fixture coordinates differ")
        balances = observed["balances_after_operations"]
        low, high = ACCOUNTING[name][:2]
        expected_nodes = {
            f"{x},64,3080": {"id": "ENERGY_REGULATOR", "energy-charge": None, "tier": None},
            f"{x + 2},64,3080": {"id": "MEDIUM_CAPACITOR", "energy-charge": balances[0], "tier": None},
            f"{x - 2},64,3080": {"id": "ADVANCED_CHARGING_BENCH", "energy-charge": balances[1], "tier": str(low)},
            f"{x},64,3082": {"id": "ADVANCED_CHARGING_BENCH", "energy-charge": balances[2], "tier": str(high)},
        }
        require(fixture.get("nodes") == expected_nodes, "Saved raw balances, tiers or machine IDs differ from actual operations")
        state = passive_cases[name]
        require(state.get("nodes") == fixture.get("nodes") and state.get("inventory_lengths") == [45, 45, 27]
                and state.get("seed_pid") == seed["pid"] and state.get("verify_pid") == restart["pid"]
                and state.get("seed_boot_id") == seed["boot_id"] and state.get("verify_boot_id") == restart["boot_id"],
                "Passive restart state/JVM does not match the saved after-image")
        checked["passive_restart"].extend({"name": name, **item} for item in pairs(
                row.get("seed"), row.get("restart"), 117, name + "/passive"))
    for row in active:
        name = row["name"]
        observed = observations[name]
        require(row.get("expected") == observed["menu_expected"] and row.get("actual") == observed["menu_after"],
                "Replay capture differs from actual operation evidence")
        checked["active_replay"].extend({"name": name, **item} for item in pairs(
                row.get("expected"), row.get("actual"), 117, name + "/replay"))
    return checked


def validate_charged_target(observer, before, after, owner, charge):
    """Only the exact charge FLOAT and one charge-lore string may change in a real battery."""
    _, _, original = observer.decode(before)
    _, _, actual = observer.decode(after)
    expected = copy.deepcopy(original)
    try:
        root = expected["value"]["entries"]
        require(root["id"] == {"type": "STRING", "value": "minecraft:gold_ingot"}
                and root["count"] == {"type": "INT", "value": 1}, "Native target material/count differs")
        components = root["components"]["entries"]
        pdc = components["minecraft:custom_data"]["entries"]["PublicBukkitValues"]["entries"]
        for key, value in {
            "slimefun:slimefun_item": {"type": "STRING", "value": "BIG_PORTABLE_CHARGER"},
            "fluffynetworkprobe:owner": {"type": "STRING", "value": owner},
            "fluffynetworkprobe:ledger": {"type": "LONG", "value": 9_007_199_254_741_111},
            "fluffynetworkprobe:payload": {"type": "BYTE_ARRAY", "value": "ff002a"},
            "slimefun:item_charge": {"type": "FLOAT", "bits": "00000000"},
        }.items():
            require(pdc.get(key) == value, "Native target identity/typed metadata differs: " + key)
        require(charge in (5, 10), "Unexpected requested item charge")
        pdc["slimefun:item_charge"] = {"type": "FLOAT", "bits": struct.pack(">f", charge).hex()}
        changed = 0

        def update_lore(node):
            nonlocal changed
            if isinstance(node, dict):
                if node == {"type": "STRING", "value": "0.0 / 1024.0 J"}:
                    node["value"] = f"{charge:.1f} / 1024.0 J"
                    changed += 1
                else:
                    for child in node.values(): update_lore(child)
            elif isinstance(node, list):
                for child in node: update_lore(child)

        update_lore(components["minecraft:lore"])
        require(changed == 1, "Expected exactly one zero-charge lore text in the native target")
        require(actual == expected,
                "Charged target changed data beyond its exact item-charge FLOAT and single charge-lore text")
    except (KeyError, TypeError) as failure:
        raise ValueError("Native rechargeable target typed structure is incomplete") from failure


def verify_loaded_binaries(report: dict, manifest: dict, work: Path, label: str) -> dict:
    """Bind actual classes to supplied originals through Paper's original-SHA remap index."""
    plugins = (work / "plugins").resolve()
    evidence = work / "evidence" / "loaded" / label
    evidence.mkdir(parents=True, exist_ok=True)
    inputs = {**manifest["inputs"], "helper": manifest["helper"]}
    bindings = {}
    for name, (role, class_name) in CLASS_INPUTS.items():
        observed = report["loaded_binaries"][name]
        original = (work / INSTALLED[role]).resolve()
        expected = inputs[role]
        require(digest(original) == expected["sha256"] and original.stat().st_size == expected["size"],
                "Installed original differs from supplied input")
        loaded = Path(observed["path"]).resolve(strict=True)
        require(loaded.is_relative_to(plugins) and observed.get("class_name") == class_name
                and type(observed.get("size")) is int and observed["size"] == loaded.stat().st_size
                and digest(loaded) == observed.get("sha256"), "Loaded plugin source differs")
        binding = {"input_sha256": expected["sha256"], "loaded_sha256": observed["sha256"],
                   "class_sha256": observed["class_sha256"]}
        if loaded == original:
            require(observed["sha256"] == expected["sha256"], "Direct loaded bytes differ")
            binding["mode"] = "direct"
        else:
            remapped = plugins / ".paper-remapped"
            index_path = remapped / "index.json"
            index = json.loads(index_path.read_text())
            mappings = index.get("mappingsHash")
            require(loaded.parent == remapped.resolve() and loaded == (remapped / original.name).resolve()
                    and index.get("hashes", {}).get(expected["sha256"].upper()) == original.name
                    and isinstance(mappings, str) and re.fullmatch(r"[0-9a-fA-F]{64}", mappings),
                    "Paper remap index does not bind the supplied original")
            binding.update(mode="paper-remapped", index_sha256=digest(index_path), mappings_sha256=mappings.lower())
            shutil.copy2(index_path, evidence / "paper-remap-index.json")
        with zipfile.ZipFile(loaded) as archive:
            require(archive.testzip() is None and len(archive.namelist()) == len(set(archive.namelist())),
                    "Invalid or ambiguous loaded archive")
            content = archive.read(class_name.replace(".", "/") + ".class")
        require(hashlib.sha256(content).hexdigest() == observed["class_sha256"], "Loaded class resource differs from its JAR")
        (evidence / (name + ".class")).write_bytes(content)
        bindings[name] = binding
    return bindings


def inspect_log(path: Path) -> dict:
    """Classify concrete plugin failures separately from retained host/network diagnostics."""
    clean = re.sub(r"\x1b\[[0-?]*[ -/]*[@-~]", "", path.read_text(encoding="utf-8", errors="replace"))
    lines = clean.splitlines()
    failures = []
    diagnostics = []
    for index, line in enumerate(lines):
        task = re.search(r"Task #\d+ for (?:FluffyMachines|Slimefun|FluffyNetworkProbe) v.* generated an exception", line)
        if task:
            context = "\n".join(lines[index:index + 28])
            failures.append({"kind": "scheduled-task", "line": line.strip(),
                             "trace": context})
        elif re.search(r"(?:Error occurred while disabling|Could not pass event .* to) "
                       r"(?:Slimefun|FluffyMachines|FluffyNetworkProbe)(?:\s|$)", line):
            failures.append({"kind": "plugin-event-or-disable", "line": line.strip(),
                             "trace": "\n".join(lines[index:index + 28])})
        elif re.search(r"(?:Error occurred while enabling|Could not load plugin|Failed to load plugin|"
                       r"NoClassDefFoundError|NoSuchMethodError|AbstractMethodError|IncompatibleClassChangeError|"
                       r"ExceptionInInitializerError|UnsupportedClassVersionError|ClassNotFoundException|"
                       r"Exception thrown while executing write task|An Exception occurred while saving a backpack|"
                       r"Could not stage backpack|shutdown is not clean|A error occurred in database thread|"
                       r"Exception while trying to .*energy-charge)", line) or re.search(
                           r"(?:ERROR|SEVERE)\]:\s*\[(?:Slimefun|FluffyMachines|FluffyNetworkProbe|SF-[^\]]+)\]", line):
            failures.append({"kind": "plugin-linkage-storage-enable", "line": line.strip()})
        elif re.search(r"(?:WARN|ERROR|SEVERE)\]", line) and not re.search(r"\bat (?:java\.|org\.|io\.|com\.|audit\.)", line):
            diagnostics.append(line.strip())
    return {"plugin_failures": failures, "other_diagnostics": diagnostics}


def digest(path: Path) -> str:
    with path.open("rb") as source:
        return hashlib.file_digest(source, "sha256").hexdigest()


def jar_input(path: Path) -> dict:
    if not path.is_file():
        raise RuntimeError(f"Missing supplied JAR: {path}")
    with zipfile.ZipFile(path) as archive:
        require(len(archive.namelist()) == len(set(archive.namelist())), "Ambiguous duplicate JAR entries")
        bad = archive.testzip()
        if bad is not None:
            raise RuntimeError(f"Corrupt supplied JAR {path}: {bad}")
    return {"path": str(path), "size": path.stat().st_size, "sha256": digest(path)}


def verify_core_source(path: Path, expected: str) -> dict:
    require(re.fullmatch(r"[0-9a-f]{40}", expected) is not None, "Expected core source must be a full SHA")
    with zipfile.ZipFile(path) as archive:
        fields = {}
        for line in archive.read("git.properties").decode("utf-8").splitlines():
            if not line or line.startswith("#") or "=" not in line:
                continue
            key, value = line.split("=", 1)
            require(key not in fields, "Duplicate source property")
            fields[key] = value
    require(fields.get("git.commit.id") == fields.get("git.source.commit") == expected,
            "Both embedded core source fields must match the reviewed commit")
    return {key: fields[key] for key in ("git.commit.id", "git.source.commit")}


def free_port() -> int:
    with socket.socket() as server:
        server.bind(("127.0.0.1", 0))
        return server.getsockname()[1]


def java_proxy_arguments() -> list[str]:
    """Honor an existing credentials-free environment proxy; never invent a route."""
    value = os.environ.get("HTTPS_PROXY") or os.environ.get("https_proxy")
    if not value:
        return []
    proxy = urlparse(value)
    if proxy.scheme != "http" or not proxy.hostname or not proxy.port or proxy.username or proxy.password:
        return []
    arguments = [f"-Dhttps.proxyHost={proxy.hostname}", f"-Dhttps.proxyPort={proxy.port}",
                 f"-Dhttp.proxyHost={proxy.hostname}", f"-Dhttp.proxyPort={proxy.port}",
                 "-Dhttp.nonProxyHosts=localhost|127.*|[::1]"]
    system_trust = Path("/etc/ssl/certs/java/cacerts")
    if system_trust.is_file():
        arguments.append(f"-Djavax.net.ssl.trustStore={system_trust}")
    return arguments


def capture_threads(work: Path, java: Path, label: str, process: subprocess.Popen) -> None:
    """Leave a bounded startup/fixture diagnostic before the launcher times out."""
    target = work / "evidence" / f"{label}.threads.txt"
    jcmd = java.with_name("jcmd")
    if not jcmd.is_file():
        return
    try:
        result = subprocess.run([str(jcmd), str(process.pid), "Thread.print", "-l"],
                                stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True, timeout=8)
        target.write_text(result.stdout, encoding="utf-8")
    except (OSError, subprocess.TimeoutExpired) as failure:
        target.write_text(f"Thread diagnostic unavailable: {failure}\n", encoding="utf-8")


def server_cycle(work: Path, java: Path, label: str, action: str | None, timeout: int, mode: str, token: str) -> dict:
    log_path = work / "evidence" / f"{label}.log"
    result_path = work / "plugins" / "FluffyNetworkProbe" / f"{action}-result.json" if action else None
    if result_path and result_path.exists():
        raise RuntimeError(f"Refusing stale phase evidence: {result_path}")
    metrics_config = work / "plugins" / "bStats" / "config.yml"
    if not metrics_config.is_file() or not re.search(r"(?m)^enabled:\s*false\s*$", metrics_config.read_text(encoding="utf-8")):
        raise RuntimeError("Disposable native runs require bStats telemetry disabled before every server boot")
    require(shutil.disk_usage(work).free >= 256 * 1024 * 1024, "Insufficient free space for native evidence")
    command = [str(java), *java_proxy_arguments(), f"-Dslimefun.energyProbe.mode={mode}",
               f"-Dslimefun.energyProbe.token={token}", "-Xms512M", "-Xmx1536M", "-jar", "server.jar", "--nogui"]
    print(f"[{label}] Starting a disposable Paper process", flush=True)
    with log_path.open("w", encoding="utf-8") as log:
        process = subprocess.Popen(command, cwd=work, stdin=subprocess.PIPE, stdout=log,
                                   stderr=subprocess.STDOUT, text=True)
        try:
            deadline = time.monotonic() + timeout
            diagnostic_at = time.monotonic() + min(45, timeout / 2)
            diagnosed = False
            ready = False
            while process.poll() is None and time.monotonic() < deadline:
                text = log_path.read_text(encoding="utf-8", errors="replace")
                if "Done (" in text:
                    ready = True
                    break
                if "Failed to start the minecraft server" in text:
                    break
                if not diagnosed and time.monotonic() > diagnostic_at:
                    capture_threads(work, java, f"{label}-startup", process)
                    diagnosed = True
                time.sleep(0.5)
            if not ready:
                if process.poll() is None:
                    process.send_signal(signal.SIGQUIT)
                    time.sleep(0.5)
                raise RuntimeError(f"Paper did not become ready; see {log_path}")
            startup_problem = None
            startup_checks = {"logs": inspect_log(log_path), "remapped_jars": []}
            for remapped in sorted((work / "plugins" / ".paper-remapped").glob("*.jar")):
                try:
                    startup_checks["remapped_jars"].append(jar_input(remapped))
                except (RuntimeError, zipfile.BadZipFile) as failure:
                    startup_problem = f"Paper-generated remap is invalid: {remapped}: {failure}"
            if startup_checks["logs"]["plugin_failures"]:
                startup_problem = startup_problem or f"Plugin startup failed; see {log_path}"
            (work / "evidence" / f"{label}-startup-checks.json").write_text(
                json.dumps({**startup_checks, "fatal": startup_problem}, indent=2) + "\n", encoding="utf-8")
            if action and not startup_problem:
                if process.stdin is None: raise RuntimeError("Native process stdin unavailable")
                process.stdin.write(f"fluffynetworkprobe {action}\n")
                process.stdin.flush()
                deadline = time.monotonic() + timeout
                diagnostic_at = time.monotonic() + min(90, timeout / 2)
                diagnosed = False
                while process.poll() is None and time.monotonic() < deadline:
                    if result_path and result_path.is_file():
                        break
                    if "Command exception: /fluffynetworkprobe" in log_path.read_text(encoding="utf-8", errors="replace"):
                        startup_problem = f"Native helper command failed; see {log_path}"
                        break
                    if not diagnosed and time.monotonic() > diagnostic_at:
                        capture_threads(work, java, f"{label}-probe", process)
                        diagnosed = True
                    time.sleep(0.2)
                if not startup_problem and (not result_path or not result_path.is_file()):
                    if process.poll() is None:
                        process.send_signal(signal.SIGQUIT)
                        time.sleep(0.5)
                    raise RuntimeError(f"Probe did not produce {action} evidence; see {log_path}")
            if process.stdin is None: raise RuntimeError("Native process stdin unavailable")
            process.stdin.write("stop\n")
            process.stdin.flush()
            try:
                code = process.wait(timeout=60)
            except subprocess.TimeoutExpired as failure:
                raise RuntimeError(f"Paper did not shut down normally; see {log_path}") from failure
            if code != 0:
                raise RuntimeError(f"Paper exited {code}; see {log_path}")
            if startup_problem:
                raise RuntimeError(startup_problem)
        finally:
            if process.poll() is None:
                process.terminate()
                try:
                    process.wait(timeout=10)
                except subprocess.TimeoutExpired:
                    process.kill()
                    process.wait(timeout=10)
            if process.stdin:
                process.stdin.close()
    evidence = {"label": label, "pid": process.pid, "log": str(log_path.relative_to(work)),
                "log_sha256": digest(log_path), "exit_code": 0}
    require("Stopping server" in log_path.read_text(encoding="utf-8", errors="replace"), "Normal native stop marker is absent")
    if not re.search(r"(?m)^enabled:\s*false\s*$", metrics_config.read_text(encoding="utf-8")):
        raise RuntimeError("The disposable bStats telemetry setting changed during the server phase")
    evidence["bstats_enabled"] = False
    evidence["log_checks"] = inspect_log(log_path)
    if result_path:
        evidence["result"] = json.loads(result_path.read_text(encoding="utf-8"))
        require(evidence["result"].get("pid") == process.pid, "Native receipt PID differs from the actual server process")
        copied = work / "evidence" / f"{label}.json"
        shutil.copy2(result_path, copied)
        evidence["result_path"] = str(copied.relative_to(work))
    print(f"[{label}] Normal shutdown", flush=True)
    return evidence


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--paper", required=True, type=Path)
    parser.add_argument("--core", required=True, type=Path)
    parser.add_argument("--addon", required=True, type=Path)
    parser.add_argument("--paper-sha256", required=True)
    parser.add_argument("--core-sha256", required=True)
    parser.add_argument("--addon-sha256", required=True)
    parser.add_argument("--core-source", required=True, help="Reviewed core commit, verified against both embedded fields")
    parser.add_argument("--addon-source", required=True, help="Reviewed external source-to-binary provenance for the pinned addon")
    parser.add_argument("--minecraft", required=True)
    parser.add_argument("--build", type=int, required=True)
    parser.add_argument("--work-dir", required=True, type=Path)
    parser.add_argument("--java", type=Path, default=Path(shutil.which("java") or "java"))
    parser.add_argument("--javac", type=Path)
    parser.add_argument("--expect", choices=("baseline", "fixed"), required=True)
    parser.add_argument("--runtime-template", type=Path,
                        help="Copy only Paper's cache/libraries/versions from a prior run of the same server JAR")
    parser.add_argument("--timeout", type=int, default=300)
    args = parser.parse_args()
    work = args.work_dir.resolve()
    if work.exists():
        parser.error("The disposable work directory must not exist; previous evidence is never overwritten")
    supplied = {name: jar_input(getattr(args, name).resolve()) for name in ("paper", "core", "addon")}
    for name, row in supplied.items():
        expected = getattr(args, name + "_sha256")
        require(re.fullmatch(r"[0-9a-f]{64}", expected) is not None and row["sha256"] == expected,
                "Supplied " + name + " does not match its independently reviewed SHA-256")
    core_fields = verify_core_source(args.core, args.core_source)
    require(re.fullmatch(r"[0-9a-f]{40}", args.addon_source) is not None, "Addon source must be a full reviewed SHA")
    require(re.fullmatch(r"[0-9]+(?:\.[0-9]+)+", args.minecraft) is not None and args.build > 0,
            "Explicit pinned Paper Minecraft version and build are required")
    token = secrets.token_hex(32)
    java = args.java.resolve()
    javac = args.javac.resolve() if args.javac else java.with_name("javac")
    if not java.is_file() or not javac.is_file():
        parser.error("A complete JDK is required; supply --java and optionally --javac")
    required_bytes = sum(row["size"] for row in supplied.values()) + 512 * 1024 * 1024
    if args.runtime_template:
        for name in ("cache", "libraries", "versions"):
            required_bytes += sum(path.stat().st_size for path in (args.runtime_template / name).rglob("*") if path.is_file())
    require(shutil.disk_usage(work.parent).free >= required_bytes, "Insufficient space for fresh native evidence and runtime inputs")
    work.mkdir(parents=True)
    (work / "evidence").mkdir()
    (work / "plugins").mkdir()
    metrics_config = work / "plugins" / "bStats" / "config.yml"
    metrics_config.parent.mkdir()
    metrics_config.write_text(
        "enabled: false\nlogFailedRequests: false\nlogSentData: false\nlogResponseStatusText: false\n", encoding="utf-8")
    shutil.copy2(supplied["paper"]["path"], work / "server.jar")
    manifest = {"schema": 2, "expected_mode": args.expect, "inputs": supplied, "run_token": token,
                "core_source": args.core_source, "core_source_fields": core_fields,
                "addon_source": args.addon_source,
                "addon_source_provenance": "Externally reviewed exact source-to-pinned-binary binding; no addon embedded-commit claim",
                "runtime": {"software": "Paper", "minecraft": args.minecraft, "build": args.build},
                "java_version": subprocess.check_output([str(java), "-version"], stderr=subprocess.STDOUT, text=True),
                "scope": "Actual registered regulator discovery/allocation with two charging benches and a capacitor; raw saved balances, complete native menus/chest and fresh-JVM replay; no production replacement, connected-player, concurrent-region or Folia claim",
                "phases": [], "result": "INCOMPLETE", "bstats_enabled_before_first_boot": False}
    manifest_path = work / "evidence" / "manifest.json"
    atexit.register(lambda: manifest_path.write_text(json.dumps(manifest, indent=2) + "\n", encoding="utf-8"))
    if args.runtime_template:
        template = args.runtime_template.resolve()
        if digest(template / "server.jar") != supplied["paper"]["sha256"]:
            raise RuntimeError("Runtime template uses a different Paper JAR")
        for name in ("cache", "libraries", "versions"):
            if (template / name).is_dir():
                shutil.copytree(template / name, work / name)
        manifest["runtime_template"] = str(template)
        print("[cache] Verified runtime cache copy complete", flush=True)
    (work / "eula.txt").write_text("eula=true\n", encoding="utf-8")
    (work / "server.properties").write_text(
        f"server-ip=127.0.0.1\nserver-port={free_port()}\nonline-mode=false\n"
        "level-name=probe-world\nlevel-type=minecraft:flat\ngenerate-structures=false\n"
        'generator-settings={"biome":"minecraft:plains","layers":[{"block":"minecraft:bedrock","height":1},{"block":"minecraft:dirt","height":2},{"block":"minecraft:grass_block","height":1}],"features":false,"lakes":false}\n'
        "spawn-protection=0\nview-distance=2\nsimulation-distance=2\n"
        "max-players=1\nspawn-animals=false\nspawn-monsters=false\n"
        "pause-when-empty-seconds=-1\nenable-rcon=false\nenable-query=false\n",
        encoding="utf-8")
    (work / "bukkit.yml").write_text("settings:\n  allow-end: false\n", encoding="utf-8")
    # Bootstrap without plugins supplies the exact Paper API/runtime dependencies.
    manifest["phases"].append(server_cycle(work, java, "bootstrap", None, args.timeout, args.expect, token))
    shutil.copy2(supplied["core"]["path"], work / "plugins" / "Slimefun-Legacy.jar")
    shutil.copy2(supplied["addon"]["path"], work / "plugins" / "FluffyMachines.jar")
    core_config = work / "plugins" / "Slimefun"
    core_config.mkdir(exist_ok=True)
    manifest["storage_fixture_configs"] = {}
    with zipfile.ZipFile(supplied["core"]["path"]) as archive:
        for filename in ("profile-storage.yml", "block-storage.yml"):
            original = archive.read(filename)
            config = original.decode("utf-8")
            config, count = re.subn(r"(?m)^storageType:\s*[^\r\n]+$", "storageType: SQLITE", config)
            if count != 1:
                raise RuntimeError(f"Expected exactly one storageType in packaged {filename}")
            if filename == "block-storage.yml":
                config, count = re.subn(r"(?m)^dataLoadMode:\s*[^\r\n]+$", "dataLoadMode: LOAD_WITH_CHUNK", config)
                if count != 1:
                    raise RuntimeError("Expected exactly one dataLoadMode in packaged block-storage.yml")
            target = core_config / filename
            target.write_text(config, encoding="utf-8")
            manifest["storage_fixture_configs"][filename] = {
                "packaged_sha256": hashlib.sha256(original).hexdigest(), "fixture_sha256": digest(target),
                "storageType": "SQLITE", **({"dataLoadMode": "LOAD_WITH_CHUNK"} if filename == "block-storage.yml" else {})}
    (core_config / "config.yml").write_text(
        "options:\n  auto-update: false\n  auto-save-delay-in-minutes: 10\n"
        "researches:\n  enable-researching: false\n"
        "stability:\n  item-doctor:\n    repair-player-on-join: false\n"
        "    repair-opened-inventories: false\n    repair-chunks-on-load: false\n"
        "    repair-picked-up-items: false\n", encoding="utf-8")
    addon_config = work / "plugins" / "FluffyMachines"
    addon_config.mkdir(exist_ok=True)
    (addon_config / "config.yml").write_text("options:\n  auto-update: false\n", encoding="utf-8")
    source_root = Path(__file__).resolve().parent
    source = source_root / "src" / "audit" / "NetworkAllocationProbe.java"
    manifest["probe_sources"] = {
        relative: digest(source_root / relative)
        for relative in PROBE_SOURCES}
    classes = work / "probe-classes"
    classes.mkdir()
    libraries = sorted({p.resolve() for name in ("libraries", "versions") for p in (work / name).rglob("*.jar")})
    if not libraries:
        raise RuntimeError("Paper bootstrap did not provide its runtime libraries")
    classpath = os.pathsep.join([supplied["core"]["path"], supplied["addon"]["path"], *map(str, libraries)])
    compile_command = [str(javac), "--release", "21", "-encoding", "UTF-8", "-cp", classpath,
                       "-d", str(classes), str(source)]
    compiled = subprocess.run(compile_command, text=True, capture_output=True)
    (work / "evidence" / "probe-compile.log").write_text(compiled.stdout + compiled.stderr, encoding="utf-8")
    if compiled.returncode:
        raise RuntimeError(f"Native helper compilation failed; see {work / 'evidence/probe-compile.log'}")
    shutil.copy2(source_root / "plugin.yml", classes / "plugin.yml")
    helper = work / "plugins" / "FluffyNetworkProbe.jar"
    with zipfile.ZipFile(helper, "w", compression=zipfile.ZIP_DEFLATED) as archive:
        for file in sorted(classes.rglob("*")):
            if file.is_file():
                archive.write(file, file.relative_to(classes).as_posix())
    manifest["helper"] = {"source_sha256": digest(source), **jar_input(helper)}
    seed_command = "run"
    manifest["phases"].append(server_cycle(work, java, "transfers", seed_command, args.timeout, args.expect, token))
    if manifest["phases"][-1]["result"].get("fatal"):
        manifest["result"] = "FAIL"
        manifest["infrastructure_failure"] = manifest["phases"][-1]["result"]["fatal"]
        print(json.dumps({"result": "FAIL", "fatal": manifest["infrastructure_failure"], "evidence": str(manifest_path)}, indent=2))
        return 2
    transfer = manifest["phases"][-1]["result"]
    validate_context(transfer, manifest)
    manifest["loaded_bindings"] = {"transfers": verify_loaded_binaries(transfer, manifest, work, "transfers")}
    manifest["phases"].append(server_cycle(work, java, "restart", "read", args.timeout, args.expect, token))
    restart = manifest["phases"][-1]["result"]
    validate_context(restart, manifest)
    manifest["loaded_bindings"]["restart"] = verify_loaded_binaries(restart, manifest, work, "restart")
    manifest["accounting"] = validate_accounting(transfer, restart, args.expect)
    plugin_failures = [issue for phase in manifest["phases"] for issue in phase["log_checks"]["plugin_failures"]]
    validation = validate_reports(transfer, restart, args.expect, plugin_failures)
    accepted = validation["accepted"]
    failures = set(validation["failed_cases"])
    case_set_ok = validation["complete_case_sets"]
    log_ok = not plugin_failures
    if args.expect == "baseline":
        manifest["baseline_reproduced"] = sorted(NEGATIVE_CONTROLS & failures)
    native = work / "plugins" / "FluffyNetworkProbe"
    captured = {name: json.loads((native / filename).read_text()) for name, filename in (
        ("fixtures", "fixtures.json"), ("passive", "restart-encodings.json"), ("active", "restart-active-encodings.json"))}
    item_comparisons = verify_item_streams(transfer, restart, captured)
    manifest["native_item_comparisons"] = {}
    for name, comparisons in item_comparisons.items():
        target = work / "evidence" / ("typed-native-" + name + "-comparisons.json")
        target.write_text(json.dumps(comparisons, indent=2) + "\n", encoding="utf-8")
        manifest["native_item_comparisons"][name] = {
            "items": len(comparisons), "raw_bytes_equal": sum(row["compressed_bytes_equal"] for row in comparisons),
            "size": target.stat().st_size, "sha256": digest(target)}
    manifest["native_restart_typed_item_parity"] = True
    manifest["native_restart_replay_item_parity"] = True
    manifest["validation"] = validation
    manifest["observed_failed_cases"] = sorted(failures)
    manifest["observed_failed_restart_cases"] = sorted(row["name"] for row in restart["cases"] if row.get("passed") is not True)
    manifest["expected_case_set_present"] = case_set_ok
    manifest["plugin_log_gate_passed"] = log_ok
    manifest["result"] = "PASS" if accepted else "FAIL"
    installed = {"core": work / "plugins" / "Slimefun-Legacy.jar", "addon": work / "plugins" / "FluffyMachines.jar", "paper": work / "server.jar"}
    manifest["binary_identity_retained"] = all(
        digest(Path(row["path"])) == row["sha256"] and digest(installed[name]) == row["sha256"]
        for name, row in supplied.items())
    if not manifest["binary_identity_retained"]:
        manifest["result"] = "FAIL"
    exported = work / "evidence" / "native"
    exported.mkdir()
    for name in ("fixtures.json", "restart-encodings.json", "restart-active-encodings.json", "run-result.json", "read-result.json"):
        shutil.copy2(native / name, exported / name)
    source_export = work / "evidence" / "source"
    for relative in manifest["probe_sources"]:
        destination = source_export / relative
        destination.parent.mkdir(parents=True, exist_ok=True)
        shutil.copy2(source_root / relative, destination)
    proof_files = [path for path in (work / "evidence").rglob("*")
                   if path.is_file() and path != manifest_path]
    manifest["proof_files"] = {
        str(path.relative_to(work)): {"size": path.stat().st_size, "sha256": digest(path)}
        for path in sorted(proof_files)
    }
    (work / "evidence" / "manifest.json").write_text(json.dumps(manifest, indent=2) + "\n", encoding="utf-8")
    if manifest["result"] == "PASS":
        try:
            spec = importlib.util.spec_from_file_location("energy_capacity_export_review", source_root / "review_export.py")
            reviewer = importlib.util.module_from_spec(spec)
            spec.loader.exec_module(reviewer)
            reviewer.verify(work / "evidence", {name: Path(row["path"]) for name, row in supplied.items()},
                            digest(manifest_path))
        except Exception:
            manifest["result"] = "FAIL"
            raise
    print(json.dumps({"result": manifest["result"], "mode": args.expect,
                      "failed_cases": sorted(failures), "evidence": str(work / 'evidence/manifest.json')}, indent=2))
    return 0 if manifest["result"] == "PASS" else 1


if __name__ == "__main__":
    try:
        sys.exit(main())
    except (OSError, RuntimeError, ValueError, zipfile.BadZipFile) as failure:
        print(f"Native regulator probe failed: {failure}", file=sys.stderr)
        sys.exit(2)
