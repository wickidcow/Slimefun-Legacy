#!/usr/bin/env python3
"""Run a test-only Networks↔Fluffy integration probe on disposable r135/r136/r137/r138/r139/r140/r141/r142/r143/r144/r145/r146/r147 Paper 26.3 full-stack data.

The regular full-stack smoke has already booted and shut down cleanly twice.
This runner adds only a temporary test plugin, starts one more offline local Paper
process, and exercises the real registered ticker and Networks storage adapter.
It must never target an existing production Minecraft installation.
"""
from __future__ import annotations

import argparse
from contextlib import contextmanager, nullcontext
import hashlib
import importlib.util
import json
import os
import re
from pathlib import Path
import subprocess
import sys
import time
import uuid
import zipfile

HERE = Path(__file__).resolve().parent
BAD_LOG = re.compile(
    r"\[(?:[^\]\r\n]*/|\d{2}:\d{2}:\d{2} )?(?:ERROR|SEVERE|FATAL)\]|"
    r"\b(?:NoClassDefFoundError|NoSuchMethodError|LinkageError|AssertionError)\b|"
    r"Error occurred while (?:enabling|disabling)|Could not load plugin|"
    r"Thread failed main thread check|Cannot (?:read world|access entity state) asynchronously|"
    r"Could not pass event\b|generated an exception|Exception in thread|"
    r"(?:^|\s)(?:[\w$]+\.)*[\w$]*(?:Exception|Error|Throwable)(?::|$)", re.MULTILINE)
EXPECTED_VERSIONS = {
    "wickidcow/SF_FluffyMachines": ("SF_FluffyMachines26.2.16.jar", "3d5286877e2307b4b9bc48be886d14d75e6889c6"),
}
# Preserve published/historical r135-r152 Fluffy source identity. Only the
# published r153 coordinated bundle advances to reviewed merged main.
FLUFFY_R153 = ("SF_FluffyMachines26.2.16.jar", "9ce05a228a0ce14e69254115b90ec46e54eac6d9")
# 4.1.80/r154: merged Fluffy 26.2.18 including Quick Withdraw #39.
FLUFFY_R154 = ("SF_FluffyMachines26.2.18.jar", "bb1a50387e8dfe34c4c4e3b592038c81c51f53f0")
# Current v4.1.82 r156 candidate now pins the separately published Fluffy 26.2.23
# (release source 6ab7394). The v4.1.81 published r156 ZIP remains immutable.
# Never accept a different source version simply because the JAR has the same name.
FLUFFY_R156 = ("SF_FluffyMachines26.2.23.jar", "6ab739439c083bcaf8e7514d51c9b9b431fca31a")
# r157 selects independently verified, published v26.2.24 without rewriting r156.
FLUFFY_R157 = ("SF_FluffyMachines26.2.24.jar", "7d6f363d55b96e5a043ea20627f68b208a48e448")
FLUFFY_R158 = ("SF_FluffyMachines26.2.25.jar", "8a285969beca91be916a6693eecca0c3a0958c7d")
# r159 adopts the separately published Foundry conservation release; preserve r158/v83.
FLUFFY_R159 = ("SF_FluffyMachines26.2.26.jar", "a9f4ccbafc450018d2193f90f3ae1a9dc975d9c1")
NETWORK_VERSIONS = {
    135: ("SF_Networks1.0.54.jar", "c24064cbeafe4f112c7d46bf3de5617fa151d88d"),
    136: ("SF_Networks1.0.55.jar", "bcdef34d362dc74aa1aab23c8961a629daa79950"),
    # r137/r138 change only MagicExpansion; keep the exact r136 storage adapters.
    137: ("SF_Networks1.0.55.jar", "bcdef34d362dc74aa1aab23c8961a629daa79950"),
    138: ("SF_Networks1.0.55.jar", "bcdef34d362dc74aa1aab23c8961a629daa79950"),
    139: ("SF_Networks1.0.57.jar", "f5486918ab7e115298b453dc23e26a2225aedaba"),
    140: ("SF_Networks1.0.58.jar", "4ebecea309e89cc60fc4f6d932505312b5468ed1"),
    141: ("SF_Networks1.0.59.jar", "560d590095206a8159d82c70e7cabe6d16aaa0d8"),
    142: ("SF_Networks1.0.59.jar", "560d590095206a8159d82c70e7cabe6d16aaa0d8"),
    143: ("SF_Networks1.0.60.jar", "d41d362c8b71073dca41abc24f6ef6a5a8688fff"),
    # r144 updates only CrystamaeHistoria and MobCapturer; retain the r143 storage adapters.
    144: ("SF_Networks1.0.60.jar", "d41d362c8b71073dca41abc24f6ef6a5a8688fff"),
    # r145 repairs GeneticChickEngineering startup; retain the r143 storage adapters.
    145: ("SF_Networks1.0.60.jar", "d41d362c8b71073dca41abc24f6ef6a5a8688fff"),
    # r146 changes only MagicExpansion; retain the r143 storage adapters.
    146: ("SF_Networks1.0.60.jar", "d41d362c8b71073dca41abc24f6ef6a5a8688fff"),
    # r147 updates SlimeHUD only; preserve the released storage pair.
    147: ("SF_Networks1.0.60.jar", "d41d362c8b71073dca41abc24f6ef6a5a8688fff"),
    # r148 updates SlimeHUD only; retain the verified 1.0.60 storage adapter.
    148: ("SF_Networks1.0.60.jar", "d41d362c8b71073dca41abc24f6ef6a5a8688fff"),
    # r149 advances only the published Networks maintenance JAR.
    149: ("SF_Networks1.0.61.jar", "9bf9f48b49dbedbf9e617ca840d9ccd57cf0c717"),
    # r150 changes only MagicExpansion; keep exact published Networks 1.0.61.
    150: ("SF_Networks1.0.61.jar", "9bf9f48b49dbedbf9e617ca840d9ccd57cf0c717"),
    # Diagnostic r151 integrates tested 1.0.62 transfer and Auto Crafter dirty-write fixes.
    151: ("SF_Networks1.0.62.jar", "288640e6dbf907a6ba238d98af206aab2d56f92b"),
    # r152 recognizes final merged Networks 1.0.62, not the staging PR SHA.
    152: ("SF_Networks1.0.62.jar", "79e4c0116cc4b4683c668a4920e67692f925b83f"),
    # r153 candidate uses the published Networks 1.0.63 release source.
    153: ("SF_Networks1.0.63.jar", "ea5777ce58c45c3c3cd4789bd155164ccbb5336b"),
    # r154 uses separately validated Networks 1.0.64 with distinct post-v1.0.63 source.
    154: ("SF_Networks1.0.64.jar", "1d46a1afd04ceae7f04c7e0849397350ce273ec5"),
    # r155 changes only Cultivation / HotbarPets, retaining the verified storage pair.
    155: ("SF_Networks1.0.64.jar", "1d46a1afd04ceae7f04c7e0849397350ce273ec5"),
    # Current v4.1.82 r156 candidate pins official Networks v1.0.65
    # (release source 8853a85), distinct from the historical v4.1.81 archive.
    156: ("SF_Networks1.0.65.jar", "8853a85c99acdb22c8d05d93f010272889922c9d"),
    # r157 current official Networks v1.0.66.
    157: ("SF_Networks1.0.66.jar", "97453ab06f9ff86baf180498406500e172c9facb"),
    158: ("SF_Networks1.0.68.jar", "9757e25a9e7f63588c7d94813dd02323bf3054d9"),
    # r159 advances only FluffyMachines; retain the exact r158 Networks release.
    159: ("SF_Networks1.0.68.jar", "9757e25a9e7f63588c7d94813dd02323bf3054d9"),
    # r160 selects the official test-API successor; retain the r159 Fluffy release.
    160: ("SF_Networks1.0.70.jar", "5f1823ef3bfdf48dd7138fc8dff76f68d3062c51"),
}


def sha256(path: Path) -> str:
    return hashlib.sha256(path.read_bytes()).hexdigest()


def expected_core_version(properties: Path) -> str:
    """Read the expected version from the checked-out source, never the running plugin."""
    values = [line.partition("=")[2].strip()
              for line in properties.read_text(encoding="utf-8").splitlines()
              if line.partition("=")[0].strip() == "projectVersion"]
    if len(values) != 1 or re.fullmatch(r"[0-9]+\.[0-9]+\.[0-9]+", values[0]) is None:
        raise RuntimeError("Native conservation test requires one valid projectVersion in gradle.properties")
    return values[0]


def validated_core_version(value: str, label: str) -> str:
    if re.fullmatch(r"[0-9]+\.[0-9]+\.[0-9]+", value or "") is None:
        raise RuntimeError(f"Native conservation test requires a valid {label} core version")
    return value


def prepare(work: Path, bundle: Path, java: Path, runtime_core_version: str | None = None) -> dict | None:
    with zipfile.ZipFile(bundle) as archive:
        manifest = json.loads(archive.read("SF_ADDON_MANIFEST.json"))
    revision = manifest.get("bundle_revision")
    if type(revision) is not int or revision not in NETWORK_VERSIONS:
        raise RuntimeError(f"Native conservation test requires r135, r136, r137, r138, r139, r140, r141, r142, r143, r144, r145, r146, r147, r148, r149, r150, r151, r152 or r153 or r154 or r155 or r156 or r157 or r158 or r159 or r160; found bundle revision {revision!r}")
    expected_versions = dict(EXPECTED_VERSIONS)
    if revision in (153, 154, 155, 156, 157, 158, 159, 160):
        expected_versions["wickidcow/SF_FluffyMachines"] = (
            FLUFFY_R159 if revision in (159, 160)
            else FLUFFY_R158 if revision == 158
            else FLUFFY_R157 if revision == 157
            else FLUFFY_R156 if revision == 156
            else FLUFFY_R154 if revision in (154, 155)
            else FLUFFY_R153
        )
    expected_versions["wickidcow/SF_NetworksExp"] = NETWORK_VERSIONS[revision]

    workspace = (Path.cwd() / "build").resolve()
    if not work.is_relative_to(workspace) or work.name != "full-stack-26.3":
        raise RuntimeError("Refusing to run outside a disposable build/full-stack-26.3 directory")
    if not (work / "smoke-result.txt").is_file() or not (work / "server.jar").is_file():
        raise RuntimeError("A passing two-boot Paper 26.3 full-stack staging directory is required")
    if "runtime smoke: PASS" not in (work / "smoke-result.txt").read_text(encoding="utf-8"):
        raise RuntimeError("Full-stack baseline did not pass before the native interoperability probe")
    if not (work / "eula.txt").is_file() or not (work / "server.properties").is_file():
        raise RuntimeError("Disposable test server fixture is incomplete")

    source_core_version = expected_core_version(Path.cwd() / "gradle.properties")
    core_version = validated_core_version(
        runtime_core_version if runtime_core_version is not None else source_core_version,
        "expected runtime",
    )

    rows = {row["repository"]: row for row in manifest["addons"]}
    resolved = {}
    for repo, (filename, commit) in expected_versions.items():
        row = rows.get(repo)
        if not row or row.get("jar") != filename or row.get("commit") != commit:
            raise RuntimeError(f"Exact r{revision} addon source mismatch: {repo}")
        binary = work / "plugins" / filename
        if not binary.is_file() or sha256(binary) != row.get("sha256"):
            raise RuntimeError(f"Staged addon JAR digest mismatch: {binary}")
        resolved[repo] = {"jar": filename, "commit": commit, "sha256": sha256(binary)}

    libraries = sorted({
        jar.resolve()
        for directory in ("libraries", "versions", "plugins")
        for jar in (work / directory).rglob("*.jar")
        if ".paper-remapped" not in jar.parts
    })
    if len(libraries) < 3:
        raise RuntimeError("Paper runtime libraries and staged addon JARs are missing")

    classes = work / "native-r135-probe-classes"
    if classes.exists() or (work / "plugins" / "R135FluffyNetworksProbe.jar").exists():
        raise RuntimeError("Refusing to overwrite a prior native integration probe")
    classes.mkdir()
    javac = java.with_name("javac")
    if not javac.is_file():
        raise RuntimeError(f"Missing complete Java 25 JDK: {javac}")
    command = [str(javac), "--release", "25", "-encoding", "UTF-8",
               "-cp", os.pathsep.join(map(str, libraries)), "-d", str(classes),
               str(HERE / "R135FluffyNetworksProbe.java")]
    result = subprocess.run(command, text=True, capture_output=True, check=False)
    (work / "native-r135-compile.log").write_text(result.stdout + result.stderr, encoding="utf-8")
    if result.returncode:
        raise RuntimeError("R135 native plugin did not compile; see native-r135-compile.log")

    plugin_jar = work / "plugins" / "R135FluffyNetworksProbe.jar"
    with zipfile.ZipFile(plugin_jar, "w", compression=zipfile.ZIP_DEFLATED) as archive:
        archive.write(HERE / "plugin.yml", "plugin.yml")
        for item in sorted(classes.rglob("*.class")):
            archive.write(item, item.relative_to(classes).as_posix())
    return {
        "status": "STARTED", "schema": 1, "bundle_revision": revision,
        "source_core_version": source_core_version,
        "expected_core_version": core_version,
        "plugin_jar_sha256": sha256(plugin_jar), "tested_addons": resolved,
        "core_jar_sha256": sha256(work / "plugins" / "Slimefun-Legacy-full-stack.jar"),
        "paper_server_sha256": sha256(work / "server.jar"),
    }


@contextmanager
def enabled_curios_fixture(work: Path):
    """Opt in only the already validated disposable boot, restoring exact config bytes."""
    workspace = (Path.cwd() / "build").resolve()
    if not work.resolve().is_relative_to(workspace) or work.name != "full-stack-26.3":
        raise RuntimeError("Refusing Curios fixture outside disposable full-stack directory")
    config = work / "plugins/Slimefun/configSFLAddons.yml"
    if not config.is_file() or config.is_symlink() or config.resolve().parent != (work / "plugins/Slimefun").absolute():
        raise RuntimeError("Curios fixture requires a regular local existing config")
    before = config.read_bytes()
    pattern = rb"(?m)^enabled:[ \t]*(?:true|false)[ \t]*(?=\r?$)"
    if len(re.findall(pattern, before)) != 1:
        raise RuntimeError("Curios fixture requires exactly one explicit root enabled boolean")
    try:
        config.write_bytes(re.sub(pattern, b"enabled: true", before))
        yield before
    finally:
        config.write_bytes(before)


def run(work: Path, java: Path, evidence: dict, timeout: int, verify_paxel: bool = False) -> None:
    log_file = work / "native-r135.console.log"
    result_file = work / "plugins" / "R135FluffyNetworksProbe" / "result.txt"
    if result_file.exists():
        raise RuntimeError("Stale probe evidence is forbidden")
    version = NETWORK_VERSIONS[evidence["bundle_revision"]][0].removeprefix("SF_Networks").removesuffix(".jar")
    fluffy_jar = evidence["tested_addons"]["wickidcow/SF_FluffyMachines"]["jar"]
    fluffy_match = (
        re.fullmatch(r"SF_FluffyMachines([0-9]+\.[0-9]+\.[0-9]+)\.jar", fluffy_jar)
        if isinstance(fluffy_jar, str) else None
    )
    if fluffy_match is None:
        raise RuntimeError("Native conservation test is missing a valid FluffyMachines bundle version")
    core_version = evidence.get("expected_core_version")
    if not isinstance(core_version, str) or re.fullmatch(r"[0-9]+\.[0-9]+\.[0-9]+", core_version) is None:
        raise RuntimeError("Native conservation test is missing a valid expected core version")
    evidence["paxel_recipe_selection"] = "REQUIRED" if verify_paxel else "NOT_TESTED"
    command = [str(java), f"-Dalbion.probe.paxel={str(verify_paxel).lower()}",
               f"-Dalbion.probe.slimefun.version={core_version}",
               f"-Dalbion.probe.networks.version={version}",
               f"-Dalbion.probe.fluffy.version={fluffy_match.group(1)}",
               "-Dterminal.jline=false", "-Dterminal.ansi=false",
               "-Xms768M", "-Xmx3G", "-jar", "server.jar", "--nogui"]

    proc = None
    output = None
    evidence["stage"] = "PROCESS_START"
    evidence["process"] = {
        "started": False, "pid": None, "terminated": False,
        "exit_code": None, "log_closed": True, "forced_kill": False,
        "command": command,
    }
    try:
        with log_file.open("w", encoding="utf-8") as output:
            evidence["process"]["log_closed"] = False
            proc = subprocess.Popen(command, cwd=work, stdin=subprocess.PIPE,
                                    stdout=output, stderr=subprocess.STDOUT, text=True)
            evidence["process"].update(started=True, pid=proc.pid)
            try:
                evidence["stage"] = "STARTUP"
                deadline = time.monotonic() + timeout
                started = False
                while time.monotonic() < deadline and proc.poll() is None:
                    log = log_file.read_text(encoding="utf-8", errors="replace")
                    if "Done (" in log and "R135 native integration probe ready" in log:
                        started = True
                        break
                    if "Error occurred while enabling" in log or "Could not load plugin" in log:
                        break
                    time.sleep(1)
                if not started:
                    raise RuntimeError("R135 integration plugin did not enable and start; inspect native-r135.console.log")
                evidence["stage"] = "NATIVE_COMMAND"
                assert proc.stdin is not None
                proc.stdin.write("r135probe run\n")
                proc.stdin.flush()
                while time.monotonic() < deadline and proc.poll() is None and not result_file.is_file():
                    time.sleep(1)
                if not result_file.is_file():
                    raise RuntimeError("R135 native integration command did not produce evidence")
                result = result_file.read_text(encoding="utf-8").splitlines()
                evidence["result"] = result[0] if result else "FAIL"
                evidence["detail"] = result[1] if len(result) > 1 else "no reason reported"
            except Exception:
                evidence["failure_stage"] = evidence["stage"]
                raise
            finally:
                evidence["stage"] = "PROCESS_SHUTDOWN"
                pending_error = sys.exc_info()[1]
                try:
                    if proc.poll() is None:
                        if proc.stdin:
                            try:
                                proc.stdin.write("stop\n")
                                proc.stdin.flush()
                            except (BrokenPipeError, OSError):
                                pass
                        try:
                            proc.wait(timeout=90)
                        except subprocess.TimeoutExpired:
                            evidence["process"]["forced_kill"] = True
                            proc.kill()
                            proc.wait(timeout=20)
                    if proc.stdin:
                        proc.stdin.close()
                except Exception as shutdown_error:
                    evidence["process"]["shutdown_error"] = str(shutdown_error)
                    if pending_error is None:
                        raise
    finally:
        # This runs after the output context closes, including startup/command
        # errors. Recording provenance must not replace the native failure.
        pending_error = sys.exc_info()[1]
        try:
            evidence["process"]["log_closed"] = output is None or output.closed
            if proc is not None:
                code = proc.poll()
                evidence["process"].update(terminated=code is not None, exit_code=code)
                evidence["process_exit_code"] = code
            if evidence["process"]["log_closed"] and log_file.is_file():
                evidence["server_log_sha256"] = sha256(log_file)
        except Exception as provenance_error:
            evidence["process_provenance_error"] = str(provenance_error)
            if pending_error is None:
                raise

    evidence["stage"] = "COMPLETED_LOG_VALIDATION"
    completed_log = log_file.read_text(encoding="utf-8", errors="replace")
    validate_completed_log(completed_log)
    evidence["stage"] = "NATIVE_RECEIPT_VALIDATION"
    record_paxel_receipts(completed_log, evidence, verify_paxel)
    if evidence.get("result") == "PASS" and proc.returncode == 0:
        verify_chunk_trace(work, evidence)
    if proc.returncode != 0 or evidence.get("result") != "PASS":
        raise RuntimeError(f"Native Networks-Fluffy integration failed: {evidence.get('detail', 'unknown')}; see {log_file}")
    evidence["stage"] = "COMPLETE"


def verify_chunk_trace(work: Path, evidence: dict) -> None:
    """Verify the passive, pre-stop, bounded native diagnostic; never load a chunk."""
    path = work / "plugins" / "R135FluffyNetworksProbe" / "chunk-observations.txt"
    if path.is_symlink() or path.parent.is_symlink() or not path.is_file():
        raise RuntimeError("Required native chunk trace is missing or not a regular local file")
    payload = path.read_bytes()
    if not payload or len(payload) > 131072:
        raise RuntimeError("Native chunk trace has invalid bounded byte size")
    try:
        lines = payload.decode("utf-8").splitlines()
    except UnicodeDecodeError as exc:
        raise RuntimeError("Native chunk trace is not UTF-8") from exc
    keys = ("target_chunk", "radius", "world_uuid", "world_seed", "events_total",
            "actions_total", "generated_loads", "populates", "events_retained", "truncated")
    if len(lines) < 11 or lines[0] != "R135_CHUNK_TRACE_V1":
        raise RuntimeError("Native chunk trace has an unknown version")
    header = {}
    for key, row in zip(keys, lines[1:11], strict=True):
        name, separator, value = row.partition("=")
        if separator != "=" or name != key:
            raise RuntimeError("Native chunk trace header is out of order or incomplete")
        header[key] = value
    if header["target_chunk"] != "256,256" or header["radius"] != "16":
        raise RuntimeError("Native chunk trace does not describe the pinned original request")
    try:
        observed_world = str(uuid.UUID(header["world_uuid"]))
        world_seed = int(header["world_seed"])
        counts = {key: int(header[key]) for key in keys[4:9]}
    except (ValueError, TypeError, AttributeError) as exc:
        raise RuntimeError("Native chunk trace identity/count fields are invalid") from exc
    if observed_world != header["world_uuid"] or not (-(2**63) <= world_seed < 2**63):
        raise RuntimeError("Native chunk trace has an invalid world identity or seed")
    if any(value < 0 for value in counts.values()) or counts["events_retained"] > 256:
        raise RuntimeError("Native chunk trace counters exceed the bounded contract")
    if counts["generated_loads"] + counts["populates"] > counts["events_total"]:
        raise RuntimeError("Native chunk trace generation counters are inconsistent")
    if counts["actions_total"] < 3:
        raise RuntimeError("Native chunk trace did not record the pinned request/ticket actions")
    if header["truncated"] not in ("true", "false"):
        raise RuntimeError("Native chunk trace truncation flag is invalid")
    truncated = counts["events_total"] + counts["actions_total"] > counts["events_retained"]
    if (header["truncated"] == "true") != truncated:
        raise RuntimeError("Native chunk trace truncation receipt disagrees with event counters")
    if len(lines) != 11 + counts["events_retained"]:
        raise RuntimeError("Native chunk trace event count disagrees with saved lines")
    phases = []
    for row in lines[11:]:
        parts = row.split("|")
        try:
            elapsed_ms = int(parts[0])
        except (ValueError, IndexError) as exc:
            raise RuntimeError("Native chunk trace has an invalid elapsed timestamp") from exc
        if elapsed_ms < 0 or len(parts) not in (3, 8):
            raise RuntimeError("Native chunk trace has a malformed event")
        if parts[1] == "ACTION":
            if len(parts) != 3:
                raise RuntimeError("Native chunk trace action has malformed fields")
            phases.append(parts[2].split(" ", 1)[0])
        else:
            if len(parts) != 8 or parts[1] not in ("LOAD", "POPULATE"):
                raise RuntimeError("Native chunk trace has an unexpected event kind")
            try:
                uuid.UUID(parts[2])
                x, z = int(parts[3]), int(parts[4])
            except (ValueError, TypeError) as exc:
                raise RuntimeError("Native chunk trace event identity is malformed") from exc
            if abs(x - 256) > 16 or abs(z - 256) > 16:
                raise RuntimeError("Native chunk trace event lies outside observation bounds")
            if parts[5] not in ("true", "false") or parts[6] not in ("true", "false"):
                raise RuntimeError("Native chunk trace event thread/generation fields are invalid")
    if "REQUEST_BEGIN" not in phases:
        raise RuntimeError("Native chunk trace omitted the original generation request start")
    evidence["chunk_trace"] = {
        "path": "plugins/R135FluffyNetworksProbe/chunk-observations.txt",
        "sha256": hashlib.sha256(payload).hexdigest(),
        "size": len(payload),
        "world_uuid": observed_world,
        "world_seed": world_seed,
        "events_total": counts["events_total"],
        "generated_loads": counts["generated_loads"],
        "populates": counts["populates"],
        "actions_total": counts["actions_total"],
        "events_retained": counts["events_retained"],
        "truncated": truncated,
    }


def validate_completed_log(log: str) -> None:
    """Reject runtime failures even when they follow the probe's PASS result."""
    if BAD_LOG.search(log):
        raise RuntimeError("Native Networks-Fluffy integration recorded a runtime failure; "
                           "inspect native-r135.console.log")


def record_paxel_receipts(log: str, evidence: dict, required: bool) -> None:
    evidence["paxel_input_consumption"] = "REQUIRED" if required else "NOT_TESTED"
    if not required:
        return
    receipts = ["PAXEL_NATIVE_RECIPE_SELECTION PASS:"] + [
        f"PAXEL_NATIVE_INPUT_CONSUMPTION PASS: {item};" for item in ("ADVENTURERS_PAXEL", "PAXEL")
    ]
    if any(receipt not in log for receipt in receipts):
        raise RuntimeError("Required native Paxel selection/consumption receipt missing")
    evidence["paxel_recipe_selection"] = "PASS"
    evidence["paxel_input_consumption"] = "PASS"


def load_failure_retention():
    """Load the adjacent test-only collector without changing import search paths."""
    name = "slimefun_r135_failure_evidence"
    spec = importlib.util.spec_from_file_location(name, HERE / "failure_evidence.py")
    if spec is None or spec.loader is None:
        raise RuntimeError("Native failure-evidence collector is unavailable")
    module = importlib.util.module_from_spec(spec)
    sys.modules[name] = module
    spec.loader.exec_module(module)
    return module


def execute_probe(work: Path, java: Path, bundle: Path, evidence: dict,
                  timeout: int, verify_paxel: bool, retain_failure: bool = False) -> None:
    """Retain a failed stopped fixture before restoring its active configuration."""
    retention = load_failure_retention() if retain_failure else None
    original_config = None
    capture = None
    primary_error = None
    try:
        with enabled_curios_fixture(work) if verify_paxel else nullcontext() as original_config:
            try:
                run(work, java, evidence, timeout, verify_paxel)
            except Exception as error:
                primary_error = error
                evidence["probe_reported_result"] = evidence.get("result")
                evidence.update(result="FAIL", error=str(error), error_type=type(error).__name__)
                evidence.setdefault("failure_stage", evidence.get("stage", "UNKNOWN"))
                if retention is not None:
                    try:
                        capture = retention.capture_failure(
                            work, repo_root=HERE.parents[2], java=java, bundle=bundle,
                            evidence=evidence, original_config=original_config,
                        )
                        evidence["failure_retention"] = capture
                    except Exception as retention_error:
                        evidence["failure_retention"] = {
                            "status": "RETENTION_FAILED", "error": str(retention_error),
                            "error_type": type(retention_error).__name__,
                        }
                        print(f"Failure evidence retention failed: {retention_error}", file=sys.stderr)
                raise
    except Exception as error:
        if primary_error is None:
            evidence["probe_reported_result"] = evidence.get("result")
            evidence.update(result="FAIL", error=str(error), error_type=type(error).__name__)
            evidence.setdefault("failure_stage", "FIXTURE_CONFIGURATION")
        elif error is not primary_error:
            evidence.setdefault("secondary_errors", []).append({
                "stage": "FIXTURE_RESTORATION", "error": str(error),
                "error_type": type(error).__name__,
            })
            raise primary_error from error
        raise
    finally:
        # Restoration is deliberately outside the immutable stopped-tree tar.
        # Any archival/writeback problem remains secondary to the failed probe.
        pending_error = sys.exc_info()[1]
        if retention is not None and capture is not None:
            try:
                capture["restoration"] = retention.finalize_restoration(capture, work, original_config)
            except Exception as restoration_error:
                capture["restoration"] = {
                    "status": "RESTORATION_EVIDENCE_FAILED", "error": str(restoration_error),
                    "error_type": type(restoration_error).__name__,
                }
                print(f"Restored configuration evidence failed: {restoration_error}", file=sys.stderr)
        try:
            (work / "native-r135-result.json").write_text(
                json.dumps(evidence, indent=2) + "\n", encoding="utf-8")
            print(json.dumps(evidence, indent=2), flush=True)
        except Exception as write_error:
            if pending_error is None:
                raise
            print(f"Native failure receipt write failed: {write_error}", file=sys.stderr)


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--runtime-dir", type=Path, required=True)
    parser.add_argument("--bundle", type=Path, required=True)
    parser.add_argument("--timeout", type=int, default=420)
    parser.add_argument(
        "--expected-core-version",
        help="Exact Slimefun version staged in the disposable runtime; defaults to projectVersion",
    )
    parser.add_argument("--verify-paxel-recipes", action="store_true",
                        help="Require new candidate Paxel patterns; never use for historical released core")
    parser.add_argument("--retain-failure-evidence", action="store_true",
                        help="Retain the stopped disposable runtime on native probe failure")
    args = parser.parse_args()
    work = args.runtime_dir.resolve()
    java = Path(os.environ["JAVA_HOME"]) / "bin" / "java"
    if not java.is_file():
        raise RuntimeError("The native r135 test requires a complete JDK 25")
    evidence = prepare(work, args.bundle.resolve(), java, args.expected_core_version)
    execute_probe(work, java, args.bundle.resolve(), evidence,
                  args.timeout, args.verify_paxel_recipes, args.retain_failure_evidence)
    return 0


if __name__ == "__main__":
    try:
        sys.exit(main())
    except (OSError, ValueError, RuntimeError, zipfile.BadZipFile) as error:
        print(f"Native Networks-Fluffy conservation FAILED: {error}", file=sys.stderr)
        sys.exit(1)
