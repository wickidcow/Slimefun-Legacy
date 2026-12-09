"""Focused offline controls; these tests never launch Java or read a saved world."""
from __future__ import annotations

import ast
import copy
import hashlib
import json
from pathlib import Path
import tempfile
import time
import unittest
from unittest.mock import patch
import uuid
import zlib

import inspect_recovery_disk as disk
import readers
import run_copied_recovery as runner


class Console:
    def __init__(self):
        self.writes = []
        self.closed = False

    def write(self, value):
        self.writes.append(value)

    def flush(self):
        pass

    def close(self):
        self.closed = True


class Child:
    def __init__(self):
        self.stdin = Console()
        self.pid = 123456789
        self.code = None
        self.terminated = self.killed = False

    def poll(self):
        return self.code

    def terminate(self):
        self.terminated = True
        self.code = -15

    def kill(self):
        self.killed = True
        self.code = -9

    def wait(self, timeout):
        return self.code


def native_receipt():
    expected = disk.fixture()
    receipt = {"schema": 1, "classification": "FOUR_POSITION_CONDITIONAL_RECOVERY_OBSERVATION",
        "run_id": "test", "phase": "initial", "enable_id": "enable", "result": "PASS", "stage": "COMPLETED",
        "baseline_report_sha256": expected["source_report_sha256"], "primary_thread": True,
        "inspected_position_count": 4, "ordinary_chunk_load_requests": 4,
        "world_name": expected["world_name"], "world_seed": expected["world_seed"],
        "minecraft_version": expected["minecraft_version"], "world_uuid": str(uuid.UUID(int=1)),
        "loaded_plugins": [{"name": "Slimefun", "version": "4.1.83", "enabled": True}], "observations": []}
    for target in expected["positions"]:
        row = {**target["world"], "chunk_x": target["chunk"]["x"], "chunk_z": target["chunk"]["z"],
            "section_y": 4, "phase": "initial", "stage": "VERIFIED", "native_status_key": "minecraft:full",
            "actual_block_id": target["block_id"], "expected_block_id": target["block_id"],
            "actual_block_properties": target["explicit_properties"],
            "expected_block_properties": target["explicit_properties"],
            "actual_poi_registry": expected["poi_registry"], "expected_poi_registry": expected["poi_registry"],
            "actual_poi_key": target["poi_type"], "expected_poi_key": target["poi_type"]}
        row.update({key: True for key in ("primary_thread_before", "primary_thread_after", "owner_thread_before",
            "owner_thread_after", "native_status_is_full", "block_state_matches", "poi_holder_present",
            "poi_registry_key_present", "poi_key_matches")})
        receipt["observations"].append(row)
    return expected, receipt


class RecoveryControls(unittest.TestCase):
    def test_pre_ready_cleanup_never_sends_console(self):
        child = Child()
        result = {"startup_done": False, "forced_kill": False}
        runner.cleanup_process(child, result)
        self.assertTrue(child.terminated)
        self.assertEqual(child.stdin.writes, [])
        self.assertTrue(result["process_termination_fallback"])

    def test_ready_stop_timeout_is_recorded_forced_kill(self):
        child = Child()
        result = {"startup_done": True, "forced_kill": False}
        with patch.object(runner, "wait_exit", return_value=False):
            runner.cleanup_process(child, result)
        self.assertEqual(child.stdin.writes, ["stop\n"])
        self.assertTrue(child.killed)
        self.assertTrue(result["forced_kill"])

    def test_log_read_failure_cannot_bypass_child_cleanup(self):
        child = Child()
        with tempfile.TemporaryDirectory() as temporary:
            work = Path(temporary)
            (work / "runtime").mkdir()
            (work / "runtime/server.properties").write_text("server-ip=127.0.0.1\n")
            (work / "evidence").mkdir()
            prepared = {"runtime_root": str(work / "runtime"), "run_id": "synthetic",
                "preparation_receipt_sha256": "0" * 64, "jdk": {"java_path": "/never-executed"}}
            with patch.object(runner, "verify_inputs"), \
                    patch.object(runner.subprocess, "Popen", return_value=child) as launch, \
                    patch.object(runner.os, "getsid", return_value=child.pid) as session, \
                    patch.object(runner.os, "getpgid", return_value=child.pid) as group, \
                    patch.object(runner, "log_text", side_effect=RuntimeError("Console exceeded evidence size bound")):
                result, path = runner.run_phase(work, prepared, "1" * 64, {}, object(), "initial",
                                                time.monotonic() + 600)
            self.assertTrue(launch.call_args.kwargs["start_new_session"])
            session.assert_called_once_with(child.pid)
            group.assert_called_once_with(child.pid)
            self.assertEqual(result["process_session_id"], child.pid)
            self.assertEqual(result["process_group_id"], child.pid)
            self.assertEqual(result["result"], "FAIL")
            self.assertTrue(child.terminated)
            self.assertTrue(result["process_terminated"])
            self.assertFalse(result["observation_command_sent"])
            self.assertFalse(result["stop_command_sent"])
            self.assertEqual(child.stdin.writes, [])
            self.assertIn("cleanup_log_error", json.loads(path.read_text()))

    def test_invalid_or_unavailable_launch_witness_stops_before_observation(self):
        gate = runner.load_log_gate()
        cases = ((123, 123456789, None, None), (123456789, 123, None, None),
                 (None, 123456789, PermissionError("session unavailable"), None),
                 (123456789, None, None, ProcessLookupError("group unavailable")))
        for session_id, group_id, session_error, group_error in cases:
            with self.subTest(session=session_id, group=group_id), tempfile.TemporaryDirectory() as temporary:
                child = Child()
                work = Path(temporary)
                (work / "runtime").mkdir()
                (work / "runtime/server.properties").write_text("server-ip=127.0.0.1\n")
                (work / "evidence").mkdir()
                prepared = {"runtime_root": str(work / "runtime"), "run_id": "synthetic",
                    "preparation_receipt_sha256": "0" * 64, "jdk": {"java_path": "/never-executed"}}
                with patch.object(runner, "verify_inputs"), \
                        patch.object(runner.subprocess, "Popen", return_value=child), \
                        patch.object(runner.os, "getsid", return_value=session_id, side_effect=session_error), \
                        patch.object(runner.os, "getpgid", return_value=group_id, side_effect=group_error):
                    result, path = runner.run_phase(work, prepared, "1" * 64, {}, gate, "initial",
                                                    time.monotonic() + 600)
                self.assertEqual(result["result"], "FAIL")
                self.assertEqual(result["failure_stage"], "LAUNCH_WITNESS")
                self.assertTrue(result["process_terminated"])
                self.assertTrue(child.terminated)
                self.assertFalse(result["observation_command_sent"])
                self.assertFalse(result["stop_command_sent"])
                self.assertEqual(child.stdin.writes, [])
                self.assertEqual(json.loads(path.read_text())["process_session_id"], session_id)

    def test_no_child_failure_has_null_launch_witness(self):
        with tempfile.TemporaryDirectory() as temporary:
            work = Path(temporary)
            (work / "runtime").mkdir()
            (work / "evidence").mkdir()
            prepared = {"runtime_root": str(work / "runtime"), "run_id": "synthetic",
                "preparation_receipt_sha256": "0" * 64, "jdk": {"java_path": "/never-executed"}}
            with patch.object(runner, "verify_inputs", side_effect=RuntimeError("preflight refused")), \
                    patch.object(runner.subprocess, "Popen") as launch, \
                    patch.object(runner.os, "getsid") as session, patch.object(runner.os, "getpgid") as group:
                result, _ = runner.run_phase(work, prepared, "1" * 64, {}, runner.load_log_gate(), "initial",
                                             time.monotonic() + 600)
            launch.assert_not_called()
            session.assert_not_called()
            group.assert_not_called()
            self.assertFalse(result["process_started"])
            self.assertIsNone(result["pid"])
            self.assertIsNone(result["process_session_id"])
            self.assertIsNone(result["process_group_id"])

    def test_completed_log_rejects_discovery_and_late_poi_errors(self):
        gate = runner.load_log_gate()
        runner.strict_gate('[12:00:00 INFO]: Done (1.0s)! For help, type "help"\n', gate)
        for text in (
            "com.mojang.authlib.exceptions.MinecraftClientException: discovery DNS failed\n",
            "POI695_RECOVERY_RESULT result=PASS\n[12:00:01 ERROR]: Accessing poi chunk off-main\n",
            "POI695_RECOVERY_RESULT result=PASS\nWatchdog detected an unresponsive server\n",
        ):
            with self.subTest(text=text), self.assertRaises(RuntimeError):
                runner.strict_gate(text, gate)

    def test_exact_native_values_required_even_when_flags_claim_pass(self):
        expected, receipt = native_receipt()
        runner.validate_native(receipt, expected, "test", "initial", "enable")
        for field, wrong in (("actual_poi_key", "minecraft:librarian"),
                             ("actual_block_properties", {"part": "foot"}),
                             ("native_status_key", "minecraft:spawn"),
                             ("owner_thread_after", False)):
            bad = copy.deepcopy(receipt)
            bad["observations"][0][field] = wrong
            with self.subTest(field=field), self.assertRaises(RuntimeError):
                runner.validate_native(bad, expected, "test", "initial", "enable")

    def test_property_timestamp_is_ignored_but_every_value_is_bound(self):
        one = runner.properties_values(b"#old timestamp\nserver-ip=127.0.0.1\nonline-mode=false\n")
        two = runner.properties_values(b"#new timestamp\nonline-mode=false\nserver-ip=127.0.0.1\n")
        self.assertEqual(runner.properties_digest(one), runner.properties_digest(two))
        two["online-mode"] = "true"
        self.assertNotEqual(runner.properties_digest(one), runner.properties_digest(two))
        for raw in (b"a=1\na=2\n", b"server-ip:0.0.0.0\n", b"a=continued\\\n"):
            with self.assertRaises(RuntimeError):
                runner.properties_values(raw)

    def test_restart_refuses_changed_or_mismatched_predecessor_identity(self):
        with tempfile.TemporaryDirectory() as temporary:
            base = Path(temporary)
            for mismatch in ("recorded_hash", "prepared_inputs", "runner", "missing_session", "wrong_group"):
                with self.subTest(mismatch=mismatch):
                    work = base / mismatch
                    work.mkdir()
                    (work / "prepared-inputs.json").write_text("{}\n")
                    (work / "prepared-capture.json").write_text("{}\n")
                    inputs_sha = runner.sha(work / "prepared-inputs.json")
                    capture_sha = runner.sha(work / "prepared-capture.json")
                    boot = {"result": "PASS", "run_id": "test", "phase": "initial", "process_started": True,
                        "pid": 123456789, "process_session_id": 123456789, "process_group_id": 123456789,
                        "process_terminated": True, "process_exit_code": 0, "log_closed": True,
                        "stop_command_sent": True, "forced_kill": False, "process_termination_fallback": False,
                        "prepared_inputs_sha256": "0" * 64 if mismatch == "prepared_inputs" else inputs_sha,
                        "preparation_receipt_sha256": capture_sha,
                        "runner_sha256": "0" * 64 if mismatch == "runner" else runner.sha(runner.__file__),
                        "log_gate_sha256": runner.GATE_SHA256}
                    if mismatch == "missing_session":
                        del boot["process_session_id"]
                    if mismatch == "wrong_group":
                        boot["process_group_id"] = 123
                    boot_path, disk_path = work / "boot.json", work / "disk.json"
                    boot_path.write_text(json.dumps(boot))
                    disk_path.write_text(json.dumps({"result": "PASS", "run_id": "test", "phase": "initial"}))
                    recorded = {"boot_receipt_sha256": "0" * 64 if mismatch == "recorded_hash" else runner.sha(boot_path),
                                "disk_receipt_sha256": runner.sha(disk_path)}
                    prepared = {"run_id": "test", "preparation_receipt_sha256": capture_sha}
                    with self.assertRaises(RuntimeError):
                        runner.verify_predecessor(work, prepared, inputs_sha, boot_path, disk_path, object(), recorded)

    def test_reused_reader_function_bodies_match_frozen_provenance(self):
        tree = ast.parse(Path(readers.__file__).read_text())
        functions = {node.name: node for node in tree.body if isinstance(node, ast.FunctionDef)}
        provenance = json.loads((runner.HERE / "reader-provenance.json").read_text())
        for source in provenance["sources"]:
            for name, pinned in source["functions"].items():
                actual = hashlib.sha256(ast.dump(functions[name], include_attributes=False).encode()).hexdigest()
                self.assertEqual(actual, pinned["ast_sha256"], name)

    def test_bounded_region_and_packing_positive_and_refusal_controls(self):
        nbt = b"\x0a\x00\x00\x08\x00\x06Status\x00\x0eminecraft:full\x00"
        decoded = readers.load_typed_decoder()(nbt)[2]
        self.assertEqual(decoded["value"]["entries"]["Status"]["value"], "minecraft:full")
        payload = zlib.compress(nbt)
        region = bytearray(12288)
        region[:4] = ((2 << 8) | 1).to_bytes(4, "big")
        region[8192:8196] = (len(payload) + 1).to_bytes(4, "big")
        region[8196] = 2
        region[8197:8197 + len(payload)] = payload
        count, _, status = readers.scan_region("r.8.8.mca", bytes(region), {(256, 256)})
        self.assertEqual((count, status), (1, {"256,256": "minecraft:full"}))
        region[4:8] = region[:4]
        with self.assertRaises(ValueError):
            readers.scan_region("r.8.8.mca", bytes(region), set())
        values, bits = readers.decode_indices(1, None)
        self.assertEqual((len(values), bits), (4096, 0))
        packed = [0] * 342
        packed[1] = 23
        packed[-1] = 19 << 15
        values, bits = readers.decode_indices(24, packed)
        self.assertEqual((bits, values[12], values[4095]), (5, 23, 19))
        with self.assertRaises(ValueError):
            readers.decode_indices(24, packed[:-1])
        with self.assertRaises(ValueError):
            readers.decode_indices(2, [15] + [0] * 255)


if __name__ == "__main__":
    unittest.main()
