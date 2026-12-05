#!/usr/bin/env python3
"""Diagnostic-only, fixed-seed Slimefun/Networks/Fluffy POI #695 native A/B.

Never a release gate or a replacement for the genuine failed run 47517682994.
The two native arms clone one clean, stopped full-addon bootstrap. They differ
only in whether a bounded target region has been pre-generated, verified FULL,
and unforced before the SAME registered r135 native operations are executed.
"""
from __future__ import annotations

import argparse
from collections import Counter
import hashlib
import io
import json
from pathlib import Path
import re
import shutil
import sys
import tarfile
import zipfile

import paper_only_ab as paper

NATIVE_HELPER = Path(__file__).resolve().parents[2] / "runtime" / "r135_fluffy_networks"
sys.path.insert(0, str(NATIVE_HELPER))
import run_probe as native  # noqa: E402

ORIGINAL_CORE_SHA = "9e231d25574b558331050c5b9723cb3bc72fffb48cda3122408a5ef29732ef31"
ORIGINAL_BUNDLE_SHA = "9c62f4b6817fcb995253b21490201ea9e152155f1f05fe6cc272d4ee16eae9d9"
FROZEN_SOURCE_RUN = "47517682994"
EXTRA_PLUGINS = {"Slimefun-Legacy-full-stack.jar", "WorldEdit-runtime.jar"}
MAX_JAR_BYTES = 64 * 1024 * 1024


def require(condition: bool, description: str) -> None:
    if not condition:
        raise RuntimeError(description)


def exact_bundle(bundle: Path) -> tuple[dict, dict[str, str]]:
    require(bundle.is_file() and paper.sha(bundle) == ORIGINAL_BUNDLE_SHA,
            "the supplied 45-addon bundle is not the original failing input")
    with zipfile.ZipFile(bundle) as archive:
        require(archive.testzip() is None, "source addon bundle ZIP CRC failed")
        manifest = json.loads(archive.read("SF_ADDON_MANIFEST.json"))
        require(manifest.get("bundle_revision") == 160,
                "original source was not addon bundle revision 160")
        records = manifest.get("addons", [])
        require(len(records) == 45, "original addon manifest must have 45 rows")
        expected = {}
        for row in records:
            name = row["jar"]
            require(name.endswith(".jar") and "/" not in name and name not in expected,
                    "invalid or duplicated addon filename in frozen manifest")
            binary = archive.read(name)
            digest = hashlib.sha256(binary).hexdigest()
            require(digest == row["sha256"], "manifest addon digest differs: " + name)
            expected[name] = digest
        require(len(expected) == 45, "frozen addon manifest lost a distinct JAR")
    return manifest, expected


def stage_original_plugins(source_tar: Path, directory: Path,
                           expected: dict[str, str]) -> dict:
    """Copy ONLY original direct plugin JARs and read-only enable-list metadata.

    Do not reuse any captured plugin config, SQLite DB, region, world or seed
    data.  Those must be generated afresh from the fixed-seed bootstrap.
    """
    require(directory.is_dir(), "missing newly created Paper-only template")
    plugins = directory / "plugins"
    require(plugins.is_dir() and not any(plugins.iterdir()),
            "source template plugin directory is not empty")
    required = set(expected) | EXTRA_PLUGINS
    found = {}
    names = None
    with tarfile.open(source_tar, "r:gz") as archive:
        for member in archive:
            if member.name == "runtime/expected-addons.txt":
                require(names is None and member.isfile() and member.size < 100_000,
                        "missing or unsafe original required-addon list")
                source = archive.extractfile(member)
                require(source is not None, "unreadable required-addon metadata")
                names = source.read().decode("utf-8")
            if (member.name.startswith("runtime/plugins/")
                    and member.name.count("/") == 2 and member.name.endswith(".jar")):
                filename = member.name.rsplit("/", 1)[-1]
                if filename == "R135FluffyNetworksProbe.jar":
                    continue
                require(filename in required and filename not in found
                        and member.isfile() and 0 < member.size <= MAX_JAR_BYTES,
                        "unexpected, duplicated or unsafe original plugin JAR: " + filename)
                source = archive.extractfile(member)
                require(source is not None, "unreadable original plugin JAR: " + filename)
                output = plugins / filename
                with source, output.open("xb") as sink:
                    shutil.copyfileobj(source, sink, 1024 * 1024)
                digest = paper.sha(output)
                if filename in expected:
                    require(digest == expected[filename],
                            "captured original addon differs from bundled official JAR: " + filename)
                if filename == "Slimefun-Legacy-full-stack.jar":
                    require(digest == ORIGINAL_CORE_SHA,
                            "captured core differs from genuine native failing binary")
                found[filename] = digest
    require(set(found) == required,
            "captured 45-addon plus core/WorldEdit JAR inventory differs")
    require(names is not None, "original required-addon enable metadata not captured")
    rows = [line.split("\t") for line in names.strip().splitlines()]
    require(len(rows) == 45 and all(len(row) == 2 for row in rows),
            "original required-enable list is malformed")
    require({row[0] for row in rows} == set(expected),
            "original enabled addons differ from frozen manifest")
    (plugins / "bStats").mkdir(exist_ok=False)
    (plugins / "bStats" / "config.yml").write_text("enabled: false\n", encoding="utf-8")
    return {"count": len(found),
            "core_sha256": found["Slimefun-Legacy-full-stack.jar"],
            "addon_count": len(expected),
            "jar_hashes": found,
            "required_addon_names": [row[1] for row in rows]}


def check_boot(log: Path, expected_names: list[str],
               previous_clean: bool) -> None:
    text = log.read_text(encoding="utf-8", errors="replace")
    require("[Slimefun] Enabling Slimefun v4.1.83" in text,
            "real Slimefun 4.1.83 was not enabled")
    missing = [name for name in expected_names if "Enabling " + name + " v" not in text]
    require(not missing, "original required addons failed to enable: " + str(missing))
    if previous_clean:
        require("Previous clean shutdown: Yes" in text
                or re.search(r"previous shutdown\s+Clean", text),
                "second bootstrap did not attest clean previous Slimefun shutdown")


def no_symlinks_for_cloning(folder: Path) -> None:
    require(not folder.is_symlink(), "disposable template is symlinked")
    for entry in folder.rglob("*"):
        require(not entry.is_symlink(), "a symlink in the disposable runtime cannot be cloned")


def run_real_native(work: Path, java: Path, bundle: Path) -> dict:
    result: dict = {"work": str(work.relative_to(Path.cwd())),
                    "status": "NOT_ATTEMPTED"}
    try:
        evidence = native.prepare(work, bundle, java)
        require(evidence is not None and evidence["bundle_revision"] == 160,
                "native compile did not bind to revision 160")
        native.execute_probe(work, java, bundle, evidence, 420, True, True)
    except Exception as error:
        result["exception"] = repr(error)
    receipt = work / "native-r135-result.json"
    if receipt.is_file():
        result["receipt_sha256"] = paper.sha(receipt)
        saved = json.loads(receipt.read_text(encoding="utf-8"))
        result["status"] = saved.get("result", "UNKNOWN")
        result["stage"] = saved.get("stage")
        result["error"] = saved.get("error")
        result["process"] = saved.get("process")
        result["chunk_trace"] = saved.get("chunk_trace")
        retention = saved.get("failure_retention", {})
        result["failure_retention"] = {
            key: retention.get(key) for key in ("status", "archive_sha256", "archive_size")
            if key in retention
        }
        require(saved.get("core_jar_sha256") == ORIGINAL_CORE_SHA,
                "the real native core identity changed between paired arms")
        if result["status"] == "PASS":
            require(not result.get("exception")
                    and saved.get("process", {}).get("exit_code") == 0,
                    "native PASS disagrees with process exit and receipt")
    log = work / "native-r135.console.log"
    if log.is_file():
        result["console_sha256"] = paper.sha(log)
        text = log.read_text(encoding="utf-8", errors="replace")
        result["poi_thread_errors"] = len(re.findall(
            r"Thread failed main thread check: Accessing poi chunk off-main", text))
        result["network_fluffy_pass"] = "R135_INTEGRATION_RESULT PASS" in text
        result["ticket_release_true"] = "R135_CHUNK_TRACE_SHUTDOWN ticket_removed=true" in text
        result["shutdown_clean"] = (
            result["status"] == "PASS" and result["poi_thread_errors"] == 0
            and not native.BAD_LOG.search(text)
            and "Stopping server" in text)
    result.setdefault("status", "UNKNOWN")
    result["region"] = paper.region_statuses(work / paper.WORLD_NAME,
                                              paper.GRID_RADIUS)
    return result


def run_staged_native(staged: Path, java: Path, bundle: Path) -> dict:
    """Use the exact native collector's canonical disposable path, one arm at a time.

    The real stopped-runtime collector intentionally refuses any other runtime
    path. Never weaken it to support this experiment. Move finished trees
    and frozen capture bytes OUT of canonical build/ before the other arm.
    """
    root = (Path.cwd() / "build").resolve()
    active = root / "full-stack-26.3"
    capture = root / "full-stack-26.3-failure-evidence"
    saved_capture = staged.parent / "full-stack-26.3-failure-evidence"
    require(staged.name == "full-stack-26.3"
            and staged.resolve().is_relative_to(root)
            and staged.is_dir() and not staged.is_symlink(),
            "invalid staged native arm")
    require(not active.exists() and not capture.exists()
            and not saved_capture.exists(),
            "canonical native runtime or failure capture is already occupied")
    shutil.move(str(staged), str(active))
    try:
        outcome = run_real_native(active, java, bundle)
    finally:
        # An abnormal native result is preserved, not rerun and not discarded.
        if active.is_dir():
            shutil.move(str(active), str(staged))
        if capture.is_dir():
            shutil.move(str(capture), str(saved_capture))
    outcome["arm"] = staged.parent.name
    outcome["captured_failure_path"] = (
        str(saved_capture.relative_to(root)) if saved_capture.is_dir() else None)
    return outcome


def decide_outcome(cases: dict) -> str:
    required = ("bootstrap_first", "bootstrap_second",
                "on_demand", "pregeneration", "pre_generated")
    if any(name not in cases for name in required):
        return "SETUP_INCOMPLETE_OR_FAILED"
    boots = (cases["bootstrap_first"], cases["bootstrap_second"])
    if not all(x.get("complete_clean") for x in boots):
        return "SETUP_INCOMPLETE_OR_FAILED"
    prep = cases["pregeneration"]
    if not (prep.get("complete_clean") and prep.get("paced_steps_complete") == 81
            and prep.get("regions", {}).get("histogram") == {"minecraft:full": 81}
            and prep.get("forceload_add_observed")
            and prep.get("forceload_remove_observed")
            and prep.get("forceload_clear_observed")):
        return "PREGENERATION_INCOMPLETE_OR_FAILED"
    arms = (cases["on_demand"], cases["pre_generated"])
    if all(x.get("status") == "PASS" and x.get("shutdown_clean")
           and x.get("chunk_trace") for x in arms):
        return "BOTH_NATIVE_ARMS_PASS_DIAGNOSTIC_ONLY"
    if any(x.get("poi_thread_errors", 0) > 0 for x in arms):
        return "NATIVE_POI_FAILURE_RECORDED"
    return "NATIVE_GUARD_OR_INSTRUMENTATION_FAILED"


def execute(artifact: Path, bundle: Path, destination: Path, java: Path) -> dict:
    paper.require(not destination.exists(), "refuse to overwrite a prior native experiment")
    paper.require(java.is_file() and java.with_name("javac").is_file(),
                  "native experiment requires explicit complete Java 25 JDK")
    paper.require(destination.resolve().is_relative_to((Path.cwd() / "build").resolve()),
                  "native experiment may only create its own disposable build folder")
    destination.mkdir(parents=True)
    cases: dict = {}
    result = {
        "schema": "poi695-native-fullstack-ab-v1",
        "scope": "DIAGNOSTIC ONLY; never Slimefun release gate",
        "source_failure_run": FROZEN_SOURCE_RUN,
        "seed": paper.SEED,
        "paper_sha256": paper.PINNED_PAPER_SHA,
        "core_sha256": ORIGINAL_CORE_SHA,
        "bundle_sha256": ORIGINAL_BUNDLE_SHA,
        "cases": cases,
        "outcome": "NOT_COMPLETED",
    }
    try:
        _manifest, expected = exact_bundle(bundle)
        template = destination / "template" / "full-stack-26.3"
        result["paper_input"] = paper.extract_paper(artifact, template)
        result["plugin_input"] = stage_original_plugins(
            artifact / "runtime-state.tar.gz", template, expected)
        baseline = [
            ("bootstrap_first", False),
            ("bootstrap_second", True),
        ]
        for label, previous_clean in baseline:
            commands = ["sf doctor status", "sf doctor registry",
                        "say POI695_NATIVE_" + label.upper() + "_DONE"]
            entry = paper.run_server(template, java, commands, label, timeout=480)
            cases[label] = entry
            paper.require(entry["complete_clean"],
                          "actual full-addon bootstrap failed on " + label)
            check_boot(template / (label + ".console.log"),
                       result["plugin_input"]["required_addon_names"],
                       previous_clean)
        # Do not pass a fake success token to the native helper. The two real,
        # independently audited server boots qualify this disposable template.
        (template / "smoke-result.txt").write_text(
            "Slimefun Legacy full-stack runtime smoke: PASS\n"
            "Origin: paired diagnostic bootstrap; 2 actual clean Java exits\n"
            "Not a release acceptance result\n", encoding="utf-8")
        no_symlinks_for_cloning(template)
        on_demand = destination / "on_demand" / "full-stack-26.3"
        prepared = destination / "pre_generated" / "full-stack-26.3"
        on_demand.parent.mkdir(parents=True)
        prepared.parent.mkdir(parents=True)
        shutil.copytree(template, on_demand, symlinks=False)
        shutil.copytree(template, prepared, symlinks=False)
        a = on_demand / "plugins" / "Slimefun-Legacy-full-stack.jar"
        b = prepared / "plugins" / "Slimefun-Legacy-full-stack.jar"
        paper.require(paper.sha(a) == paper.sha(b) == ORIGINAL_CORE_SHA,
                      "paired native cores are not the frozen original bytes")
        a_world = on_demand / paper.WORLD_NAME / "level.dat"
        b_world = prepared / paper.WORLD_NAME / "level.dat"
        paper.require(paper.sha(a_world) == paper.sha(b_world),
                      "paired bootstrap world bytes differ before intervention")
        result["bootstrap_level_dat_sha256"] = paper.sha(a_world)
        # Run on-demand first as a genuine negative-control fixture. A real
        # shutdown failure is recorded and its stopped world retained, not retried.
        cases["on_demand"] = run_staged_native(on_demand, java, bundle)
        # On the independent copy, prepare EXACTLY the same 9x9 chunk area
        # with 81 paced, individually acknowledged vanilla forceload commands.
        prep = paper.run_server(prepared, java, paper.pregeneration_commands(),
                                "pregeneration", timeout=720)
        prep["regions"] = paper.region_statuses(prepared / paper.WORLD_NAME,
                                                paper.GRID_RADIUS)
        cases["pregeneration"] = prep
        complete = (prep["complete_clean"] and prep["paced_steps_complete"] == 81
                    and prep["regions"]["histogram"] == {"minecraft:full": 81}
                    and prep["forceload_add_observed"]
                    and prep["forceload_remove_observed"]
                    and prep["forceload_clear_observed"])
        if complete:
            cases["pre_generated"] = run_staged_native(prepared, java, bundle)
        result["outcome"] = decide_outcome(cases)
    except Exception as error:
        result["outcome"] = "EXPERIMENT_SETUP_OR_COLLECTION_FAILED"
        result["error"] = repr(error)
    finally:
        (destination / "result.json").write_text(
            json.dumps(result, indent=2, sort_keys=True) + "\n", encoding="utf-8")
    return result


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--artifact", type=Path, required=True)
    parser.add_argument("--bundle", type=Path, required=True)
    parser.add_argument("--out", type=Path, required=True)
    parser.add_argument("--java", type=Path, required=True)
    args = parser.parse_args()
    summary = execute(args.artifact.resolve(), args.bundle.resolve(),
                      args.out.resolve(), args.java.resolve())
    print(json.dumps({k: v for k, v in summary.items() if k != "cases"},
                     indent=2, sort_keys=True))
    # A native failure remains a failure even in this independent diagnostic job.
    return 0 if summary["outcome"] == "BOTH_NATIVE_ARMS_PASS_DIAGNOSTIC_ONLY" else 1


if __name__ == "__main__":
    raise SystemExit(main())
