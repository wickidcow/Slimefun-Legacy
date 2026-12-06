#!/usr/bin/env python3
"""POI #695: source-pinned A22 + Bfirst11 / Blast10 crossover controls.

Only test/addon cohort composition changes from verified green 22/21 groups.
Original Paper26.3/273, real source SHA, seed, Java25 minimum ticket helper,
and complete-log post-STOP POI guard are UNCHANGED. This is not a release gate.
"""
from __future__ import annotations

import argparse
import hashlib
import json
from pathlib import Path
import shutil
import zipfile

import paper_only_ab as paper
import native_fullstack_ab as full
import core_only_ticket_ab as core
import minimal_ticket_ab as minimal
import trio_ticket_ab as trio
import trio_worldedit_ab as quartet
import addon_cohort_ab as cohort

OVERLAPS = {"A_B_FIRST": 33, "A_B_LAST": 32, "A_B_FIRST6": 28,
            "A_B_NEXT5": 27, "A_B_FIRST3": 25, "A_B_NEXT3": 25,
            "A_B_FIRST3_LUCKY": 26, "A_B_FIRST3_MAGIC": 26,
            "A_B_FIRST3_MILITARY": 26,
            "A_B_LUCKY_ONLY": 23, "A_B_MAGIC_ONLY": 23,
            "A_B_LUCKY_IE2": 24, "A_B_LUCKY_JEG": 24,
            "A_B_LUCKY_LITE": 24, "A_B_MAGIC_IE2": 24,
            "A_B_MAGIC_JEG": 24, "A_B_MAGIC_LITE": 24,
            "A_B_LUCKY_IE2_JEG": 25, "A_B_LUCKY_IE2_LITE": 25, "A_B_LUCKY_JEG_LITE": 25,
            "B_MAGIC_ONLY": 1, "B_LITE_ONLY": 1, "B_MAGIC_LITE": 2,
            "A_FIRST11_MAGIC_LITE": 13, "A_LAST11_MAGIC_LITE": 13,
            "A_MINUS_Q1_MAGIC_LITE": 19,
            "A_MINUS_Q2_MAGIC_LITE": 18,
            "A_MINUS_Q3_MAGIC_LITE": 19,
            "A_MINUS_Q4_MAGIC_LITE": 18,
            "A_MINUS_ALCHIMIA_MAGIC_LITE": 23,
            "A_MINUS_EXTRAHEADS_MAGIC_LITE": 23,
            "A_MINUS_FLOWERPOWER_MAGIC_LITE": 23,
            "A_MINUS_HOTBARPETS_MAGIC_LITE": 23}
MINIMAL_B_REPOS = {
    "B_MAGIC_ONLY": {"wickidcow/SF_MagicExpansion"},
    "B_LITE_ONLY": {"wickidcow/SF_LiteXpansion"},
    "B_MAGIC_LITE": {"wickidcow/SF_MagicExpansion", "wickidcow/SF_LiteXpansion"},
}
A_HALF_REPOS = {
    "A_FIRST11_MAGIC_LITE": (
        "SF_AlchimiaVitae", "SF_BetterChests", "SF_BetterFarming",
        "SF_CrystamaeHistoria", "SF_CultivationLegacy", "SF_DankTech2",
        "SF_DracFun2", "SF_DynaTech", "SF_ElectricSpawners",
        "SF_ExoticGarden", "SF_ExtraHeads",
    ),
    "A_LAST11_MAGIC_LITE": (
        "SF_FNAmplifications", "SF_FastMachines", "SF_FinalTECH",
        "SF_FlowerPower", "SF_FoxyMachines", "SF_Galactifun",
        "SF_Gastronomicon", "SF_GeneticChickEngineering", "SF_HotbarPets",
        "SF_IDreamOfEasy", "SF_InfernalExpansion",
    ),
}
# Fixed disjoint omitted blocks of the original A22 alphabetical roster.
# Their union is A22; each remaining cohort spans both former clean halves.
A_OMITTED_QUARTERS = {
    "A_MINUS_Q1_MAGIC_LITE": (0, 5),
    "A_MINUS_Q2_MAGIC_LITE": (5, 11),
    "A_MINUS_Q3_MAGIC_LITE": (11, 16),
    "A_MINUS_Q4_MAGIC_LITE": (16, 22),
}
# Equal-size near-full controls: one representative omission per prior quarter.
A_OMITTED_SINGLES = {
    "A_MINUS_ALCHIMIA_MAGIC_LITE": "SF_AlchimiaVitae",
    "A_MINUS_EXTRAHEADS_MAGIC_LITE": "SF_ExtraHeads",
    "A_MINUS_FLOWERPOWER_MAGIC_LITE": "SF_FlowerPower",
    "A_MINUS_HOTBARPETS_MAGIC_LITE": "SF_HotbarPets",
}
BASE_TOTAL = 4


def require(value: bool, message: str) -> None:
    if not value:
        raise RuntimeError(message)


def select_and_stage(bundle: Path, runtime: Path, group: str) -> dict:
    require(group in OVERLAPS, "unknown fixed intersecting addon cohort")
    manifest, source = full.exact_bundle(bundle)
    rows = sorted((x for x in manifest["addons"]
                   if x["repository"] not in cohort.BASE_REPOS),
                  key=lambda x: x["repository"])
    require(len(manifest["addons"]) == 45 and len(rows) == 43
            and len({r["repository"] for r in rows}) == 43,
            "original official source roster changed")
    a, b = rows[:22], rows[22:]
    require(len(a) == 22 and len(b) == 21, "original frozen cohort split differs")
    # Bfirst11 was the actual red loaded-stack negative, while B-last10
    # was clean. These two new predeclared conditions partition ONLY Bfirst11
    # into six/five original source-ordered addon JARs with A22 held fixed.
    b_partitions = {
        "A_B_FIRST": b[:11],
        "A_B_LAST": b[11:],
        "A_B_FIRST6": b[:6],
        "A_B_NEXT5": b[6:11],
        "A_B_FIRST3": b[:3],
        "A_B_NEXT3": b[3:6],
        # Each condition changes ONE additional official addon. No runtime
        # retries or production jar substitutions; all source pins retained.
        "A_B_FIRST3_LUCKY": b[:3] + b[3:4],
        "A_B_FIRST3_MAGIC": b[:3] + b[4:5],
        "A_B_FIRST3_MILITARY": b[:3] + b[5:6],
        # Remove all of Bfirst3 from the genuine conditional Lucky/Magic
        # negatives. These two arms hold A22 fixed, adding only one of B.
        "A_B_LUCKY_ONLY": b[3:4],
        "A_B_MAGIC_ONLY": b[4:5],
        # Hold the clean A22 + Lucky or Magic baseline and add exactly
        # ONE member from the otherwise clean Infinity/JEG/LiteXpansion trio.
        # This isolates conditional interactions, not a plugin root cause.
        "A_B_LUCKY_IE2": b[3:4] + b[0:1],
        "A_B_LUCKY_JEG": b[3:4] + b[1:2],
        "A_B_LUCKY_LITE": b[3:4] + b[2:3],
        "A_B_MAGIC_IE2": b[4:5] + b[0:1],
        "A_B_MAGIC_JEG": b[4:5] + b[1:2],
        "A_B_MAGIC_LITE": b[4:5] + b[2:3],
        # Lucky single-partner conditions passed; isolate each two-member subset.
        "A_B_LUCKY_IE2_JEG": b[3:4] + b[0:2],
        "A_B_LUCKY_IE2_LITE": b[3:4] + b[0:1] + b[2:3],
        "A_B_LUCKY_JEG_LITE": b[3:4] + b[1:3],
        # Remove all A22 addons; Magic and Lite require only Slimefun.
        "B_MAGIC_ONLY": b[4:5],
        "B_LITE_ONLY": b[2:3],
        "B_MAGIC_LITE": b[4:5] + b[2:3],
        "A_FIRST11_MAGIC_LITE": b[4:5] + b[2:3],
        "A_LAST11_MAGIC_LITE": b[4:5] + b[2:3],
        "A_MINUS_Q1_MAGIC_LITE": b[4:5] + b[2:3],
        "A_MINUS_Q2_MAGIC_LITE": b[4:5] + b[2:3],
        "A_MINUS_Q3_MAGIC_LITE": b[4:5] + b[2:3],
        "A_MINUS_Q4_MAGIC_LITE": b[4:5] + b[2:3],
        "A_MINUS_ALCHIMIA_MAGIC_LITE": b[4:5] + b[2:3],
        "A_MINUS_EXTRAHEADS_MAGIC_LITE": b[4:5] + b[2:3],
        "A_MINUS_FLOWERPOWER_MAGIC_LITE": b[4:5] + b[2:3],
        "A_MINUS_HOTBARPETS_MAGIC_LITE": b[4:5] + b[2:3],
    }
    selected_b = b_partitions[group]
    selected_a = [] if group in MINIMAL_B_REPOS else a
    if group in MINIMAL_B_REPOS:
        require({row["repository"] for row in selected_b} == MINIMAL_B_REPOS[group],
                "minimal Magic/Lite source identity differs from predeclared selection")
    if group in A_HALF_REPOS:
        selected_a = a[:11] if group == "A_FIRST11_MAGIC_LITE" else a[11:]
        require(tuple(row["repository"] for row in selected_a) ==
                tuple("wickidcow/" + repo for repo in A_HALF_REPOS[group]),
                "A11 source identity differs from predeclared selection")
        require({row["repository"] for row in selected_b} == MINIMAL_B_REPOS["B_MAGIC_LITE"],
                "Magic/Lite pair source identity differs from predeclared selection")
    if group in A_OMITTED_QUARTERS or group in A_OMITTED_SINGLES:
        expected_a = (A_HALF_REPOS["A_FIRST11_MAGIC_LITE"]
                      + A_HALF_REPOS["A_LAST11_MAGIC_LITE"])
        require(tuple(row["repository"] for row in a) ==
                tuple("wickidcow/" + repo for repo in expected_a),
                "A22 source identity differs from predeclared selection")
        require({row["repository"] for row in selected_b} == MINIMAL_B_REPOS["B_MAGIC_LITE"],
                "Magic/Lite pair source identity differs from predeclared selection")
        if group in A_OMITTED_QUARTERS:
            first, end = A_OMITTED_QUARTERS[group]
            selected_a = a[:first] + a[end:]
        else:
            omitted_repo = "wickidcow/" + A_OMITTED_SINGLES[group]
            selected_a = [row for row in a if row["repository"] != omitted_repo]
            require(len(selected_a) == 21, "exactly one original A22 member must be omitted")
    selected = selected_a + selected_b
    require(len(selected) == OVERLAPS[group]
            and len({row["repository"] for row in selected}) == len(selected),
            "overlap contains duplicate official source row")
    plugins = runtime / "plugins"
    base = {core.CORE_NAME, quartet.WORLDEDIT_JAR,
            *(v[0] for v in trio.SELECTED.values())}
    require({p.name for p in plugins.glob("*.jar")} == base,
            "overlap requires exact clean core/Networks/Fluffy/WorldEdit base")
    # Validate the entire pinned selection before changing the disposable runtime.
    # The original bundle SHA and per-JAR size limits bound the selected inputs.
    stored = {}
    prepared = {}
    with zipfile.ZipFile(bundle) as archive:
        for row in selected:
            filename = row["jar"]
            require(filename.endswith(".jar") and "/" not in filename
                    and "\\" not in filename and filename not in base
                    and filename not in stored and filename in source and source[filename] == row["sha256"],
                    "frozen official overlap row/manifest mismatch")
            contents = archive.read(filename)
            require(0 < len(contents) <= cohort.MAX_ADDON_BYTES
                    and hashlib.sha256(contents).hexdigest() == row["sha256"],
                    "overlap source JAR differs from its immutable SHA")
            plugin, version = cohort.plugin_descriptor(contents)
            prepared[filename] = contents
            stored[filename] = {
                "repository": row["repository"], "name": plugin,
                "version": version, "sha256": row["sha256"],
                "commit": row["commit"],
            }
    require(len(stored) == len(prepared) == OVERLAPS[group],
            "source-pinned overlap prepared wrong plugin count")
    # All input validation succeeded. Only now create new files exclusively.
    created = []
    try:
        for filename, contents in prepared.items():
            output = plugins / filename
            with output.open("xb") as dest:
                created.append(output)
                dest.write(contents)
            require(paper.sha(output) == stored[filename]["sha256"],
                    "overlap addon staged bytes changed")
        require({p.name for p in plugins.glob("*.jar")} == base | set(prepared),
                "source-pinned overlap loaded wrong plugin inventory")
    except Exception:
        # Remove only paths successfully created by this staging operation;
        # never touch baseline files or an existing path that refused creation.
        for output in reversed(created):
            output.unlink()
        raise
    return {
        "cohort": group, "count": len(stored), "plugins": stored,
        "source_commit_order": [x["repository"] for x in selected],
        "intersection_base_count": len(selected_a),
        "added_b_count": len(selected_b),
        "excluded_b_count": len(b) - len(selected_b),
    }


def classify(cases: dict, group: str) -> str:
    require(group in OVERLAPS, "invalid native crossover condition")
    return quartet.classify(cases).replace("TRIO_WORLDEDIT", "OVERLAP_" + group)


def execute(artifact: Path, bundle: Path, destination: Path,
            java: Path, group: str) -> dict:
    require(group in OVERLAPS, "unknown overlap group")
    require(not destination.exists(), "do not overwrite an earlier experiment")
    require(destination.resolve().is_relative_to((Path.cwd() / "build").resolve()),
            "experiment can only write to a new repository build directory")
    require(java.is_file() and java.with_name("javac").is_file(),
            "complete Java25 JDK required")
    destination.mkdir(parents=True)
    cases = {}
    result = {
        "schema": "poi695-overlapping-addon-minimal-ticket-ab-v1",
        "scope": "DIAGNOSTIC ONLY — no release pass or issue closure",
        "group": group, "count": OVERLAPS[group],
        "paper_sha256": paper.PINNED_PAPER_SHA,
        "core_sha256": full.ORIGINAL_CORE_SHA,
        "bundle_sha256": full.ORIGINAL_BUNDLE_SHA,
        "source_failure_run": 47517682994,
        "seed": paper.SEED, "cases": cases, "outcome": "NOT_STARTED",
    }
    try:
        template = destination / "template"
        result["paper"] = paper.extract_paper(artifact, template)
        result["core"] = core.stage_core_only(
            artifact / "runtime-state.tar.gz", template)
        result["trio"] = trio.stage_trio(bundle, template)
        result["worldedit"] = quartet.stage_worldedit(
            artifact / "runtime-state.tar.gz", template)
        result["selection"] = select_and_stage(bundle, template, group)
        for label, previous in (("bootstrap_first", False),
                                ("bootstrap_second", True)):
            actions = [
                "sf doctor status", "sf doctor registry",
                f"say POI695_OVERLAP_{group}_{label.upper()}_DONE"]
            item = paper.run_server(template, java, actions, label, timeout=480)
            cases[label] = item
            require(item["complete_clean"],
                    "original overlap failed clean bootstrap: " + label)
            quartet.verify_boot(template / (label + ".console.log"), previous)
            cohort.verify_enable(template / (label + ".console.log"),
                                 result["selection"])
        baseline = paper.region_statuses(
            template / paper.WORLD_NAME, paper.GRID_RADIUS)
        require(baseline["central_status"] != "minecraft:full",
                "overlap bootstrap already generated remote negative control")
        result["bootstrap_region_histogram"] = baseline["histogram"]
        full.no_symlinks_for_cloning(template)
        result["minimal_helper"] = minimal.compile_helper(
            template, destination / "compiled-minimal", java)
        on_demand = destination / "on_demand"
        prepared = destination / "pre_generated"
        shutil.copytree(template, on_demand)
        shutil.copytree(template, prepared)
        baseline_sha = paper.sha(template / paper.WORLD_NAME / "level.dat")
        result["baseline_level_dat_sha256"] = baseline_sha
        binaries = {core.CORE_NAME: full.ORIGINAL_CORE_SHA,
                    quartet.WORLDEDIT_JAR: quartet.WORLDEDIT_SHA256}
        binaries.update({name: row["sha256"]
                         for name, row in result["trio"].items()})
        binaries.update({name: row["sha256"]
                         for name, row in result["selection"]["plugins"].items()})
        binaries[minimal.PLUGIN_NAME] = result["minimal_helper"]["jar_sha256"]
        require(len(binaries) == BASE_TOTAL + OVERLAPS[group] + 1,
                "source baseline and crossover total JAR count mismatch")
        for work in (on_demand, prepared):
            require(paper.sha(work / paper.WORLD_NAME / "level.dat")
                    == baseline_sha, "paired overlap world bytes are not identical")
            shutil.copy2(
                destination / "compiled-minimal" / minimal.PLUGIN_NAME,
                work / "plugins" / minimal.PLUGIN_NAME)
            require({j.name: paper.sha(j)
                     for j in (work / "plugins").glob("*.jar")} == binaries,
                    "crossover candidate differs from immutable source JARs")
        cases["on_demand"] = cohort.run_arm(
            on_demand, java, "on_demand", binaries, result["selection"])
        if not cases["on_demand"]["proven_clean"]:
            cases["on_demand"]["stopped_world"] = minimal.freeze_failure(
                on_demand, destination / "on_demand-stopped-failure.zip",
                cases["on_demand"])
        prep = paper.run_server(
            prepared, java, paper.pregeneration_commands(),
            "pregeneration", timeout=720)
        prep["regions"] = paper.region_statuses(
            prepared / paper.WORLD_NAME, paper.GRID_RADIUS)
        cases["pregeneration"] = prep
        if (prep["complete_clean"] and prep["paced_steps_complete"] == 81
                and prep["regions"]["histogram"] == {"minecraft:full": 81}
                and prep["forceload_add_observed"]
                and prep["forceload_remove_observed"]
                and prep["forceload_clear_observed"]):
            cases["pre_generated"] = cohort.run_arm(
                prepared, java, "pre_generated",
                binaries, result["selection"])
            if not cases["pre_generated"]["proven_clean"]:
                cases["pre_generated"]["stopped_world"] = minimal.freeze_failure(
                    prepared, destination / "pre_generated-stopped-failure.zip",
                    cases["pre_generated"])
        result["outcome"] = classify(cases, group)
    except Exception as exc:
        result["outcome"] = "EXPERIMENT_SETUP_OR_COLLECTION_FAILED"
        result["error"] = repr(exc)
    finally:
        (destination / "result.json").write_text(
            json.dumps(result, sort_keys=True, indent=2) + "\n",
            encoding="utf-8")
    return result


def main() -> int:
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument("--group", choices=OVERLAPS, required=True)
    p.add_argument("--artifact", type=Path, required=True)
    p.add_argument("--bundle", type=Path, required=True)
    p.add_argument("--out", type=Path, required=True)
    p.add_argument("--java", type=Path, required=True)
    args = p.parse_args()
    result = execute(args.artifact.resolve(), args.bundle.resolve(),
                     args.out.resolve(), args.java.resolve(), args.group)
    print(json.dumps({key: val for key, val in result.items() if key != "cases"},
                     indent=2, sort_keys=True))
    return 0 if result["outcome"] == (
        "BOTH_OVERLAP_" + args.group + "_ARMS_CLEAN_DIAGNOSTIC_ONLY"
    ) else 1


if __name__ == "__main__":
    raise SystemExit(main())
