"""Focused stopped-session controls; no server or operating-system child is started."""
from contextlib import ExitStack
import errno
import hashlib
import json
from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch

import prepare_capture as collector


class CollectorSessionControls(unittest.TestCase):
    PID = 42101
    MEMBER = 42102

    def setUp(self):
        self.temp = tempfile.TemporaryDirectory(prefix="poi695-session-control-")
        self.addCleanup(self.temp.cleanup)
        self.work = Path(self.temp.name)
        self.runtime = self.work / "runtime"
        self.runtime.mkdir()
        self.evidence = self.work / "evidence"
        self.evidence.mkdir()
        prepared = {"work_root": str(self.work), "runtime_root": str(self.runtime)}
        self.preparation_hash = self.write("prepared-capture.json", prepared)
        self.inputs_hash = self.write("prepared-inputs.json", {"run_id": "offline-control"})
        self.write("evidence/started-initial.json", {"run_id": "offline-control", "phase": "initial"})
        (self.evidence / "console-initial.log").write_bytes(b"retained control log\n")
        self.receipt = {
            "run_id": "offline-control", "phase": "initial", "runtime_root": str(self.runtime),
            "preparation_receipt_sha256": self.preparation_hash, "prepared_inputs_sha256": self.inputs_hash,
            "process_started": True, "pid": self.PID, "process_session_id": self.PID,
            "process_group_id": self.PID, "process_terminated": True, "process_exit_code": 0,
            "log_closed": True, "forced_kill": False, "result": "FAIL", "original_failure_remains": "FAIL",
            "console_sha256": hashlib.sha256(b"retained control log\n").hexdigest(),
        }
        self.boot_path = self.evidence / "boot-initial.json"
        self.write("evidence/boot-initial.json", self.receipt)

    def write(self, relative, value):
        raw = (json.dumps(value, sort_keys=True) + "\n").encode()
        (self.work / relative).write_bytes(raw)
        return hashlib.sha256(raw).hexdigest()

    def guard(self, session=777, group=777, kill_error=None, sid_error=None, pgid_error=None):
        with ExitStack() as stack:
            stack.enter_context(patch.object(collector, "_current_process_ids", return_value=[self.MEMBER]))
            stack.enter_context(patch.object(collector.os, "kill", side_effect=kill_error or ProcessLookupError()))
            stack.enter_context(patch.object(collector.os, "getsid", return_value=session, side_effect=sid_error))
            stack.enter_context(patch.object(collector.os, "getpgid", return_value=group, side_effect=pgid_error))
            cwd_read = stack.enter_context(patch.object(collector.os, "readlink", side_effect=AssertionError("cwd read")))
            result = collector._process_guard(self.work, [self.boot_path])
            cwd_read.assert_not_called()
            return result

    def test_active_original_child_is_rejected(self):
        with patch.object(collector.os, "kill", return_value=None):
            with self.assertRaisesRegex(RuntimeError, "Recorded PID is still present"):
                collector._process_guard(self.work, [self.boot_path])

    def test_dead_original_pid_with_session_survivor_is_rejected(self):
        with self.assertRaisesRegex(RuntimeError, "Surviving member"):
            self.guard(session=self.PID, group=self.MEMBER)

    def test_dead_original_pid_with_group_survivor_is_rejected(self):
        with self.assertRaisesRegex(RuntimeError, "Surviving member"):
            self.guard(session=777, group=self.PID)

    def test_unrelated_session_is_accepted_without_cwd_inspection(self):
        result = self.guard()
        phase = result["phases"]["initial"]
        self.assertEqual(phase["recorded_result"], "FAIL")
        self.assertEqual(phase["process_session_id"], self.PID)
        self.assertEqual(phase["process_group_id"], self.PID)

    def test_unrelated_zero_identity_kernel_process_is_accepted(self):
        result = self.guard(session=0, group=0)
        self.assertEqual(result["phases"]["initial"]["recorded_result"], "FAIL")

    def test_negative_or_noninteger_observed_identity_refuses(self):
        for field in ("session", "group"):
            for value in (-1, "0", False):
                with self.subTest(field=field, value=value):
                    with self.assertRaisesRegex(RuntimeError, "Invalid observed process session/group identity"):
                        self.guard(**{field: value})

    def test_identity_permission_and_other_errors_refuse(self):
        for keyword, error in (
            ("sid_error", PermissionError(errno.EPERM, "denied")),
            ("pgid_error", PermissionError(errno.EPERM, "denied")),
            ("pgid_error", OSError(errno.EIO, "unresolved")),
        ):
            with self.subTest(lookup=keyword, errno=error.errno):
                with self.assertRaisesRegex(RuntimeError, "Cannot resolve process session/group"):
                    self.guard(**{keyword: error})

    def test_process_enumeration_error_refuses(self):
        with patch.object(collector, "_current_process_ids", side_effect=PermissionError(errno.EACCES, "denied")):
            with self.assertRaisesRegex(RuntimeError, "Cannot enumerate process identities"):
                collector._require_server_sessions_ended([(self.PID, self.PID, self.PID)])

    def test_vanished_identity_races_are_accepted(self):
        for keyword in ("sid_error", "pgid_error"):
            with self.subTest(lookup=keyword):
                result = self.guard(session=777, **{keyword: ProcessLookupError(errno.ESRCH, "gone")})
                self.assertEqual(result["phases"]["initial"]["recorded_result"], "FAIL")

    def test_observed_server_session_cannot_be_erased_by_later_vanish(self):
        with self.assertRaisesRegex(RuntimeError, "Surviving member"):
            self.guard(session=self.PID, pgid_error=ProcessLookupError(errno.ESRCH, "gone"))

    def test_missing_mismatched_or_malformed_witness_refuses(self):
        for field in ("process_session_id", "process_group_id"):
            for value in (None, self.MEMBER, str(self.PID), True):
                with self.subTest(field=field, value=value):
                    changed = dict(self.receipt)
                    changed[field] = value
                    self.write("evidence/boot-initial.json", changed)
                    with patch.object(collector.os, "kill", side_effect=AssertionError("witness not checked first")):
                        with self.assertRaisesRegex(RuntimeError, "Server session/group witness"):
                            collector._process_guard(self.work, [self.boot_path])

    def test_no_child_failure_has_no_session_census(self):
        record = dict(self.receipt)
        record.update(process_started=False, pid=None, process_session_id=None,
                      process_group_id=None, process_exit_code=None)
        self.write("evidence/boot-initial.json", record)
        with patch.object(collector, "_current_process_ids", side_effect=AssertionError("no server was launched")):
            result = collector._process_guard(self.work, [self.boot_path])
        self.assertEqual(result["phases"]["initial"]["recorded_result"], "FAIL")

    def test_no_child_failure_with_session_witness_refuses(self):
        record = dict(self.receipt)
        record.update(process_started=False, pid=None, process_exit_code=None)
        self.write("evidence/boot-initial.json", record)
        with self.assertRaisesRegex(RuntimeError, "Invalid no-child failure receipt"):
            collector._process_guard(self.work, [self.boot_path])


if __name__ == "__main__":
    unittest.main()
