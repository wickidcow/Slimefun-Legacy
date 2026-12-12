"""Synthetic receipt rejection controls; these tests do not execute a native JVM."""
import copy
import hashlib
import importlib.util
from pathlib import Path
import tempfile
import unittest
import uuid

PATH = Path(__file__).parent / "runtime/rune_output_conservation/run_probe.py"
SPEC = importlib.util.spec_from_file_location("native_rune_probe", PATH)
PROBE = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(PROBE)
SOURCE = "a" * 40


def receipt(software="Folia", minecraft="26.3", build="30"):
    cases = {}
    for name, (ritual, mode) in PROBE.CASES.items():
        cancelled = mode == "cancelled"
        amount = 1 if mode == "accepted_one" else 3
        row = {"ritual": ritual, "mode": mode, "completed": True, "owned": True,
               "runes_before": amount, "runes_after": amount if cancelled else amount - 1,
               "spawn_events": 1, "valid_outputs": 0 if cancelled else 1,
               "native_cancelled_event": cancelled, "target_removed": not cancelled,
               "rune_removed": amount == 1, "target_uuid": str(uuid.uuid4()), "rune_uuid": str(uuid.uuid4()),
               "input_bytes_preserved" if cancelled else "output_bytes_preserved": True}
        if mode == "remove_listener":
            row.update(native_remove_events=1, listener_change_preserved=True)
        cases[name] = row
    payloads = {name: ("synthetic fixture " + name.replace("-after.bin", "-before.bin")).encode()
                for name in PROBE.expected_captures()}
    return {"schema": 1, "status": "PASS", "token": "synthetic-token", "failures": [],
            "core_source": SOURCE, "core_version": "4.1.83", "software": software,
            "minecraft": minecraft, "server_version": f"{minecraft}-{build}-synthetic",
            "folia": software == "Folia", "scope": "native_shared_rune_output_transaction",
            "chunk_ticket": {"world": "rune-output-probe-world", "x": 0, "z": 0,
                             "acquired": True, "released_before_result": True},
            "cases": cases, "captures": {name: hashlib.sha256(data).hexdigest() for name, data in payloads.items()}}, payloads


class RuneNativeReceiptRejectionTest(unittest.TestCase):
    def validate(self, data, software="Folia", minecraft="26.3", build="30"):
        PROBE.validate_result(data, source=SOURCE, version="4.1.83", software=software,
                              minecraft=minecraft, build=build, token="synthetic-token")

    def test_complete_minimum_paper_and_folia_controls(self):
        for platform in (("Paper", "1.21.11", "132"), ("Folia", "26.3", "30")):
            with self.subTest(platform=platform):
                self.validate(receipt(*platform)[0], *platform)

    def test_missing_or_malformed_chunk_ticket_is_refused(self):
        for value in (None, {}, [], "released"):
            data, _ = receipt()
            if value is None:
                del data["chunk_ticket"]
            else:
                data["chunk_ticket"] = value
            with self.assertRaisesRegex(RuntimeError, "chunk ticket"):
                self.validate(data)

    def test_chunk_ticket_must_be_acquired_and_released_at_the_trial_chunk(self):
        for key, values in (("world", ["world"]), ("x", [1, False, 0.0]), ("z", [-1, False, 0.0]),
                            ("acquired", [False, 1, "true"]), ("released_before_result", [False, 1, "true"])):
            for value in [*values, None]:
                with self.subTest(key=key, value=value):
                    data, _ = receipt()
                    if value is None:
                        del data["chunk_ticket"][key]
                    else:
                        data["chunk_ticket"][key] = value
                    with self.assertRaisesRegex(RuntimeError, "chunk ticket"):
                        self.validate(data)

    def test_poi_failure_after_a_successful_ticket_release_still_fails(self):
        self.validate(receipt()[0])
        with tempfile.TemporaryDirectory() as temporary:
            console, native = Path(temporary) / "console.log", Path(temporary) / "latest.log"
            for destination in (console, native):
                console.write_text("RUNE_OUTPUT_PROBE PASS\nStopping server\n")
                native.write_text(console.read_text())
                destination.write_text(destination.read_text() + "Thread failed main thread check: Accessing poi chunk off-main\n")
                with self.assertRaisesRegex(RuntimeError, "runtime failure"):
                    PROBE.output(native, console)

    def test_wrong_source_platform_boot_or_scope_is_refused(self):
        for key, value in (("core_source", "b" * 40), ("core_version", "other"), ("token", "stale"),
                           ("software", "Paper"), ("minecraft", "26.2"), ("server_version", "26.3-31-other"),
                           ("folia", False), ("scope", "all_folia_gameplay"), ("status", "FAIL"),
                           ("failures", ["lost item"])):
            with self.subTest(key=key):
                data, _ = receipt()
                data[key] = value
                with self.assertRaises(RuntimeError):
                    self.validate(data)

    def test_missing_or_extra_cases_are_refused(self):
        for extra in (False, True):
            data, _ = receipt()
            if extra:
                data["cases"]["invented_pass"] = {}
            else:
                del data["cases"]["soulbound_cancelled"]
            with self.assertRaisesRegex(RuntimeError, "Missing or unexpected"):
                self.validate(data)

    def test_unexecuted_or_foreign_case_is_refused(self):
        for key, value in (("completed", False), ("owned", False), ("mode", "accepted_many"), ("ritual", "other")):
            data, _ = receipt()
            data["cases"]["enchantment_cancelled"][key] = value
            with self.assertRaises(RuntimeError):
                self.validate(data)

    def test_quantity_duplicates_and_boolean_counters_are_refused(self):
        for key, value in (("runes_before", 4), ("runes_after", 1), ("spawn_events", 0),
                           ("spawn_events", True), ("valid_outputs", 2)):
            data, _ = receipt()
            data["cases"]["soulbound_accepted_many"][key] = value
            with self.assertRaisesRegex(RuntimeError, "quantity/event"):
                self.validate(data)

    def test_cancelled_output_must_preserve_inputs_and_have_no_output(self):
        for key, value in (("native_cancelled_event", False), ("target_removed", True),
                           ("rune_removed", True), ("input_bytes_preserved", False), ("valid_outputs", 1)):
            data, _ = receipt()
            data["cases"]["enchantment_cancelled"][key] = value
            with self.assertRaises(RuntimeError):
                self.validate(data)

    def test_accepted_output_requires_exact_bytes_and_one_rune_cost(self):
        for key, value in (("output_bytes_preserved", False), ("target_removed", False),
                           ("rune_removed", False), ("runes_after", 1)):
            data, _ = receipt()
            data["cases"]["soulbound_accepted_one"][key] = value
            with self.assertRaises(RuntimeError):
                self.validate(data)

    def test_native_removal_listener_must_execute_and_survive(self):
        for key, value in (("native_remove_events", 0), ("native_remove_events", True),
                           ("listener_change_preserved", False)):
            data, _ = receipt()
            data["cases"]["soulbound_remove_listener"][key] = value
            with self.assertRaisesRegex(RuntimeError, "Removal-listener"):
                self.validate(data)

    def test_original_input_identities_must_be_real_and_distinct(self):
        data, _ = receipt()
        values = ["", "missing", data["cases"]["soulbound_cancelled"]["rune_uuid"]]
        for value in values:
            broken = copy.deepcopy(data)
            broken["cases"]["enchantment_cancelled"]["target_uuid"] = value
            with self.assertRaisesRegex(RuntimeError, "identity"):
                self.validate(broken)

    def test_missing_changed_and_unexpected_capture_hashes_are_refused(self):
        data, _ = receipt()
        for variant in ("missing", "extra", "invalid", "cancelled_change"):
            broken = copy.deepcopy(data)
            key = "enchantment_cancelled-target-after.bin"
            if variant == "missing":
                del broken["captures"][key]
            elif variant == "extra":
                broken["captures"]["invented.bin"] = "0" * 64
            else:
                broken["captures"][key] = "invalid" if variant == "invalid" else "f" * 64
            with self.assertRaises(RuntimeError):
                self.validate(broken)

    def test_original_native_capture_files_must_match_manifest(self):
        data, payloads = receipt()
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary)
            for name, payload in payloads.items():
                (root / name).write_bytes(payload)
            PROBE.validate_captures(root, data["captures"])
            target = root / "enchantment_cancelled-target-after.bin"
            original = target.read_bytes()
            target.write_bytes(b"changed quantity or metadata")
            with self.assertRaisesRegex(RuntimeError, "bytes changed"):
                PROBE.validate_captures(root, data["captures"])
            target.write_bytes(original)
            (root / "extra.bin").write_bytes(b"stale")
            with self.assertRaisesRegex(RuntimeError, "incomplete or unexpected"):
                PROBE.validate_captures(root, data["captures"])

    def test_linked_native_capture_is_refused(self):
        data, payloads = receipt()
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary)
            for name, payload in payloads.items():
                (root / name).write_bytes(payload)
            target = root / "soulbound_cancelled-target-after.bin"
            target.unlink()
            target.symlink_to(root / "soulbound_cancelled-target-before.bin")
            with self.assertRaisesRegex(RuntimeError, "ordinary fixture"):
                PROBE.validate_captures(root, data["captures"])

    def test_runtime_ownership_and_listener_errors_in_either_log_fail(self):
        messages = ["Thread failed main thread check", "RUNE_OUTPUT_PROBE unexpected failure",
                    "Could not pass event ItemSpawnEvent to Slimefun", "NoSuchMethodError",
                    "Entity task for NativeRuneOutputProbe generated an exception"]
        with tempfile.TemporaryDirectory() as temporary:
            console, native = Path(temporary) / "console.log", Path(temporary) / "latest.log"
            for destination in (console, native):
                for message in messages:
                    console.write_text("RUNE_OUTPUT_PROBE PASS")
                    native.write_text("RUNE_OUTPUT_PROBE PASS")
                    destination.write_text(message)
                    with self.assertRaisesRegex(RuntimeError, "runtime failure"):
                        PROBE.output(native, console)


if __name__ == "__main__":
    unittest.main()
