"""Re-run the v83 same-coordinate regression on one exact v84 runtime JAR.

Diagnostic only. Preserve the original addon and probe, including the new
modular replacement, and check their stopped SQLite state on every boot.
"""
import argparse
import hashlib
import json
import re
import shutil
import sqlite3
import tempfile
import zipfile
from pathlib import Path
from unittest.mock import patch

import candidate_core
import paper_smoke
from paper_smoke import digest
from storage_audit import decode_data, inspect_database, require

HEAD = "8c0c81538f77b08bceae05ed9bc242a572c6d1bf"
MERGE = "210411d401797b1a79b3425c56a4e57a683accad"
BRANCH = "integration/v84-doctor-verified-writes"
CORE = {
    "repository": "wickidcow/Slimefun-Legacy", "source": MERGE, "head_source": HEAD,
    "run_id": 49461675516, "artifact_id": 16843335561, "name": "Slimefun-Legacy-candidate.jar",
    "size": 9211876, "sha256": "a2790370eacfc85053dbc5bb2617242152a859cf72fb9e9df492b3548e82def4",
    "descriptor_version": "4.1.84",
}
# Build job 151383191507 passed. The published v83 aggregate failed.
# Require raw identity with the retained distribution and probe. Never use
# that run as a passing baseline or substitute a universal verification.
ADDON = {
    "repository": "wickidcow/SF_UltimateGen", "source": "f29fc10b56874e262992e5537a96c64a059d2685",
    "run_id": 49208746259, "artifact_id": 16716360062, "name": "SF_UltimateGenerator3.0.0.jar",
    "size": 88356, "sha256": "eb0c6ab0243040e5dc425b0104b1e560435454cdcf32986f6fd6464383173033",
    "probe_artifact_id": 16715971570, "probe_size": 132297,
    "probe_sha256": "89725284444dff82c917ccef8bf0b8ad2b92058f4baa7437fd1942e2ab8778c5",
}
FIXTURE = "bdabe4468e4a49df3e20516b93b7538196e37400"
LANES = ("purpur-26.3", "paper-26.4")


def verify_producer(run, commit, archive):
    require(run["id"] == CORE["run_id"] and run["run_attempt"] == 1
            and run["event"] == "pull_request" and run["status"] == "completed"
            and run["conclusion"] == "success" and run["head_branch"] == BRANCH
            and run["head_sha"] == HEAD and run["path"] == ".github/workflows/build-sfl-addons-compat-bundle.yml"
            and run["repository"]["full_name"] == CORE["repository"]
            and run["repository"]["id"] == run["head_repository"]["id"] == 1309316921
            and any(pr["number"] == 747 and pr["base"]["ref"] == "master" and pr["head"]["ref"] == BRANCH
                    for pr in run["pull_requests"]), "Unreviewed producer run")
    require(commit["sha"] == MERGE and commit["tree"]["sha"] == "01a2e55891ec2d9bc67b0c853e3f917b26769919"
            and [p["sha"] for p in commit["parents"]] == ["426d9a6bcd9f2085c0483ff8880ec8819e602b4a", HEAD],
            "Wrong PR checkout")
    require(archive["id"] == CORE["artifact_id"] and archive["name"] == "sfl-26.3-candidate-core"
            and archive["expired"] is False and archive["size_in_bytes"] == 8282228
            and archive["digest"] == "sha256:beff1785854da0a405f5875a2df7854094b404b8763f9bff694b61f86959c189"
            and archive["workflow_run"]["id"] == CORE["run_id"] and archive["workflow_run"]["head_sha"] == HEAD,
            "Unexpected producer archive")


def verify_inputs():
    verify_producer(*(json.loads(Path(f"core-{name}.json").read_text()) for name in ("run", "checkout", "artifact")))
    core = Path("inputs") / CORE["name"]
    addon = Path("addon/build/libs") / ADDON["name"]
    probe = Path("addon/build/runtime-probe/UltimateGeneratorsRuntimeProbe.jar")
    candidate_core.checked_file(core, CORE, "Core")
    candidate_core.checked_file(addon, ADDON, "Rebuilt addon")
    candidate_core.checked_file(probe, {"size": ADDON["probe_size"], "sha256": ADDON["probe_sha256"]}, "Rebuilt probe")
    with zipfile.ZipFile(core) as jar:
        properties = jar.read("git.properties").decode().splitlines()
        for key, value in (("git.branch", BRANCH), ("git.commit.id", MERGE), ("git.source.commit", MERGE),
                           ("git.build.version", CORE["descriptor_version"])):
            require([line for line in properties if line.startswith(key + "=")] == [key + "=" + value],
                    "Unexpected " + key)
    # Reuse only the two independently pinned server rows. The prior runner's
    # historical core/addon and production approval records are out of scope.
    lock_path = Path("fixture/compatibility/v84-resume-lock.json")
    require(digest(lock_path) == "c95f0c039ea65fcbcb7b24f8f6e695d1cafc3088da5ab72a65957d3b510fcb50",
            "Unexpected diagnostic runner lock")
    pins = json.loads(lock_path.read_text())
    paper_smoke.validate_reviewed_paper(pins["experimental_paper"])
    lanes = {"purpur-26.3": pins["lanes"]["purpur-26.3"], "paper-26.4": pins["experimental_paper"]}
    return {"scope": "diagnostic-only-replacement-725", "core": CORE, "addon": ADDON, "lanes": lanes}, core, addon, probe


def verify_server(lane, receipt, jar):
    paper = lane["software"] == "paper"
    url = lane["url"] if paper else "https://api.purpurmc.org/v2/purpur/26.3/2646/download"
    require(receipt["software"] == lane["software"] and receipt["minecraft"] == lane["minecraft"]
            and receipt["server_build"] == lane["build"] and receipt["server_url"] == url
            and receipt["channel"] == ("ALPHA" if paper else "pinned-experimental")
            and receipt["server_sha256"] == lane["sha256"], "Unexpected server receipt")
    require(jar.is_file() and not jar.is_symlink() and digest(jar) == lane["sha256"]
            and zipfile.is_zipfile(jar), "Wrong pinned launcher bytes")
    if paper:
        require(receipt["pin_source"] == lane["pin_source"] and jar.stat().st_size == lane["size"],
                "Unexpected experimental launcher provenance")
    algorithm = receipt["upstream_checksum_algorithm"]
    require(algorithm == "sha256" or (not paper and algorithm == "md5"), "Unknown upstream checksum algorithm")
    with jar.open("rb") as stream:
        require(hashlib.file_digest(stream, algorithm).hexdigest() == receipt["upstream_checksum"],
                "Upstream checksum mismatch")


def configure_flat_world(directory):
    path = directory / "server.properties"
    text = path.read_text()
    require("level-type=minecraft:flat\n" in text and "generator-settings=" not in text
            and "server-ip=127.0.0.1\n" in text, "Unexpected disposable server settings")
    settings = {"biome": "minecraft:plains", "features": False, "lakes": False,
                "layers": [{"block": "minecraft:bedrock", "height": 1}, {"block": "minecraft:dirt", "height": 2},
                           {"block": "minecraft:grass_block", "height": 1}]}
    path.write_text(text + "generator-settings=" + json.dumps(settings, separators=(",", ":")) + "\n")


def verify_clean(log):
    require(not re.search(r"\b(?:ERROR|FATAL|SEVERE)\]|Accessing poi chunk off-main|Watchdog", log, re.I),
            "Runtime error in completed log")
    require("Stopping server" in log and "Awaiting termination of I/O pool" in log,
            "Incomplete shutdown log")


def ender_state(db, files):
    """The original fixture audits only two positions. Check the third on a private copy."""
    location = "smoke-world;8199:170:8196"
    with tempfile.TemporaryDirectory() as tmp:
        for name, expected in files.items():
            require(name in {db.name + suffix for suffix in ("", "-shm", "-wal", "-journal")},
                    "Unexpected database sidecar")
            target = Path(tmp) / name
            shutil.copyfile(db.with_name(name), target)
            require(digest(target) == expected, "Stopped database changed")
        conn = sqlite3.connect((Path(tmp) / db.name).as_uri() + "?mode=ro", uri=True)
        try:
            conn.execute("PRAGMA query_only=ON")
            parents = list(conn.execute("SELECT sf_id FROM block_record WHERE loc=?", (location,)))
            stock = list(conn.execute("SELECT i_slot FROM block_inventory WHERE loc=?", (location,)))
            rows = list(conn.execute("SELECT data_key,data_val FROM block_data WHERE loc=?", (location,)))
            metadata = {key: decode_data(value) for key, value in rows}
            require(parents == [("SFUG_ENDER_CRYSTAL_GENERATOR",)] and not stock
                    and len(metadata) == len(rows) and metadata.get("sfug-replacement-probe") == "new-ender"
                    and metadata.get("energy-charge", "0") == "0", "Modular replacement mismatch")
            return {location: {"parent_ids": [parents[0][0]], "marker": metadata["sfug-replacement-probe"],
                               "charge": metadata.get("energy-charge", "0"), "inventory": stock}}
        finally:
            conn.close()


def inspect_stopped(directory, phase, software):
    storage = directory / "data-storage/Slimefun"
    db = storage / "block-storage.db"
    report = inspect_database(db, software)
    require((storage / ".clean-shutdown").read_text() == "Slimefun Legacy clean shutdown\n"
            and not report["errors"] and report["integrity"] == ["ok"] and not report["foreign_key_violations"]
            and len(report["replacement_rows"]) == 2, "Stopped storage audit failed")
    report["replacement_rows"].update(ender_state(db, report["database_files"]))
    report["phase"] = phase
    out = directory / f"storage-all-{phase}.json"
    out.write_text(json.dumps(report, indent=2, sort_keys=True) + "\n")
    return report["replacement_rows"], digest(out)


def run(lane_name):
    require(lane_name in LANES, "Unreviewed lane")
    lock, core, addon, probe = verify_inputs()
    lane = lock["lanes"][lane_name]
    work = Path("evidence") / lane_name
    original_boot = paper_smoke.boot
    phases = {}
    snapshots = []

    def checked_boot(directory, label, software, *, core_version):
        require(directory == work.resolve() and software == lane["software"]
                and core_version == CORE["descriptor_version"], "Wrong boot target")
        receipt = json.loads((directory / "runtime-receipt.json").read_text())
        verify_server(lane, receipt, directory / "paper.jar")
        if label == "first":
            configure_flat_world(directory)
        result = original_boot(directory, label, software, core_version=core_version)
        verify_clean((directory / f"{label}.console.log").read_text())
        rows, phases[label] = inspect_stopped(directory, label, software)
        snapshots.append(rows)
        require(rows == snapshots[0], "Persisted position or inventory bytes changed across restart")
        return result

    with patch.object(paper_smoke, "boot", checked_boot):
        paper_smoke.main(["--software", lane["software"], "--minecraft", lane["minecraft"],
                          "--server-build", str(lane["build"]), "--source", ADDON["source"],
                          "--core", str(core), "--addon", str(addon), "--probe", str(probe),
                          "--work", str(work)], core_candidate=CORE,
                         reviewed_paper=lane if lane_name == "paper-26.4" else None)
    require(tuple(phases) == paper_smoke.RUNTIME_PHASES and len(snapshots) == 4, "Incomplete native boots")
    result = candidate_core.verify_result(lock, lane_name, work)
    verify_server(lane, result["receipt"], work / "paper.jar")
    result.update(fixture=FIXTURE, stopped_audit_sha256=phases, replacement_rows=snapshots[-1])
    (work / "candidate-verification.json").write_text(json.dumps(result, indent=2, sort_keys=True) + "\n")
    print("DIAGNOSTIC_PASS", lane_name, CORE["sha256"])


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("lane", choices=LANES)
    run(parser.parse_args().lane)
