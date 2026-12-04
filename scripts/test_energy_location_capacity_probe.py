"""Reject incomplete, stale or arithmetically false native energy evidence."""

import base64
import copy
import gzip
import hashlib
import importlib.util
import json
from pathlib import Path
import struct
import tempfile
import unittest
import zipfile


ROOT = Path(__file__).resolve().parent / "runtime" / "energy_location_capacity"


def load(name, filename):
    spec = importlib.util.spec_from_file_location(name, ROOT / filename)
    module = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(module)
    return module


probe = load("energy_location_capacity_probe", "run_probe.py")
nbt = load("energy_location_capacity_nbt_test", "compare_native_nbt.py")
reviewer = load("energy_location_capacity_export_test", "review_export.py")
TOKEN = "ab" * 32
SOURCE = "12" * 20
SEED_BOOT = "11111111-1111-1111-1111-111111111111"
RESTART_BOOT = "22222222-2222-2222-2222-222222222222"
FLAGS = {"ENERGY_REGULATOR": True, "ADVANCED_CHARGING_BENCH": False}
CASES = [
    ("mixed-last-low", 0, 1, "low", [512, 0, 0], [128, 128, 256], [256, 128, 128]),
    ("mixed-last-high", 0, 1, "high", [512, 0, 0], [128, 128, 256], [0, 256, 256]),
    ("uniform-low", 0, 0, "low", [512, 0, 0], [256, 128, 128], [256, 128, 128]),
    ("uniform-high", 1, 1, "high", [512, 0, 0], [0, 256, 256], [0, 256, 256]),
    ("legacy-consumer-overcapacity", 0, 0, "low", [512, 2000, 0], [384, 2000, 128], [384, 2000, 128]),
    ("legacy-source-overcapacity-demand", 0, 0, "low", [1024, 0, 0], [768, 128, 128], [256, 128, 128]),
    ("legacy-source-overcapacity-no-demand", 0, 0, "low", [1024, 128, 128], [1024, 128, 128], [1024, 128, 128]),
]
FAILURES = {
    "mixed-last-low": {"location_budget"},
    "mixed-last-high": {"location_budget"},
    "legacy-source-overcapacity-demand": {"energy_total_after_allocation", "energy_total_after_debit"},
}


def utf(value):
    data = value.encode("utf-8")
    return struct.pack(">H", len(data)) + data


def item(charge=0, reverse=False, long_value=9_007_199_254_741_111, amount=13):
    fields = [b"\x08" + utf("id") + utf("minecraft:stone"),
              b"\x03" + utf("count") + struct.pack(">i", amount),
              b"\x04" + utf("typed-ledger") + struct.pack(">q", long_value),
              b"\x05" + utf("charge") + struct.pack(">f", charge)]
    if reverse:
        fields.reverse()
    return base64.b64encode(b"\x0a\x00\x00" + b"".join(fields) + b"\x00").decode()


def battery(owner, charge=0, reverse=False, long_value=9_007_199_254_741_111, amount=1):
    def tag(kind, name, value):
        return bytes([kind]) + utf(name) + value
    pdc = [tag(8, "slimefun:slimefun_item", utf("BIG_PORTABLE_CHARGER")),
           tag(8, "fluffynetworkprobe:owner", utf(owner)),
           tag(4, "fluffynetworkprobe:ledger", struct.pack(">q", long_value)),
           tag(7, "fluffynetworkprobe:payload", struct.pack(">i", 3) + b"\xff\x00\x2a"),
           tag(5, "slimefun:item_charge", struct.pack(">f", charge))]
    if reverse: pdc.reverse()
    lore = bytes([10]) + struct.pack(">i", 1) + tag(8, "text", utf(f"{charge:.1f} / 1024.0 J")) + b"\x00"
    components = tag(10, "minecraft:custom_data", tag(10, "PublicBukkitValues", b"".join(pdc) + b"\x00") + b"\x00")
    components += tag(9, "minecraft:lore", lore) + b"\x00"
    fields = [tag(3, "DataVersion", struct.pack(">i", 4671)), tag(8, "id", utf("minecraft:gold_ingot")),
              tag(3, "count", struct.pack(">i", amount)), tag(10, "components", components)]
    if reverse: fields.reverse()
    return base64.b64encode(b"\x0a\x00\x00" + b"".join(fields) + b"\x00").decode()


def reports(mode="baseline"):
    seed = {"phase": "run", "pid": 101, "boot_id": SEED_BOOT, "mode": mode, "run_token": TOKEN,
            "passed": mode == "fixed", "registered_synchronized_tickers": dict(FLAGS), "cases": []}
    restart = {**copy.deepcopy(seed), "phase": "read", "pid": 202, "boot_id": RESTART_BOOT, "cases": []}
    captured = {"fixtures": [], "passive": [], "active": []}
    for index, (name, low, high, warm, initial, desired, old) in enumerate(CASES):
        allocated = desired if mode == "fixed" else old
        costs = [10 * (1 + low), 10 * (1 + high)]
        final = [allocated[0], allocated[1] - costs[0], allocated[2] - costs[1]]
        historical = name.startswith("legacy-source-")
        before_raw = list(map(str, initial))
        if historical:
            before_raw[0] = "001024"
        allocated_raw = list(map(str, allocated))
        final_raw = list(map(str, final))
        if name == "legacy-source-overcapacity-no-demand":
            allocated_raw[0] = final_raw[0] = "001024"
        shared = 128 * (1 + (low if warm == "low" else high))
        local = [128 * (1 + low), 128 * (1 + high)]
        capacity = local if mode == "fixed" else [shared, shared]
        x = 3080 + index * 64
        regulator, source = f"{x},64,3080", f"{x + 2},64,3080"
        blocks = {regulator: "minecraft:player_head[powered=false,rotation=0]",
                  source: "minecraft:player_head[powered=false,rotation=0]",
                  f"{x - 2},64,3080": "minecraft:smithing_table",
                  f"{x},64,3082": "minecraft:smithing_table",
                  f"{x + 2},64,3082": "minecraft:chest[facing=north,type=single,waterlogged=false]"}
        expected_blocks = dict(blocks)
        demand = initial[1] < capacity[0] or initial[2] < capacity[1]
        expected_blocks[regulator] = blocks[regulator].replace("powered=false", "powered=" + str(demand).lower())
        expected_blocks[source] = blocks[source].replace("powered=false", "powered=true")
        before_items = [""] * 117
        before_items[20] = battery(name + "-low")
        before_items[65] = battery(name + "-high")
        before_items[101] = item()
        expected_items = list(before_items)
        expected_items[20] = battery(name + "-low", 5 * (1 + low))
        expected_items[65] = battery(name + "-high", 5 * (1 + high))
        observed = {
            "low_tier": low, "high_tier": high, "warm_last": warm,
            "source_is_historical_raw_fixture": historical,
            "shared_capacity_at_allocation": shared, "location_capacities": capacity,
            "warmup_location_capacities": [local, local, local] if mode == "fixed" else [],
            "location_capacities_after_operations": local if mode == "fixed" else [],
            "capacity_method_owner": probe.BENCH_CLASS if mode == "fixed" else "legacy-no-argument",
            "balances_before": before_raw, "balances_after_allocation": allocated_raw,
            "balances_after_operations": final_raw, "total_before": sum(initial),
            "total_after_allocation": sum(allocated), "total_after_operations": sum(final),
            "expected_operation_costs": costs, "expected_consumer_balances": desired[1:],
            "expected_remainder_if_allocated": desired[0], "blocks_before": blocks,
            "blocks_expected": expected_blocks, "blocks_after": dict(expected_blocks),
            "inventory_lengths": [45, 45, 27], "charged_slots": [20, 65],
            "menu_before": before_items, "menu_after_allocation": list(before_items),
            "menu_expected": expected_items, "menu_after": list(expected_items),
        }
        failed = FAILURES.get(name, set()) if mode == "baseline" else set()
        assertions = [{"id": key, "passed": key not in failed} for key in sorted(probe.assertion_ids(name, mode))]
        row = {"name": name, "passed": not failed, "assertions": assertions, "observation": observed}
        seed["cases"].append(row)
        replay = copy.deepcopy(row)
        replay["name"] = "replay-" + name
        for slot, suffix, tier in ((20, "-low", low), (65, "-high", high)):
            for key in ("menu_before", "menu_after_allocation"):
                replay["observation"][key][slot] = battery("replay-" + name + suffix)
            for key in ("menu_expected", "menu_after"):
                replay["observation"][key][slot] = battery("replay-" + name + suffix, 5 * (1 + tier))
        restart["cases"].append(replay)
        nodes = {
            regulator: {"id": "ENERGY_REGULATOR", "energy-charge": None, "tier": None},
            source: {"id": "MEDIUM_CAPACITOR", "energy-charge": final_raw[0], "tier": None},
            f"{x - 2},64,3080": {"id": "ADVANCED_CHARGING_BENCH", "energy-charge": final_raw[1], "tier": str(low)},
            f"{x},64,3082": {"id": "ADVANCED_CHARGING_BENCH", "energy-charge": final_raw[2], "tier": str(high)},
        }
        captured["fixtures"].append({"name": name, "x": x, "y": 64, "z": 3080, "mode": mode,
            "run_token": TOKEN, "seed_pid": 101, "seed_boot_id": SEED_BOOT, "nodes": nodes,
            "blocks": expected_blocks, "menu": expected_items, "inventory_lengths": [45, 45, 27]})
        captured["passive"].append({"name": name, "seed": list(expected_items), "restart": list(expected_items)})
        captured["active"].append({"name": "replay-" + name, "expected": list(replay["observation"]["menu_expected"]),
                                   "actual": list(replay["observation"]["menu_after"])})
        restart["cases"].append({"name": "restart-" + name, "passed": True,
            "assertions": [{"id": key, "passed": True} for key in sorted(probe.PASSIVE_ASSERTIONS)],
            "observation": {"seed_pid": 101, "verify_pid": 202, "seed_boot_id": SEED_BOOT,
                "verify_boot_id": RESTART_BOOT, "nodes": copy.deepcopy(nodes), "inventory_lengths": [45, 45, 27]}})
    return seed, restart, captured


class ReceiptContract(unittest.TestCase):
    def check(self, seed, restart, accepted, mode="baseline", failures=None):
        self.assertEqual(accepted, probe.validate_reports(seed, restart, mode, failures or [])["accepted"])

    def test_exact_baseline_and_fixed_are_distinct(self):
        for mode in ("baseline", "fixed"):
            seed, restart, _ = reports(mode)
            self.check(seed, restart, True, mode)
            self.check(seed, restart, False, "fixed" if mode == "baseline" else "baseline")

    def test_missing_duplicate_or_extra_case_is_rejected(self):
        for change in (lambda rows: rows.pop(), lambda rows: rows.append(copy.deepcopy(rows[0])),
                       lambda rows: rows.append({"name": "invented", "passed": True, "assertions": []})):
            seed, restart, _ = reports()
            change(seed["cases"])
            self.check(seed, restart, False)

    def test_missing_duplicate_or_extra_assertion_is_rejected(self):
        for change in (lambda rows: rows.pop(), lambda rows: rows.append(copy.deepcopy(rows[0])),
                       lambda rows: rows.append({"id": "invented", "passed": True})):
            seed, restart, _ = reports()
            change(seed["cases"][0]["assertions"])
            self.check(seed, restart, False)

    def test_safety_failure_in_expected_negative_case_is_rejected(self):
        seed, restart, _ = reports()
        next(row for row in seed["cases"][0]["assertions"] if row["id"] == "allocation_inventory")["passed"] = False
        self.check(seed, restart, False)

    def test_passive_restart_failure_is_rejected(self):
        seed, restart, _ = reports()
        row = next(row for row in restart["cases"] if row["name"].startswith("restart-"))
        row["assertions"][0]["passed"] = row["passed"] = False
        self.check(seed, restart, False)

    def test_replay_must_reproduce_exact_negative(self):
        seed, restart, _ = reports()
        row = restart["cases"][0]
        for assertion in row["assertions"]:
            assertion["passed"] = True
        row["passed"] = True
        self.check(seed, restart, False)

    def test_inconsistent_summary_and_string_truth_are_rejected(self):
        for field in ("passed", "assertion"):
            seed, restart, _ = reports()
            if field == "passed": seed["cases"][0]["passed"] = True
            else: seed["cases"][0]["assertions"][0]["passed"] = "true"
            self.check(seed, restart, False)

    def test_stale_mode_token_pid_or_boot_are_rejected(self):
        for key, value in (("mode", "fixed"), ("run_token", "cd" * 32), ("pid", 101), ("boot_id", SEED_BOOT)):
            seed, restart, _ = reports()
            restart[key] = value
            self.check(seed, restart, False)

    def test_fatal_plugin_failure_or_wrong_phase_is_rejected(self):
        seed, restart, _ = reports()
        self.check(seed, restart, False, failures=[{"kind": "storage-failure"}])
        restart["fatal"] = "failed storage"
        self.check(seed, restart, False)
        del restart["fatal"]
        restart["phase"] = "run"
        self.check(seed, restart, False)

    def test_changed_native_ticker_contract_is_rejected(self):
        seed, restart, _ = reports()
        seed["registered_synchronized_tickers"] = {}
        self.check(seed, restart, False)

    def test_fixed_requires_location_capacity_assertions(self):
        seed, restart, _ = reports("fixed")
        seed["cases"][0]["assertions"] = [row for row in seed["cases"][0]["assertions"] if row["id"] != "location_capacity"]
        self.check(seed, restart, False, "fixed")


class RawAccountingContract(unittest.TestCase):
    def test_all_fourteen_trajectories_recompute_in_both_modes(self):
        for mode in ("baseline", "fixed"):
            seed, restart, _ = reports(mode)
            checked = probe.validate_accounting(seed, restart, mode)
            self.assertEqual(14, len(checked))
            self.assertEqual(1024 if mode == "baseline" else 0, sum(row["allocation_loss"] for row in checked))

    def test_green_assertions_cannot_mask_wrong_allocation(self):
        seed, restart, _ = reports("fixed")
        seed["cases"][0]["observation"]["balances_after_allocation"] = ["0", "256", "256"]
        with self.assertRaises(ValueError): probe.validate_accounting(seed, restart, "fixed")

    def test_source_clamping_is_rejected_even_if_reported_total_is_adjusted(self):
        seed, restart, _ = reports("fixed")
        observed = seed["cases"][5]["observation"]
        observed["balances_after_allocation"][0] = "512"
        observed["total_after_allocation"] = 768
        with self.assertRaises(ValueError): probe.validate_accounting(seed, restart, "fixed")

    def test_non_decimal_and_numeric_raw_energy_are_rejected(self):
        for value in (512, True, "-1", "1.0", "", "NaN"):
            with self.assertRaises(ValueError): probe.read_balances([value, "0", None])

    def test_wrong_total_cost_tier_or_capacity_owner_is_rejected(self):
        for key, value in (("total_after_allocation", 0), ("expected_operation_costs", [10, 10]),
                           ("low_tier", 1), ("capacity_method_owner", "EnergyNetComponent"),
                           ("warmup_location_capacities", [[128, 128]] * 3)):
            seed, restart, _ = reports("fixed")
            seed["cases"][0]["observation"][key] = value
            with self.assertRaises(ValueError): probe.validate_accounting(seed, restart, "fixed")

    def test_no_demand_raw_string_cannot_be_normalized(self):
        seed, restart, _ = reports("fixed")
        seed["cases"][6]["observation"]["balances_after_allocation"][0] = "1024"
        with self.assertRaises(ValueError): probe.validate_accounting(seed, restart, "fixed")

    def test_constructed_historical_fixture_cannot_be_relabelled(self):
        seed, restart, _ = reports("fixed")
        seed["cases"][5]["observation"]["source_is_historical_raw_fixture"] = False
        with self.assertRaises(ValueError): probe.validate_accounting(seed, restart, "fixed")

    def test_whole_block_state_and_power_oracle_are_checked(self):
        for key in ("3080,64,3080", "3082,64,3082"):
            seed, restart, _ = reports("fixed")
            observed = seed["cases"][0]["observation"]
            observed["blocks_after"][key] = observed["blocks_expected"][key] = "minecraft:air"
            with self.assertRaises(ValueError): probe.validate_accounting(seed, restart, "fixed")


class NativeCaptureContract(unittest.TestCase):
    def test_full_streams_pass_and_compound_order_alone_is_allowed(self):
        seed, restart, captured = reports("fixed")
        captured["passive"][0]["restart"][20] = battery("mixed-last-low-low", charge=5, reverse=True)
        checked = probe.verify_item_streams(seed, restart, captured)
        self.assertEqual(21, len(checked["passive_restart"]))
        self.assertEqual(20, sum(row["compressed_bytes_equal"] for row in checked["passive_restart"]))

    def test_quantity_or_large_typed_long_change_is_rejected(self):
        for altered in (battery("mixed-last-low-low", charge=5, amount=12),
                        battery("mixed-last-low-low", charge=5, long_value=9_007_199_254_741_112)):
            seed, restart, captured = reports("fixed")
            captured["passive"][0]["restart"][20] = altered
            with self.assertRaises(ValueError): probe.verify_item_streams(seed, restart, captured)

    def test_allocation_inventory_change_is_rejected(self):
        seed, restart, captured = reports("fixed")
        seed["cases"][0]["observation"]["menu_after_allocation"][101] = item(amount=14)
        with self.assertRaises(ValueError): probe.verify_item_streams(seed, restart, captured)

    def test_omitted_physical_slot_and_missing_capture_are_rejected(self):
        for kind in ("slot", "capture"):
            seed, restart, captured = reports("fixed")
            if kind == "slot": captured["passive"][0]["restart"].pop()
            else: captured["passive"].pop()
            with self.assertRaises(ValueError): probe.verify_item_streams(seed, restart, captured)

    def test_stale_saved_run_and_changed_saved_energy_are_rejected(self):
        for kind in ("token", "energy"):
            seed, restart, captured = reports("fixed")
            if kind == "token": captured["fixtures"][0]["run_token"] = "cd" * 32
            else: captured["fixtures"][0]["nodes"]["3082,64,3080"]["energy-charge"] = "0"
            with self.assertRaises(ValueError): probe.verify_item_streams(seed, restart, captured)

    def test_unrelated_expected_item_cannot_change(self):
        seed, restart, captured = reports("fixed")
        observed = seed["cases"][0]["observation"]
        observed["menu_expected"][101] = observed["menu_after"][101] = item(amount=14)
        with self.assertRaises(ValueError): probe.verify_item_streams(seed, restart, captured)

    def test_expected_and_actual_target_cannot_share_a_metadata_corruption(self):
        seed, restart, captured = reports("fixed")
        altered = battery("mixed-last-low-low", charge=5, long_value=9_007_199_254_741_112)
        observed = seed["cases"][0]["observation"]
        observed["menu_expected"][20] = observed["menu_after"][20] = altered
        captured["fixtures"][0]["menu"][20] = altered
        captured["passive"][0]["seed"][20] = captured["passive"][0]["restart"][20] = altered
        with self.assertRaises(ValueError): probe.verify_item_streams(seed, restart, captured)

    def test_exact_requested_charge_and_owner_are_required(self):
        for altered in (battery("mixed-last-low-low", charge=6), battery("foreign-owner", charge=5)):
            seed, restart, captured = reports("fixed")
            observed = seed["cases"][0]["observation"]
            observed["menu_expected"][20] = observed["menu_after"][20] = altered
            with self.assertRaises(ValueError): probe.verify_item_streams(seed, restart, captured)


class NativeNbtContract(unittest.TestCase):
    def test_exact_typed_value_and_compound_order(self):
        self.assertTrue(nbt.compare(item(), item(reverse=True))["typed_tree_equal_ignoring_compound_order_only"])
        self.assertFalse(nbt.compare(item(), item(amount=12))["typed_tree_equal_ignoring_compound_order_only"])

    def test_float_bits_and_primitive_types_are_not_normalized(self):
        self.assertFalse(nbt.compare(item(charge=0.0), item(charge=-0.0))["typed_tree_equal_ignoring_compound_order_only"])
        left = b"\x0a\x00\x00\x03" + utf("v") + struct.pack(">i", 7) + b"\x00"
        right = b"\x0a\x00\x00\x04" + utf("v") + struct.pack(">q", 7) + b"\x00"
        self.assertFalse(nbt.compare(left, right)["typed_tree_equal_ignoring_compound_order_only"])

    def test_duplicates_truncation_trailing_bytes_and_bad_base64_are_rejected(self):
        raw = base64.b64decode(item())
        duplicate = b"\x0a\x00\x00" + (b"\x01" + utf("v") + b"\x01") * 2 + b"\x00"
        for malformed in (raw[:-1], raw + b"x", duplicate, "!!not-base64!!"):
            with self.assertRaises((ValueError, EOFError)): nbt.decode(malformed)

    def test_inflation_depth_and_collection_budgets_are_enforced(self):
        deep = b"\x0a\x00\x00" + (b"\x0a" + utf("v")) * 50 + b"\x00" * 51
        long_list = b"\x0a\x00\x00\x09" + utf("v") + b"\x01" + struct.pack(">i", 8193)
        for malformed in (gzip.compress(b"x" * (nbt.MAX_INFLATED + 1)), deep, long_list):
            with self.assertRaises(ValueError): nbt.decode(malformed)


class ProvenanceContract(unittest.TestCase):
    def complete_export(self, root):
        loaded, manifest = self.loaded_fixture(root)
        evidence = root / "evidence"
        evidence.mkdir()
        seed, restart, captured = reports("fixed")
        manifest.update({"schema": 2, "result": "PASS", "expected_mode": "fixed", "binary_identity_retained": True,
            "run_token": TOKEN, "core_source": SOURCE, "addon_source": "34" * 20,
            "runtime": {"software": "Paper", "minecraft": "1.21.11", "build": 132},
            "phases": [], "loaded_bindings": {}, "native_item_comparisons": {}})
        for report in (seed, restart):
            report.update({"core_source": SOURCE, "core_source_field": SOURCE, "software": "Paper",
                "minecraft": "1.21.11", "server_version": "1.21.11-132-master@test",
                "loaded_binaries": copy.deepcopy(loaded["loaded_binaries"])})
        for label, report, pid in (("bootstrap", None, 55), ("transfers", seed, 101), ("restart", restart, 202)):
            log = evidence / (label + ".log")
            log.write_text("Stopping server\n")
            phase = {"label": label, "pid": pid, "log": "evidence/" + log.name,
                     "log_sha256": probe.digest(log), "exit_code": 0, "log_checks": probe.inspect_log(log)}
            if report is not None:
                target = evidence / (label + ".json")
                target.write_text(json.dumps(report))
                phase.update({"result": report, "result_path": "evidence/" + target.name})
                manifest["loaded_bindings"][label] = probe.verify_loaded_binaries(report, manifest, root, label)
            manifest["phases"].append(phase)
        native = evidence / "native"
        native.mkdir()
        for name, data in (("fixtures.json", captured["fixtures"]), ("restart-encodings.json", captured["passive"]),
                           ("restart-active-encodings.json", captured["active"]), ("run-result.json", seed),
                           ("read-result.json", restart)):
            (native / name).write_text(json.dumps(data))
        for name, rows in probe.verify_item_streams(seed, restart, captured).items():
            path = evidence / ("typed-native-" + name + "-comparisons.json")
            path.write_text(json.dumps(rows))
            manifest["native_item_comparisons"][name] = {"items": len(rows),
                "raw_bytes_equal": sum(row["compressed_bytes_equal"] for row in rows),
                "size": path.stat().st_size, "sha256": probe.digest(path)}
        manifest["validation"] = probe.validate_reports(seed, restart, "fixed", [])
        manifest["accounting"] = probe.validate_accounting(seed, restart, "fixed")
        manifest["probe_sources"] = {}
        for name in probe.PROBE_SOURCES:
            path = evidence / "source" / name
            path.parent.mkdir(parents=True, exist_ok=True)
            path.write_bytes((ROOT / name).read_bytes())
            manifest["probe_sources"][name] = probe.digest(path)
        manifest["helper"]["source_sha256"] = manifest["probe_sources"]["src/audit/NetworkAllocationProbe.java"]
        manifest["proof_files"] = {"evidence/" + str(path.relative_to(evidence)):
            {"size": path.stat().st_size, "sha256": probe.digest(path)}
            for path in evidence.rglob("*") if path.is_file()}
        (evidence / "manifest.json").write_text(json.dumps(manifest))
        return evidence, manifest

    def test_complete_export_rechecks_without_original_runtime_directory(self):
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary)
            evidence, manifest = self.complete_export(root)
            moved = root / "downloaded-evidence"
            evidence.rename(moved)
            reviewed = reviewer.verify(moved, expected_manifest=probe.digest(moved / "manifest.json"))
            self.assertEqual("PASS", reviewed["result"])
            self.assertEqual(14, reviewed["accounting_trajectories"])
            self.assertEqual(10, reviewed["loaded_classes"])
            self.assertFalse(reviewed["input_jars_independently_rechecked"])

    def test_export_rejects_source_omission_helper_mismatch_and_unindexed_files(self):
        for kind in ("source", "helper", "extra"):
            with tempfile.TemporaryDirectory() as temporary:
                evidence, manifest = self.complete_export(Path(temporary))
                if kind == "source": del manifest["probe_sources"]["run_probe.py"]
                elif kind == "helper": manifest["helper"]["source_sha256"] = "00" * 32
                else: (evidence / "unindexed.txt").write_text("stale")
                (evidence / "manifest.json").write_text(json.dumps(manifest))
                with self.assertRaises(ValueError): reviewer.verify(evidence)

    def test_both_embedded_source_fields_are_required(self):
        with tempfile.TemporaryDirectory() as temporary:
            path = Path(temporary) / "core.jar"
            for fields, accepted in ((f"git.commit.id={SOURCE}\ngit.source.commit={SOURCE}\n", True),
                                     (f"git.commit.id={SOURCE}\n", False),
                                     (f"git.commit.id={SOURCE}\ngit.source.commit={'34' * 20}\n", False),
                                     (f"git.commit.id={SOURCE}\ngit.commit.id={SOURCE}\ngit.source.commit={SOURCE}\n", False)):
                with zipfile.ZipFile(path, "w") as archive: archive.writestr("git.properties", fields)
                if accepted: probe.verify_core_source(path, SOURCE)
                else:
                    with self.assertRaises(ValueError): probe.verify_core_source(path, SOURCE)

    def test_runtime_mode_source_and_run_must_match(self):
        manifest = {"expected_mode": "fixed", "run_token": TOKEN, "core_source": SOURCE,
                    "runtime": {"minecraft": "1.21.11", "build": 132}}
        report = {"mode": "fixed", "run_token": TOKEN, "core_source": SOURCE, "core_source_field": SOURCE,
                  "software": "Paper", "minecraft": "1.21.11", "server_version": "1.21.11-132-master@test",
                  "loaded_binaries": {key: {} for key in probe.CLASS_INPUTS}}
        probe.validate_context(report, manifest)
        for key, value in (("mode", "baseline"), ("core_source_field", "34" * 20),
                           ("run_token", "cd" * 32), ("server_version", "1.21.11-133-master@test"),
                           ("software", "Folia"), ("loaded_binaries", {})):
            changed = {**report, key: value}
            with self.assertRaises(ValueError): probe.validate_context(changed, manifest)

    def test_unsafe_evidence_paths_are_rejected(self):
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary)
            (root / "proof.txt").write_text("proof")
            self.assertEqual(root / "proof.txt", reviewer.evidence_path(root, "evidence/proof.txt"))
            for relative in ("../proof.txt", "evidence/../proof.txt", str(root / "proof.txt"), "elsewhere/proof.txt"):
                with self.assertRaises(ValueError): reviewer.evidence_path(root, relative)

    def loaded_fixture(self, root, remap=False):
        plugins = root / "plugins"
        plugins.mkdir()
        manifest = {"inputs": {}}
        report = {"loaded_binaries": {}}
        identities = {}
        for role in ("core", "addon", "helper"):
            path = root / probe.INSTALLED[role]
            with zipfile.ZipFile(path, "w") as archive:
                for _, (class_role, class_name) in probe.CLASS_INPUTS.items():
                    if class_role == role:
                        archive.writestr(class_name.replace(".", "/") + ".class", ("test-class:" + class_name).encode())
            identity = probe.jar_input(path)
            identities[role] = identity
            if role == "helper": manifest[role] = identity
            else: manifest["inputs"][role] = identity
        if remap:
            remapped = plugins / ".paper-remapped"
            remapped.mkdir()
            for role in identities:
                path = root / probe.INSTALLED[role]
                (remapped / path.name).write_bytes(path.read_bytes())
            (remapped / "index.json").write_text(json.dumps({"mappingsHash": "ab" * 32,
                "hashes": {row["sha256"].upper(): Path(row["path"]).name for row in identities.values()}}))
        for name, (role, class_name) in probe.CLASS_INPUTS.items():
            path = root / probe.INSTALLED[role]
            if remap: path = plugins / ".paper-remapped" / path.name
            report["loaded_binaries"][name] = {**probe.jar_input(path), "class_name": class_name,
                "class_sha256": hashlib.sha256(("test-class:" + class_name).encode()).hexdigest()}
        return report, manifest

    def test_direct_and_paper_remapped_classes_bind_to_originals(self):
        for remap in (False, True):
            with tempfile.TemporaryDirectory() as temporary:
                root = Path(temporary)
                report, manifest = self.loaded_fixture(root, remap)
                bindings = probe.verify_loaded_binaries(report, manifest, root, "transfers")
                self.assertEqual(5, len(bindings))
                self.assertTrue(all(row["mode"] == ("paper-remapped" if remap else "direct") for row in bindings.values()))

    def test_wrong_class_bytes_and_wrong_original_remap_binding_are_rejected(self):
        for kind in ("class", "remap"):
            with tempfile.TemporaryDirectory() as temporary:
                root = Path(temporary)
                report, manifest = self.loaded_fixture(root, kind == "remap")
                if kind == "class": report["loaded_binaries"]["network"]["class_sha256"] = "00" * 32
                else: (root / "plugins/.paper-remapped/index.json").write_text(json.dumps({"mappingsHash": "ab" * 32, "hashes": {}}))
                with self.assertRaises(ValueError): probe.verify_loaded_binaries(report, manifest, root, "transfers")

    def test_loaded_source_outside_plugin_directory_is_rejected(self):
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary)
            report, manifest = self.loaded_fixture(root)
            external = root / "substitute.jar"
            external.write_bytes((root / probe.INSTALLED["core"]).read_bytes())
            report["loaded_binaries"]["network"]["path"] = str(external)
            with self.assertRaises(ValueError): probe.verify_loaded_binaries(report, manifest, root, "transfers")

    def test_plugin_disable_and_event_failures_are_fatal(self):
        with tempfile.TemporaryDirectory() as temporary:
            path = Path(temporary) / "server.log"
            for plugin in ("Slimefun", "FluffyMachines", "FluffyNetworkProbe"):
                for text in (f"Error occurred while disabling {plugin} v1.0",
                             f"Could not pass event InventoryClickEvent to {plugin} v1.0"):
                    path.write_text("[12:00:00 ERROR]: " + text + "\nStopping server\n")
                    self.assertEqual(1, len(probe.inspect_log(path)["plugin_failures"]))

    def test_host_diagnostics_are_retained_separately(self):
        with tempfile.TemporaryDirectory() as temporary:
            path = Path(temporary) / "server.log"
            path.write_text("[12:00:00 ERROR]: Failed to request yggdrasil public key\n")
            checked = probe.inspect_log(path)
            self.assertEqual([], checked["plugin_failures"])
            self.assertEqual(1, len(checked["other_diagnostics"]))


if __name__ == "__main__":
    unittest.main()
