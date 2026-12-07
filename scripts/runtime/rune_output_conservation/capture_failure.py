#!/usr/bin/env python3
"""Freeze a failed, stopped rune fixture; never run or repair a world.

Reuse the bounded, no-follow collector and archive verifier from the existing
full-stack retention implementation, without changing that collector's paths
or weakening the rune probe's verdict. Only the disposable runner fixture is
admitted. The caller retains its original exception even if capture fails.
"""
from __future__ import annotations

import datetime
import importlib.util
import io
import os
from pathlib import Path
import tarfile

HERE = Path(__file__).resolve().parent
SPEC = importlib.util.spec_from_file_location(
    "rune_retention_primitives", HERE.parent / "r135_fluffy_networks/failure_evidence.py")
PRIMITIVES = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(PRIMITIVES)
SOURCE_PATHS = (
    "scripts/runtime/rune_output_conservation/run_probe.py",
    "scripts/runtime/rune_output_conservation/capture_failure.py",
    "scripts/runtime/rune_output_conservation/NativeRuneOutputProbe.java",
    "scripts/runtime/entity_retirement/run_probe.py",
    "scripts/runtime/r135_fluffy_networks/failure_evidence.py",
    ".github/workflows/native-rune-output.yml",
)


def capture_stopped_failure(work, *, runner_temp, repo_root, java, evidence):
    r = PRIMITIVES
    work, runner_temp, repo_root, java = map(r._absolute, (work, runner_temp, repo_root, java))
    r._require(work == runner_temp / "native-rune-output", "Wrong disposable rune runtime path")
    r._require(java.parent.name == "bin", "A JDK bin/java path is required")
    state, frozen = r._process_context(evidence)
    r._require(state == "POST_PROCESS_EXIT", "Rune capture requires a stopped JVM")
    output = runner_temp / "native-rune-output-failure-evidence"
    result = {"schema": 1, "status": "IN_PROGRESS", "runtime_result": "FAIL",
              "scope": "STOPPED_RUNE_FIXTURE_ONLY", "process_state": state,
              "runtime_dir": str(work), "seed_interpretation": "NOT_DECODED",
              "restart_integrity": "NOT_TESTED"}
    with r._absolute_directory(repo_root) as repo_fd, r._absolute_directory(runner_temp) as temp_fd:
        with r._absolute_directory(work) as runtime_fd:
            os.mkdir(output.name, mode=0o700, dir_fd=temp_fd)
            with r._absolute_directory(output) as output_fd:
                r._replace_json(output_fd, "capture-status.json", result)
                try:
                    before = r._scan(runtime_fd)
                    identity = r._git_identity(repo_root)
                    jdk, release = r._jdk_identity(java)
                    context = {"schema": 1, "runtime_result": "FAIL",
                               "scope": result["scope"], "process_state": state,
                               "captured_utc": datetime.datetime.now(datetime.timezone.utc).isoformat(),
                               "source": identity, "evidence": frozen,
                               "seed_interpretation": "NOT_DECODED", "restart_integrity": "NOT_TESTED",
                               "binary_provenance": "Archived installed/remapped bytes, not loaded-class attestation"}
                    context_raw = r._json_bytes(context)
                    temporary = "runtime-state.tar.gz.partial"
                    fd = os.open(temporary, os.O_WRONLY | os.O_CREAT | os.O_EXCL | os.O_NOFOLLOW | os.O_CLOEXEC,
                                 0o600, dir_fd=output_fd)
                    try:
                        with os.fdopen(fd, "wb", closefd=False) as stream:
                            with tarfile.open(fileobj=stream, mode="w:gz", compresslevel=6) as tar:
                                writer = r._Archive(tar)
                                for relative, row in sorted(before.items()):
                                    name = "runtime" + ("/" + relative if relative else "")
                                    if row["type"] == "directory":
                                        writer.directory(name)
                                    elif row["type"] == "control_fifo":
                                        writer.fifo(name)
                                    else:
                                        writer.file(name, runtime_fd, relative, row["fingerprint"])
                                writer.data("failure-context.json", context_raw)
                                writer.data("provenance/jdk/release", release)
                                writer.data("provenance/jdk/identity.json", r._json_bytes(jdk))
                                for relative in SOURCE_PATHS:
                                    writer.file("provenance/source/" + relative, repo_fd, relative)
                                inventory = {"schema": 1, "runtime_result": "FAIL",
                                             "entries": writer.entries,
                                             "total_regular_bytes": writer.bytes,
                                             "inventory_self_excluded": True}
                                inventory_raw = r._json_bytes(inventory)
                                member = tarfile.TarInfo("archive-inventory.json")
                                member.size = len(inventory_raw)
                                member.mode = 0o600
                                tar.addfile(member, io.BytesIO(inventory_raw))
                            stream.flush()
                            os.fsync(fd)
                    finally:
                        os.close(fd)
                    r._require(r._scan(runtime_fd) == before, "Runtime changed during stopped capture")
                    r._same_directory(repo_root, repo_fd)
                    r._same_directory(runner_temp, temp_fd)
                    r._same_directory(work, runtime_fd)
                    r._same_directory(output, output_fd)
                    r._verify_archive(output_fd, temporary, inventory_raw)
                    archive = r._hash_file(output_fd, temporary, r.MAX_TOTAL_BYTES + 64 * 1024 * 1024)
                    r._write_exclusive(output_fd, "archive-inventory.json", inventory_raw)
                    os.rename(temporary, "runtime-state.tar.gz", src_dir_fd=output_fd, dst_dir_fd=output_fd)
                    os.fsync(output_fd)
                    result.update(status="CAPTURED_FAILURE", source=identity,
                                  archive_sha256=archive["sha256"], archive_bytes=archive["bytes"],
                                  inventory_sha256=r._digest(inventory_raw),
                                  context_sha256=r._digest(context_raw),
                                  regular_files=sum(row["type"] == "file" for row in writer.entries.values()),
                                  regular_bytes=writer.bytes)
                    r._replace_json(output_fd, "manifest.json", result)
                    r._replace_json(output_fd, "capture-status.json", result)
                    return result
                except Exception as exc:
                    result.update(status="INCOMPLETE", retention_error_type=type(exc).__name__,
                                  retention_error=str(exc))
                    try:
                        r._replace_json(output_fd, "capture-status.json", result)
                    except Exception:
                        pass
                    raise


def retain_without_masking(work, *, repo_root, java, process, failure, expected):
    """Called only outside the closed console context; original failure stays authoritative."""
    if process is None or process.poll() is None:
        return
    runner_temp = os.environ.get("RUNNER_TEMP")
    if not runner_temp:
        print("Rune failure retention not attempted: RUNNER_TEMP is absent", flush=True)
        return
    evidence = {"result": "FAIL", "failure_stage": "post_stop_native_validation",
                "error_type": type(failure).__name__, "error": str(failure),
                "process": {"started": True, "terminated": True, "log_closed": True,
                            "pid": process.pid, "exit_code": process.returncode},
                "expected_inputs": expected}
    try:
        result = capture_stopped_failure(work, runner_temp=Path(runner_temp),
                                         repo_root=repo_root, java=java, evidence=evidence)
        print("Rune stopped failure retained: " + result["archive_sha256"], flush=True)
    except Exception as secondary:
        print("Rune stopped failure retention incomplete: " + str(secondary), flush=True)
