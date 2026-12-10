"""Issue 725 diagnostic for one combined core and the original SFUG fixture.

The addon and probe are local rebuilds. The immutable addon lock supplies the
reference bytes. The original storage, log and runtime verification stays in
the pinned fixture checkout. No attestation or release asset is generated.
"""
import argparse
import json
import re
import zipfile
from pathlib import Path

import candidate_core as candidate
import paper_smoke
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
LANES = ("paper-26.3", "folia-26.3")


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


def verify_inputs():
    verify_producer(*(json.loads(Path("core-" + name + ".json").read_text())
                      for name in ("run", "checkout", "artifact")))
    lock = json.loads(candidate.LOCK.read_text())
    candidate.validate_lock(lock)
    lock["core"] = CORE
    candidate.validate_lock(lock)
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


def run(lane_name):
    require(lane_name in LANES, "Unreviewed lane")
    lock, core, distribution, probe = verify_inputs()
    lane = lock["lanes"][lane_name]
    work = Path("evidence") / lane_name
    # The original Paper downloader validates the current upstream checksum.
    # Additionally require the historical checksum before the very first boot.
    original = paper_smoke.download_paper

    def pinned_paper(directory, version, pin):
        result = original(directory, version, pin)
        require(result["server_build"] == lane["build"] and result["server_sha256"] == lane["sha256"],
                "Paper differs from the historical server")
        return result

    # The original Folia downloader already hard-pins the build and digest.
    if lane["software"] == "paper":
        paper_smoke.download_paper = pinned_paper
    try:
        paper_smoke.main(["--software", lane["software"], "--minecraft", lane["minecraft"],
                          "--server-build", str(lane["build"]), "--source", ADDON,
                          "--core", str(core), "--addon", str(distribution), "--probe", str(probe),
                          "--work", str(work)], core_candidate=CORE)
    finally:
        paper_smoke.download_paper = original
    result = candidate.verify_result(lock, lane_name, work)
    result["inputs"] = {"fixture": FIXTURE, "producer_commit": PRODUCER, "core_filename": core.name,
                        "archive": "combined-doctor-test-input",
                        "addon_and_probe": "local rebuilds matched the historical raw SHA-256 pins"}
    (work / "candidate-verification.json").write_text(json.dumps(result, indent=2) + "\n")
    print("DIAGNOSTIC_PASS", lane_name, CORE["sha256"])


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("lane", choices=LANES)
    run(parser.parse_args().lane)
