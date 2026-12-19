"""Synthetic stopped-rune retention controls. Never launches a server."""
from contextlib import redirect_stdout
import copy
import hashlib
import importlib.util
import io
import json
import os
from pathlib import Path
import tarfile
import tempfile
import unittest
from unittest.mock import Mock, patch

PATH = Path(__file__).parent / "runtime/rune_output_conservation/capture_failure.py"
SPEC = importlib.util.spec_from_file_location("rune_failure_capture_test", PATH)
CAPTURE = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(CAPTURE)


class RuneFailureRetentionTest(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.addCleanup(self.temp.cleanup)
        self.root = Path(self.temp.name)
        self.repo = self.root / "repo"
        self.runner = self.root / "runner"
        self.work = self.runner / "native-rune-output"
        self.work.mkdir(parents=True)
        self.output = self.runner / "native-rune-output-failure-evidence"
        self.java = self.root / "jdk/bin/java"
        self.files = {
            "console.log": b"RUNE_OUTPUT_PROBE PASS\nStopping server\nAccessing poi chunk off-main\n",
            "logs/latest.log": b"native log",
            "server.properties": b"level-name=rune-output-probe-world\n",
            "rune-output-probe-world/level.dat": b"opaque world data",
            "rune-output-probe-world/region/r.0.-1.mca": b"opaque region data",
            "data-storage/Slimefun/block-storage.db": b"opaque SQLite bytes",
            "plugins/Slimefun-Legacy-rune-probe.jar": b"opaque core",
            "plugins/NativeRuneOutputProbe.jar": b"opaque helper",
        }
        for name, raw in self.files.items():
            path = self.work / name
            path.parent.mkdir(parents=True, exist_ok=True)
            path.write_bytes(raw)
        for name in CAPTURE.SOURCE_PATHS:
            path = self.repo / name
            path.parent.mkdir(parents=True, exist_ok=True)
            path.write_text(name)
        self.evidence = {"result": "FAIL", "failure_stage": "post_stop_native_validation",
                         "error": "Native rune probe recorded a runtime failure",
                         "error_type": "RuntimeError",
                         "process": {"started": True, "terminated": True, "log_closed": True,
                                     "pid": 123, "exit_code": 0}}
        for name, value in (("_git_identity", {"checkout_commit": "1" * 40, "checkout_tree": "2" * 40}),
                            ("_jdk_identity", ({"java": {"sha256": "3" * 64}}, b"JAVA_VERSION=21\n"))):
            manager = patch.object(CAPTURE.PRIMITIVES, name, return_value=value)
            manager.start()
            self.addCleanup(manager.stop)

    def capture(self, **overrides):
        args = {"runner_temp": self.runner, "repo_root": self.repo, "java": self.java,
                "evidence": self.evidence}
        args.update(overrides)
        return CAPTURE.capture_stopped_failure(self.work, **args)

    def test_completed_failure_retains_exact_world_and_logs(self):
        result = self.capture()
        self.assertEqual(result["status"], "CAPTURED_FAILURE")
        self.assertEqual(result["runtime_result"], "FAIL")
        self.assertEqual(result["restart_integrity"], "NOT_TESTED")
        archive = self.output / "runtime-state.tar.gz"
        self.assertEqual(hashlib.sha256(archive.read_bytes()).hexdigest(), result["archive_sha256"])
        with tarfile.open(archive, "r:gz") as tar:
            inventory = json.loads(tar.extractfile("archive-inventory.json").read())
            for name, raw in self.files.items():
                member = "runtime/" + name
                self.assertEqual(tar.extractfile(member).read(), raw)
                self.assertEqual(inventory["entries"][member]["sha256"], hashlib.sha256(raw).hexdigest())
                self.assertEqual((self.work / name).read_bytes(), raw)
            context = json.loads(tar.extractfile("failure-context.json").read())
            self.assertEqual(context["evidence"], self.evidence)
        self.assertFalse((self.output / "runtime-state.tar.gz.partial").exists())

    def test_refuses_running_unclosed_or_pass_context(self):
        for kind in ("running", "unclosed", "pass", "unstarted"):
            evidence = copy.deepcopy(self.evidence)
            if kind == "running":
                evidence["process"]["terminated"] = False
            elif kind == "unclosed":
                evidence["process"]["log_closed"] = False
            elif kind == "pass":
                evidence["result"] = "PASS"
            else:
                evidence["process"].update(started=False, terminated=False, pid=None, exit_code=None)
            with self.subTest(kind=kind), self.assertRaises(RuntimeError):
                self.capture(evidence=evidence)
            self.assertFalse(self.output.exists())

    def test_refuses_another_runner_root_and_existing_capture(self):
        with self.assertRaises(RuntimeError):
            self.capture(runner_temp=self.root)
        first = self.capture()["archive_sha256"]
        with self.assertRaises(FileExistsError):
            self.capture()
        self.assertEqual(hashlib.sha256((self.output / "runtime-state.tar.gz").read_bytes()).hexdigest(), first)

    def test_symlink_produces_incomplete_status_not_finished_archive(self):
        (self.work / "foreign").symlink_to(self.repo)
        with self.assertRaises(RuntimeError):
            self.capture()
        self.assertEqual(json.loads((self.output / "capture-status.json").read_text())["status"], "INCOMPLETE")
        self.assertFalse((self.output / "runtime-state.tar.gz").exists())

    def test_secondary_failure_is_reported_without_masking_runtime_failure(self):
        process = Mock(pid=123, returncode=0)
        process.poll.return_value = 0
        with patch.dict(os.environ, {"RUNNER_TEMP": str(self.runner)}), \
             patch.object(CAPTURE, "capture_stopped_failure", side_effect=OSError("capture error")) as capture, \
             redirect_stdout(io.StringIO()) as output:
            CAPTURE.retain_without_masking(self.work, repo_root=self.repo, java=self.java,
                                           process=process, failure=RuntimeError("original"),
                                           expected={"core_sha256": "a" * 64})
        self.assertEqual(capture.call_args.kwargs["evidence"]["error"], "original")
        self.assertIn("capture error", output.getvalue())

    def test_running_process_never_calls_collector(self):
        process = Mock()
        process.poll.return_value = None
        with patch.object(CAPTURE, "capture_stopped_failure") as capture:
            CAPTURE.retain_without_masking(self.work, repo_root=self.repo, java=self.java,
                                           process=process, failure=RuntimeError("original"), expected={})
        capture.assert_not_called()


if __name__ == "__main__":
    unittest.main()
