#!/usr/bin/env python3
"""Run at most two normal recovery observations on a fresh, verified capture copy.

The retained original #695 failure is authoritative regardless of this result.
No endpoint, authentication, POI, block, ticket or world data repair is performed.
"""
from __future__ import annotations

import argparse
from datetime import datetime, timezone
import hashlib
import importlib.util
import json
import os
from pathlib import Path
import re
import shutil
import signal
import socket
import subprocess
import sys
import time
import uuid
import zipfile

sys.dont_write_bytecode = True

import inspect_recovery_disk as disk
import prepare_capture

HERE = Path(__file__).resolve().parent
ROOT = HERE.parents[3]
GATE = ROOT / "scripts/runtime/r135_fluffy_networks/run_probe.py"
GATE_SHA256 = "30c2f1f5cf05f1792710e247bbfa0050477f9ce0ab35433f2903e14155c60a67"
MAX_LOG = 64 * 1024 * 1024
MAX_RECEIPT = 128 * 1024
STARTUP_SECONDS = 180
OBSERVATION_SECONDS = 120
SHUTDOWN_SECONDS = 90
PRE_READY_TERMINATE_SECONDS = 30
KILL_WAIT_SECONDS = 20
OVERALL_SECONDS = 14 * 60
CLEANUP_RESERVE_SECONDS = 150


def require(ok, message):
    if not ok:
        raise RuntimeError(message)


def sha(path):
    digest = hashlib.sha256()
    with Path(path).open("rb") as stream:
        for block in iter(lambda: stream.read(1024 * 1024), b""):
            digest.update(block)
    return digest.hexdigest()


def now():
    return datetime.now(timezone.utc).isoformat()


def write_json(path, value):
    with path.open("x", encoding="utf-8") as stream:
        json.dump(value, stream, indent=2)
        stream.write("\n")


def read_json(path, limit=MAX_RECEIPT):
    require(path.is_file() and not path.is_symlink() and path.stat().st_size <= limit,
            "Missing, nonregular or oversized JSON evidence: " + str(path))
    return json.loads(path.read_text(encoding="utf-8"))


def log_text(path):
    require(path.stat().st_size <= MAX_LOG, "Console exceeded evidence size bound")
    return path.read_text(encoding="utf-8", errors="replace")


def load_log_gate():
    require(sha(GATE) == GATE_SHA256, "Pinned completed-log validator changed")
    spec = importlib.util.spec_from_file_location("poi695_completed_log_gate", GATE)
    module = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(module)
    return module


def strict_gate(text, gate):
    gate.validate_completed_log(text)
    require(not re.search(r"Watchdog|Accessing poi chunk off-main|missing[^\n]*poi\s*chunk|"
                          r"poi\s*chunk[^\n]*missing", text, re.I),
            "POI/watchdog/missing-holder log failure")
    require("Enabling R135FluffyNetworksProbe" not in text
            and "R135 native integration probe ready" not in text,
            "Original native test helper unexpectedly enabled")


def snapshot_sources(evidence):
    target = evidence / "sources"
    target.mkdir()
    paths = sorted(p for p in HERE.rglob("*")
                   if p.is_file() and "__pycache__" not in p.parts)
    paths.extend([GATE, ROOT / "scripts/runtime/energy_location_capacity/compare_native_nbt.py"])
    result = {}
    for path in paths:
        relative = path.relative_to(ROOT)
        out = target / relative
        out.parent.mkdir(parents=True, exist_ok=True)
        shutil.copyfile(path, out)
        require(sha(path) == sha(out), "Diagnostic source copy changed")
        result[str(relative)] = sha(out)
    write_json(evidence / "source-manifest.json", result)
    return result


def compile_probe(work, prepared, expected):
    build = work / "evidence/build"
    build.mkdir()
    classes = build / "classes"
    classes.mkdir()
    runtime = Path(prepared["runtime_root"])
    source = HERE / "probe/Poi695RecoveryProbe.java"
    require(sha(source) == expected["probe_source_sha256"], "Reviewed Java observer source changed")
    implementation = runtime / "versions/26.3/paper-26.3.jar"
    require(sha(implementation) == expected["runtime_sha256"], "Captured implementation changed")
    classpath = [implementation] + sorted((runtime / "libraries").rglob("*.jar"))
    require(len(classpath) == 113, "Captured compilation classpath membership differs")
    hashes = {str(p.relative_to(runtime)): sha(p) for p in classpath}
    jdk = prepared["jdk"]
    command = [jdk["javac_path"], "--release", "25", "-encoding", "UTF-8", "-proc:none",
               "-classpath", os.pathsep.join(map(str, classpath)), "-d", str(classes), str(source)]
    write_json(build / "compile-command.json", command)
    receipt = {"result": "FAIL", "java_source_sha256": sha(source), "classpath_sha256": hashes,
               "jdk": jdk, "server_executed_by_build": False}
    try:
        with (build / "javac.stdout.txt").open("x") as out, (build / "javac.stderr.txt").open("x") as err:
            compiled = subprocess.run(command, stdout=out, stderr=err, timeout=60, check=False)
        receipt["javac_exit_code"] = compiled.returncode
        require(compiled.returncode == 0, "Observer compilation failed; see retained compiler logs")
        actual = {str(p.relative_to(classes)): sha(p) for p in sorted(classes.rglob("*.class"))}
        receipt["compiled_class_sha256"] = actual
        require(actual == expected["probe_class_sha256"], "Compiled observer differs from reviewed class bytes")
        jar = build / "Poi695RecoveryProbe.jar"
        command = [jdk["jar_path"], "--create", "--file", str(jar),
                   "--manifest", str(HERE / "probe/MANIFEST.MF"),
                   "-C", str(classes), ".", "-C", str(HERE / "probe"), "plugin.yml"]
        write_json(build / "jar-command.json", command)
        with (build / "jar.stdout.txt").open("x") as out, (build / "jar.stderr.txt").open("x") as err:
            packaged = subprocess.run(command, stdout=out, stderr=err, timeout=20, check=False)
        receipt["jar_exit_code"] = packaged.returncode
        require(packaged.returncode == 0, "Observer packaging failed; see retained packager logs")
        with zipfile.ZipFile(jar) as archive:
            require(archive.testzip() is None, "Observer archive CRC differs")
            require(b"paperweight-mappings-namespace: mojang" in archive.read("META-INF/MANIFEST.MF"),
                    "Observer mappings metadata missing")
            require(archive.read("plugin.yml") == (HERE / "probe/plugin.yml").read_bytes(),
                    "Observer descriptor changed in packaging")
            packaged_classes = {n: hashlib.sha256(archive.read(n)).hexdigest()
                                for n in archive.namelist() if n.endswith(".class")}
            require(packaged_classes == actual, "Packaged observer classes changed")
        receipt.update(result="PASS", jar=str(jar), jar_bytes=jar.stat().st_size, jar_sha256=sha(jar))
        return jar
    except Exception as exc:
        receipt.update(error_type=type(exc).__name__, error=str(exc))
        raise
    finally:
        write_json(build / "build-receipt.json", receipt)


def properties_values(raw):
    values = {}
    for line in raw.decode("utf-8").splitlines():
        if not line or line.startswith(("#", "!")):
            continue
        require("=" in line and not line.endswith("\\"), "Unsupported server-property syntax")
        key, val = line.split("=", 1)
        require(key and key == key.strip() and key not in values, "Invalid or duplicate server property")
        values[key] = val
    return values


def properties_digest(values):
    # Bind every stored value without publishing the generated management secret.
    return hashlib.sha256(json.dumps(values, sort_keys=True, separators=(",", ":")).encode()).hexdigest()


def configure_inputs(work, captured, jar, source_hashes, run_id):
    runtime = Path(captured["runtime_root"])
    for relative, digest in captured["immutable_file_sha256"].items():
        require(sha(runtime / relative) == digest, "Prepared immutable input changed: " + relative)
    for relative, digest in captured["initial_region_sha256"].items():
        require(sha(runtime / relative) == digest, "Original target region changed before launch")
    require(not (runtime / "plugins/R135FluffyNetworksProbe.jar").exists(),
            "Original helper was not quarantined")
    properties = runtime / "server.properties"
    require(properties.is_file() and not properties.is_symlink() and properties.stat().st_size <= 65536,
            "Invalid captured server properties")
    before = properties.read_bytes()
    original = properties_values(before)
    require(original.get("level-name") == "full-stack-smoke-world"
            and original.get("pause-when-empty-seconds") in (None, "-1")
            and original.get("pause-when-empty") in (None, "-1"), "Captured world/pause profile differs")
    for key in ("enable-query", "enable-rcon", "management-server-enabled"):
        require(original.get(key) == "false", "Unexpected enabled listener: " + key)
    require("server-ip" in original and "server-port" in original, "Missing captured listener properties")
    with socket.socket(socket.AF_INET, socket.SOCK_STREAM) as listener:
        listener.bind(("127.0.0.1", 0))
        port = listener.getsockname()[1]
    replacements = {"server-ip": "127.0.0.1", "server-port": str(port)}
    lines = before.decode("utf-8").splitlines(keepends=True)
    after = "".join((line.split("=", 1)[0] + "=" + replacements[line.split("=", 1)[0]]
                     + ("\n" if line.endswith("\n") else ""))
                    if not line.startswith("#") and line.split("=", 1)[0] in replacements
                    else line for line in lines).encode("utf-8")
    changed = properties_values(after)
    require(changed == {**original, **replacements}, "Unexpected server-property change")
    properties.write_bytes(after)
    installed = runtime / "plugins/Poi695RecoveryProbe.jar"
    require(not installed.exists(), "Observer is already installed")
    shutil.copyfile(jar, installed)
    require(sha(installed) == sha(jar), "Installed observer differs")
    expected = dict(captured["immutable_file_sha256"])
    # Minecraft rewrites its timestamp comment at startup. All property values
    # remain guarded below; preserve actual file hashes as observations.
    expected.pop("server.properties", None)
    expected["plugins/Poi695RecoveryProbe.jar"] = sha(installed)
    java_home = Path(captured["jdk"]["home"])
    java_files = {name: sha(java_home / name)
                  for name in ("bin/java", "bin/javac", "bin/jar", "lib/modules", "release")}
    result = {"schema": 1, "run_id": run_id, "runtime_root": str(runtime), "port": port,
        "prepared_at_utc": now(), "preparation_receipt_sha256": sha(Path(captured["preparation_receipt"])),
        "baseline_inventory_sha256": captured["baseline_inventory_sha256"],
        "source_artifact": captured["source_artifact"], "jdk": captured["jdk"],
        "java_file_sha256": java_files, "expected_file_sha256": expected, "source_sha256": source_hashes,
        "server_properties": {"before_sha256": hashlib.sha256(before).hexdigest(),
            "after_sha256": sha(properties), "changed_keys": replacements,
            "complete_property_map_sha256": properties_digest(changed),
            "authentication_and_endpoints_changed": False},
        "phase_order": ["initial", "restart"], "original_failure_remains": "FAIL"}
    write_json(work / "prepared-inputs.json", result)
    return result


def verify_inputs(work, prepared, prepared_sha):
    runtime = Path(prepared["runtime_root"])
    require(runtime == work / "runtime" and runtime.is_dir() and not runtime.is_symlink(),
            "Prepared runtime root differs")
    require(sha(work / "prepared-inputs.json") == prepared_sha, "Prepared inputs changed between phases")
    for relative, digest in prepared["source_sha256"].items():
        require(sha(ROOT / relative) == digest, "Reviewed diagnostic source changed")
    expected_jars = {name for name in prepared["expected_file_sha256"] if name.endswith(".jar")}
    observed_jars = {str(path.relative_to(runtime)) for path in runtime.rglob("*.jar")}
    require(observed_jars == expected_jars, "Frozen runtime JAR path set changed")
    for relative, digest in prepared["expected_file_sha256"].items():
        path = runtime / relative
        require(not path.is_symlink() and sha(path) == digest, "Immutable runtime input changed: " + relative)
    for relative, digest in prepared["java_file_sha256"].items():
        require(sha(Path(prepared["jdk"]["home"]) / relative) == digest, "Verified native JDK changed")
    properties = runtime / "server.properties"
    require(properties.is_file() and not properties.is_symlink() and properties.stat().st_size <= 65536,
            "Invalid runtime server properties")
    values = properties_values(properties.read_bytes())
    require(properties_digest(values) == prepared["server_properties"]["complete_property_map_sha256"],
            "Runtime server property values changed")
    require(values.get("server-ip") == "127.0.0.1" and values.get("server-port") == str(prepared["port"]),
            "Runtime loopback listener differs")
    require(not (runtime / "plugins/R135FluffyNetworksProbe.jar").exists(), "Original helper reappeared")
    for key in ("JAVA_TOOL_OPTIONS", "JDK_JAVA_OPTIONS", "_JAVA_OPTIONS"):
        require(not os.environ.get(key), "Unreviewed JVM injection option is set: " + key)
    with socket.socket(socket.AF_INET, socket.SOCK_STREAM) as listener:
        listener.bind(("127.0.0.1", prepared["port"]))


def validate_native(receipt, expected, run_id, phase, enable_id, previous_uuid=None):
    require(receipt.get("schema") == 1
            and receipt.get("classification") == "FOUR_POSITION_CONDITIONAL_RECOVERY_OBSERVATION"
            and receipt.get("run_id") == run_id and receipt.get("phase") == phase
            and receipt.get("enable_id") == enable_id, "Native observation identity differs")
    require(receipt.get("baseline_report_sha256") == expected["source_report_sha256"],
            "Native baseline report identity differs")
    require(receipt.get("result") == "PASS" and receipt.get("stage") == "COMPLETED"
            and receipt.get("primary_thread") is True
            and receipt.get("inspected_position_count") == 4
            and receipt.get("ordinary_chunk_load_requests") == 4, "Native observation did not complete exactly four positions")
    require(receipt.get("world_name") == expected["world_name"]
            and receipt.get("world_seed") == expected["world_seed"]
            and receipt.get("minecraft_version") == expected["minecraft_version"], "Native world/runtime identity differs")
    uuid.UUID(receipt["world_uuid"])
    if previous_uuid is not None:
        require(receipt["world_uuid"] == previous_uuid, "World UUID changed between phases")
    plugins = receipt.get("loaded_plugins", [])
    require(isinstance(plugins, list) and len(plugins) <= 128, "Native plugin inventory differs")
    core = [p for p in plugins if p.get("name") == "Slimefun"]
    require(len(core) == 1 and core[0].get("version") == expected["core_descriptor_version"]
            and core[0].get("enabled") is True, "Native core descriptor identity differs")
    require(not any(p.get("name") == "R135FluffyNetworksProbe" for p in plugins), "Original helper loaded")
    rows = receipt.get("observations", [])
    require(isinstance(rows, list) and len(rows) == 4, "Native observation count differs")
    for row, target in zip(rows, expected["positions"]):
        require(all(row.get(k) == v for k, v in target["world"].items())
                and row.get("chunk_x") == target["chunk"]["x"]
                and row.get("chunk_z") == target["chunk"]["z"]
                and row.get("section_y") == target["section_y"], "Native position set or order differs")
        require(row.get("phase") == phase and row.get("stage") == "VERIFIED"
                and row.get("native_status_key") == "minecraft:full", "Native phase/status differs")
        for key in ("primary_thread_before", "primary_thread_after", "owner_thread_before", "owner_thread_after",
                    "native_status_is_full", "block_state_matches", "poi_holder_present",
                    "poi_registry_key_present", "poi_key_matches"):
            require(row.get(key) is True, "Native observation guard failed: " + key)
        require(row.get("actual_block_id") == row.get("expected_block_id") == target["block_id"]
                and row.get("actual_block_properties") == row.get("expected_block_properties")
                == target["explicit_properties"], "Exact native block state differs")
        require(row.get("actual_poi_registry") == row.get("expected_poi_registry") == expected["poi_registry"]
                and row.get("actual_poi_key") == row.get("expected_poi_key") == target["poi_type"],
                "Exact native POI registry key differs")


def wait_exit(proc, seconds):
    deadline = time.monotonic() + seconds
    while proc.poll() is None and time.monotonic() < deadline:
        time.sleep(0.25)
    return proc.poll() is not None


def require_launch_witness(record):
    pid = record.get("pid")
    require(type(pid) is int and pid > 0
            and type(record.get("process_session_id")) is int
            and type(record.get("process_group_id")) is int
            and record["process_session_id"] == record["process_group_id"] == pid,
            "Missing or mismatched server launch session/group witness")


def cleanup_process(proc, result):
    """Never queue a console command before the normal startup marker."""
    if proc is None or proc.poll() is not None:
        result["cleanup_method"] = "NO_RUNNING_CHILD"
        return
    if result["startup_done"]:
        result["cleanup_method"] = "NORMAL_CONSOLE_STOP"
        try:
            proc.stdin.write("stop\n")
            proc.stdin.flush()
            result["stop_command_sent"] = True
        except (BrokenPipeError, OSError):
            result["stop_write_failed"] = True
        stopped = wait_exit(proc, SHUTDOWN_SECONDS)
    else:
        result["cleanup_method"] = "PROCESS_TERMINATE_BEFORE_STARTUP_READY"
        result["process_termination_fallback"] = True
        proc.terminate()
        stopped = wait_exit(proc, PRE_READY_TERMINATE_SECONDS)
    if not stopped:
        result["forced_kill"] = True
        proc.kill()
        proc.wait(timeout=KILL_WAIT_SECONDS)


def run_phase(work, prepared, prepared_sha, expected, gate, phase, deadline, predecessor=None):
    evidence = work / "evidence"
    runtime = Path(prepared["runtime_root"])
    run_id = prepared["run_id"]
    log_file = evidence / f"console-{phase}.log"
    record_file = evidence / f"boot-{phase}.json"
    start_file = evidence / f"started-{phase}.json"
    probe_file = runtime / "plugins/Poi695RecoveryProbe" / f"recovery-{phase}.json"
    require(not any(p.exists() for p in (log_file, record_file, start_file, probe_file)),
            "Phase already attempted or stale observation exists")
    command = [prepared["jdk"]["java_path"], f"-Dalbion.poi.phase={phase}", f"-Dalbion.poi.runId={run_id}",
               "-Dterminal.jline=false", "-Dterminal.ansi=false", "-Xms768M", "-Xmx3G",
               "-jar", "server.jar", "--nogui"]
    result = {"schema": 1, "run_id": run_id, "phase": phase, "result": "FAIL", "stage": "PREFLIGHT",
        "started_at_utc": now(), "runtime_root": str(runtime), "command": command,
        "runner_sha256": sha(__file__), "prepared_inputs_sha256": prepared_sha,
        "preparation_receipt_sha256": prepared["preparation_receipt_sha256"],
        "log_gate_sha256": GATE_SHA256, "original_failure_remains": "FAIL", "predecessor": predecessor,
        "process_started": False, "pid": None, "process_terminated": True, "process_exit_code": None,
        "process_session_id": None, "process_group_id": None,
        "log_closed": False, "forced_kill": False, "process_termination_fallback": False,
        "startup_done": False, "probe_ready": False, "observation_command_sent": False,
        "stop_command_sent": False}
    write_json(start_file, {"run_id": run_id, "phase": phase, "started_at_utc": now()})
    proc, pending = None, None
    try:
        with log_file.open("x", encoding="utf-8") as output:
            try:
                verify_inputs(work, prepared, prepared_sha)
                result["server_properties_before_sha256"] = sha(runtime / "server.properties")
                require(time.monotonic() < deadline - CLEANUP_RESERVE_SECONDS,
                        "Overall time budget exhausted before phase")
                result["stage"] = "STARTUP"
                proc = subprocess.Popen(command, cwd=runtime, stdin=subprocess.PIPE, stdout=output,
                                        stderr=subprocess.STDOUT, text=True, start_new_session=True)
                result.update(pid=proc.pid, process_started=True, process_terminated=False, stage="LAUNCH_WITNESS")
                result["process_session_id"] = os.getsid(proc.pid)
                result["process_group_id"] = os.getpgid(proc.pid)
                require_launch_witness(result)
                result["stage"] = "STARTUP"
                print(json.dumps({"phase": phase, "stage": "STARTUP", "pid": proc.pid}), flush=True)
                until = min(time.monotonic() + STARTUP_SECONDS, deadline - CLEANUP_RESERVE_SECONDS)
                ready_pattern = re.compile(r"POI695_RECOVERY_READY phase=" + re.escape(phase)
                    + r" runId=" + re.escape(run_id) + r" enableId=([0-9a-f-]{36})")
                enable_id = None
                while proc.poll() is None and time.monotonic() < until:
                    text = log_text(log_file)
                    result["startup_done"] = "Done (" in text
                    ready = ready_pattern.findall(text)
                    require(len(ready) <= 1, "Repeated observer readiness marker")
                    result["probe_ready"] = len(ready) == 1
                    strict_gate(text, gate)
                    if result["startup_done"] and result["probe_ready"]:
                        enable_id = str(uuid.UUID(ready[0]))
                        break
                    time.sleep(0.5)
                require(enable_id is not None, "Server and observer did not reach startup readiness")
                result["stage"] = "OWNER_THREAD_OBSERVATION"
                proc.stdin.write("poi695recovery verify\n")
                proc.stdin.flush()
                result["observation_command_sent"] = True
                until = min(time.monotonic() + OBSERVATION_SECONDS, deadline - CLEANUP_RESERVE_SECONDS)
                while proc.poll() is None and time.monotonic() < until and not probe_file.is_file():
                    strict_gate(log_text(log_file), gate)
                    time.sleep(0.5)
                require(probe_file.is_file(), "No fresh native observation receipt")
                probe = read_json(probe_file)
                result["native_receipt_sha256"] = sha(probe_file)
                result["native_receipt"] = probe
                shutil.copyfile(probe_file, evidence / f"native-{phase}.json")
                previous_uuid = None if predecessor is None else predecessor["world_uuid"]
                validate_native(probe, expected, run_id, phase, enable_id, previous_uuid)
                strict_gate(log_text(log_file), gate)
            except BaseException as exc:
                pending = exc
                result.update(failure_stage=result["stage"], primary_error_type=type(exc).__name__,
                              primary_error=str(exc)[:2048])
            finally:
                result["stage"] = "SHUTDOWN"
                # A final observed Done marker can permit normal cleanup after an earlier failure.
                try:
                    result["startup_done"] = result["startup_done"] or "Done (" in log_text(log_file)
                except BaseException as exc:
                    result["cleanup_log_error"] = str(exc)[:2048]
                    if pending is None:
                        pending = exc
                        result.setdefault("failure_stage", "SHUTDOWN_LOG_READ")
                finally:
                    # Log bounds/read errors must never bypass child termination.
                    try:
                        cleanup_process(proc, result)
                    except BaseException as exc:
                        result["cleanup_error"] = str(exc)[:2048]
                        if pending is None:
                            pending = exc
                        if proc is not None and proc.poll() is None:
                            result["forced_kill"] = True
                            proc.kill()
                            proc.wait(timeout=KILL_WAIT_SECONDS)
                    finally:
                        if proc is not None:
                            result["process_terminated"] = proc.poll() is not None
                            result["process_exit_code"] = proc.poll()
                            if proc.stdin is not None:
                                proc.stdin.close()
        result["log_closed"] = True
        if (runtime / "server.properties").is_file():
            result["server_properties_after_sha256"] = sha(runtime / "server.properties")
        result["stage"] = "COMPLETED_LOG_VALIDATION"
        strict_gate(log_text(log_file), gate)
        require(result["process_started"] and result["process_terminated"]
                and result["process_exit_code"] == 0 and result["stop_command_sent"]
                and not result["forced_kill"] and not result["process_termination_fallback"],
                "Server did not complete a normal observed startup and shutdown")
        require("Stopping server" in log_text(log_file), "Normal shutdown marker is absent")
        if pending is not None:
            raise pending
        require(sha(probe_file) == result["native_receipt_sha256"], "Native receipt changed after publication")
        result.update(result="PASS", stage="COMPLETE")
    except BaseException as exc:
        result.update(error_type=type(exc).__name__, error=str(exc)[:2048])
        result.setdefault("failure_stage", result["stage"])
    finally:
        # Reaping is recorded even when cleanup or completed-log validation rejects the phase.
        if proc is not None:
            result["process_terminated"] = proc.poll() is not None
            result["process_exit_code"] = proc.poll()
        result["log_closed"] = True
        result.update(completed_at_utc=now(), console_sha256=sha(log_file), console_bytes=log_file.stat().st_size)
        write_json(record_file, result)
    print(json.dumps({"phase": phase, "result": result["result"], "failure_stage": result.get("failure_stage"),
                      "observation_command_sent": result["observation_command_sent"],
                      "forced_kill": result["forced_kill"], "process_exit_code": result["process_exit_code"]}), flush=True)
    return result, record_file


def verify_predecessor(work, prepared, prepared_sha, boot_path, disk_path, gate, recorded):
    require(sha(boot_path) == recorded["boot_receipt_sha256"]
            and sha(disk_path) == recorded["disk_receipt_sha256"],
            "Initial phase receipts changed after their completed observations")
    boot = read_json(boot_path, 2 * MAX_RECEIPT)
    stopped = read_json(disk_path, 2 * MAX_RECEIPT)
    require(boot["result"] == stopped["result"] == "PASS"
            and boot["run_id"] == stopped["run_id"] == prepared["run_id"]
            and boot["phase"] == stopped["phase"] == "initial", "Initial phase did not qualify")
    require(boot["process_started"] and boot["process_terminated"] and boot["process_exit_code"] == 0
            and boot["log_closed"] and boot["stop_command_sent"] and not boot["forced_kill"]
            and not boot["process_termination_fallback"], "Initial process did not stop normally")
    require_launch_witness(boot)
    require(boot["prepared_inputs_sha256"] == prepared_sha == sha(work / "prepared-inputs.json")
            and boot["preparation_receipt_sha256"] == prepared["preparation_receipt_sha256"]
            == sha(work / "prepared-capture.json"), "Initial capture or experiment identity differs")
    require(boot["runner_sha256"] == sha(__file__)
            and boot["log_gate_sha256"] == GATE_SHA256 == sha(GATE),
            "Initial controller or completed-log gate identity differs")
    require(stopped["inspector_sha256"] == sha(HERE / "inspect_recovery_disk.py")
            and stopped["readers_sha256"] == sha(HERE / "readers.py")
            and stopped["fixture_sha256"] == sha(HERE / "four-positions.json"), "Stopped inspector inputs changed")
    runtime = Path(prepared["runtime_root"])
    for field, relative in (("block_region", "region/r.8.8.mca"), ("poi_region", "poi/r.8.8.mca")):
        path = runtime / "full-stack-smoke-world/dimensions/minecraft/overworld" / relative
        row = stopped[field]
        require(row["path"] == str(path) and row["bytes"] == path.stat().st_size and row["sha256"] == sha(path),
                "Inspected initial stopped region changed before restart")
    console = work / "evidence/console-initial.log"
    require(sha(console) == boot["console_sha256"], "Initial completed console changed")
    strict_gate(log_text(console), gate)
    require(sha(runtime / "plugins/Poi695RecoveryProbe/recovery-initial.json") == boot["native_receipt_sha256"],
            "Initial native receipt changed")
    return {"boot_receipt_sha256": sha(boot_path), "disk_receipt_sha256": sha(disk_path),
            "world_uuid": boot["native_receipt"]["world_uuid"]}


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--artifact", type=Path, required=True)
    parser.add_argument("--work", type=Path, required=True)
    args = parser.parse_args()
    work = args.work.absolute()
    require(not os.path.lexists(work), "Work directory must be fresh")
    deadline = time.monotonic() + OVERALL_SECONDS
    run_id = str(uuid.uuid4())
    report = {"schema": 1, "run_id": run_id, "result": "FAIL", "started_at_utc": now(),
        "classification": "CONDITIONAL_FOUR_POSITION_COPIED_WORLD_RECOVERY_ONLY",
        "original_failure_remains": "FAIL", "phases": [], "work": str(work),
        "no_manual_world_or_poi_repair": True, "maximum_phases": 2}
    prepared = None
    phase_paths = []
    try:
        for key in ("JAVA_TOOL_OPTIONS", "JDK_JAVA_OPTIONS", "_JAVA_OPTIONS"):
            require(not os.environ.get(key), "Unreviewed JVM injection option is set: " + key)
        captured = prepare_capture.prepare_capture(args.artifact, work)
        require(captured["status"] == "PREPARED_VERIFIED_CAPTURE", "Capture preparation did not pass")
        prepared = captured
        evidence = work / "evidence"
        evidence.mkdir(exist_ok=True)
        expected = disk.fixture()
        gate = load_log_gate()
        source_hashes = snapshot_sources(evidence)
        jar = compile_probe(work, captured, expected)
        configured = configure_inputs(work, captured, jar, source_hashes, run_id)
        prepared_sha = sha(work / "prepared-inputs.json")
        predecessor = None
        for phase in ("initial", "restart"):
            if phase == "restart":
                predecessor = verify_predecessor(work, configured, prepared_sha,
                    evidence / "boot-initial.json", evidence / "disk-initial.json", gate, report["phases"][0])
            boot, boot_path = run_phase(work, configured, prepared_sha, expected, gate, phase, deadline, predecessor)
            phase_paths.append(boot_path)
            row = {"phase": phase, "boot_result": boot["result"], "boot_receipt_sha256": sha(boot_path)}
            report["phases"].append(row)
            require(boot["process_terminated"] and boot["log_closed"], "Cannot inspect an active or uncertain runtime")
            stopped_path = evidence / f"disk-{phase}.json"
            stopped = disk.record_inspection(Path(captured["runtime_root"]), phase, run_id, stopped_path)
            row.update(disk_result=stopped["result"], disk_receipt_sha256=sha(stopped_path))
            require(boot["result"] == "PASS", "Boot phase failed; no later phase is permitted")
            require(stopped["result"] == "PASS", "Stopped disk observation failed; no restart is permitted")
        report["result"] = "PASS"
    except BaseException as exc:
        report.update(error_type=type(exc).__name__, error=str(exc)[:2048])
    finally:
        if prepared is not None:
            boots = [read_json(p, 2 * MAX_RECEIPT) for p in phase_paths]
            summary = {"run_id": run_id, "runtime_root": prepared["runtime_root"], "result": report["result"],
                "processes_started": sum(p["process_started"] for p in boots),
                "all_processes_terminated": all(p["process_terminated"] and p["log_closed"] for p in boots),
                "original_failure_remains": "FAIL", "error_type": report.get("error_type"), "error": report.get("error")}
            evidence = work / "evidence"
            evidence.mkdir(exist_ok=True)
            write_json(evidence / "run-summary.json", summary)
            try:
                collected = prepare_capture.collect_delta(work, phase_paths, work / "stopped-runtime-delta.zip",
                                                          evidence_paths=[evidence])
                report["stopped_evidence"] = collected
            except BaseException as exc:
                report.update(result="FAIL", collection_error_type=type(exc).__name__, collection_error=str(exc)[:2048])
        report["completed_at_utc"] = now()
        if work.is_dir() and not work.is_symlink():
            write_json(work / "result.json", report)
    print(json.dumps({"result": report["result"], "phases": report["phases"],
                      "original_failure_remains": "FAIL", "error": report.get("error"),
                      "collection_error": report.get("collection_error")}), flush=True)
    return 0 if report["result"] == "PASS" else 1


def terminate_requested(signum, frame):
    raise KeyboardInterrupt("Controller termination requested")


if __name__ == "__main__":
    signal.signal(signal.SIGTERM, terminate_requested)
    raise SystemExit(main())
