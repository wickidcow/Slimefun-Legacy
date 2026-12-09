#!/usr/bin/env python3
"""Prepare the pinned stopped capture and collect a stopped-runtime evidence delta.

This module never executes Java. Server files are written only beneath an absent,
explicit work directory outside the repository. Failure evidence is not a pass.
"""
from __future__ import annotations

import argparse
from datetime import datetime, timezone
import hashlib
import json
import os
from pathlib import Path, PurePosixPath
import shutil
import stat
import sys
import tarfile
import zipfile

sys.dont_write_bytecode = True

ARTIFACT_ID = 16307281549
ARTIFACT_RUN_ID = 48341311806
ARTIFACT_JOB_ID = 148464844922
OUTER_BYTES = 360949806
OUTER_SHA256 = "39f2ba48a287f114f936b3cf1ba54ec4eb11e19f9bab681dd4308dfc06c577c6"
INNER_BYTES = 360929712
INNER_SHA256 = "4ae480b9e125458f89336537600949c24e83f982859699b630525f950c2d41e4"
INVENTORY_BYTES = 277813
INVENTORY_SHA256 = "aad1bdaee5c2e4654041b9559df41627bac6a14491e5009535adc5b5415fe4a2"
JDK_IDENTITY_SHA256 = "a4a4967d8c2f1f53aef87e9ecb902e307d6d69f49d11690461ee3042afddf479"
OLD_HELPER = "plugins/R135FluffyNetworksProbe.jar"
OLD_HELPER_SHA256 = "91987b769e20f682d3b915b29b5fe809868be1a102038fecb05cfa90be0843c7"
OLD_DESCRIPTOR_SHA256 = "00b083764461e155baa17285df1528db889f4e7b1242a31c76a288298fbe36a9"
PINNED_FILES = {
    "plugins/Slimefun-Legacy-full-stack.jar": "f0903b6b69231849c6ee5af2922a7d5572f94ef26df66e44d7c93f7ac37f1f39",
    "server.jar": "2279e4e07120679c8847eee24565b37494b8189b7fd9f33767a3757f2f041364",
    "versions/26.3/paper-26.3.jar": "8f7a7e5bcf7c0554866b8786aa91255355f4e2f51c7b37dfb04c28a4b6488de8",
    "plugins/Slimefun/configSFLAddons.yml": "79489593dd3b51c8a417246f5a7b658b925a73c224444ecacecee163e6b624f4",
    OLD_HELPER: OLD_HELPER_SHA256,
}
REGION_PINS = {
    "full-stack-smoke-world/dimensions/minecraft/overworld/region/r.8.8.mca":
        "b7cafcd11d60dd367855f5350ddf1ddcea1a1c3bdc8ad036ad13828bac700c8e",
    "full-stack-smoke-world/dimensions/minecraft/overworld/poi/r.8.8.mca":
        "0696162c655ab81091b29eb478248527d531042ea32017df6fd1f84243ae4fb0",
}
CAPTURED_JDK = {
    "bin/java": (16264, "119be7dc09c11c805f4face21d268d4b05f807a56d5c6fca1956fc35f6d2c35b"),
    "lib/modules": (146147580, "b1e4e4a6de031b989b81e6d5bc46ca255df0200d0a1eb7f2ca953add3d55706d"),
    "release": (1615, "ecaa39a00171ea6cad126f37360a6584bfc7ed17b5cbefe5257e111cace484db"),
}
REPOSITORY = Path(__file__).resolve().parents[4]
CHUNK = 1024 * 1024
MAX_FILE = 128 * CHUNK
MAX_ENTRIES = 4096


def require(condition, message):
    if not condition:
        raise RuntimeError(message)


def now():
    return datetime.now(timezone.utc).isoformat()


def relative_name(raw):
    name = str(raw)
    require(0 < len(name) <= 4096 and "\\" not in name and "\x00" not in name, "Invalid relative path")
    require(all(p not in {"", ".", ".."} and len(p) <= 255 for p in name.split("/")), "Unsafe path component")
    require(not PurePosixPath(name).is_absolute(), "Absolute archive path refused")
    return name


def safe_path(path):
    path = Path(path).absolute()
    require(".." not in path.parts, "Parent traversal refused")
    for candidate in [path, *path.parents]:
        require(not candidate.is_symlink(), f"Symlink refused: {candidate}")
    return path


def file_identity(info):
    return (info.st_dev, info.st_ino, info.st_mode, info.st_size, info.st_mtime_ns, info.st_ctime_ns)


def hash_file(path, limit=MAX_FILE, sink=None):
    path = safe_path(path)
    before = path.lstat()
    require(stat.S_ISREG(before.st_mode) and before.st_nlink == 1, f"Non-regular/hardlinked file: {path}")
    require(0 <= before.st_size <= limit, f"File exceeds size bound: {path}")
    digest, count = hashlib.sha256(), 0
    with os.fdopen(os.open(path, os.O_RDONLY | os.O_NOFOLLOW), "rb") as stream:
        require(file_identity(os.fstat(stream.fileno())) == file_identity(before), "File changed before read")
        while data := stream.read(CHUNK):
            count += len(data)
            require(count <= before.st_size, "File grew during read")
            digest.update(data)
            if sink is not None:
                sink.write(data)
        require(count == before.st_size and file_identity(os.fstat(stream.fileno())) == file_identity(before),
                "File changed during read")
    return {"type": "file", "bytes": count, "sha256": digest.hexdigest()}, file_identity(before)


def read_json(path):
    record, identity = hash_file(path, 4 * CHUNK)
    raw = Path(path).read_bytes()
    require(hashlib.sha256(raw).hexdigest() == record["sha256"], "JSON changed during read")
    return json.loads(raw), record, identity


def write_new(path, data):
    path = safe_path(path)
    with os.fdopen(os.open(path, os.O_WRONLY | os.O_CREAT | os.O_EXCL | os.O_NOFOLLOW, 0o600), "wb") as stream:
        stream.write(data)


def write_json(path, value):
    write_new(path, (json.dumps(value, indent=2, sort_keys=True) + "\n").encode())


def walk(root):
    pending, paths = [safe_path(root)], []
    while pending:
        path = pending.pop()
        info = path.lstat()
        require(stat.S_ISREG(info.st_mode) or stat.S_ISDIR(info.st_mode), f"Special file or link refused: {path}")
        paths.append(path)
        require(len(paths) <= MAX_ENTRIES, "Entry count bound exceeded")
        if stat.S_ISDIR(info.st_mode):
            with os.scandir(path) as children:
                pending.extend(Path(child.path) for child in children)
    return sorted(paths)


def verify_jdk(java_home=None):
    requested = java_home or os.environ.get("JAVA_HOME")
    require(requested, "JAVA_HOME or an explicit Java home is required")
    # Hosted JAVA_HOME may itself be a symlink. Verify its resolved native bytes,
    # never a command wrapper, and do not execute java/javac/jar for identification.
    home = Path(requested).resolve(strict=True)
    require(home.is_dir(), "Java home is not a directory")
    records = {}
    for name in ("bin/java", "lib/modules", "release", "bin/javac", "bin/jar"):
        path = (home / name).resolve(strict=True)
        require(path.is_relative_to(home), "JDK component escapes its resolved home")
        record, _ = hash_file(path, 512 * CHUNK)
        captured = CAPTURED_JDK.get(name)
        if captured is not None:
            require((record["bytes"], record["sha256"]) == captured, f"Captured JDK mismatch: {name}")
        record.update(path=str(path), matches_capture=captured is not None)
        if captured is None:
            record["qualification"] = "Observed host launcher; the capture did not hash this launcher separately"
        records[name] = record
    return {"home": str(home), "java_path": records["bin/java"]["path"],
            "javac_path": records["bin/javac"]["path"], "jar_path": records["bin/jar"]["path"],
            "files": records, "captured_identity_sha256": JDK_IDENTITY_SHA256}


def prepare_capture(artifact: Path, work: Path, java_home: Path | None = None) -> dict:
    """Verify/copy the exact capture into fresh work, then quarantine its old helper."""
    artifact, work = safe_path(artifact), safe_path(work)
    require(not os.path.lexists(work) and work.parent.is_dir(), "Work must be an absent directory with an existing parent")
    require(not work.is_relative_to(REPOSITORY), "Server data must remain outside the repository")
    original, _ = hash_file(artifact, 512 * CHUNK)
    require((original["bytes"], original["sha256"]) == (OUTER_BYTES, OUTER_SHA256), "Original artifact differs")
    jdk = verify_jdk(java_home)
    require(shutil.disk_usage(work.parent).free > 428468052 + 1024 * CHUNK, "Insufficient free disk")
    started = now()
    with zipfile.ZipFile(artifact) as outer:
        expected_members = {"archive-inventory.json", "capture-status.json", "restoration.json",
                            "manifest.json", "restored-configSFLAddons.yml", "runtime-state.tar.gz"}
        infos = outer.infolist()
        require(len(infos) == 6 and {i.filename for i in infos} == expected_members, "Unexpected/duplicate ZIP members")
        for info in infos:
            relative_name(info.filename)
            require(not info.is_dir() and not stat.S_ISLNK(info.external_attr >> 16) and not info.flag_bits & 1,
                    "Unsupported ZIP member")
        require(outer.getinfo("archive-inventory.json").file_size == INVENTORY_BYTES, "Inventory size differs")
        raw_inventory = outer.read("archive-inventory.json")
        require(hashlib.sha256(raw_inventory).hexdigest() == INVENTORY_SHA256, "Inventory hash differs")
        inventory = json.loads(raw_inventory)
        require(inventory["inventory_self_excluded"] is True and len(inventory["entries"]) == 1501,
                "Unexpected inventory schema/count")
        declared, excluded = {}, {}
        for name, entry in inventory["entries"].items():
            relative_name(name)
            require(type(entry["archived"]) is bool, "Invalid archived flag")
            if entry["archived"]:
                require(entry["type"] in {"file", "directory"}, "Unsupported archived entry type")
                if entry["type"] == "file":
                    require(type(entry["bytes"]) is int and 0 <= entry["bytes"] <= MAX_FILE, "Invalid file size")
                declared[name] = entry
            else:
                require(entry["type"] == "control_fifo", "Unexpected unarchived entry")
                excluded[name] = entry
        require(len(declared) == 1499 and set(excluded) == {"runtime/first.stdin", "runtime/second.stdin"},
                "Unexpected declared/excluded member set")
        runtime_entries = {n: e for n, e in declared.items() if n == "runtime" or n.startswith("runtime/")}
        files = {n: e for n, e in runtime_entries.items() if e["type"] == "file"}
        require(len(files) == 824 and len(runtime_entries) == 1484
                and sum(e["bytes"] for e in files.values()) == 428468052, "Runtime bounds differ")
        for name, expected in {**PINNED_FILES, **REGION_PINS}.items():
            require(files["runtime/" + name]["sha256"] == expected, f"Pinned input differs: {name}")
        require(outer.getinfo("runtime-state.tar.gz").file_size == INNER_BYTES, "Inner archive size differs")
        digest, size = hashlib.sha256(), 0
        with outer.open("runtime-state.tar.gz") as source:
            while data := source.read(CHUNK):
                size += len(data)
                require(size <= INNER_BYTES, "Inner archive exceeded bound")
                digest.update(data)
        require(size == INNER_BYTES and digest.hexdigest() == INNER_SHA256, "Inner archive hash differs")
        os.mkdir(work, 0o700)
        runtime = work / "runtime"
        os.mkdir(runtime, 0o700)
        seen, selected = set(), {}
        selected_names = {"provenance/jdk/identity.json", "provenance/jdk/release"}
        try:
            with outer.open("runtime-state.tar.gz") as compressed:
                with tarfile.open(fileobj=compressed, mode="r|gz") as archive:
                    for member in archive:
                        name = relative_name(member.name.removesuffix("/"))
                        require(name not in seen and len(seen) < 1500, "Duplicate/excess TAR member")
                        seen.add(name)
                        require(member.sparse is None and (member.isfile() or member.isdir()), "Unsupported TAR type")
                        if name == "archive-inventory.json":
                            require(member.isfile() and member.size == INVENTORY_BYTES, "Inner inventory type/size differs")
                            require(archive.extractfile(member).read() == raw_inventory, "Self-excluded inventory differs")
                            continue
                        require(name in declared, f"Undeclared TAR member: {name}")
                        entry = declared[name]
                        require((member.isdir() and entry["type"] == "directory")
                                or (member.isfile() and entry["type"] == "file"), "TAR type differs from inventory")
                        require(member.size == entry.get("bytes", 0), "TAR size differs from inventory")
                        target = work / name if name in runtime_entries else None
                        if target is not None:
                            for parent in reversed(PurePosixPath(name).parents):
                                if str(parent) == ".":
                                    continue
                                require(str(parent) in runtime_entries
                                        and runtime_entries[str(parent)]["type"] == "directory", "Undeclared parent")
                                destination = work / str(parent)
                                if not os.path.lexists(destination):
                                    os.mkdir(destination, 0o700)
                                require(stat.S_ISDIR(destination.lstat().st_mode), "Runtime parent conflict")
                        if member.isdir():
                            if target is not None and not os.path.lexists(target):
                                os.mkdir(target, 0o700)
                            continue
                        digest, count, saved = hashlib.sha256(), 0, bytearray()
                        output = None
                        try:
                            if target is not None:
                                flags = os.O_WRONLY | os.O_CREAT | os.O_EXCL | os.O_NOFOLLOW
                                output = os.fdopen(os.open(target, flags, 0o600), "wb")
                            with archive.extractfile(member) as source:
                                while data := source.read(CHUNK):
                                    count += len(data)
                                    require(count <= entry["bytes"], "TAR file exceeded bound")
                                    digest.update(data)
                                    if output is not None:
                                        output.write(data)
                                    if name in selected_names:
                                        require(count <= 4096, "Captured JDK metadata exceeded bound")
                                        saved.extend(data)
                        finally:
                            if output is not None:
                                output.close()
                        require(count == entry["bytes"] and digest.hexdigest() == entry["sha256"],
                                f"TAR file digest differs: {name}")
                        if name in selected_names:
                            selected[name] = bytes(saved)
            require(seen == set(declared) | {"archive-inventory.json"}, "Final TAR census differs")
            require(hashlib.sha256(selected["provenance/jdk/identity.json"]).hexdigest() == JDK_IDENTITY_SHA256,
                    "Captured JDK identity differs")
            captured_jdk = json.loads(selected["provenance/jdk/identity.json"])
            for relative, key in (("bin/java", "java"), ("lib/modules", "modules"), ("release", "release")):
                expected = CAPTURED_JDK[relative]
                require((captured_jdk[key]["bytes"], captured_jdk[key]["sha256"]) == expected,
                        "Captured JDK fields differ")
            observed = {}
            for path in walk(runtime):
                name = relative_name(path.relative_to(work))
                require(name in runtime_entries, "Extra extracted runtime path")
                if path.is_dir():
                    observed[name] = {"type": "directory"}
                else:
                    observed[name] = hash_file(path)[0]
                expected = {k: v for k, v in runtime_entries[name].items() if k != "archived"}
                require(observed[name] == expected, f"Post-copy identity differs: {name}")
            require(set(observed) == set(runtime_entries), "Missing extracted runtime path")
            require(hash_file(artifact, 512 * CHUNK)[0]["sha256"] == OUTER_SHA256, "Original archive changed")
            baseline_path = work / "baseline-runtime-inventory.json"
            write_json(baseline_path, {"schema": 1, "phase": "EXACT_CAPTURE_BEFORE_HELPER_QUARANTINE",
                "runtime_root": str(runtime), "source_artifact_id": ARTIFACT_ID, "source_outer_sha256": OUTER_SHA256,
                "source_inner_sha256": INNER_SHA256, "source_inventory_sha256": INVENTORY_SHA256,
                "regular_files": 824, "regular_bytes": 428468052, "directories": 660, "entries": observed})
            source_dir = work / "capture-provenance"
            os.mkdir(source_dir, 0o700)
            write_new(source_dir / "archive-inventory.json", raw_inventory)
            write_new(source_dir / "manifest.json", outer.read("manifest.json"))
            write_new(source_dir / "captured-jdk-identity.json", selected["provenance/jdk/identity.json"])
            write_new(source_dir / "captured-jdk-release.txt", selected["provenance/jdk/release"])
            quarantine_dir = work / "excluded-helper"
            os.mkdir(quarantine_dir, 0o700)
            old_helper, quarantined = runtime / OLD_HELPER, quarantine_dir / "R135FluffyNetworksProbe.jar"
            require(hash_file(old_helper)[0]["sha256"] == OLD_HELPER_SHA256, "Old helper differs")
            with zipfile.ZipFile(old_helper) as helper:
                require(helper.getinfo("plugin.yml").file_size == 330, "Old helper descriptor size differs")
                descriptor = helper.read("plugin.yml")
            require(hashlib.sha256(descriptor).hexdigest() == OLD_DESCRIPTOR_SHA256, "Old helper descriptor differs")
            write_new(quarantine_dir / "plugin.yml", descriptor)
            require(not os.path.lexists(quarantined), "Quarantine destination already exists")
            old_helper.rename(quarantined)
            require(not old_helper.exists() and hash_file(quarantined)[0]["sha256"] == OLD_HELPER_SHA256,
                    "Old helper quarantine did not verify")
            original_hashes = {n.removeprefix("runtime/"): e["sha256"] for n, e in files.items()}
            fixed_configs = {"bukkit.yml", "spigot.yml", "config/paper-global.yml", "config/paper-world-defaults.yml",
                             "plugins/Slimefun/configSFLAddons.yml"}
            immutable = {n: h for n, h in original_hashes.items() if n != OLD_HELPER
                         and (n.endswith(".jar") or n in fixed_configs or n.endswith("/paper-world.yml"))}
            receipt_path = work / "prepared-capture.json"
            result = {"schema": 1, "status": "PREPARED_VERIFIED_CAPTURE", "started_utc": started,
                "completed_utc": now(), "runtime_execution": "NOT_EXECUTED", "work_root": str(work),
                "runtime_root": str(runtime), "preparation_receipt": str(receipt_path),
                "baseline_inventory": str(baseline_path), "baseline_inventory_sha256": hash_file(baseline_path)[0]["sha256"],
                "source_artifact": {"id": ARTIFACT_ID, "run_id": ARTIFACT_RUN_ID, "job_id": ARTIFACT_JOB_ID,
                    "path": str(artifact), "bytes": OUTER_BYTES, "sha256": OUTER_SHA256,
                    "inner_sha256": INNER_SHA256, "inventory_sha256": INVENTORY_SHA256},
                "immutable_file_sha256": immutable, "initial_region_sha256": REGION_PINS,
                "original_file_sha256": original_hashes, "jdk": jdk,
                "quarantine": {"original_relative_path": OLD_HELPER, "path": str(quarantined), "bytes": 8991,
                    "sha256": OLD_HELPER_SHA256, "descriptor_sha256": OLD_DESCRIPTOR_SHA256},
                "tar_members": 1500, "declared_archived_entries": 1499, "unarchived_entries_not_created": excluded,
                "runtime_regular_files": 824, "runtime_regular_bytes": 428468052, "runtime_directories": 660,
                "post_copy_hash_verification": True, "original_archive_unchanged": True,
                "preparer_sha256": hash_file(Path(__file__))[0]["sha256"],
                "original_failure_remains": "FAIL"}
            write_json(receipt_path, result)
            return result
        except Exception as exc:
            write_json(work / "preparation-failure.json", {"status": "FAIL", "completed_utc": now(),
                "runtime_execution": "NOT_EXECUTED", "error_type": type(exc).__name__, "error": str(exc),
                "source_artifact_id": ARTIFACT_ID, "source_outer_sha256": OUTER_SHA256})
            raise


def _current_process_ids():
    for entry in Path("/proc").iterdir():
        if entry.name.isdigit():
            yield int(entry.name)


def _require_server_sessions_ended(witnesses):
    """Inspect identity only, scoped to the explicitly witnessed server launches."""
    if not witnesses:
        return
    sessions = {session for _, session, _ in witnesses}
    groups = {group for _, _, group in witnesses}
    try:
        for pid in _current_process_ids():
            require(type(pid) is int and pid > 0, "Invalid enumerated process ID")
            try:
                session = os.getsid(pid)
            except ProcessLookupError:
                # No tracked membership was observed before this PID vanished.
                continue
            except OSError as exc:
                raise RuntimeError(f"Cannot resolve process session/group identity for PID {pid}") from exc
            # Unrelated kernel processes can have zero identities. Recorded
            # server witnesses remain strictly positive and equal their PID.
            require(type(session) is int and session >= 0,
                    "Invalid observed process session/group identity")
            require(session not in sessions,
                    f"Surviving member of a recorded server session/process group: PID {pid}")
            try:
                group = os.getpgid(pid)
            except ProcessLookupError:
                # The successfully observed session was unrelated to our server.
                continue
            except OSError as exc:
                raise RuntimeError(f"Cannot resolve process session/group identity for PID {pid}") from exc
            require(type(group) is int and group >= 0, "Invalid observed process session/group identity")
            require(group not in groups,
                    f"Surviving member of a recorded server session/process group: PID {pid}")
    except OSError as exc:
        raise RuntimeError("Cannot enumerate process identities; collection refused") from exc


def _process_guard(work, receipt_paths):
    runtime = work / "runtime"
    prepared, preparation_hash, _ = read_json(work / "prepared-capture.json")
    require(prepared["work_root"] == str(work) and prepared["runtime_root"] == str(runtime),
            "Preparation path identity differs")
    evidence = safe_path(work / "evidence")
    require(evidence.is_dir(), "Missing observation evidence directory")
    paths = [safe_path(p) for p in receipt_paths]
    require(len(paths) == len(set(paths)) <= 2, "Duplicate/excess process receipts")
    starts = {p.name for p in evidence.glob("started-*.json")}
    boots = {p.name for p in evidence.glob("boot-*.json")}
    phase_records, witnesses = {}, []
    if not paths:
        require(not starts and not boots, "Phase evidence exists without a supplied final receipt")
        summary, summary_hash, _ = read_json(evidence / "run-summary.json")
        require(summary["runtime_root"] == str(runtime) and summary.get("result") == "FAIL"
                and summary.get("processes_started") == 0 and summary.get("all_processes_terminated") is True
                and summary.get("original_failure_remains") == "FAIL", "Missing explicit no-process failure receipt")
        run_id = summary["run_id"]
        phase_records["no_process_started"] = {"receipt_sha256": summary_hash["sha256"], "recorded_result": "FAIL"}
    else:
        inputs, input_hash, _ = read_json(work / "prepared-inputs.json")
        run_id = inputs["run_id"]
        require(starts and "started-initial.json" in starts
                and starts <= {"started-initial.json", "started-restart.json"}, "Unexpected/missing started phase")
        require(boots == {n.replace("started-", "boot-") for n in starts}
                and {p.name for p in paths} == boots and all(p.parent == evidence for p in paths),
                "Every started phase must have its supplied final receipt")
        for path in sorted(paths):
            phase = path.name.removeprefix("boot-").removesuffix(".json")
            marker, _, _ = read_json(evidence / f"started-{phase}.json")
            record, record_hash, _ = read_json(path)
            require(marker["run_id"] == record["run_id"] == run_id
                    and marker["phase"] == record["phase"] == phase, "Phase identity mismatch")
            require(record["runtime_root"] == str(runtime)
                    and record["preparation_receipt_sha256"] == preparation_hash["sha256"]
                    and record["prepared_inputs_sha256"] == input_hash["sha256"], "Boot input identity mismatch")
            require(record.get("process_terminated") is True and record.get("log_closed") is True,
                    "Process/log is not recorded closed")
            require(record.get("result") in {"PASS", "FAIL"} and record.get("original_failure_remains") == "FAIL",
                    "Missing recorded outcome/original failure")
            pid = record.get("pid")
            session, group = record.get("process_session_id"), record.get("process_group_id")
            no_child = record.get("process_started") is False and pid is None
            if no_child:
                require(record.get("process_exit_code") is None and record["result"] == "FAIL"
                        and session is None and group is None,
                        "Invalid no-child failure receipt")
            else:
                require(record.get("process_started") is True and type(pid) is int and pid > 0
                        and type(record.get("process_exit_code")) is int,
                        "Missing terminated PID/exit code")
                require(type(session) is int and type(group) is int and session == group == pid,
                        "Server session/group witness does not match its dedicated child PID")
                try:
                    os.kill(pid, 0)
                except ProcessLookupError:
                    pass
                except PermissionError:
                    raise RuntimeError("Recorded PID may still exist; collection refused")
                else:
                    raise RuntimeError("Recorded PID is still present; collection refused")
                witnesses.append((pid, session, group))
            console = evidence / f"console-{phase}.log"
            console_hash = None
            if console.exists():
                console_hash = hash_file(console, 64 * CHUNK)[0]["sha256"]
                require(record.get("console_sha256") == console_hash, "Closed console hash differs")
            else:
                require(no_child and record.get("console_sha256") is None, "Missing final console")
            phase_records[phase] = {"receipt_sha256": record_hash["sha256"], "recorded_result": record["result"],
                "pid": pid, "process_exit_code": record.get("process_exit_code"),
                "process_session_id": session, "process_group_id": group,
                "forced_kill": record.get("forced_kill"), "console_sha256": console_hash}
    _require_server_sessions_ended(witnesses)
    return {"run_id": run_id, "preparation_receipt_sha256": preparation_hash["sha256"], "phases": phase_records}


def collect_delta(work: Path, process_receipts: list[Path], output: Path, evidence_paths=()) -> dict:
    """Collect bounded changes after recorded termination; retain failures as failures.

    No recorded child is allowed only with an explicit FAIL/no-process summary.
    This does not grant a runtime verdict. The original GitHub artifact is bound
    by its identity and hash, without a dependency on private checkpoint storage.
    """
    work, output = safe_path(work), safe_path(output)
    runtime = work / "runtime"
    require(output.parent.is_dir() and output.is_relative_to(work) and not output.is_relative_to(runtime),
            "Delta output must be outside runtime beneath work")
    sidecar = output.with_suffix(output.suffix + ".receipt.json")
    require(not os.path.lexists(output) and not os.path.lexists(sidecar), "Delta output/receipt already exists")
    started = now()
    process_before = _process_guard(work, process_receipts)
    prepared, _, _ = read_json(work / "prepared-capture.json")
    baseline_path = safe_path(prepared["baseline_inventory"])
    require(baseline_path == work / "baseline-runtime-inventory.json", "Unexpected baseline path")
    baseline, baseline_hash, _ = read_json(baseline_path)
    require(baseline_hash["sha256"] == prepared["baseline_inventory_sha256"]
            and baseline["runtime_root"] == str(runtime) and baseline["source_outer_sha256"] == OUTER_SHA256,
            "Verified baseline identity differs")
    original, _ = hash_file(Path(prepared["source_artifact"]["path"]), 512 * CHUNK)
    require((original["bytes"], original["sha256"]) == (OUTER_BYTES, OUTER_SHA256), "Original artifact differs")
    inputs_path = work / "prepared-inputs.json"
    inputs = read_json(inputs_path)[0] if inputs_path.exists() else {}
    declared_new = {"runtime/" + relative_name(n) for n in inputs.get("expected_file_sha256", {})}
    mutable = ("runtime/full-stack-smoke-world/", "runtime/data-storage/", "runtime/plugins/", "runtime/config/",
               "runtime/logs/", "runtime/crash-reports/", "runtime/.paper/", "runtime/cache/")
    new_suffixes = {".json", ".log", ".gz", ".txt", ".yml", ".yaml", ".properties", ".dat", ".dat_old",
                   ".dat_new", ".mca", ".mcc", ".tmp", ".lock", ".db", ".db-wal", ".db-shm", ".db-journal", ".bin"}
    evidence_suffixes = {".json", ".log", ".txt", ".md", ".py", ".java", ".class", ".jar", ".yml", ".yaml",
                         ".mf", ".properties"}
    prior, final, identities, changed = baseline["entries"], {}, {}, []
    total = delta_bytes = 0
    for path in walk(runtime):
        name = relative_name(path.relative_to(work))
        if path.is_dir():
            final[name] = {"type": "directory"}
            require(name not in prior or prior[name]["type"] == "directory", "Runtime path type changed")
            if name not in prior:
                require(any((name + "/").startswith(p) for p in mutable), "Unexpected runtime directory")
            continue
        record, identity = hash_file(path)
        total += record["bytes"]
        require(total <= 1024 * CHUNK, "Final runtime exceeds byte bound")
        require(name not in prior or prior[name]["type"] == "file", "Runtime path type changed")
        if name not in prior and name not in declared_new:
            allowed = any(name.startswith(p) for p in mutable) and path.suffix.lower() in new_suffixes
            allowed |= name.startswith("runtime/data-storage/Slimefun/block-backups/") and path.suffix == ".zip"
            allowed |= name.startswith("runtime/hs_err_pid") and path.suffix == ".log"
            require(allowed, f"Unexpected new runtime file: {name}")
        final[name], identities[path] = record, identity
        if name not in prior or record != prior[name]:
            changed.append(name)
            delta_bytes += record["bytes"]
            require(delta_bytes <= 512 * CHUNK, "Runtime delta exceeds byte bound")
    removed = sorted(set(prior) - set(final))
    roots = [work / "evidence", work / "capture-provenance", work / "excluded-helper", Path(__file__).parent]
    roots.extend(Path(p) if Path(p).is_absolute() else work / relative_name(p) for p in evidence_paths)
    candidates = {p for p in work.iterdir() if p.is_file() and p.suffix.lower() in evidence_suffixes}
    for root in roots:
        root = safe_path(root)
        require(root.exists() and root != work and not root.is_relative_to(runtime)
                and not output.is_relative_to(root), "Missing/invalid evidence root")
        require(root.is_relative_to(work) or root.is_relative_to(REPOSITORY), "Evidence is outside work/repository")
        require(root != REPOSITORY, "Whole repository evidence refused")
        candidates.update(p for p in walk(root) if p.is_file() and "__pycache__" not in p.parts)
    evidence_files, evidence_bytes = {}, 0
    for path in sorted(candidates):
        require(path not in {output, sidecar} and path.suffix.lower() in evidence_suffixes,
                f"Unexpected evidence file: {path}")
        record, identity = hash_file(path)
        evidence_bytes += record["bytes"]
        require(evidence_bytes <= 128 * CHUNK and len(evidence_files) < MAX_ENTRIES, "Evidence exceeds bounds")
        if path.is_relative_to(work):
            name = "evidence/" + relative_name(path.relative_to(work))
        else:
            name = "source/" + relative_name(path.relative_to(REPOSITORY))
        require(name not in evidence_files, "Duplicate evidence archive name")
        evidence_files[name] = (path, record)
        identities[path] = identity
    require(_process_guard(work, process_receipts) == process_before, "Process receipts changed while scanning")
    checksums = {}
    with zipfile.ZipFile(output, "x", compression=zipfile.ZIP_DEFLATED, compresslevel=6, allowZip64=False) as archive:
        def put_json(name, value):
            data = (json.dumps(value, indent=2, sort_keys=True) + "\n").encode()
            archive.writestr(name, data)
            checksums[name] = {"bytes": len(data), "sha256": hashlib.sha256(data).hexdigest()}

        for name in changed:
            evidence_files["delta/" + name] = (work / name, final[name])
        for name, (path, expected) in sorted(evidence_files.items()):
            relative_name(name)
            with archive.open(name, "w") as target:
                copied, identity = hash_file(path, sink=target)
            require(copied == expected and identity == identities[path], "Input changed during packaging")
            checksums[name] = {"bytes": copied["bytes"], "sha256": copied["sha256"]}
        require(_process_guard(work, process_receipts) == process_before, "Process state changed during packaging")
        for path, identity in identities.items():
            require(file_identity(path.lstat()) == identity, "Input metadata changed during packaging")
        require({relative_name(p.relative_to(work)) for p in walk(runtime)} == set(final),
                "Runtime paths changed during packaging")
        put_json("metadata/final-runtime-inventory.json", {"schema": 1, "entries": final, "regular_bytes": total})
        put_json("metadata/runtime-delta.json", {"schema": 1, "baseline_sha256": baseline_hash["sha256"],
            "added_regular_files": [n for n in changed if n not in prior],
            "changed_regular_files": [n for n in changed if n in prior],
            "removed_paths": [{"path": n, "baseline": prior[n]} for n in removed],
            "added_directories": [n for n, e in final.items() if e["type"] == "directory" and n not in prior],
            "delta_regular_bytes": delta_bytes})
        receipt = {"schema": 1, "collection_status": "COMPLETE", "started_utc": started, "completed_utc": now(),
            "runtime_root": str(runtime), "runtime_verdict": "NOT_ASSESSED_BY_COLLECTOR",
            "original_failure_remains": "FAIL", "process_observations": process_before,
            "baseline_sha256": baseline_hash["sha256"], "source_artifact": prepared["source_artifact"],
            "source_archive_embedded": False, "private_checkpoint_dependency": False,
            "collector_sha256": hash_file(Path(__file__))[0]["sha256"],
            "runtime_changed_or_added_files": len(changed), "runtime_removed_paths": len(removed),
            "runtime_delta_bytes": delta_bytes, "evidence_bytes": evidence_bytes, "read_only_runtime": True}
        put_json("metadata/collection-receipt.json", receipt)
        put_json("metadata/file-checksums.json", {"schema": 1, "self_excluded": True, "files": checksums})
    # Reopen the finished ZIP before issuing a successful collection receipt.
    with zipfile.ZipFile(output) as archive:
        require(archive.testzip() is None, "Delta ZIP CRC verification failed")
        names = archive.namelist()
        require(len(names) == len(set(names)) and set(names) == set(checksums), "Delta ZIP member census differs")
        for name, expected in checksums.items():
            with archive.open(name) as source:
                digest, size = hashlib.sha256(), 0
                while data := source.read(CHUNK):
                    size += len(data)
                    require(size <= expected["bytes"], "Packaged entry exceeded bound")
                    digest.update(data)
            require(size == expected["bytes"] and digest.hexdigest() == expected["sha256"],
                    "Packaged entry checksum differs")
    archive_record = hash_file(output, 768 * CHUNK)[0]
    result = {"collection_status": "COMPLETE", "archive": str(output), **archive_record,
              "source_artifact_id": ARTIFACT_ID, "source_artifact_sha256": OUTER_SHA256,
              "original_failure_remains": "FAIL", "runtime_verdict": "NOT_ASSESSED_BY_COLLECTOR",
              "process_observations": process_before, "zip_crc_and_member_hashes_verified": True}
    write_json(sidecar, result)
    return result


def main():
    parser = argparse.ArgumentParser(description="Verify and stage the exact stopped #695 capture; never boot Java")
    parser.add_argument("--artifact", type=Path, required=True)
    parser.add_argument("--work", type=Path, required=True)
    parser.add_argument("--java-home", type=Path)
    args = parser.parse_args()
    result = prepare_capture(args.artifact, args.work, args.java_home)
    print(json.dumps({k: result[k] for k in ("status", "runtime_root", "preparation_receipt", "baseline_inventory_sha256")}))


if __name__ == "__main__":
    main()
