#!/usr/bin/env python3
"""POI #695: minimal getChunkAt/ticket with original full Slimefun addon load.

A test-only, fixed-seed factorial control on the original Paper26.3/273,
Slimefun core and 45 official-addon JARs from the real native failure.
The minimal helper, NOT the Networks/Fluffy item test, is invoked. A red
native shutdown must stay red; this never releases Slimefun v4.1.84.
"""
from __future__ import annotations

import argparse
import hashlib
import json
from pathlib import Path
import shutil

import paper_only_ab as paper
import minimal_ticket_ab as minimal
import native_fullstack_ab as full


def require(cond: bool, message: str) -> None:
    if not cond:
        raise RuntimeError(message)


def audit_fullstack_minimal(work: Path, row: dict, expected: dict,
                            addon_names: list[str],
                            minimal_jar_sha: str) -> dict:
    """Verify every original binary and the actual minimal API command + stop.

    Do NOT turn off the original Paper-only scanner. We separately check
    45 original addon identities and the additional helper, rather than
    reclassifying a full plugin stack as a one-plugin Paper-only fixture.
    """
    log = work / (row["label"] + ".console.log")
    require(log.is_file() and not log.is_symlink(),
            "missing stopped real full-addon minimal console")
    raw = log.read_text(encoding="utf-8", errors="replace")
    names = {**expected, minimal.PLUGIN_NAME: minimal_jar_sha}
    found = {p.name: paper.sha(p) for p in (work / "plugins").glob("*.jar")}
    require(len(found) == 48 and set(found) == set(names),
            "full-addon minimal fixture has an unexpected or missing direct JAR")
    require(all(found[name] == digest for name, digest in names.items()),
            "a staged addon/core/helper binary was mutated across the test")
    counts = {label: raw.count(label) for label in minimal.REQUIRED_MARKERS}
    complete = all(value == 1 for value in counts.values())
    complete = complete and raw.count("seed=" + str(paper.SEED)) == 1
    complete = complete and row.get("complete_clean", False)
    complete = complete and not paper.POI_MARKERS.search(raw)
    primary = len(minimal.POI_PRIMARY.findall(raw))
    if primary:
        complete = False
    required_enabled = ["Enabling " + name + " v" for name in addon_names]
    missing_enabled = [name for name in required_enabled if name not in raw]
    if "[Slimefun] Enabling Slimefun v4.1.83" not in raw or missing_enabled:
        complete = False
    return {
        "original_47_hashes_match": True,
        "direct_jar_count": 48,
        "minimal_jar_sha256": minimal_jar_sha,
        "marker_counts": counts,
        "source_seed_once": raw.count("seed=" + str(paper.SEED)) == 1,
        "missing_addon_enable_lines": missing_enabled,
        "primary_poi_events": primary,
        "console_sha256": paper.sha(log),
        "complete_clean": bool(complete),
    }


def run_minimal_arm(work: Path, java: Path, name: str, original: dict,
                    addon_names: list[str], helper_sha: str) -> dict:
    row = paper.run_server(work, java, [
        "poi695ticket run", "say POI695_FULLADDON_MINIMAL_" + name.upper() + "_DONE"
    ], name, timeout=480)
    expected = dict(original)
    row["audit"] = audit_fullstack_minimal(
        work, row, expected, addon_names, helper_sha)
    row["regions"] = paper.region_statuses(work / paper.WORLD_NAME,
                                            paper.GRID_RADIUS)
    row["proven_clean"] = row["audit"]["complete_clean"]
    return row


def classify(cases: dict) -> str:
    required_boots = ("bootstrap_first", "bootstrap_second")
    if any(not cases.get(name, {}).get("complete_clean") for name in required_boots):
        return "BOOTSTRAP_OR_SETUP_FAILED"
    if "on_demand" not in cases:
        return "ON_DEMAND_NOT_COMPLETED"
    prep = cases.get("pregeneration")
    if prep is None:
        return "PREGENERATION_NOT_COMPLETED"
    if (not prep.get("complete_clean")
            or prep.get("paced_steps_complete") != 81
            or prep.get("regions", {}).get("histogram") != {"minecraft:full": 81}
            or not prep.get("forceload_add_observed")
            or not prep.get("forceload_remove_observed")
            or not prep.get("forceload_clear_observed")):
        return "PREGENERATION_INCOMPLETE_OR_FAILED"
    if "pre_generated" not in cases:
        return "PRE_GENERATED_NOT_COMPLETED"
    arms = (cases["on_demand"], cases["pre_generated"])
    if any(arm.get("audit", {}).get("primary_poi_events", 0) for arm in arms):
        return "GENUINE_FULLADDON_MINIMAL_POI_FAILURE_RECORDED"
    if all(arm.get("proven_clean") for arm in arms):
        return "BOTH_FULLADDON_MINIMAL_ARMS_CLEAN_DIAGNOSTIC_ONLY"
    return "FULLADDON_MINIMAL_RUNTIME_OR_RECEIPT_FAILED"


def execute(artifact: Path, bundle: Path, destination: Path, java: Path) -> dict:
    require(not destination.exists(), "refuse to overwrite a prior diagnostic run")
    require(destination.resolve().is_relative_to((Path.cwd() / "build").resolve()),
            "fulladdon minimal experiment is restricted to a new build directory")
    require(java.is_file() and java.with_name("javac").is_file(),
            "exact Java25 JDK is required")
    destination.mkdir(parents=True)
    cases: dict = {}
    result = {
        "schema": "poi695-fulladdon-minimal-ticket-ab-v1",
        "scope": "diagnostic only, no release gate",
        "source_failure_run": "47517682994",
        "seed": paper.SEED,
        "paper_sha256": paper.PINNED_PAPER_SHA,
        "original_core_sha256": full.ORIGINAL_CORE_SHA,
        "original_addon_bundle_sha256": full.ORIGINAL_BUNDLE_SHA,
        "cases": cases,
        "outcome": "NOT_COMPLETED",
    }
    try:
        _manifest, expected_addons = full.exact_bundle(bundle)
        template = destination / "template" / "full-stack-26.3"
        result["paper"] = paper.extract_paper(artifact, template)
        captured_plugins = full.stage_original_plugins(
            artifact / "runtime-state.tar.gz", template, expected_addons)
        result["plugins"] = {
            "count": captured_plugins["count"],
            "addon_count": captured_plugins["addon_count"],
            "core_sha256": captured_plugins["core_sha256"],
            "worldedit_sha256": captured_plugins["jar_hashes"]["WorldEdit-runtime.jar"],
        }
        original_hashes = captured_plugins["jar_hashes"]
        for label, previous in (("bootstrap_first", False),
                                ("bootstrap_second", True)):
            command = ["sf doctor status", "sf doctor registry",
                       "say POI695_FULL_MINIMAL_" + label.upper() + "_DONE"]
            case = paper.run_server(template, java, command, label, timeout=480)
            cases[label] = case
            require(case["complete_clean"],
                    "full 45-addon bootstrap failed in " + label)
            full.check_boot(template / (label + ".console.log"),
                            captured_plugins["required_addon_names"], previous)
        baseline = paper.region_statuses(
            template / paper.WORLD_NAME, paper.GRID_RADIUS)
        result["bootstrap_regions"] = {
            "central_status": baseline["central_status"],
            "histogram": baseline["histogram"],
        }
        require(baseline["central_status"] != "minecraft:full",
                "the full stack bootstrap pre-generated the remote negative control")
        full.no_symlinks_for_cloning(template)
        source_build = destination / "compiled-minimal"
        result["minimal_helper"] = minimal.compile_helper(template, source_build, java)
        first = destination / "on_demand"
        second = destination / "pre_generated"
        shutil.copytree(template, first)
        shutil.copytree(template, second)
        def baseline_hash(work):
            return paper.sha(work / paper.WORLD_NAME / "level.dat")
        result["identical_initial_world_sha256"] = baseline_hash(template)
        require(baseline_hash(first) == baseline_hash(second)
                == result["identical_initial_world_sha256"],
                "full-addon minimal arms do not share identical stopped baseline world")
        for work in (first, second):
            plugin = work / "plugins" / minimal.PLUGIN_NAME
            shutil.copy2(source_build / minimal.PLUGIN_NAME, plugin)
            require(paper.sha(plugin) == result["minimal_helper"]["jar_sha256"],
                    "full addon minimal arms have differing helper JARs")
            jar_names = {p.name: paper.sha(p)
                         for p in (work / "plugins").glob("*.jar")}
            require(len(jar_names) == 48
                    and all(jar_names.get(name) == digest
                            for name, digest in original_hashes.items()),
                    "one full-addon arm changed the frozen core or 45-addon inputs")
        cases["on_demand"] = run_minimal_arm(
            first, java, "on_demand", original_hashes,
            captured_plugins["required_addon_names"],
            result["minimal_helper"]["jar_sha256"])
        if not cases["on_demand"]["proven_clean"]:
            cases["on_demand"]["stopped_world"] = minimal.freeze_failure(
                first, destination / "on_demand-stopped-failure.zip",
                cases["on_demand"])
        prep = paper.run_server(second, java, paper.pregeneration_commands(),
                                "pregeneration", timeout=720)
        prep["regions"] = paper.region_statuses(
            second / paper.WORLD_NAME, paper.GRID_RADIUS)
        cases["pregeneration"] = prep
        if (prep["complete_clean"] and prep["paced_steps_complete"] == 81
                and prep["regions"]["histogram"] == {"minecraft:full": 81}
                and prep["forceload_add_observed"]
                and prep["forceload_remove_observed"]
                and prep["forceload_clear_observed"]):
            cases["pre_generated"] = run_minimal_arm(
                second, java, "pre_generated", original_hashes,
                captured_plugins["required_addon_names"],
                result["minimal_helper"]["jar_sha256"])
            if not cases["pre_generated"]["proven_clean"]:
                cases["pre_generated"]["stopped_world"] = minimal.freeze_failure(
                    second, destination / "pre_generated-stopped-failure.zip",
                    cases["pre_generated"])
        result["outcome"] = classify(cases)
    except Exception as error:
        result["outcome"] = "EXPERIMENT_SETUP_OR_COLLECTION_FAILED"
        result["error"] = repr(error)
    finally:
        (destination / "result.json").write_text(
            json.dumps(result, indent=2, sort_keys=True) + "\n", encoding="utf-8")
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
    print(json.dumps({k: v for k, v in result.items() if k != "cases"},
                     sort_keys=True, indent=2))
    return 0 if result["outcome"] == "BOTH_FULLADDON_MINIMAL_ARMS_CLEAN_DIAGNOSTIC_ONLY" else 1


if __name__ == "__main__":
    raise SystemExit(main())
