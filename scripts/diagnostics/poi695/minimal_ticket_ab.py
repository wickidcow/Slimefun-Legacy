#!/usr/bin/env python3
"""Fixed-seed pinned Paper-only POI #695 API/ticket lifecycle A/B.

Do not use as a Slimefun release gate. The only Java plugin is the checked-in
minimal test class, compiled against the EXACT Paper runtime recovered from a
real failed Slimefun test, with NO Slimefun or addon JARs installed.

Both arms clone one fresh, clean, stopped world. The real Java helper performs
one synchronous getChunkAt(256,256), adds one plugin chunk ticket, and removes
that same ticket during onDisable, like the original Slimefun native helper.
"""
from __future__ import annotations

import argparse
import hashlib
import json
from pathlib import Path
import re
import shutil
import subprocess
import tarfile
import time
import zipfile

import paper_only_ab as paper

HERE = Path(__file__).resolve().parent
JAVA_SOURCE = HERE / "MinimalTicketProbe.java"
PLUGIN_NAME = "POI695MinimalTicket.jar"
REQUIRED_MARKERS = (
    "POI695_MINIMAL_READY",
    "POI695_MINIMAL_REQUEST_BEGIN chunk=256,256",
    "POI695_MINIMAL_REQUEST_COMPLETE chunk=256,256",
    "POI695_MINIMAL_TICKET_ADDED chunk=256,256",
    "POI695_MINIMAL_COMMAND_PASS",
    "POI695_MINIMAL_TICKET_REMOVED=true",
)
POI_PRIMARY = re.compile(
    r"(?m)^\[[^\r\n]*\](?::)?\s+\[ca\.spottedleaf\.moonrise\.common\.util\.TickThread\]"
    r"\s+Thread failed main thread check: Accessing poi chunk off-main"
)
MAX_FROZEN_FILE_BYTES = 128 * 1024 * 1024
MAX_FROZEN_TOTAL_BYTES = 512 * 1024 * 1024


def require(value: bool, explanation: str) -> None:
    if not value:
        raise RuntimeError(explanation)


def compile_helper(runtime: Path, output: Path, java: Path) -> dict:
    """Compile Java25 helper from tracked source against the pinned Paper JARs."""
    require(JAVA_SOURCE.is_file() and not JAVA_SOURCE.is_symlink(),
            "missing regular checked-in minimal Java source")
    javac = java.with_name("javac")
    require(javac.is_file(), "Java25 compiler missing")
    require(runtime.is_dir() and (runtime / "server.jar").is_file(),
            "the pinned Paper bootstrap is missing")
    require(not output.exists(), "refusing to overwrite previous helper build")
    output.mkdir(parents=True)
    jars = sorted({
        path.resolve() for root in ("libraries", "versions")
        for path in (runtime / root).rglob("*.jar")
        if not path.is_symlink() and ".paper-remapped" not in path.parts
    })
    require(len(jars) > 1, "original Paper implementation libraries missing")
    classes = output / "classes"
    classes.mkdir()
    classpath = [runtime / "server.jar", *jars]
    import os
    command = [str(javac), "--release", "25", "-encoding", "UTF-8",
               "-cp", os.pathsep.join(map(str, classpath)),
               "-d", str(classes), str(JAVA_SOURCE)]
    result = subprocess.run(command, capture_output=True, text=True,
                            check=False, timeout=120)
    (output / "javac.log").write_text(
        result.stdout + result.stderr, encoding="utf-8")
    require(result.returncode == 0,
            "minimal Paper API test class failed compilation, inspect javac.log")
    built_classes = sorted(classes.rglob("*.class"))
    require(len(built_classes) == 1
            and built_classes[0].relative_to(classes).as_posix()
                == "audit/MinimalTicketProbe.class",
            "minimal Paper control compiled unexpected classes")
    descriptor = (
        "name: POI695MinimalTicket\n"
        "main: audit.MinimalTicketProbe\n"
        "version: '1.0.0'\n"
        "api-version: '1.21.11'\n"
        "commands:\n"
        "  poi695ticket:\n"
        "    description: Run one original Paper chunk request and ticket\n"
    )
    dest = output / PLUGIN_NAME
    with zipfile.ZipFile(dest, "x", compression=zipfile.ZIP_DEFLATED) as archive:
        archive.writestr("plugin.yml", descriptor)
        for path in built_classes:
            archive.write(path, path.relative_to(classes).as_posix())
    with zipfile.ZipFile(dest) as archive:
        require(archive.testzip() is None and set(archive.namelist())
                == {"plugin.yml", "audit/MinimalTicketProbe.class"},
                "built test-only helper has an unexpected or invalid ZIP entry")
    return {
        "source_sha256": paper.sha(JAVA_SOURCE),
        "jar_sha256": paper.sha(dest),
        "jar_size": dest.stat().st_size,
        "classes": len(built_classes),
        "javac_log_sha256": paper.sha(output / "javac.log"),
        "classpath_jars": len(classpath),
    }


def check_minimal_receipts(work: Path, row: dict) -> dict:
    """Fail on any missing/duplicated command or ticket-lifecycle marker."""
    log = work / (row["label"] + ".console.log")
    require(log.is_file() and not log.is_symlink(),
            "missing original closed Paper console for minimal API probe")
    data = log.read_text(encoding="utf-8", errors="replace")
    marker_counts = {name: data.count(name) for name in REQUIRED_MARKERS}
    stamp = "seed=" + str(paper.SEED)
    has_seed = data.count(stamp) == 1
    primary = POI_PRIMARY.findall(data)
    marker_ok = all(n == 1 for n in marker_counts.values()) and has_seed
    installed = sorted(p.name for p in (work / "plugins").glob("*.jar"))
    no_other_plugins = installed == [PLUGIN_NAME]
    # Re-audit the complete console independently of the outer runner. A
    # native exception after the helper's PASS marker cannot be green.
    clean = (bool(row.get("complete_clean")) and marker_ok
             and no_other_plugins and not primary
             and not paper.POI_MARKERS.search(data))
    # The primary violation count is diagnostic, not an error allowlist.
    return {
        "command_receipts": marker_counts,
        "seed_exactly_once": has_seed,
        "primary_poi_errors": len(primary),
        "original_log_sha256": paper.sha(log),
        "complete_clean": clean,
        "no_other_plugins": no_other_plugins,
        "failure_lines": row.get("poi_or_watchdog_faults", []),
    }


def freeze_failure(work: Path, target: Path, row: dict) -> dict:
    """Only after the server has terminated, preserve a bounded failed world."""
    require(not target.exists(), "refusing to overwrite original failed-world evidence")
    require(isinstance(row.get("exit_code"), int),
            "cannot capture a running Java process")
    require(work.is_dir() and not work.is_symlink(),
            "refusing to archive an invalid disposable runtime")
    world = work / paper.WORLD_NAME
    require(world.is_dir() and not world.is_symlink(),
            "stopped world missing for negative control")
    candidates = [work / "server.properties", work / (row["label"] + ".console.log")]
    candidates += sorted(world.rglob("*"))
    files = []
    total = 0
    for path in candidates:
        require(not path.is_symlink(), "symlink in failed Paper world capture")
        if path.is_dir():
            continue
        require(path.is_file(), "non-regular entry in failed world")
        size = path.stat().st_size
        require(size <= MAX_FROZEN_FILE_BYTES,
                "oversized file in failed world capture")
        total += size
        require(total <= MAX_FROZEN_TOTAL_BYTES,
                "unbounded failed world capture")
        files.append({"name": path.relative_to(work).as_posix(),
                      "size": size, "sha256": paper.sha(path)})
    target.parent.mkdir(parents=True, exist_ok=True)
    with zipfile.ZipFile(target, "x", compression=zipfile.ZIP_DEFLATED) as archive:
        for record in files:
            archive.write(work / record["name"], record["name"])
        archive.writestr("capture-inventory.json",
                         json.dumps({"format": "poi695-minimal-stopped-v1",
                                     "files": files}, sort_keys=True, indent=2))
    with zipfile.ZipFile(target) as archive:
        require(archive.testzip() is None,
                "failed-world capture failed CRC validation")
    return {"path": str(target), "bytes": target.stat().st_size,
            "sha256": paper.sha(target), "files": len(files),
            "original_world_bytes": total}


def no_symlinks_before_clone(folder: Path) -> None:
    require(folder.is_dir() and not folder.is_symlink(),
            "initial Paper-only template path invalid")
    for item in folder.rglob("*"):
        require(not item.is_symlink(),
                "refusing to copy a symlink from the original Paper runtime")


def run_arm(work: Path, java: Path, name: str) -> dict:
    commands = ["poi695ticket run", "say POI695_MINIMAL_" + name.upper() + "_DONE"]
    row = paper.run_server(work, java, commands, name, timeout=480)
    row["plugin"] = check_minimal_receipts(work, row)
    row["regions"] = paper.region_statuses(work / paper.WORLD_NAME,
                                             paper.GRID_RADIUS)
    row["proven_clean"] = (row["plugin"]["complete_clean"]
                           and row["plugin"]["primary_poi_errors"] == 0)
    return row


def classify(cases: dict) -> str:
    if not cases.get("bootstrap", {}).get("complete_clean"):
        return "BOOTSTRAP_FAILED"
    if not cases.get("on_demand"):
        return "ON_DEMAND_INCOMPLETE"
    if cases["on_demand"].get("plugin", {}).get("primary_poi_errors", 0):
        return "GENUINE_MINIMAL_POI_FAILURE_RECORDED"
    if not cases.get("pregeneration"):
        return "PREGENERATION_MISSING"
    prep = cases["pregeneration"]
    if (not prep.get("complete_clean")
            or prep.get("paced_steps_complete") != 81
            or prep.get("regions", {}).get("histogram") != {"minecraft:full": 81}
            or not prep.get("forceload_add_observed")
            or not prep.get("forceload_remove_observed")
            or not prep.get("forceload_clear_observed")):
        return "PREGENERATION_INCOMPLETE_OR_FAILED"
    if not cases.get("pre_generated"):
        return "PREPARED_ARM_INCOMPLETE"
    arms = (cases["on_demand"], cases["pre_generated"])
    if any(a.get("plugin", {}).get("primary_poi_errors", 0) for a in arms):
        return "GENUINE_MINIMAL_POI_FAILURE_RECORDED"
    if all(a.get("proven_clean") for a in arms):
        return "BOTH_MINIMAL_ARMS_CLEAN_DIAGNOSTIC_ONLY"
    return "NATIVE_PLUGIN_OR_SHUTDOWN_VALIDATION_FAILED"


def execute(artifact: Path, destination: Path, java: Path) -> dict:
    require(not destination.exists(), "refusing to overwrite earlier experiment")
    require(destination.resolve().is_relative_to((Path.cwd() / "build").resolve()),
            "minimal experiment may only use a new repository build directory")
    require(java.is_file() and java.with_name("javac").is_file(),
            "explicit complete Java25 JDK is required")
    destination.mkdir(parents=True)
    cases: dict = {}
    result = {
        "schema": "poi695-minimal-paper-ticket-ab-v1",
        "scope": "diagnostic only; not Slimefun or release qualification",
        "paper_sha256": paper.PINNED_PAPER_SHA,
        "paper_build": "26.3-273",
        "source_failure_run": "47517682994",
        "world_seed": paper.SEED,
        "target_chunk": f"{paper.TARGET_CHUNK},{paper.TARGET_CHUNK}",
        "source_native": "World.getChunkAt, addPluginChunkTicket, removePluginChunkTicket",
        "installed_addons": [],
        "cases": cases,
        "outcome": "NOT_STARTED",
    }
    try:
        template = destination / "bootstrap"
        result["original_frozen_paper"] = paper.extract_paper(artifact, template)
        require(not list((template / "plugins").iterdir()),
                "minimal bootstrap must contain ZERO other plugins")
        cases["bootstrap"] = paper.run_server(template, java, [], "bootstrap")
        require(cases["bootstrap"]["complete_clean"],
                "unchanged Paper server baseline failed")
        baseline = paper.region_statuses(template / paper.WORLD_NAME, paper.GRID_RADIUS)
        result["baseline_regions"] = {
            "histogram": baseline["histogram"],
            "central_status": baseline["central_status"],
        }
        require(baseline["central_status"] != "minecraft:full",
                "bootstrap accidentally pre-generated the target control")
        no_symlinks_before_clone(template)
        result["bootstrap_world_hash"] = paper.sha(template / paper.WORLD_NAME / "level.dat")
        source_build = destination / "compiled-helper"
        result["helper"] = compile_helper(template, source_build, java)
        a = destination / "on_demand"
        b = destination / "pre_generated"
        shutil.copytree(template, a)
        shutil.copytree(template, b)
        require(paper.sha(a / paper.WORLD_NAME / "level.dat")
                == paper.sha(b / paper.WORLD_NAME / "level.dat")
                == result["bootstrap_world_hash"],
                "on-demand/pre-generated worlds do not share the identical stopped baseline")
        for path in (a, b):
            target = path / "plugins" / PLUGIN_NAME
            shutil.copy2(source_build / PLUGIN_NAME, target)
            require(paper.sha(target) == result["helper"]["jar_sha256"],
                    "one of the paired minimal plugins differs from exact source JAR")
            require(len(list((path / "plugins").glob("*.jar"))) == 1,
                    "minimal experiment contains other plugin JARs")
        cases["on_demand"] = run_arm(a, java, "on_demand")
        if not cases["on_demand"]["proven_clean"]:
            cases["on_demand"]["frozen_world"] = freeze_failure(
                a, destination / "on_demand-stopped-failure.zip",
                cases["on_demand"])
        cases["pregeneration"] = paper.run_server(
            b, java, paper.pregeneration_commands(), "pregeneration", timeout=720)
        cases["pregeneration"]["regions"] = paper.region_statuses(
            b / paper.WORLD_NAME, paper.GRID_RADIUS)
        prep = cases["pregeneration"]
        if (prep["complete_clean"] and prep["paced_steps_complete"] == 81
                and prep["regions"]["histogram"] == {"minecraft:full": 81}
                and prep["forceload_add_observed"] and prep["forceload_remove_observed"]
                and prep["forceload_clear_observed"]):
            cases["pre_generated"] = run_arm(b, java, "pre_generated")
            if not cases["pre_generated"]["proven_clean"]:
                cases["pre_generated"]["frozen_world"] = freeze_failure(
                    b, destination / "pre_generated-stopped-failure.zip",
                    cases["pre_generated"])
        result["outcome"] = classify(cases)
    except Exception as error:
        result["outcome"] = "EXPERIMENT_SETUP_OR_COLLECTION_FAILED"
        result["error"] = repr(error)
    finally:
        (destination / "result.json").write_text(
            json.dumps(result, sort_keys=True, indent=2) + "\n", encoding="utf-8")
    return result


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--artifact", type=Path, required=True)
    parser.add_argument("--out", type=Path, required=True)
    parser.add_argument("--java", type=Path, required=True)
    args = parser.parse_args()
    result = execute(args.artifact.resolve(), args.out.resolve(),
                     args.java.resolve())
    print(json.dumps({k: v for k, v in result.items() if k != "cases"},
                     sort_keys=True, indent=2))
    # A genuine Paper-only POI failure is a red diagnostic, never a green skip.
    return 0 if result["outcome"] == "BOTH_MINIMAL_ARMS_CLEAN_DIAGNOSTIC_ONLY" else 1


if __name__ == "__main__":
    raise SystemExit(main())
