#!/usr/bin/env python3
"""POI #695: add exactly original WorldEdit to clean Slimefun+Networks+Fluffy trio.

Test-only original-source factorial isolation. All Paper/core/addon/WorldEdit
bytes, seed, chunk ticket command, error classifier, pre-generation and STOP
are pinned. Never a release or production workaround.
"""
from __future__ import annotations

import argparse
import json
from pathlib import Path
import shutil
import tarfile

import paper_only_ab as paper
import minimal_ticket_ab as minimal
import native_fullstack_ab as full
import core_only_ticket_ab as core
import trio_ticket_ab as trio

WORLDEDIT_JAR = "WorldEdit-runtime.jar"
WORLDEDIT_SHA256 = "166365c44bad4cd916200b288cf391d3770e3197d1eca84ff74f3914d933e289"
WORLDEDIT_ARCHIVE_NAME = "runtime/plugins/" + WORLDEDIT_JAR


def require(condition: bool, message: str) -> None:
    if not condition:
        raise RuntimeError(message)


def stage_worldedit(tar_path: Path, template: Path) -> dict:
    """Stage only original exact WorldEdit binary; do not use captured DBs/world."""
    plugins = template / "plugins"
    require(plugins.is_dir() and {p.name for p in plugins.glob("*.jar")}
            == {core.CORE_NAME, *(row[0] for row in trio.SELECTED.values())},
            "WorldEdit control must start with exactly the known clean core trio")
    seen = 0
    with tarfile.open(tar_path, "r:gz") as archive:
        for member in archive:
            if member.name != WORLDEDIT_ARCHIVE_NAME:
                continue
            seen += 1
            require(seen == 1 and member.isfile() and 0 < member.size < 32 * 1024 * 1024,
                    "captured original WorldEdit runtime is duplicated/unsafe")
            opened = archive.extractfile(member)
            require(opened is not None, "cannot read frozen WorldEdit plugin JAR")
            with opened, (plugins / WORLDEDIT_JAR).open("xb") as writer:
                shutil.copyfileobj(opened, writer, 1024 * 1024)
    file = plugins / WORLDEDIT_JAR
    require(seen == 1 and file.is_file() and paper.sha(file) == WORLDEDIT_SHA256,
            "WorldEdit binary differs from original failing server")
    require(len(list(plugins.glob("*.jar"))) == 4,
            "WorldEdit addition changed another direct plugin JAR")
    return {"jar": WORLDEDIT_JAR, "sha256": WORLDEDIT_SHA256,
            "total_production_jars": 4}


def verify_boot(log: Path, previous_clean: bool) -> None:
    trio.check_trio_boot(log, previous_clean)
    txt = log.read_text(encoding="utf-8", errors="replace")
    require("Enabling WorldEdit v" in txt,
            "original WorldEdit did not enable in the test-only control")


def audit(work: Path, row: dict, exact_jars: dict[str, str]) -> dict:
    plugins = {p.name: paper.sha(p)
               for p in (work / "plugins").glob("*.jar")}
    require(len(plugins) == 5 and plugins == exact_jars,
            "WorldEdit control mutated or substituted original JARs")
    path = work / (row["label"] + ".console.log")
    require(path.is_file() and not path.is_symlink(),
            "WorldEdit control lacks a complete normal server console")
    log = path.read_text(encoding="utf-8", errors="replace")
    marks = {name: log.count(name) for name in minimal.REQUIRED_MARKERS}
    seed_ok = log.count("seed=" + str(paper.SEED)) == 1
    core_ok = "Enabling Slimefun v4.1.83" in log
    network_ok = "Enabling Networks v1.0.70" in log
    fluffy_ok = "Enabling FluffyMachines v26.2.26" in log
    edit_ok = "Enabling WorldEdit v" in log
    primary = len(minimal.POI_PRIMARY.findall(log))
    clean = bool(row.get("complete_clean")
                 and all(n == 1 for n in marks.values())
                 and seed_ok and core_ok and network_ok and fluffy_ok and edit_ok
                 and primary == 0 and not paper.POI_MARKERS.search(log))
    return {"exact_five_jar_source_match": True,
            "minimal_markers": marks,
            "seed_exactly_once": seed_ok,
            "core_enabled": core_ok,
            "networks_enabled": network_ok,
            "fluffy_enabled": fluffy_ok,
            "worldedit_enabled": edit_ok,
            "primary_poi_events": primary,
            "console_sha256": paper.sha(path),
            "complete_clean": clean}


def run_arm(work: Path, java: Path, name: str,
            original: dict[str, str]) -> dict:
    row = paper.run_server(work, java, [
        "poi695ticket run", "say POI695_TRIO_EDIT_" + name.upper() + "_DONE"
    ], name, timeout=480)
    row["audit"] = audit(work, row, original)
    row["regions"] = paper.region_statuses(
        work / paper.WORLD_NAME, paper.GRID_RADIUS)
    row["proven_clean"] = row["audit"]["complete_clean"]
    return row


def classify(cases: dict) -> str:
    return trio.classify(cases).replace("TRIO", "TRIO_WORLDEDIT")


def execute(artifact: Path, bundle: Path, destination: Path,
            java: Path) -> dict:
    require(not destination.exists(), "refuse to overwrite earlier diagnostic run")
    require(destination.resolve().is_relative_to((Path.cwd() / "build").resolve()),
            "WorldEdit control must use newly created disposable build directory")
    require(java.is_file() and java.with_name("javac").is_file(),
            "complete explicit Java25 JDK is required")
    destination.mkdir(parents=True)
    cases = {}
    result = {
        "schema": "poi695-trio-plus-worldedit-minimal-ab-v1",
        "scope": "DIAGNOSTIC ONLY — never release/issue closure",
        "seed": paper.SEED,
        "server_sha256": paper.PINNED_PAPER_SHA,
        "core_sha256": full.ORIGINAL_CORE_SHA,
        "official_bundle_sha256": full.ORIGINAL_BUNDLE_SHA,
        "original_failure_run": "47517682994",
        "cases": cases,
        "outcome": "NOT_STARTED",
    }
    try:
        template = destination / "template"
        result["paper_input"] = paper.extract_paper(artifact, template)
        result["core_input"] = core.stage_core_only(
            artifact / "runtime-state.tar.gz", template)
        result["trio"] = trio.stage_trio(bundle, template)
        result["worldedit"] = stage_worldedit(
            artifact / "runtime-state.tar.gz", template)
        for label, previous in (("bootstrap_first", False),
                                ("bootstrap_second", True)):
            commands = ["sf doctor status", "sf doctor registry",
                        "say POI695_TRIO_EDIT_" + label.upper() + "_DONE"]
            case = paper.run_server(template, java, commands, label, timeout=480)
            cases[label] = case
            require(case["complete_clean"],
                    "full quartet bootstrap failed: " + label)
            verify_boot(template / (label + ".console.log"), previous)
        region = paper.region_statuses(template / paper.WORLD_NAME,
                                        paper.GRID_RADIUS)
        require(region["central_status"] != "minecraft:full",
                "quartet bootstrap pre-generated negative control")
        result["baseline_region_histogram"] = region["histogram"]
        full.no_symlinks_for_cloning(template)
        result["helper"] = minimal.compile_helper(
            template, destination / "compiled-minimal", java)
        left = destination / "on_demand"
        right = destination / "pre_generated"
        shutil.copytree(template, left)
        shutil.copytree(template, right)
        baseline = paper.sha(template / paper.WORLD_NAME / "level.dat")
        result["identical_cloned_level_dat_sha256"] = baseline
        source = {core.CORE_NAME: full.ORIGINAL_CORE_SHA,
                  WORLDEDIT_JAR: WORLDEDIT_SHA256}
        source.update({name: row["sha256"] for name, row in result["trio"].items()})
        source[minimal.PLUGIN_NAME] = result["helper"]["jar_sha256"]
        for work in (left, right):
            require(paper.sha(work / paper.WORLD_NAME / "level.dat") == baseline,
                    "the two cloned worlds are not byte-identical initially")
            shutil.copy2(destination / "compiled-minimal" / minimal.PLUGIN_NAME,
                         work / "plugins" / minimal.PLUGIN_NAME)
            require({p.name: paper.sha(p)
                     for p in (work / "plugins").glob("*.jar")} == source,
                    "WorldEdit/control source hash changed during cloning")
        cases["on_demand"] = run_arm(left, java, "on_demand", source)
        if not cases["on_demand"]["proven_clean"]:
            cases["on_demand"]["stopped_world"] = minimal.freeze_failure(
                left, destination / "on_demand-stopped-failure.zip",
                cases["on_demand"])
        prep = paper.run_server(right, java, paper.pregeneration_commands(),
                                "pregeneration", timeout=720)
        prep["regions"] = paper.region_statuses(right / paper.WORLD_NAME,
                                                paper.GRID_RADIUS)
        cases["pregeneration"] = prep
        if (prep["complete_clean"] and prep["paced_steps_complete"] == 81
                and prep["regions"]["histogram"] == {"minecraft:full": 81}
                and prep["forceload_add_observed"] and prep["forceload_remove_observed"]
                and prep["forceload_clear_observed"]):
            cases["pre_generated"] = run_arm(
                right, java, "pre_generated", source)
            if not cases["pre_generated"]["proven_clean"]:
                cases["pre_generated"]["stopped_world"] = minimal.freeze_failure(
                    right, destination / "pre_generated-stopped-failure.zip",
                    cases["pre_generated"])
        result["outcome"] = classify(cases)
    except Exception as error:
        result["outcome"] = "EXPERIMENT_SETUP_OR_COLLECTION_FAILED"
        result["error"] = repr(error)
    finally:
        (destination / "result.json").write_text(
            json.dumps(result, indent=2, sort_keys=True) + "\n",
            encoding="utf-8")
    return result


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--artifact", type=Path, required=True)
    parser.add_argument("--bundle", type=Path, required=True)
    parser.add_argument("--out", type=Path, required=True)
    parser.add_argument("--java", type=Path, required=True)
    a = parser.parse_args()
    result = execute(a.artifact.resolve(), a.bundle.resolve(),
                     a.out.resolve(), a.java.resolve())
    print(json.dumps({k: v for k, v in result.items() if k != "cases"},
                     sort_keys=True, indent=2))
    return 0 if result["outcome"] == "BOTH_TRIO_WORLDEDIT_ARMS_CLEAN_DIAGNOSTIC_ONLY" else 1


if __name__ == "__main__":
    raise SystemExit(main())
