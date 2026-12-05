#!/usr/bin/env python3
"""POI #695: two dependency-valid 22/21 addon cohorts around clean quartet.

This is ONLY a source-pinned diagnostic, never release acceptance. Use exact
Paper26.3/273, original failure seed and official 45-addon r160 source bytes.
Two independent CI jobs test disjoint cohorts on the original clean
Slimefun + Networks + FluffyMachines + WorldEdit quartet.

A genuine post-STOP POI-thread check is always a RED native result. It is
preserved with its stopped world; the code never retries or waives it.
"""
from __future__ import annotations

import argparse
import hashlib
import json
from pathlib import Path
import re
import shutil
import zipfile

import paper_only_ab as paper
import native_fullstack_ab as full
import minimal_ticket_ab as minimal
import core_only_ticket_ab as core
import trio_ticket_ab as trio
import trio_worldedit_ab as quartet

BASE_REPOS = frozenset({
    "wickidcow/SF_NetworksExp",
    "wickidcow/SF_FluffyMachines",
})
ALL_REMAINING = 43
A_COUNT = 22
B_COUNT = 21
MAX_ADDON_BYTES = 64 * 1024 * 1024
COHORTS = ("A", "B")


def require(value: bool, message: str) -> None:
    if not value:
        raise RuntimeError(message)


def plugin_descriptor(jar: bytes) -> tuple[str, str]:
    """Read exact plugin metadata, without assuming jar filename is plugin name."""
    with zipfile.ZipFile(__import__("io").BytesIO(jar)) as archive:
        require(archive.testzip() is None, "official addon JAR has bad CRC")
        filename = next((x for x in ("paper-plugin.yml", "plugin.yml")
                         if x in archive.namelist()), None)
        require(filename is not None, "selected addon has no plugin descriptor")
        raw = archive.read(filename).decode("utf-8-sig")
    def field(key: str) -> str:
        found = re.findall(r"(?mi)^" + key + r":\s*(.*?)\s*$", raw)
        require(len(found) == 1, "addon metadata missing/duplicate " + key)
        return found[0].split("#", 1)[0].strip().strip("'\"")
    plugin, version = field("name"), field("version")
    require(re.fullmatch(r"[a-zA-Z][a-zA-Z0-9_.-]{1,90}", plugin) is not None
            and re.fullmatch(r"[0-9A-Za-z][0-9A-Za-z_.+-]{0,60}", version) is not None,
            "source addon declared invalid plugin identity")
    return plugin, version


def select_and_stage(bundle: Path, template: Path, cohort: str) -> dict:
    require(cohort in COHORTS, "unknown addon cohort")
    manifest, expected = full.exact_bundle(bundle)
    rows = manifest["addons"]
    remaining = sorted(
        (row for row in rows if row["repository"] not in BASE_REPOS),
        key=lambda row: row["repository"],
    )
    require(len(rows) == 45 and len(remaining) == ALL_REMAINING
            and len({x["repository"] for x in remaining}) == ALL_REMAINING,
            "original 45-addon roster changed; refuse cohort inference")
    split = A_COUNT
    selected = remaining[:split] if cohort == "A" else remaining[split:]
    require(len(selected) == (A_COUNT if cohort == "A" else B_COUNT),
            "original cohort size differs from fixed 22/21 split")
    plugins = template / "plugins"
    original_base = {
        core.CORE_NAME, quartet.WORLDEDIT_JAR,
        *(v[0] for v in trio.SELECTED.values()),
    }
    require(plugins.is_dir()
            and {p.name for p in plugins.glob("*.jar")} == original_base,
            "cohort staging requires exact clean core/Networks/Fluffy/WorldEdit")
    stored = {}
    with zipfile.ZipFile(bundle) as archive:
        for row in selected:
            name = row["jar"]
            require(name in expected
                    and name.endswith(".jar")
                    and name not in original_base
                    and "/" not in name and "\\" not in name,
                    "cohort has invalid or overlapping official JAR")
            contents = archive.read(name)
            require(0 < len(contents) <= MAX_ADDON_BYTES
                    and row["sha256"] == expected[name]
                    and hashlib.sha256(contents).hexdigest() == row["sha256"],
                    "cohort source checksum/size mismatch: " + name)
            plugin_name, version = plugin_descriptor(contents)
            destination = plugins / name
            with destination.open("xb") as output:
                output.write(contents)
            require(paper.sha(destination) == row["sha256"],
                    "cohort addon copy changed bytes")
            stored[name] = {
                "repository": row["repository"],
                "name": plugin_name, "version": version,
                "sha256": row["sha256"], "commit": row["commit"],
            }
    require(len(stored) == len(selected)
            and len(list(plugins.glob("*.jar"))) == len(original_base) + len(selected),
            "cohort staging introduced unexpected source JAR")
    return {"cohort": cohort, "count": len(stored),
            "source_commit_order": [x["repository"] for x in selected],
            "plugins": stored, "all_official_roster_size": len(rows)}


def verify_enable(log_file: Path, selected: dict) -> None:
    quartet.verify_boot(log_file, previous_clean=False)
    log = log_file.read_text(encoding="utf-8", errors="replace")
    for name, info in selected["plugins"].items():
        label = f"Enabling {info['name']} v"
        require(log.count(label) == 1,
                f"selected official addon {name} did not enable exactly once")


def check_runtime(work: Path, row: dict, expected: dict,
                  selected: dict) -> dict:
    jar_sha = {path.name: paper.sha(path)
               for path in (work / "plugins").glob("*.jar")}
    require(jar_sha == expected,
            "cohort native run substituted or changed original plugin binaries")
    path = work / (row["label"] + ".console.log")
    require(path.is_file() and not path.is_symlink(),
            "native cohort complete console missing")
    data = path.read_text(encoding="utf-8", errors="replace")
    receipts = {label: data.count(label) for label in minimal.REQUIRED_MARKERS}
    seed_ok = data.count("seed=" + str(paper.SEED)) == 1
    core_ok = "Enabling Slimefun v4.1.83" in data
    base_ok = all(
        f"Enabling {n} v{v}" in data
        for n, v in (("Networks", "1.0.70"),
                     ("FluffyMachines", "26.2.26"))
    ) and "Enabling WorldEdit v" in data
    missing = [
        info["name"] for info in selected["plugins"].values()
        if data.count(f"Enabling {info['name']} v") != 1
    ]
    primary = len(minimal.POI_PRIMARY.findall(data))
    clean = bool(row.get("complete_clean") and seed_ok and core_ok
                 and base_ok and not missing and primary == 0
                 and all(count == 1 for count in receipts.values())
                 and not paper.POI_MARKERS.search(data))
    return {
        "original_source_jars_match": True,
        "direct_jar_count": len(expected),
        "selected_cohort": selected["cohort"],
        "all_selected_addons_enabled": not missing,
        "missing_addons": missing,
        "seed_once": seed_ok,
        "minimal_ticket_receipts": receipts,
        "primary_poi_events": primary,
        "console_sha256": paper.sha(path),
        "complete_clean": clean,
    }


def run_arm(work: Path, java: Path, name: str, expected: dict,
            selected: dict) -> dict:
    row = paper.run_server(
        work, java,
        ["poi695ticket run",
         f"say POI695_COHORT_{selected['cohort']}_{name.upper()}_DONE"],
        name, timeout=480)
    row["audit"] = check_runtime(work, row, expected, selected)
    row["regions"] = paper.region_statuses(
        work / paper.WORLD_NAME, paper.GRID_RADIUS)
    row["proven_clean"] = row["audit"]["complete_clean"]
    return row


def classify(cases: dict, cohort: str) -> str:
    require(cohort in COHORTS, "unknown cohort in classification")
    result = quartet.classify(cases)
    return result.replace("TRIO_WORLDEDIT", "COHORT_" + cohort)


def execute(artifact: Path, bundle: Path, destination: Path,
            java: Path, cohort: str) -> dict:
    require(cohort in COHORTS, "cohort argument must be A or B")
    require(not destination.exists(), "refuse to overwrite a prior cohort experiment")
    require(destination.resolve().is_relative_to((Path.cwd() / "build").resolve()),
            "addon cohort may only run inside new repository build directory")
    require(java.is_file() and java.with_name("javac").is_file(),
            "explicit complete Java25 JDK required")
    destination.mkdir(parents=True)
    cases = {}
    result = {
        "schema": "poi695-addon-cohort-minimal-ticket-ab-v1",
        "scope": "DIAGNOSTIC ONLY, not release or issue closure",
        "cohort": cohort,
        "original_paper_sha256": paper.PINNED_PAPER_SHA,
        "original_core_sha256": full.ORIGINAL_CORE_SHA,
        "original_official_bundle_sha256": full.ORIGINAL_BUNDLE_SHA,
        "world_seed": paper.SEED,
        "original_failed_run": 47517682994,
        "cases": cases, "outcome": "NOT_STARTED",
    }
    try:
        template = destination / "template"
        result["paper"] = paper.extract_paper(artifact, template)
        result["core"] = core.stage_core_only(
            artifact / "runtime-state.tar.gz", template)
        result["trio"] = trio.stage_trio(bundle, template)
        result["worldedit"] = quartet.stage_worldedit(
            artifact / "runtime-state.tar.gz", template)
        selected = select_and_stage(bundle, template, cohort)
        result["selection"] = selected
        for label, previous in (("bootstrap_first", False),
                                ("bootstrap_second", True)):
            actions = [
                "sf doctor status", "sf doctor registry",
                f"say POI695_COHORT_{cohort}_{label.upper()}_DONE",
            ]
            case = paper.run_server(template, java, actions, label, timeout=480)
            cases[label] = case
            require(case["complete_clean"],
                    "selected cohort real bootstrap failed: " + label)
            quartet.verify_boot(template / (label + ".console.log"), previous)
            verify_enable(template / (label + ".console.log"), selected)
        baseline = paper.region_statuses(
            template / paper.WORLD_NAME, paper.GRID_RADIUS)
        require(baseline["central_status"] != "minecraft:full",
                "cohort bootstrap pre-generated original remote negative control")
        result["initial_region_histogram"] = baseline["histogram"]
        full.no_symlinks_for_cloning(template)
        result["minimal_helper"] = minimal.compile_helper(
            template, destination / "compiled-minimal", java)
        a, b = destination / "on_demand", destination / "pre_generated"
        shutil.copytree(template, a)
        shutil.copytree(template, b)
        baseline_hash = paper.sha(template / paper.WORLD_NAME / "level.dat")
        result["identical_baseline_level_dat_sha256"] = baseline_hash
        pinned = {core.CORE_NAME: full.ORIGINAL_CORE_SHA,
                  quartet.WORLDEDIT_JAR: quartet.WORLDEDIT_SHA256}
        pinned.update({name: info["sha256"]
                       for name, info in result["trio"].items()})
        pinned.update({name: info["sha256"]
                       for name, info in selected["plugins"].items()})
        pinned[minimal.PLUGIN_NAME] = result["minimal_helper"]["jar_sha256"]
        for work in (a, b):
            require(paper.sha(work / paper.WORLD_NAME / "level.dat")
                    == baseline_hash,
                    "two cohort arms do not start from same saved world")
            shutil.copy2(
                destination / "compiled-minimal" / minimal.PLUGIN_NAME,
                work / "plugins" / minimal.PLUGIN_NAME)
            require({x.name: paper.sha(x)
                     for x in (work / "plugins").glob("*.jar")} == pinned,
                    "cloned cohort JAR identity differs from the original source")
        cases["on_demand"] = run_arm(a, java, "on_demand", pinned, selected)
        if not cases["on_demand"]["proven_clean"]:
            cases["on_demand"]["stopped_world"] = minimal.freeze_failure(
                a, destination / "on_demand-stopped-failure.zip",
                cases["on_demand"])
        pregeneration = paper.run_server(
            b, java, paper.pregeneration_commands(),
            "pregeneration", timeout=720)
        pregeneration["regions"] = paper.region_statuses(
            b / paper.WORLD_NAME, paper.GRID_RADIUS)
        cases["pregeneration"] = pregeneration
        if (pregeneration["complete_clean"]
                and pregeneration["paced_steps_complete"] == 81
                and pregeneration["regions"]["histogram"] == {"minecraft:full": 81}
                and pregeneration["forceload_add_observed"]
                and pregeneration["forceload_remove_observed"]
                and pregeneration["forceload_clear_observed"]):
            cases["pre_generated"] = run_arm(
                b, java, "pre_generated", pinned, selected)
            if not cases["pre_generated"]["proven_clean"]:
                cases["pre_generated"]["stopped_world"] = minimal.freeze_failure(
                    b, destination / "pre_generated-stopped-failure.zip",
                    cases["pre_generated"])
        result["outcome"] = classify(cases, cohort)
    except Exception as exc:
        result["outcome"] = "EXPERIMENT_SETUP_OR_COLLECTION_FAILED"
        result["error"] = repr(exc)
    finally:
        (destination / "result.json").write_text(
            json.dumps(result, indent=2, sort_keys=True) + "\n",
            encoding="utf-8")
    return result


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--cohort", choices=COHORTS, required=True)
    parser.add_argument("--artifact", type=Path, required=True)
    parser.add_argument("--bundle", type=Path, required=True)
    parser.add_argument("--out", type=Path, required=True)
    parser.add_argument("--java", type=Path, required=True)
    args = parser.parse_args()
    result = execute(args.artifact.resolve(), args.bundle.resolve(),
                     args.out.resolve(), args.java.resolve(), args.cohort)
    print(json.dumps({k: v for k, v in result.items() if k != "cases"},
                     sort_keys=True, indent=2))
    return 0 if result["outcome"] == (
        "BOTH_COHORT_" + args.cohort + "_ARMS_CLEAN_DIAGNOSTIC_ONLY"
    ) else 1


if __name__ == "__main__":
    raise SystemExit(main())
