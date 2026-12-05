#!/usr/bin/env python3
"""POI #695 fixed-seed minimal ticket with original core + Networks + Fluffy.

Dependency-valid intermediate test between original core-only (clean) and
full 45-addon load (genuine shutdown POI failure). No production/plugin edit,
no native Networks/Fluffy item operations, no error allowlist or retries.
"""
from __future__ import annotations

import argparse
import hashlib
import json
from pathlib import Path
import shutil
import zipfile

import paper_only_ab as paper
import minimal_ticket_ab as minimal
import native_fullstack_ab as full
import core_only_ticket_ab as core

SELECTED = {
    "wickidcow/SF_NetworksExp": ("SF_Networks1.0.70.jar", "Networks", "1.0.70"),
    "wickidcow/SF_FluffyMachines": (
        "SF_FluffyMachines26.2.26.jar", "FluffyMachines", "26.2.26"),
}


def require(condition: bool, reason: str) -> None:
    if not condition:
        raise RuntimeError(reason)


def stage_trio(bundle: Path, template: Path) -> dict:
    """Admit 2 exact source-pinned dependency-valid addons, no other plugins."""
    manifest, expected = full.exact_bundle(bundle)
    rows = {row["repository"]: row for row in manifest["addons"]}
    dest = template / "plugins"
    require(dest.is_dir() and (dest / core.CORE_NAME).is_file(),
            "trio template lacks the previously verified core")
    require({p.name for p in dest.glob("*.jar")} == {core.CORE_NAME},
            "trio template already contains another JAR")
    selected = {}
    with zipfile.ZipFile(bundle) as archive:
        for repo, (filename, plugin, version) in SELECTED.items():
            row = rows.get(repo)
            require(row is not None and row["jar"] == filename
                    and row["sha256"] == expected[filename],
                    "frozen official addon source or version differs: " + repo)
            data = archive.read(filename)
            require(0 < len(data) < 16 * 1024 * 1024,
                    "invalid exact addon byte size: " + filename)
            output = dest / filename
            with output.open("xb") as writer:
                writer.write(data)
            require(paper.sha(output) == row["sha256"],
                    "pinned addon JAR was corrupted during staging")
            selected[filename] = {
                "repository": repo, "name": plugin, "version": version,
                "sha256": row["sha256"], "source_commit": row["commit"]}
    require(len(selected) == 2
            and len(list(dest.glob("*.jar"))) == 3,
            "trio must stage exactly core, Networks and FluffyMachines")
    return selected


def check_trio_boot(path: Path, previous: bool) -> None:
    core.check_boot(path, previous)
    raw = path.read_text(encoding="utf-8", errors="replace")
    for _repo, (_jar, plugin, version) in SELECTED.items():
        require(f"Enabling {plugin} v{version}" in raw,
                "exact original addon failed to enable: " + plugin)


def audit_trio(work: Path, row: dict, pinned: dict) -> dict:
    actual = {p.name: paper.sha(p) for p in (work / "plugins").glob("*.jar")}
    require(len(actual) == 4 and actual == pinned,
            "trio native fixture has altered/missing/unexpected plugin bytes")
    log = work / (row["label"] + ".console.log")
    require(log.is_file() and not log.is_symlink(),
            "missing complete trio ticket server log")
    data = log.read_text(encoding="utf-8", errors="replace")
    counts = {name: data.count(name) for name in minimal.REQUIRED_MARKERS}
    seed_ok = data.count("seed=" + str(paper.SEED)) == 1
    addon_enabled = all(
        f"Enabling {name} v{version}" in data
        for _repo, (_jar, name, version) in SELECTED.items())
    core_enabled = "Enabling Slimefun v4.1.83" in data
    primary = len(minimal.POI_PRIMARY.findall(data))
    clean = bool(row.get("complete_clean")
                 and all(count == 1 for count in counts.values())
                 and seed_ok and addon_enabled and core_enabled
                 and not paper.POI_MARKERS.search(data) and primary == 0)
    return {
        "pinned_original_core_and_both_addons_match": True,
        "direct_jar_count": 4,
        "core_enabled": core_enabled,
        "both_addons_enabled": addon_enabled,
        "marker_counts": counts,
        "seed_once": seed_ok,
        "primary_poi_events": primary,
        "console_sha256": paper.sha(log),
        "complete_clean": clean,
    }


def run_arm(work: Path, java: Path, name: str, pinned: dict) -> dict:
    row = paper.run_server(work, java, [
        "poi695ticket run", "say POI695_TRIO_" + name.upper() + "_DONE"
    ], name, timeout=480)
    row["audit"] = audit_trio(work, row, pinned)
    row["regions"] = paper.region_statuses(
        work / paper.WORLD_NAME, paper.GRID_RADIUS)
    row["proven_clean"] = row["audit"]["complete_clean"]
    return row


def classify(cases: dict) -> str:
    result = core.classify(cases)
    return result.replace("CORE_ONLY", "TRIO")


def execute(artifact: Path, bundle: Path, destination: Path, java: Path) -> dict:
    require(not destination.exists(),
            "refusing to overwrite an earlier fixed-seed trio experiment")
    require(destination.resolve().is_relative_to((Path.cwd() / "build").resolve()),
            "trio trial must stay inside a new disposable build/ path")
    require(java.is_file() and java.with_name("javac").is_file(),
            "explicit complete Java25 JDK is required")
    destination.mkdir(parents=True)
    cases: dict = {}
    result = {"schema": "poi695-core-networks-fluffy-minimal-ab-v1",
              "scope": "test-only source-pinned addon subset; never release gate",
              "paper_sha256": paper.PINNED_PAPER_SHA,
              "core_sha256": full.ORIGINAL_CORE_SHA,
              "bundle_sha256": full.ORIGINAL_BUNDLE_SHA,
              "source_failure_run": "47517682994",
              "seed": paper.SEED,
              "selected_addons": [],
              "cases": cases, "outcome": "NOT_COMPLETED"}
    try:
        template = destination / "template"
        result["paper_source"] = paper.extract_paper(artifact, template)
        result["core_source"] = core.stage_core_only(
            artifact / "runtime-state.tar.gz", template)
        result["selected_addons"] = stage_trio(bundle, template)
        for label, previous in (("bootstrap_first", False),
                                ("bootstrap_second", True)):
            row = paper.run_server(template, java,
                ["sf doctor status", "sf doctor registry",
                 "say POI695_TRIO_" + label.upper() + "_DONE"],
                label, timeout=480)
            cases[label] = row
            require(row["complete_clean"],
                    "trio initial bootstrap failed: " + label)
            check_trio_boot(template / (label + ".console.log"), previous)
        baseline = paper.region_statuses(
            template / paper.WORLD_NAME, paper.GRID_RADIUS)
        result["initial_region_histogram"] = baseline["histogram"]
        require(baseline["central_status"] != "minecraft:full",
                "trio bootstrap unexpectedly generated remote negative control")
        full.no_symlinks_for_cloning(template)
        result["helper"] = minimal.compile_helper(
            template, destination / "compiled-minimal", java)
        first = destination / "on_demand"
        second = destination / "pre_generated"
        shutil.copytree(template, first)
        shutil.copytree(template, second)
        result["cloned_level_dat_sha256"] = paper.sha(
            template / paper.WORLD_NAME / "level.dat")
        pinned = {core.CORE_NAME: full.ORIGINAL_CORE_SHA}
        pinned.update({jar: item["sha256"]
                       for jar, item in result["selected_addons"].items()})
        pinned[minimal.PLUGIN_NAME] = result["helper"]["jar_sha256"]
        for work in (first, second):
            require(paper.sha(work / paper.WORLD_NAME / "level.dat")
                    == result["cloned_level_dat_sha256"],
                    "trio arms are not cloned from the exact same stopped world")
            helper = work / "plugins" / minimal.PLUGIN_NAME
            shutil.copy2(destination / "compiled-minimal" / minimal.PLUGIN_NAME,
                         helper)
            require({p.name: paper.sha(p)
                     for p in (work / "plugins").glob("*.jar")} == pinned,
                    "trio arms differ from original pinned source/plugin bytes")
        cases["on_demand"] = run_arm(first, java, "on_demand", pinned)
        if not cases["on_demand"]["proven_clean"]:
            cases["on_demand"]["stopped_world"] = minimal.freeze_failure(
                first, destination / "on_demand-stopped-failure.zip",
                cases["on_demand"])
        preparation = paper.run_server(second, java, paper.pregeneration_commands(),
                                       "pregeneration", timeout=720)
        preparation["regions"] = paper.region_statuses(
            second / paper.WORLD_NAME, paper.GRID_RADIUS)
        cases["pregeneration"] = preparation
        if (preparation["complete_clean"]
                and preparation["paced_steps_complete"] == 81
                and preparation["regions"]["histogram"] == {"minecraft:full": 81}
                and preparation["forceload_add_observed"]
                and preparation["forceload_remove_observed"]
                and preparation["forceload_clear_observed"]):
            cases["pre_generated"] = run_arm(
                second, java, "pre_generated", pinned)
            if not cases["pre_generated"]["proven_clean"]:
                cases["pre_generated"]["stopped_world"] = minimal.freeze_failure(
                    second, destination / "pre_generated-stopped-failure.zip",
                    cases["pre_generated"])
        result["outcome"] = classify(cases)
    except Exception as error:
        result["outcome"] = "EXPERIMENT_SETUP_OR_CAPTURE_FAILED"
        result["error"] = repr(error)
    finally:
        (destination / "result.json").write_text(
            json.dumps(result, sort_keys=True, indent=2) + "\n",
            encoding="utf-8")
    return result


def main() -> int:
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument("--artifact", type=Path, required=True)
    p.add_argument("--bundle", type=Path, required=True)
    p.add_argument("--out", type=Path, required=True)
    p.add_argument("--java", type=Path, required=True)
    a = p.parse_args()
    result = execute(a.artifact.resolve(), a.bundle.resolve(),
                     a.out.resolve(), a.java.resolve())
    print(json.dumps({key: value for key, value in result.items()
                      if key != "cases"}, indent=2, sort_keys=True))
    return 0 if result["outcome"] == "BOTH_TRIO_ARMS_CLEAN_DIAGNOSTIC_ONLY" else 1


if __name__ == "__main__":
    raise SystemExit(main())
