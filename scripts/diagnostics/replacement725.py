"""Issue 725 experimental Folia 30 diagnostic with a test-only identity probe.

The addon and probe are local rebuilds. The immutable addon lock supplies the
reference bytes. The original storage, log and runtime verification stays in
the pinned fixture checkout. No attestation or release asset is generated.
"""
import argparse
import hashlib
import json
import re
import shutil
import zipfile
from pathlib import Path

import candidate_core as candidate
import paper_smoke
from paper_smoke import digest
from storage_audit import inspect_database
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
LANES = ("folia-26.3",)
FOLIA_SHA256 = "a49e498c4973edbd1aaac2ca72da72e06ad8d423842f6a9595fab60e33f07cab"
FOLIA_URL = f"https://fill-data.papermc.io/v1/objects/{FOLIA_SHA256}/folia-26.3-30.jar"
# Doctor artifact 16400822302 reports Bukkit.getVersion(). The separate
# bootstrap and server banner below come from artifact 16402798981.
BUKKIT_VERSION = "26.3-30-4e39ccd (MC: 26.3)"
SERVER_VERSION = "26.3-30-ver/26.3.x@4e39ccd (2026-11-29T15:46:23Z)"
TEST_ROOT = Path("folia30-test-only")
TEST_SHA256 = "e547963acb4127b05dca82f82855342f7ef9e24404c37e8b67cace53c77d5ad5"
PACKAGE = "com/wickidcow/ultimategenerators/probe/"
SOURCES = {
    "FoliaRegionProbe": "83f1ac1ac5d196e13bd8b8830d7f9d6f72bbd3341f4c791a43590fdebf27aef8",
    "CreativeProbe": "8c1cf6af49c8ca8871c16d9f2693845897b7a8e6ba2474a5a68f550460a937d6",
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
    # Keep the historical fixture unchanged on disk. Only this diagnostic uses
    # the exact Folia 30 binary from the combined Doctor run.
    lock["lanes"]["folia-26.3"].update(build=30, sha256=FOLIA_SHA256)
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


def prepare_sources():
    verify_inputs()
    TEST_ROOT.mkdir()
    for name in ("build.gradle.kts", "gradle.properties", "settings.gradle.kts", ".deps/Slimefun-Legacy.jar"):
        target = TEST_ROOT / name
        target.parent.mkdir(parents=True, exist_ok=True)
        shutil.copyfile(Path("addon") / name, target)
    shutil.copytree("addon/src/runtimeProbe", TEST_ROOT / "src/runtimeProbe")
    for name, expected in SOURCES.items():
        path = TEST_ROOT / "src/runtimeProbe/java" / PACKAGE / (name + ".java")
        raw = path.read_bytes()
        require(digest(path) == expected and raw.count(b'Bukkit.getVersion().startsWith("26.3-3-")') == 1
                and raw.count(b"26.3-3-") == 1, "Unexpected Java probe source: " + name)
        path.write_bytes(raw.replace(b"26.3-3-", BUKKIT_VERSION.encode("ascii")))


def verify_rebuild(raw):
    rebuilt = TEST_ROOT / "build/runtime-probe" / raw.name
    helper = TEST_ROOT / "Folia30-test-only.jar"
    details = {}
    # Compare the javac results. Only one CONSTANT_Utf8 entry per reviewed
    # class can differ, including its two-byte length. No bytecode is edited.
    def constant(value):
        return b"\x01" + len(value).to_bytes(2, "big") + value.encode("ascii")

    old, new = constant("26.3-3-"), constant(BUKKIT_VERSION)
    with zipfile.ZipFile(raw) as original, zipfile.ZipFile(rebuilt) as compiled, zipfile.ZipFile(helper, "x") as out:
        names = original.namelist()
        require(len(set(names)) == len(names) == 23 and compiled.namelist() == names
                and original.testzip() is None and compiled.testzip() is None, "Probe archive mismatch")
        for name in names:
            before, after = original.read(name), compiled.read(name)
            if before != after:
                key = Path(name).stem
                require(key in SOURCES and name == PACKAGE + key + ".class" and before.count(old) == 1
                        and after == before.replace(old, new), "Unexpected binary change: " + name)
                relative = Path("src/runtimeProbe/java") / PACKAGE / (key + ".java")
                source, copy = Path("addon") / relative, TEST_ROOT / relative
                require(digest(source) == SOURCES[key] and copy.read_bytes() == source.read_bytes().replace(
                    b"26.3-3-", BUKKIT_VERSION.encode("ascii")), "Unreviewed test source")
                details[key] = {"source_sha256": digest(source), "test_source_sha256": digest(copy),
                                "original_class_sha256": hashlib.sha256(before).hexdigest(),
                                "test_class_sha256": hashlib.sha256(after).hexdigest()}
            # Normalize only ZIP packaging for a cross-runner SHA-256.
            info = zipfile.ZipInfo(name, (1980, 2, 1, 0, 0, 0))
            info.create_system = 3
            info.external_attr = (0o40755 << 16 | 0x10) if info.is_dir() else (0o100644 << 16)
            out.writestr(info, after)
    require(set(details) == set(SOURCES) and digest(helper) == TEST_SHA256, "Test-only probe pin mismatch")
    proof = {"scope": "test-only-folia30-identity", "source": ADDON, "historical_probe_sha256": digest(raw),
             "recompiled_archive_sha256": digest(rebuilt), "installed_probe_sha256": TEST_SHA256,
             "original_literal": "26.3-3-", "test_literal": BUKKIT_VERSION, "changed_classes": details,
             "unchanged_entries": len(names) - len(details)}
    Path("test-only-probe.json").write_text(json.dumps(proof, indent=2) + "\n")
    return helper


def runtime_lock():
    # Preserve the historical artifact IDs and checksums separately. The
    # pinned fixture's result verifier must compare against the installed helper.
    lock = diagnostic_lock()
    addon = lock["addon"]
    addon["historical_probe_artifact_id"] = addon.pop("probe_artifact_id")
    addon["historical_probe_sha256"] = addon["probe_sha256"]
    addon["probe_sha256"] = TEST_SHA256
    addon["probe_scope"] = "test-only-folia30-identity"
    return lock


def verify_server(receipt, jar):
    require(receipt["software"] == "folia" and receipt["minecraft"] == "26.3"
            and receipt["server_build"] == 30 and receipt["server_url"] == FOLIA_URL
            and receipt["channel"] == "pinned-experimental" and receipt["server_sha256"] == FOLIA_SHA256
            and receipt["upstream_checksum_algorithm"] == "sha256" and receipt["upstream_checksum"] == FOLIA_SHA256
            and receipt["test_only_folia_descriptor"] is True and receipt["probe_sha256"] == TEST_SHA256,
            "Unexpected experimental server or test helper receipt")
    require(jar.is_file() and not jar.is_symlink() and digest(jar) == FOLIA_SHA256
            and zipfile.is_zipfile(jar), "Wrong pinned launcher bytes")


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


def verify_banner(log):
    expected = ["[bootstrap] Loading Folia " + SERVER_VERSION + " for Minecraft 26.3",
                "This server is running Folia version " + SERVER_VERSION + " (Implementing API version 26.3.build.30-stable)"]
    require(re.findall(r"(?m)^\[[^\n\]]+ INFO\]: (\[bootstrap\] Loading .*|This server is running .*)$", log)
            == expected, "Wrong Folia 30 identity")
    require(not re.search(r"\b(?:ERROR|FATAL|SEVERE)\]|Accessing poi chunk off-main|Watchdog", log, re.I),
            "Runtime error in completed Folia log")


def verify_final_database(work):
    report = inspect_database(work / "data-storage/Slimefun/block-storage.db", "folia")
    require(not report["errors"] and report["integrity"] == ["ok"] and not report["foreign_key_violations"]
            and len(report["replacement_rows"]) == 4, "Final read-only SQLite inspection failed")
    for phase in ("first", "restart"):
        previous = json.loads((work / f"storage-{phase}.json").read_text())
        require(previous["replacement_rows"] == report["replacement_rows"],
                "Final replacement rows or inventory hashes diverged from " + phase)
    return report


def run(lane_name):
    require(lane_name in LANES, "Unreviewed lane")
    lock, core, distribution, raw_probe = verify_inputs()
    probe = verify_rebuild(raw_probe)
    lane = lock["lanes"][lane_name]
    work = Path("evidence") / lane_name
    original_boot = paper_smoke.boot
    original_folia = paper_smoke.FOLIA_PIN, paper_smoke.FOLIA_SHA256, paper_smoke.FOLIA_URL
    phases = []

    def checked_boot(directory, label, software, *, core_version):
        require(directory == work.resolve() and software == lane["software"]
                and core_version == CORE["descriptor_version"], "Wrong boot target")
        receipt = json.loads((directory / "runtime-receipt.json").read_text())
        verify_server(receipt, directory / "paper.jar")
        require(digest(directory / "plugins/UltimateGeneratorsRuntimeProbe.jar") == TEST_SHA256,
                "Installed test helper changed")
        if label == "first":
            configure_flat_world(directory)
        result = original_boot(directory, label, software, core_version=core_version)
        verify_banner((directory / f"{label}.console.log").read_text())
        phases.append(label)
        return result

    # Keep the original download, checksum and JAR checks for this exact binary.
    try:
        paper_smoke.FOLIA_PIN = lane["build"]
        paper_smoke.FOLIA_SHA256 = lane["sha256"]
        paper_smoke.FOLIA_URL = FOLIA_URL
        paper_smoke.boot = checked_boot
        paper_smoke.main(["--software", lane["software"], "--minecraft", lane["minecraft"],
                          "--server-build", str(lane["build"]), "--source", ADDON,
                          "--core", str(core), "--addon", str(distribution), "--probe", str(probe),
                          "--work", str(work)], core_candidate=CORE)
    finally:
        paper_smoke.boot = original_boot
        paper_smoke.FOLIA_PIN, paper_smoke.FOLIA_SHA256, paper_smoke.FOLIA_URL = original_folia
    require(tuple(phases) == paper_smoke.RUNTIME_PHASES, "Incomplete or out-of-order native boots")
    verify_inputs()
    result = candidate.verify_result(runtime_lock(), lane_name, work)
    verify_server(result["receipt"], work / "paper.jar")
    result["final_sqlite_audit"] = verify_final_database(work)
    result["inputs"] = {"fixture": FIXTURE, "producer_commit": PRODUCER, "core_filename": core.name,
                        "archive": "combined-doctor-test-input",
                        "raw_addon_and_probe": "local rebuilds matched the historical raw SHA-256 pins",
                        "disposable_world": "explicit flat plains layers, loopback only",
                        "test_only_helper": json.loads(Path("test-only-probe.json").read_text())}
    (work / "candidate-verification.json").write_text(json.dumps(result, indent=2) + "\n")
    print("DIAGNOSTIC_PASS", lane_name, CORE["sha256"])


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("lane", choices=LANES)
    run(parser.parse_args().lane)
