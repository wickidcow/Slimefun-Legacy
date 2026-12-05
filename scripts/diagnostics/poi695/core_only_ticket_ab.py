#!/usr/bin/env python3
"""POI #695 core-only control with the original single Paper chunk ticket API.

The exact original Slimefun Legacy core is loaded, but NONE of its 45 addons,
WorldEdit, or native Networks/Fluffy machine probes are installed. Runs two
fixed-seed, stopped-world-cloned arms with one checked minimal Java25 helper.
A true Paper ERROR after game command PASS remains a genuine failed result.
"""
from __future__ import annotations

import argparse
import hashlib
import json
from pathlib import Path
import shutil
import tarfile

import paper_only_ab as paper
import minimal_ticket_ab as minimal
import native_fullstack_ab as full

CORE_NAME = "Slimefun-Legacy-full-stack.jar"
ORIGINAL_TAR_FILE = "runtime/plugins/" + CORE_NAME
MAX_CORE_BYTES = 32 * 1024 * 1024


def require(ok: bool, explanation: str) -> None:
    if not ok:
        raise RuntimeError(explanation)


def stage_core_only(archive: Path, template: Path) -> dict:
    """Extract exactly one pinned core JAR, no other plugin or old-world data."""
    dest = template / "plugins"
    require(dest.is_dir() and not any(dest.iterdir()),
            "core-only template must begin with an empty plugin directory")
    core = dest / CORE_NAME
    seen = 0
    with tarfile.open(archive, "r:gz") as source:
        for member in source:
            if member.name != ORIGINAL_TAR_FILE:
                continue
            seen += 1
            require(seen == 1 and member.isfile()
                    and 0 < member.size <= MAX_CORE_BYTES,
                    "original Slimefun core has invalid or duplicate source bytes")
            opened = source.extractfile(member)
            require(opened is not None, "cannot read original Slimefun core JAR")
            with opened, core.open("xb") as target:
                shutil.copyfileobj(opened, target, 1024 * 1024)
    require(seen == 1 and core.is_file()
            and paper.sha(core) == full.ORIGINAL_CORE_SHA,
            "core-only input is not the original failing Slimefun binary")
    require(len(list(dest.glob("*.jar"))) == 1,
            "core-only source unexpectedly installed a second plugin JAR")
    bstats = dest / "bStats"
    bstats.mkdir(exist_ok=False)
    (bstats / "config.yml").write_text("enabled: false\n", encoding="utf-8")
    return {"name": CORE_NAME, "sha256": paper.sha(core),
            "direct_plugin_jars": 1}


def check_boot(log: Path, previous: bool) -> None:
    data = log.read_text(encoding="utf-8", errors="replace")
    require("Enabling Slimefun v4.1.83" in data,
            "original Slimefun core did not enable in core-only test")
    if previous:
        require("Previous clean shutdown: Yes" in data
                or __import__("re").search(r"previous shutdown\s+Clean", data),
                "core-only second bootstrap did not attest a clean prior shutdown")


def audit_core_minimal(work: Path, row: dict, source_sha: str,
                       helper_sha: str) -> dict:
    """Check the exact 2-plugin inventory and all completed log markers."""
    jarset = {x.name: paper.sha(x) for x in (work / "plugins").glob("*.jar")}
    require(len(jarset) == 2
            and jarset == {CORE_NAME: source_sha, minimal.PLUGIN_NAME: helper_sha},
            "core-only experiment contains missing, modified or unexpected plugin JARs")
    log = work / (row["label"] + ".console.log")
    require(log.is_file() and not log.is_symlink(),
            "core-only minimal helper complete console is missing")
    text = log.read_text(encoding="utf-8", errors="replace")
    counts = {marker: text.count(marker) for marker in minimal.REQUIRED_MARKERS}
    markers_ok = all(n == 1 for n in counts.values())
    seed_ok = text.count("seed=" + str(paper.SEED)) == 1
    core_enabled = "Enabling Slimefun v4.1.83" in text
    primary_poi = len(minimal.POI_PRIMARY.findall(text))
    clean = bool(row.get("complete_clean") and markers_ok
                 and seed_ok and core_enabled and primary_poi == 0
                 and not paper.POI_MARKERS.search(text))
    return {"only_original_core_plus_minimal": True,
            "jar_hashes_match": True, "direct_jar_count": 2,
            "core_enabled": core_enabled,
            "seed_exactly_once": seed_ok,
            "markers": counts,
            "primary_poi_events": primary_poi,
            "complete_clean": clean,
            "console_sha256": paper.sha(log)}


def run_arm(work: Path, java: Path, name: str, core_sha: str,
            helper_sha: str) -> dict:
    row = paper.run_server(
        work, java, ["poi695ticket run",
                     "say POI695_CORE_ONLY_" + name.upper() + "_DONE"],
        name, timeout=480)
    row["audit"] = audit_core_minimal(work, row, core_sha, helper_sha)
    row["regions"] = paper.region_statuses(
        work / paper.WORLD_NAME, paper.GRID_RADIUS)
    row["proven_clean"] = row["audit"]["complete_clean"]
    return row


def classify(cases: dict) -> str:
    if any(not cases.get(name, {}).get("complete_clean")
           for name in ("bootstrap_first", "bootstrap_second")):
        return "CORE_ONLY_BOOTSTRAP_FAILED"
    if "on_demand" not in cases:
        return "ON_DEMAND_NOT_COMPLETED"
    if "pregeneration" not in cases:
        return "PREGENERATION_NOT_COMPLETED"
    pre = cases["pregeneration"]
    if (not pre.get("complete_clean")
            or pre.get("paced_steps_complete") != 81
            or pre.get("regions", {}).get("histogram") != {"minecraft:full": 81}
            or not pre.get("forceload_add_observed")
            or not pre.get("forceload_remove_observed")
            or not pre.get("forceload_clear_observed")):
        return "PREGENERATION_INCOMPLETE_OR_FAILED"
    if "pre_generated" not in cases:
        return "PRE_GENERATED_NOT_COMPLETED"
    arms = (cases["on_demand"], cases["pre_generated"])
    if any(arm.get("audit", {}).get("primary_poi_events", 0) for arm in arms):
        return "GENUINE_CORE_ONLY_POI_FAILURE_RECORDED"
    if all(arm.get("proven_clean") for arm in arms):
        return "BOTH_CORE_ONLY_ARMS_CLEAN_DIAGNOSTIC_ONLY"
    return "CORE_ONLY_NATIVE_ERROR_OR_RECEIPT_MISMATCH"


def execute(artifact: Path, destination: Path, java: Path) -> dict:
    require(not destination.exists(), "refuse to overwrite a previous core-only trial")
    require(destination.resolve().is_relative_to(
            (Path.cwd() / "build").resolve()),
            "core-only trial must remain in a newly created disposable build directory")
    require(java.is_file() and java.with_name("javac").is_file(),
            "complete Java25 runtime is required")
    destination.mkdir(parents=True)
    cases: dict = {}
    result = {"schema": "poi695-core-only-minimal-ticket-ab-v1",
              "scope": "diagnostic, NEVER a release gate or a root-cause conclusion",
              "paper_sha256": paper.PINNED_PAPER_SHA,
              "core_sha256": full.ORIGINAL_CORE_SHA,
              "original_failed_run": "47517682994",
              "seed": paper.SEED,
              "installed_addons": 0,
              "cases": cases, "outcome": "NOT_COMPLETED"}
    try:
        template = destination / "template"
        result["paper_provenance"] = paper.extract_paper(artifact, template)
        result["core"] = stage_core_only(
            artifact / "runtime-state.tar.gz", template)
        for label, previous in (("bootstrap_first", False),
                                ("bootstrap_second", True)):
            row = paper.run_server(
                template, java,
                ["sf doctor status", "sf doctor registry",
                 "say POI695_CORE_ONLY_" + label.upper() + "_DONE"],
                label, timeout=480)
            cases[label] = row
            require(row["complete_clean"],
                    "core-only bootstrap process failed at " + label)
            check_boot(template / (label + ".console.log"), previous)
        baseline = paper.region_statuses(
            template / paper.WORLD_NAME, paper.GRID_RADIUS)
        result["baseline_region_histogram"] = baseline["histogram"]
        require(baseline["central_status"] != "minecraft:full",
                "remote core-only target was already fully generated")
        full.no_symlinks_for_cloning(template)
        result["helper"] = minimal.compile_helper(
            template, destination / "compiled-minimal", java)
        a = destination / "on_demand"
        b = destination / "pre_generated"
        shutil.copytree(template, a)
        shutil.copytree(template, b)
        baseline_digest = paper.sha(template / paper.WORLD_NAME / "level.dat")
        require(paper.sha(a / paper.WORLD_NAME / "level.dat") == baseline_digest
                and paper.sha(b / paper.WORLD_NAME / "level.dat") == baseline_digest,
                "two core-only arms do not start from the same stopped world")
        result["initial_level_dat_sha256"] = baseline_digest
        for work in (a, b):
            helper = work / "plugins" / minimal.PLUGIN_NAME
            shutil.copy2(destination / "compiled-minimal" / minimal.PLUGIN_NAME,
                         helper)
            require(paper.sha(helper) == result["helper"]["jar_sha256"],
                    "core-only arms have mismatched compiled helper binaries")
            require(paper.sha(work / "plugins" / CORE_NAME)
                    == full.ORIGINAL_CORE_SHA,
                    "core-only arm changed the frozen Slimefun core JAR")
        cases["on_demand"] = run_arm(a, java, "on_demand",
                                     full.ORIGINAL_CORE_SHA,
                                     result["helper"]["jar_sha256"])
        if not cases["on_demand"]["proven_clean"]:
            cases["on_demand"]["stopped_world"] = minimal.freeze_failure(
                a, destination / "on_demand-stopped-failure.zip",
                cases["on_demand"])
        pre = paper.run_server(b, java, paper.pregeneration_commands(),
                               "pregeneration", timeout=720)
        pre["regions"] = paper.region_statuses(
            b / paper.WORLD_NAME, paper.GRID_RADIUS)
        cases["pregeneration"] = pre
        if (pre["complete_clean"] and pre["paced_steps_complete"] == 81
                and pre["regions"]["histogram"] == {"minecraft:full": 81}
                and pre["forceload_add_observed"]
                and pre["forceload_remove_observed"]
                and pre["forceload_clear_observed"]):
            cases["pre_generated"] = run_arm(
                b, java, "pre_generated", full.ORIGINAL_CORE_SHA,
                result["helper"]["jar_sha256"])
            if not cases["pre_generated"]["proven_clean"]:
                cases["pre_generated"]["stopped_world"] = minimal.freeze_failure(
                    b, destination / "pre_generated-stopped-failure.zip",
                    cases["pre_generated"])
        result["outcome"] = classify(cases)
    except Exception as error:
        result["outcome"] = "EXPERIMENT_SETUP_OR_CAPTURE_FAILED"
        result["error"] = repr(error)
    finally:
        (destination / "result.json").write_text(
            json.dumps(result, indent=2, sort_keys=True) + "\n",
            encoding="utf-8")
    return result


def main() -> int:
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument("--artifact", type=Path, required=True)
    p.add_argument("--out", type=Path, required=True)
    p.add_argument("--java", type=Path, required=True)
    args = p.parse_args()
    result = execute(args.artifact.resolve(), args.out.resolve(),
                     args.java.resolve())
    print(json.dumps({k: v for k, v in result.items() if k != "cases"},
                     indent=2, sort_keys=True))
    return 0 if result["outcome"] == "BOTH_CORE_ONLY_ARMS_CLEAN_DIAGNOSTIC_ONLY" else 1


if __name__ == "__main__":
    raise SystemExit(main())
