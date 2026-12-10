"""Issue 725 diagnostic for one combined core and the original SFUG fixture.

The addon and probe are local rebuilds. The immutable addon lock supplies the
reference bytes. The original storage, log and runtime verification stays in
the pinned fixture checkout. No attestation or release asset is generated.
"""
import argparse
import hashlib
import json
import re
import zipfile
from pathlib import Path

import candidate_core as candidate
import paper_smoke
from storage_audit import inspect_database
from paper_smoke import digest
from verify_universal_receipts import require

SOURCE = "360c4b083e3312b84c07a08c0ddb1298245d294d"
PRODUCER = "f94ebccc47165e6a344efba522656fcdbd7122a3"
BRANCH = "exp/v84-doctor-frames-273-20261210"
ADDON = "4d29d5587efb0c1171caef256f27e7b9fe5c0411"
FIXTURE = "af75bc2cd40068fa263e3e3e510095722ebed09f"
CORE = {
    "repository": "wickidcow/Slimefun-Legacy", "source": SOURCE,
    "run_id": 48534880038, "artifact_id": 16400896930,
    "name": "Slimefun-Legacy4.1.83.jar", "descriptor_version": "4.1.83",
    "size": 9062837, "sha256": "752bb38f67f71fb3583bedbbad720974ba8d2a23a42e987a4b46e97e70ab75d7",
}
LANES = ("paper-26.3", "purpur-26.3", "folia-26.3")
PURPUR_SHA256 = "e2ce89ba0b73103fad27ff6df86a8a01d32aea538821bddbdaa9a34048677d40"
FOLIA_SHA256 = "0c4cc7dd82c40bd1effa8a9c4cacfad55d41b7dc38377900957c961c2952c022"
SERVER_URLS = {
    "paper-26.3": "https://fill-data.papermc.io/v1/objects/2279e4e07120679c8847eee24565b37494b8189b7fd9f33767a3757f2f041364/paper-26.3-273.jar",
    "purpur-26.3": "https://api.purpurmc.org/v2/purpur/26.3/2646/download",
    "folia-26.3": f"https://fill-data.papermc.io/v1/objects/{FOLIA_SHA256}/folia-26.3-3.jar",
}


def verify_producer(run, commit, archive):
    require(run["id"] == CORE["run_id"] and run["run_attempt"] == 1
            and run["event"] == "push" and run["status"] == "completed"
            and run["conclusion"] == "success" and run["head_branch"] == BRANCH
            and run["head_sha"] == PRODUCER
            and run["path"] == ".github/workflows/doctor-frames-273.yml"
            and run["repository"]["full_name"] == CORE["repository"]
            and run["repository"]["id"] == run["head_repository"]["id"] == 1309316921,
            "Unreviewed producer run")
    require(commit["sha"] == PRODUCER and [p["sha"] for p in commit["parents"]] == [SOURCE]
            and commit["tree"]["sha"] == "6a8b9e172d9168649895b714b6d50de6895e35e2",
            "Producer checkout mismatch")
    require(archive["id"] == CORE["artifact_id"] and archive["name"] == "combined-doctor-test-input"
            and archive["expired"] is False and archive["size_in_bytes"] == 8144218
            and archive["digest"] == "sha256:e5e6f3fce9356cc7a89b30ade6d052cc746c0b8d2dc070a88110e6ff363b2b12"
            and archive["workflow_run"]["id"] == CORE["run_id"]
            and archive["workflow_run"]["head_sha"] == PRODUCER,
            "Unexpected combined core archive")


def diagnostic_lock():
    require(digest(candidate.LOCK) == "4e982b182cebe91442796635fcfef1519b97a9cb08f68b6836400f0354d12383",
            "Unexpected historical fixture lock")
    lock = json.loads(candidate.LOCK.read_text())
    candidate.validate_lock(lock)
    require(lock["lanes"]["purpur-26.3"] == {
        "software": "purpur", "minecraft": "26.3", "build": 2646, "sha256": PURPUR_SHA256,
    }, "Unexpected Purpur pin")
    require(lock["lanes"]["folia-26.3"]["build"] == paper_smoke.FOLIA_PIN == 3
            and lock["lanes"]["folia-26.3"]["sha256"] == paper_smoke.FOLIA_SHA256 == FOLIA_SHA256,
            "Unexpected original Folia pin")
    lock["core"] = CORE
    candidate.validate_lock(lock)
    return lock


def verify_inputs():
    verify_producer(*(json.loads(Path("core-" + name + ".json").read_text())
                      for name in ("run", "checkout", "artifact")))
    lock = diagnostic_lock()
    addon = lock["addon"]
    require(addon["source"] == ADDON and addon["run_id"] == 47720786641,
            "Unexpected reference build")
    # The core name in the fixture schema is logical. Keep the actual file and
    # producer archive names in the evidence to distinguish it from a release.
    core = Path("inputs/Slimefun-Legacy-doctor.jar")
    distribution = Path("addon/build/libs") / addon["name"]
    probe = Path("addon/build/runtime-probe/UltimateGeneratorsRuntimeProbe.jar")
    candidate.checked_file(core, CORE, "Combined core")
    candidate.checked_file(distribution, addon, "Local addon rebuild")
    require(probe.is_file() and not probe.is_symlink() and digest(probe) == addon["probe_sha256"],
            "Rebuilt probe differs from reference")
    with zipfile.ZipFile(core) as jar:
        properties = jar.read("git.properties").decode().splitlines()
        for key, value in (("git.branch", BRANCH), ("git.commit.id", SOURCE), ("git.source.commit", SOURCE)):
            require([line for line in properties if line.startswith(key + "=")] == [key + "=" + value],
                    "Unexpected " + key)
        descriptor = jar.read("plugin.yml").decode()
        require(re.search(r"(?m)^name:\s*Slimefun\s*$", descriptor)
                and re.search(r"""(?m)^version:\s*['"]?4\.1\.83['"]?\s*$""", descriptor),
                "Unexpected core descriptor")
    with zipfile.ZipFile(distribution) as jar:
        require(b"folia-supported:" not in jar.read("plugin.yml"), "Unexpected production descriptor")
    return lock, core, distribution, probe


def verify_server(lane_name, receipt, jar):
    lane = diagnostic_lock()["lanes"][lane_name]
    require(receipt["software"] == lane["software"] and receipt["minecraft"] == lane["minecraft"]
            and receipt["server_build"] == lane["build"] and receipt["server_url"] == SERVER_URLS[lane_name]
            and receipt["channel"] == ("stable" if lane["software"] == "paper" else "pinned-experimental")
            and receipt["server_sha256"] == lane["sha256"], "Unexpected experimental server receipt")
    require(jar.is_file() and not jar.is_symlink() and digest(jar) == lane["sha256"]
            and zipfile.is_zipfile(jar), "Wrong pinned launcher bytes")
    algorithm = receipt["upstream_checksum_algorithm"]
    if algorithm == "md5" and lane["software"] == "purpur":
        # Purpur currently supplies MD5. Its independent SHA-256 pin above is mandatory.
        with jar.open("rb") as stream:
            expected = hashlib.file_digest(stream, "md5").hexdigest()
    else:
        require(algorithm == "sha256", "Unexpected upstream checksum algorithm")
        expected = lane["sha256"]
    require(receipt["upstream_checksum"] == expected, "Upstream launcher checksum mismatch")


def configure_flat_world(directory):
    # Only the new disposable server gets explicit flat layers. Empty settings
    # in the historical fixture caused a real MapLike error on the first boot.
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


def verify_final_database(work, software):
    report = inspect_database(work / "data-storage/Slimefun/block-storage.db", software)
    require(not report["errors"] and report["integrity"] == ["ok"] and not report["foreign_key_violations"]
            and len(report["replacement_rows"]) == (4 if software == "folia" else 2), "Final read-only SQLite inspection failed")
    for phase in ("first", "restart"):
        previous = json.loads((work / f"storage-{phase}.json").read_text())
        require(previous["replacement_rows"] == report["replacement_rows"],
                "Final replacement rows or inventory hashes diverged from " + phase)
    return report


def run(lane_name):
    require(lane_name in LANES, "Unreviewed lane")
    lock, core, distribution, probe = verify_inputs()
    lane = lock["lanes"][lane_name]
    work = Path("evidence") / lane_name
    original_boot = paper_smoke.boot
    phases = []

    def checked_boot(directory, label, software, *, core_version):
        require(directory == work.resolve() and software == lane["software"]
                and core_version == CORE["descriptor_version"], "Wrong boot target")
        receipt = json.loads((directory / "runtime-receipt.json").read_text())
        verify_server(lane_name, receipt, directory / "paper.jar")
        if label == "first":
            configure_flat_world(directory)
        result = original_boot(directory, label, software, core_version=core_version)
        verify_clean((directory / f"{label}.console.log").read_text())
        phases.append(label)
        return result

    # Both upstream downloaders retain their original checksum and JAR checks.
    # Verify the independent launcher pin before every boot, including the first.
    try:
        paper_smoke.boot = checked_boot
        paper_smoke.main(["--software", lane["software"], "--minecraft", lane["minecraft"],
                          "--server-build", str(lane["build"]), "--source", ADDON,
                          "--core", str(core), "--addon", str(distribution), "--probe", str(probe),
                          "--work", str(work)], core_candidate=CORE)
    finally:
        paper_smoke.boot = original_boot
    require(tuple(phases) == paper_smoke.RUNTIME_PHASES, "Incomplete or out-of-order native boots")
    result = candidate.verify_result(lock, lane_name, work)
    verify_server(lane_name, result["receipt"], work / "paper.jar")
    result["final_sqlite_audit"] = verify_final_database(work, lane["software"])
    result["inputs"] = {"fixture": FIXTURE, "producer_commit": PRODUCER, "core_filename": core.name,
                        "archive": "combined-doctor-test-input",
                        "addon_and_probe": "local rebuilds matched the historical raw SHA-256 pins"}
    (work / "candidate-verification.json").write_text(json.dumps(result, indent=2) + "\n")
    print("DIAGNOSTIC_PASS", lane_name, CORE["sha256"])


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("lane", choices=LANES)
    run(parser.parse_args().lane)
