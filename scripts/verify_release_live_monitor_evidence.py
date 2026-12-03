#!/usr/bin/env python3
"""Offline acceptance of native monitor evidence for the exact release core bytes.

The collector freezes the latest exact-master workflow, verifies downloaded ZIP
identities and safe extraction, then rechecks run/job/artifact metadata. This
module revalidates the actual core, phase receipts, logs and saved baselines.
It never starts a server, accesses the network or grants publication permission.
"""
from __future__ import annotations

import hashlib
import io
import json
from pathlib import Path
import re
import stat
import sys
import uuid
import zipfile

ROOT = Path(__file__).resolve().parent.parent
if str(ROOT) not in sys.path:
    sys.path.insert(0, str(ROOT))

from scripts import collect_release_runtime_evidence as collector
from scripts.runtime.live_identity_monitor import run_probe as probe

WORKFLOW = ".github/workflows/native-live-identity-monitor.yml"
CORE_NAME = "Slimefun-Legacy-live-monitor.jar"
LANES = {
    "Paper": ("145", "64bc3219f7ee2a23ad79690c911bfc35767b2ce7383c78aa191980f7e383426a"),
    "Folia": ("30", "a49e498c4973edbd1aaac2ca72da72e06ad8d423842f6a9595fab60e33f07cab"),
}
ARTIFACT_JOBS = {"live-identity-monitor-core": "Build exact-source live monitor candidate"} | {
    f"native-live-monitor-{software}-26.3": f"Native live monitor on {software} 26.3 build {build}"
    for software, (build, _) in LANES.items()
}
BASELINES = {f"{kind}-{index}.bin" for kind in
             ("player", "chest", "machine-output", "machine-row", "drop") for index in range(2)}
IDENTITIES = {f"drop-{index}.uuid" for index in range(2)}
PROBE_CLASSES = {"io/github/wickidcow/validation/" + name + ".class" for name in (
    "NativeLiveIdentityMonitorProbe", "NativeLiveIdentityMonitorProbe$MenuBaseline",
    "NativeLiveIdentityMonitorProbe$DropBaseline", "NativeLiveMonitorUnload",
    "NativeAutomaticInventoryRepairProbe", "NativeKnowledgeTomeProbe", "NativeKnowledgeTomeProbe$Gate",
    "NativeKnowledgeTomeProbe$OwnerCheckedResearch")}


class LiveMonitorEvidenceError(ValueError):
    """Missing or inconsistent exact-release native monitor evidence."""


def require(condition: bool, message: str) -> None:
    if not condition:
        raise LiveMonitorEvidenceError(message)


def read(path: Path, limit: int = 128 * 1024 * 1024) -> bytes:
    require(stat.S_ISREG(path.lstat().st_mode) and path.stat().st_size <= limit,
            "Missing, unsafe or oversized native monitor evidence: " + path.name)
    data = path.read_bytes()
    require(len(data) <= limit, "Native monitor evidence grew beyond its limit")
    return data


def unique(pairs: list[tuple]) -> dict:
    result = {}
    for key, value in pairs:
        require(key not in result, "Duplicate native monitor JSON key")
        result[key] = value
    return result


def read_json(path: Path) -> dict:
    def nonfinite(value: str):
        raise LiveMonitorEvidenceError("Non-finite native monitor JSON number")
    result = json.loads(read(path, 8 * 1024 * 1024), object_pairs_hook=unique, parse_constant=nonfinite)
    require(isinstance(result, dict), "Expected native monitor JSON object")
    return result


def sha(data: bytes) -> str:
    return hashlib.sha256(data).hexdigest()


def validate_probe(path: Path, expected_sha: str) -> None:
    raw = read(path, 8 * 1024 * 1024)
    require(sha(raw) == expected_sha, "Installed native monitor probe bytes changed")
    with zipfile.ZipFile(io.BytesIO(raw)) as archive:
        entries = archive.infolist()
        names = set(archive.namelist())
        require(0 < len(entries) <= 256 and len(entries) == len(names)
                and sum(entry.file_size for entry in entries) <= 8 * 1024 * 1024
                and PROBE_CLASSES | {"plugin.yml"} <= names and archive.testzip() is None,
                "Native monitor probe archive or required classes are invalid")
        descriptor = archive.read("plugin.yml").decode("utf-8")
        for key, value in {"name": probe.PLUGIN, "version": "1.0.0",
                           "main": "io.github.wickidcow.validation.NativeLiveIdentityMonitorProbe",
                           "api-version": "1.21.11", "folia-supported": "true",
                           "depend": "[Slimefun]"}.items():
            fields = re.findall(r"(?m)^" + re.escape(key) + r":\s*([^\r\n]+)$", descriptor)
            require(fields == [value], "Native monitor probe descriptor mismatch: " + key)
        require(re.search(r"(?m)^  livemonitorprobe:\s*$", descriptor) is not None,
                "Native monitor probe command missing")
        for name in names:
            if name.endswith(".class"):
                content = archive.read(name)
                require(len(content) >= 8 and content[:8] == bytes.fromhex("cafebabe00000041"),
                        "Native monitor probe bytecode must target non-preview Java 21")


def validate_metadata(root: Path, expected_source: str) -> dict:
    run, jobs, artifacts = (read_json(root / name) for name in ("run.json", "jobs.json", "artifacts.json"))
    collector.validate_run(run, collector.REPOSITORY, expected_source, WORKFLOW, {"push", "workflow_dispatch"})
    require(collector.integer(run["repository"].get("id"))
            and run["repository"]["id"] == run["head_repository"].get("id"),
            "Native monitor repository identities differ")
    rows = jobs.get("jobs")
    require(isinstance(rows, list) and type(jobs.get("total_count")) is int
            and jobs["total_count"] == len(rows) == len(ARTIFACT_JOBS)
            and all(isinstance(row, dict) and collector.integer(row.get("run_attempt")) for row in rows)
            and {row.get("name") for row in rows} == set(ARTIFACT_JOBS.values()),
            "Missing or unexpected native monitor jobs")
    require(len({row.get("id") for row in rows}) == len(rows)
            and all(collector.integer(row.get("id")) for row in rows)
            and max(row.get("run_attempt", 0) for row in rows) == run["run_attempt"],
            "Native monitor job identities or attempts differ")
    records = artifacts.get("artifacts")
    require(isinstance(records, list) and type(artifacts.get("total_count")) is int
            and artifacts["total_count"] == len(records) == len(ARTIFACT_JOBS)
            and all(isinstance(row, dict) for row in records)
            and len({row.get("id") for row in records}) == len(records),
            "Missing, duplicate or unexpected native monitor artifacts")
    for name, job in ARTIFACT_JOBS.items():
        artifact = collector.artifact_for_job(artifacts, name, jobs, job, run)
        require(artifact.get("workflow_run", {}).get("head_branch") == "master"
                and collector.integer(artifact.get("size_in_bytes")),
                "Native monitor artifact branch or byte size mismatch")
    return run


def validate_boot(root: Path, boot: dict, *, source: str, version: str,
                  software: str, build: str, token: str, phase: str) -> None:
    require(boot.get("phase") == phase and type(boot.get("normal_shutdown_exit_code")) is int
            and boot["normal_shutdown_exit_code"] == 0, "Native monitor boot did not stop normally")
    require(isinstance(boot.get("result"), dict) and isinstance(boot.get("shutdown"), dict),
            "Native monitor boot receipt is incomplete")
    proof = root / "plugins" / probe.PLUGIN
    paths = {
        "result_sha256": proof / f"{phase}-result.json",
        "shutdown_sha256": proof / f"{phase}-shutdown.json",
        "console_sha256": root / f"{phase}-console.log",
        "clients_sha256": root / f"{phase}-clients.log",
        "native_log_sha256": root / f"{phase}-native.log",
    }
    raw = {key: read(path) for key, path in paths.items()}
    require(all(sha(data) == boot.get(key) for key, data in raw.items()),
            "Native monitor raw phase file checksum mismatch")
    result = read_json(paths["result_sha256"])
    shutdown = read_json(paths["shutdown_sha256"])
    require(result == boot.get("result") and shutdown == boot.get("shutdown"),
            "Native monitor embedded and raw receipts differ")
    probe.validate_result(result, source=source, version=version, software=software,
                          build=build, token=token, phase=phase)
    require(shutdown.get("token") == token and shutdown.get("phase") == phase
            and shutdown.get("server_stopping") is True, "Wrong native monitor shutdown receipt")
    probe.validate_logs(raw["console_sha256"].decode("utf-8"), raw["clients_sha256"].decode("utf-8"),
                        phase=phase, token=token)
    probe.validate_logs(raw["native_log_sha256"].decode("utf-8"), raw["clients_sha256"].decode("utf-8"),
                        phase=phase, token=token)


def verify_live_monitor_evidence(evidence_dir: Path, core: Path, expected_source: str) -> dict:
    require(re.fullmatch(r"[0-9a-f]{40}", expected_source) is not None, "Expected full release source")
    root = evidence_dir / "live-monitor"
    run = validate_metadata(root, expected_source)
    candidate = root / "live-identity-monitor-core"
    require(stat.S_ISDIR(candidate.lstat().st_mode)
            and {path.name for path in candidate.iterdir()} == {CORE_NAME, "metadata.json"},
            "Unexpected native monitor core artifact membership")
    tested_core = read(candidate / CORE_NAME)
    require(bool(tested_core) and tested_core == read(core), "Native monitor tested different release core bytes")
    metadata = read_json(candidate / "metadata.json")
    version = probe.retirement_helpers().validate_core(candidate / CORE_NAME, metadata, expected_source)
    digest = sha(tested_core)
    expected_bridges = [{"name": name, "version": "5.12.3", "sha256": checksum,
                         "url": f"https://github.com/ViaVersion/{name}/releases/download/5.12.3/{name}-5.12.3.jar"}
                        for name, checksum in probe.BRIDGES.items()]
    accepted = []
    for software, (build, server_sha) in LANES.items():
        lane = root / f"native-live-monitor-{software}-26.3"
        evidence = read_json(lane / "evidence.json")
        require(type(evidence.get("schema")) is int and evidence["schema"] == 1
                and evidence.get("status") == "PASS" and evidence.get("source_commit") == expected_source
                and evidence.get("core_version") == version and evidence.get("core_sha256") == digest,
                "Native monitor evidence does not identify the release core")
        require(evidence.get("software") == software and evidence.get("minecraft") == "26.3"
                and evidence.get("build") == build and evidence.get("server_sha256") == server_sha,
                "Native monitor server pin mismatch")
        require(evidence.get("client_protocol") == "26.1"
                and evidence.get("client_dependency") == "minecraft-protocol@1.68.0"
                and evidence.get("client_lock_sha256") == sha(read(probe.HERE / "client/package-lock.json"))
                and evidence.get("test_only_protocol_bridge") == expected_bridges
                and re.fullmatch(r"[0-9a-f]{64}", str(evidence.get("probe_sha256", ""))) is not None,
                "Native monitor test-only client provenance mismatch")
        validate_probe(lane / "plugins" / f"{probe.PLUGIN}.jar", evidence["probe_sha256"])
        boots = evidence.get("boots")
        require(isinstance(boots, list) and len(boots) == 2 and all(isinstance(row, dict) for row in boots),
                "Native monitor requires exactly two boot receipts")
        require(isinstance(boots[0].get("result"), dict), "Native monitor seed result is missing")
        token = boots[0].get("result", {}).get("token")
        require(isinstance(token, str) and str(uuid.UUID(token)) == token, "Invalid native monitor session token")
        for phase, boot in zip(("seed", "restart"), boots):
            validate_boot(lane, boot, source=expected_source, version=version,
                          software=software, build=build, token=token, phase=phase)
        proof = lane / "plugins" / probe.PLUGIN
        baseline = evidence.get("fixture_baseline_sha256")
        require(isinstance(baseline, dict) and set(baseline) == BASELINES
                and {path.name for path in proof.glob("*.bin")} == BASELINES,
                "Native monitor persisted baseline set is incomplete")
        require(all((data := read(proof / name)) and sha(data) == baseline[name] for name in BASELINES),
                "Native monitor persisted baseline bytes changed")
        identities = evidence.get("fixture_identity_sha256")
        require(isinstance(identities, dict) and set(identities) == IDENTITIES
                and {path.name for path in proof.glob("*.uuid")} == IDENTITIES,
                "Native monitor persisted drop identity set is incomplete")
        values = []
        for name in sorted(IDENTITIES):
            raw = read(proof / name, 128)
            value = raw.decode("utf-8")
            require(sha(raw) == identities[name] and str(uuid.UUID(value)) == value,
                    "Native monitor persisted drop identity bytes changed or are invalid")
            values.append(value)
        require(len(set(values)) == len(IDENTITIES), "Native monitor persisted drop identities are not distinct")
        require(not list(proof.glob("*-failure.txt")), "Native monitor fixture recorded a failure")
        accepted.append({"software": software, "build": build, "server_sha256": server_sha,
                         "boots": ["seed", "restart"], "evidence_sha256": sha(read(lane / "evidence.json"))})
    return {"status": "PASS_EXACT_RELEASE_LIVE_MONITOR", "source": expected_source,
            "core_sha256": digest, "workflow_run_id": run["id"], "run_attempt": run["run_attempt"],
            "lanes": accepted, "publication_authorization": False,
            "scope": "Read-only event-discovered source observations and separate automatic opened-inventory repair regression; not universal producer, addon or shop acceptance"}
