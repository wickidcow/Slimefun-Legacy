"""Synthetic rejection controls; only the separate runtime harness executes Minecraft."""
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

PATH = Path(__file__).parent / "runtime/supreme_producer/run_probe.py"
SPEC = importlib.util.spec_from_file_location("supreme_producer_probe", PATH)
PROBE = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(PROBE)
SOURCE = "a" * 40
TOKEN = "d88b0b39-e039-4f73-af85-0427cc8eca09"


def encoded_text(value):
    data = value.encode()
    return struct.pack(">H", len(data)) + data


def encoded_payload(tag, value):
    if tag == 3:
        return struct.pack(">i", value)
    if tag == 4:
        return struct.pack(">q", value)
    if tag == 8:
        return encoded_text(value)
    if tag == 10:
        return b"".join(bytes([kind]) + encoded_text(key) + encoded_payload(kind, payload)
                        for key, (kind, payload) in value.items()) + b"\0"
    raise ValueError(tag)


def item_bytes(amount, name="canonical", owner=(8, "original-owner"), reverse=False):
    fields = {
        "DataVersion": (3, 4671),
        "id": (8, "minecraft:diamond"),
        "count": (3, amount),
        "components": (10, {
            "minecraft:custom_name": (8, name),
            "minecraft:custom_data": (10, {
                "slimefun:slimefun_item": (8, "CARBONADO"),
                "fixture:owner": owner,
                "fixture:ledger": (4, 7311123456),
            }),
        }),
    }
    if reverse:
        fields = dict(reversed(tuple(fields.items())))
    return gzip.compress(b"\x0a\0\0" + encoded_payload(10, fields), mtime=0)


def write_item(path, amount, **kwargs):
    path.write_bytes(item_bytes(amount, **kwargs))


def producer_files(folder, baseline=False, restarted=False):
    write_item(folder / "distinct-before.bin", 3, name="distinct gold hover name")
    write_item(folder / "fresh-reference-before.bin", 1)
    write_item(folder / "delivery-slot-40.bin", 8 if baseline else 3, name="distinct gold hover name")
    if baseline:
        (folder / "seed.fail").write_text(PROBE.BASELINE_FAILURE + "\n")
        (folder / "delivery-state.txt").write_text("slot=40 amount=8 freshSimilar=false\n")
    else:
        (folder / "seed.pass").write_text("PASS\n")
        (folder / "delivery-state.txt").write_text(
            "slot=40 amount=3 freshSimilar=false\nslot=41 amount=5 freshSimilar=true\n")
        write_item(folder / "delivery-slot-41.bin", 5)
        write_item(folder / "slot-40.bin", 3, name="distinct gold hover name", reverse=True)
        write_item(folder / "slot-41.bin", 5, reverse=True)
        write_item(folder / "actual-carbonado.bin", 5)
        write_item(folder / "cheat-reference.bin", 1)
        if restarted:
            (folder / "verify.pass").write_text("PASS\n")
            write_item(folder / "restart-slot-40.bin", 3, name="distinct gold hover name", reverse=True)
            write_item(folder / "restart-slot-41.bin", 5, reverse=True)


def binding_receipt(phase="seed", runtime="paper-1.21.11-132", mode="candidate"):
    minecraft, build, java, _ = PROBE.RUNTIMES[runtime]
    data = {"schema": 1, "status": "PASS", "token": TOKEN, "phase": phase, "mode": mode, "pid": 1234,
            "core_source": SOURCE, "core_version": "4.1.83", "addon_version": "1.0.22",
            "software": "Paper", "minecraft": minecraft, "server_version": f"{minecraft}-{build}-synthetic",
            "java_version": f"{java}.0.1", "loaded_binaries": {name: {} for name in PROBE.CLASS_INPUTS},
            "guards": [], "captures": {}, "representations": []}
    for name in sorted(PROBE.REPRESENTATIONS):
        kind = name.replace("held_", "").replace("_held", "")
        other = ("io.github.thebusybiscuit.slimefun4.utils.itemstack.ItemStackWrapper" if kind == "wrapper"
                 else "org.bukkit.inventory.ItemStack" if kind == "plain"
                 else "io.github.thebusybiscuit.slimefun4.api.items.SlimefunItemStack")
        held = "org.bukkit.craftbukkit.inventory.CraftItemStack"
        data["representations"].append({
            "name": name, "left_class": held if name.startswith("held_") else other,
            "right_class": other if name.startswith("held_") else held,
            "full_meta_equal": True, "service_similar": True, "inputs_unchanged": True, "raw_native_result": True})
    payloads = {}
    if mode == "candidate":
        for name in sorted(PROBE.GUARDS):
            same = name.endswith("_identical")
            data["guards"].append({"name": name, "native_similar": same, "fits": same, "fit_all": same,
                                   "wrapper_forward": same, "wrapper_reverse": same,
                                   "existing_before": 3, "incoming_before": 5, "existing_after": 8 if same else 3,
                                   "remainder": 0 if same else 5, "passed": True})
            before_name = "canonical" if same else name
            prefix = phase + "-" + name + "-"
            payloads[prefix + "existing-before.bin"] = item_bytes(3, name=before_name)
            payloads[prefix + "incoming-before.bin"] = item_bytes(5)
            payloads[prefix + "existing-after.bin"] = item_bytes(8 if same else 3, name=before_name)
            if not same:
                payloads[prefix + "remainder.bin"] = item_bytes(5)
        data["captures"] = {name: hashlib.sha256(payload).hexdigest() for name, payload in payloads.items()}
    return data, payloads


class SupremeReceiptTest(unittest.TestCase):
    def setUp(self):
        self.temporary = tempfile.TemporaryDirectory()
        self.root = Path(self.temporary.name)
        self.addCleanup(self.temporary.cleanup)

    def validate_binding(self, data, runtime="paper-1.21.11-132", phase="seed", mode="candidate"):
        PROBE.validate_bindings(data, token=TOKEN, phase=phase, mode=mode,
                                source=SOURCE, version="4.1.83", runtime=runtime)

    def test_upstream_probe_is_pinned_byte_for_byte(self):
        source = PROBE.HERE / (PROBE.PRODUCER + ".java")
        self.assertEqual(PROBE.PRODUCER_SHA, PROBE.digest(source))
        payload = source.read_bytes()
        blob = hashlib.sha1(b"blob " + str(len(payload)).encode() + b"\0" + payload).hexdigest()
        self.assertEqual(PROBE.PRODUCER_BLOB, blob)

    def test_baseline_accepts_only_exact_quantity_and_metadata_defect(self):
        producer_files(self.root, baseline=True)
        result = PROBE.validate_producer(self.root, baseline=True)
        self.assertEqual("EXPECTED_BASELINE_DEFECT", result["outcome"])
        self.assertFalse(result["restart"])
        for amount, name in ((3, "distinct gold hover name"), (8, "rewritten metadata")):
            write_item(self.root / "delivery-slot-40.bin", amount, name=name)
            with self.assertRaisesRegex(RuntimeError, "exact metadata assimilation"):
                PROBE.validate_producer(self.root, baseline=True)

    def test_baseline_refuses_another_failure_even_with_expected_delivery(self):
        producer_files(self.root, baseline=True)
        (self.root / "seed.fail").write_text("java.lang.AssertionError: unrelated failure\n")
        with self.assertRaisesRegex(RuntimeError, "Unexpected baseline failure"):
            PROBE.validate_producer(self.root, baseline=True)

    def test_candidate_requires_separate_preserved_stacks_and_restart_captures(self):
        producer_files(self.root, restarted=True)
        result = PROBE.validate_producer(self.root, baseline=False, restarted=True)
        self.assertEqual(("PASS", 3, 5, True),
                         (result["outcome"], result["distinct_quantity"], result["fresh_quantity"], result["restart"]))
        (self.root / "restart-slot-41.bin").unlink()
        with self.assertRaises(FileNotFoundError):
            PROBE.validate_producer(self.root, baseline=False, restarted=True)

    def test_candidate_refuses_loss_extra_output_and_reference_rewrites(self):
        for name, amount, label in (("slot-40.bin", 8, "distinct gold hover name"),
                                    ("slot-41.bin", 4, "canonical"),
                                    ("cheat-reference.bin", 1, "rewritten"),
                                    ("restart-slot-40.bin", 3, "rewritten")):
            with self.subTest(name=name):
                producer_files(self.root, restarted=True)
                write_item(self.root / name, amount, name=label)
                with self.assertRaises(RuntimeError):
                    PROBE.validate_producer(self.root, baseline=False, restarted=True)

    def test_unexpected_or_duplicate_delivery_slots_are_refused(self):
        producer_files(self.root)
        for state in ("slot=40 amount=3 freshSimilar=false\nslot=40 amount=5 freshSimilar=true\n",
                      "slot=40 amount=3 freshSimilar=false\nslot=41 amount=5 freshSimilar=true\nextra\n"):
            (self.root / "delivery-state.txt").write_text(state)
            with self.assertRaises(RuntimeError):
                PROBE.validate_producer(self.root, baseline=False)

    def test_unexpected_capture_and_fail_marker_are_refused(self):
        producer_files(self.root)
        write_item(self.root / "unclaimed.bin", 1)
        with self.assertRaisesRegex(RuntimeError, "unexpected producer capture"):
            PROBE.validate_producer(self.root, baseline=False)
        (self.root / "unclaimed.bin").unlink()
        (self.root / "verify.fail").write_text("failed")
        with self.assertRaisesRegex(RuntimeError, "did not pass"):
            PROBE.validate_producer(self.root, baseline=False)

    def test_decoder_keeps_pdc_types_and_compound_order_is_not_identity(self):
        paths = [self.root / str(i) for i in range(3)]
        write_item(paths[0], 3, owner=(8, "7"))
        write_item(paths[1], 3, owner=(4, 7))
        write_item(paths[2], 3, owner=(8, "7"), reverse=True)
        decoded = [PROBE.decode_item(path) for path in paths]
        self.assertNotEqual(decoded[0], decoded[1])
        self.assertEqual(decoded[0], decoded[2])
        self.assertNotEqual(paths[0].read_bytes(), paths[2].read_bytes())

    def test_decoder_refuses_trailing_truncated_duplicate_and_oversized_nbt(self):
        cases = [
            gzip.decompress(item_bytes(3)) + b"\0",
            b"\x0a\0\0\x03\0\x05count\0",
            b"\x0a\0\0" + b"\x03\0\x05count\0\0\0\x03" * 2 + b"\0",
            b"\0" * (1024 * 1024 + 1),
        ]
        for raw in cases:
            (self.root / "bad.bin").write_bytes(gzip.compress(raw))
            with self.assertRaises(RuntimeError):
                PROBE.decode_item(self.root / "bad.bin")

    def test_each_runtime_and_both_phases_require_all_ten_guards(self):
        for runtime in PROBE.RUNTIMES:
            for phase in ("seed", "verify"):
                data, _ = binding_receipt(phase=phase, runtime=runtime)
                self.validate_binding(data, runtime, phase)
        data, _ = binding_receipt(mode="baseline")
        self.validate_binding(data, mode="baseline")
        data["guards"] = [{"passed": True}]
        with self.assertRaisesRegex(RuntimeError, "Baseline unexpectedly"):
            self.validate_binding(data, mode="baseline")

    def test_foreign_source_runtime_boot_version_and_boolean_pid_are_refused(self):
        for key, value in (("core_source", "b" * 40), ("token", "stale"), ("schema", 2), ("schema", True),
                           ("status", "FAIL"), ("core_version", "other"), ("addon_version", "1.0.23"),
                           ("software", "Folia"), ("minecraft", "26.2"), ("pid", True),
                           ("phase", "verify"), ("mode", "baseline"),
                           ("server_version", "1.21.11-132-beta"), ("java_version", "25.0.1")):
            with self.subTest(key=key):
                data, _ = binding_receipt()
                data[key] = value
                with self.assertRaises(RuntimeError):
                    self.validate_binding(data)

    def test_duplicate_guards_missing_binaries_and_fake_quantity_are_refused(self):
        data, _ = binding_receipt()
        data["guards"][0] = copy.deepcopy(data["guards"][1])
        with self.assertRaisesRegex(RuntimeError, "Missing/duplicate"):
            self.validate_binding(data)
        data, _ = binding_receipt()
        data["loaded_binaries"].pop("menu")
        with self.assertRaisesRegex(RuntimeError, "loaded class"):
            self.validate_binding(data)
        for key, value in (("existing_before", True), ("incoming_before", 6),
                           ("existing_after", 99), ("passed", False), ("fits", False),
                           ("wrapper_forward", False), ("wrapper_reverse", False)):
            data, _ = binding_receipt()
            row = next(row for row in data["guards"] if row["name"] == "menu_identical")
            row[key] = value
            with self.assertRaises(RuntimeError):
                self.validate_binding(data)

    def test_matching_registered_and_wrapper_shapes_cannot_be_skipped_or_rejected(self):
        data, _ = binding_receipt()
        data["representations"][0] = copy.deepcopy(data["representations"][1])
        with self.assertRaisesRegex(RuntimeError, "representation control"):
            self.validate_binding(data)
        for key, value in (("service_similar", False), ("full_meta_equal", False), ("inputs_unchanged", False),
                           ("left_class", "org.bukkit.inventory.ItemStack")):
            data, _ = binding_receipt()
            row = next(row for row in data["representations"] if row["name"] == "held_wrapper")
            row[key] = value
            with self.assertRaises(RuntimeError):
                self.validate_binding(data)
        data, _ = binding_receipt()
        row = data["representations"][0]
        row.pop("raw_native_result")
        row["raw_native_exception"] = "java.lang.ClassCastException"
        self.validate_binding(data)
        row["raw_native_exception"] = "java.lang.UnsupportedOperationException"
        with self.assertRaisesRegex(RuntimeError, "Unexpected raw platform"):
            self.validate_binding(data)

    def test_native_guard_files_are_bound_and_metadata_survives(self):
        data, payloads = binding_receipt()
        for name, payload in payloads.items():
            (self.root / name).write_bytes(payload)
        self.validate_binding(data)
        PROBE.validate_guard_captures(self.root, data)
        name = "seed-menu_pdc_type-existing-after.bin"
        write_item(self.root / name, 3, owner=(4, 7))
        with self.assertRaisesRegex(RuntimeError, "capture changed"):
            PROBE.validate_guard_captures(self.root, data)
        data["captures"][name] = PROBE.digest(self.root / name)
        with self.assertRaisesRegex(RuntimeError, "lost metadata"):
            PROBE.validate_guard_captures(self.root, data)

    def test_baseline_log_accepts_one_exact_known_failure_only(self):
        path = self.root / "console.log"
        known = "[Server thread/ERROR]: [SupremeNativeTechProbe] SUPREME_NATIVE_TECH_FAIL\n" \
                + PROBE.BASELINE_FAILURE + "\n"
        path.write_text(known)
        PROBE.inspect_log(path, baseline=True)
        for extra in (known, "java.lang.NoSuchMethodError: other\n",
                      "[Server thread/ERROR]: [Supreme] unrelated error\n",
                      "Task #123 for Supreme v1.0.22 generated an exception\n"):
            path.write_text(known + extra)
            with self.assertRaises(RuntimeError):
                PROBE.inspect_log(path, baseline=True)
        path.write_text(known)
        with self.assertRaises(RuntimeError):
            PROBE.inspect_log(path, baseline=False)

    def test_unexpected_server_errors_and_different_auth_failures_are_refused(self):
        path = self.root / "console.log"
        known = "[12:34:56 ERROR]: Failed to request yggdrasil public key\n" \
                "com.mojang.authlib.exceptions.MinecraftClientException: " \
                "Failed to read from https://api.minecraftservices.com/publickeys\n" \
                "Caused by: java.net.UnknownHostException: api.minecraftservices.com\n"
        path.write_text(known)
        result = PROBE.inspect_log(path, baseline=False)
        self.assertEqual(1, result["external_auth_key_dns_failures"])
        for content in (known.replace("UnknownHostException", "SSLHandshakeException"),
                        "[12:34:56 ERROR]: No key layers in MapLike[{}]\n",
                        "[12:34:56 ERROR]: Unexpected database write failure\n"):
            path.write_text(content)
            with self.assertRaises(RuntimeError):
                PROBE.inspect_log(path, baseline=False)

    def test_shutdown_requires_same_process_boot_and_real_server_stop(self):
        data, _ = binding_receipt()
        expected = {"schema": 1, "token": TOKEN, "phase": "seed", "mode": "candidate",
                    "pid": 1234, "server_stopping": True}
        arguments = {"pid": 1234, "token": TOKEN, "phase": "seed", "mode": "candidate"}
        PROBE.validate_shutdown(data, expected, **arguments)
        for key, value in (("schema", True), ("token", "foreign"), ("phase", "verify"),
                           ("mode", "baseline"), ("pid", 4321), ("server_stopping", False)):
            actual = dict(expected)
            actual[key] = value
            with self.assertRaisesRegex(RuntimeError, "Wrong-boot"):
                PROBE.validate_shutdown(data, actual, **arguments)
        data["pid"] = 4321
        with self.assertRaisesRegex(RuntimeError, "different process"):
            PROBE.validate_shutdown(data, expected, **arguments)

    def test_shutdown_readiness_requires_native_quiescence_and_actual_boot(self):
        expected = {"schema": 1, "token": TOKEN, "phase": "seed", "mode": "candidate", "pid": 1234,
                    "active_plugin_workers": 0, "zero_worker_samples": 20, "interval_ticks": 1, "waited_ticks": 120}
        arguments = {"pid": 1234, "token": TOKEN, "phase": "seed", "mode": "candidate"}
        PROBE.validate_readiness(expected, **arguments)
        for key, value in (("pid", 4321), ("phase", "verify"), ("active_plugin_workers", 1),
                           ("active_plugin_workers", False), ("zero_worker_samples", 19),
                           ("interval_ticks", 0), ("waited_ticks", 19), ("waited_ticks", 1801)):
            changed = dict(expected)
            changed[key] = value
            with self.assertRaisesRegex(RuntimeError, "shutdown readiness"):
                PROBE.validate_readiness(changed, **arguments)


class LoadedBinaryBindingTest(unittest.TestCase):
    def setUp(self):
        self.temporary = tempfile.TemporaryDirectory()
        self.root = Path(self.temporary.name)
        self.addCleanup(self.temporary.cleanup)
        (self.root / "plugins").mkdir()
        (self.root / "evidence").mkdir()

    def fixture(self, remapped):
        data, _ = binding_receipt()
        supplied = {}
        classes = {}
        for label, (filename, class_name) in PROBE.CLASS_INPUTS.items():
            classes.setdefault(filename, {})[class_name.replace(".", "/") + ".class"] = label.encode()
        for filename, entries in classes.items():
            path = self.root / "plugins" / filename
            with zipfile.ZipFile(path, "w") as archive:
                for name, payload in entries.items():
                    archive.writestr(name, payload)
            supplied[filename] = {"sha256": PROBE.digest(path), "size": path.stat().st_size}
        remap = self.root / "plugins/.paper-remapped"
        if remapped:
            remap.mkdir()
            for filename, entries in classes.items():
                with zipfile.ZipFile(remap / filename, "w") as archive:
                    for name, payload in entries.items():
                        archive.writestr(name, payload + b" remapped")
            (remap / "index.json").write_text(json.dumps({
                "hashes": {row["sha256"].upper(): filename for filename, row in supplied.items()},
                "mappingsHash": "d" * 64, "skippedHashes": []}))
        for label, (filename, class_name) in PROBE.CLASS_INPUTS.items():
            loaded = (remap if remapped else self.root / "plugins") / filename
            with zipfile.ZipFile(loaded) as archive:
                payload = archive.read(class_name.replace(".", "/") + ".class")
            data["loaded_binaries"][label] = {
                "path": str(loaded), "size": loaded.stat().st_size, "sha256": PROBE.digest(loaded),
                "class_name": class_name, "class_sha256": hashlib.sha256(payload).hexdigest()}
        return data, supplied

    def test_direct_loaded_bytes_and_class_resources_match_exact_inputs(self):
        data, supplied = self.fixture(False)
        result = PROBE.verify_loaded_binaries(data, supplied, self.root)
        self.assertEqual({"direct"}, {row["mode"] for row in result.values()})
        self.assertEqual(len(PROBE.CLASS_INPUTS), len(list((self.root / "evidence").glob("*.class"))))

    def test_remapped_runtime_retains_original_index_and_distinct_loaded_hashes(self):
        data, supplied = self.fixture(True)
        result = PROBE.verify_loaded_binaries(data, supplied, self.root)
        self.assertEqual({"paper-remapped"}, {row["mode"] for row in result.values()})
        self.assertTrue(all(row["input_sha256"] != row["loaded_sha256"] for row in result.values()))
        self.assertTrue((self.root / "evidence/seed-paper-remap-index.json").is_file())

    def test_mutated_original_and_wrong_class_observation_are_refused(self):
        data, supplied = self.fixture(False)
        data["loaded_binaries"]["menu"]["class_sha256"] = "0" * 64
        with self.assertRaisesRegex(RuntimeError, "class resource"):
            PROBE.verify_loaded_binaries(data, supplied, self.root)
        (self.root / "plugins/Supreme.jar").write_bytes(b"changed original")
        with self.assertRaises(RuntimeError):
            PROBE.verify_loaded_binaries(data, supplied, self.root)

    def test_remap_without_original_hash_binding_is_refused(self):
        data, supplied = self.fixture(True)
        index = self.root / "plugins/.paper-remapped/index.json"
        value = json.loads(index.read_text())
        value["hashes"] = {}
        index.write_text(json.dumps(value))
        with self.assertRaisesRegex(RuntimeError, "does not bind"):
            PROBE.verify_loaded_binaries(data, supplied, self.root)

    def test_loaded_jar_outside_fixture_plugins_is_refused(self):
        data, supplied = self.fixture(False)
        external = self.root / "foreign.jar"
        external.write_bytes((self.root / "plugins/Slimefun-Legacy.jar").read_bytes())
        data["loaded_binaries"]["core"]["path"] = str(external)
        with self.assertRaisesRegex(RuntimeError, "differs from observed"):
            PROBE.verify_loaded_binaries(data, supplied, self.root)


if __name__ == "__main__":
    unittest.main()
