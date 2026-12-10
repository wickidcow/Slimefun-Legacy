"""Three matched shutdown arms per core on unprepared #702 clones. No native retry, release gate or production plugin changes."""
from __future__ import annotations

import argparse
import hashlib
import json
import os
from pathlib import Path
import re
import shutil
import subprocess
import uuid
import zipfile

import minimal_ticket_ab as minimal
import native_fullstack_ab as full
import paper_only_ab as paper

HERE = Path(__file__).resolve().parent
BASE = "53d148a12e5b7b81f922c7b689a6f890352ee5c6"
WORLD_EDIT = "166365c44bad4cd916200b288cf391d3770e3197d1eca84ff74f3914d933e289"
PAPER_RUNTIME = "8f7a7e5bcf7c0554866b8786aa91255355f4e2f51c7b37dfb04c28a4b6488de8"
HELPER = "POI695MatchedTicket.jar"
CORE_NAME = "Slimefun-Legacy-full-stack.jar"
CANDIDATE = "752bb38f67f71fb3583bedbbad720974ba8d2a23a42e987a4b46e97e70ab75d7"
MODES = ("lookup", "release", "ticket")
BOOTS = ("bootstrap_first", "bootstrap_second")
PREFIX = "POI695_PAIR "
CLEAN = "ALL_THREE_CLEAN_DIAGNOSTIC_ONLY"
require = paper.require


def compile_helper(server, output, java):
    source = HERE / "MatchedTicketProbe.java"
    classes = output / "classes"
    classes.mkdir(parents=True)
    jars = [server / "server.jar", *sorted(
        p for base in ("libraries", "versions") for p in (server / base).rglob("*.jar")
        if ".paper-remapped" not in p.parts)]
    result = subprocess.run([str(java.with_name("javac")), "--release", "25", "-proc:none",
                             "-encoding", "UTF-8", "-cp", os.pathsep.join(map(str, jars)),
                             "-d", str(classes), str(source)], capture_output=True, timeout=120)
    (output / "javac.log").write_bytes(result.stdout + result.stderr)
    cls = classes / "audit/MatchedTicketProbe.class"
    require(result.returncode == 0 and list(classes.rglob("*.class")) == [cls], "helper compile failed")
    jar = output / HELPER
    descriptor = ("name: POI695MatchedTicket\nmain: audit.MatchedTicketProbe\nversion: '1.0.0'\n"
                  "api-version: '1.21.11'\ncommands:\n  poi695pair:\n    description: Run one matched arm\n")
    with zipfile.ZipFile(jar, "x") as out:
        out.writestr(zipfile.ZipInfo("plugin.yml"), descriptor)
        out.writestr(zipfile.ZipInfo("audit/MatchedTicketProbe.class"), cls.read_bytes())
    return {"source_sha256": paper.sha(source), "class_sha256": paper.sha(cls), "jar_sha256": paper.sha(jar)}


def inventory(work):
    full.no_symlinks_for_cloning(work)
    return {p.relative_to(work).as_posix(): paper.sha(p) for p in sorted(work.rglob("*")) if p.is_file()}


def verify_jars(work, expected):
    jars = list((work / "plugins").glob("*.jar"))
    require(all(p.is_file() and not p.is_symlink() for p in jars)
            and {p.name: paper.sha(p) for p in jars} == expected, "changed direct plugin JAR set")


def attest(markers, mode, world=None):
    require(mode in MODES and len(markers) == (7 if mode == "release" else 6), "unexpected helper events")
    uid = re.fullmatch(r"BEGIN " + mode + r" world=([0-9a-f-]{36}) seed=" + str(paper.SEED), markers[1])
    require(uid is not None and str(uuid.UUID(uid[1])) == uid[1], "wrong mode, world or seed")
    require(world is None or uid[1] == world, "different world UUID")
    last = {"lookup": "NO_PLUGIN_TICKET", "release": "DISABLED_RELEASED", "ticket": "REMOVE true"}
    expected = ["READY", markers[1], "FIRST 256,256", "SECOND 256,256" if mode == "lookup" else "ADD true"]
    if mode == "release":
        expected.append("RELEASE true")
    expected.extend(["PASS " + mode, last[mode]])
    require(markers == expected, "incorrect or out-of-order ticket evidence")
    return uid[1]


def audit(work, row, names, expected, world=None):
    label = row["label"]
    log = work / (label + ".console.log")
    require(log.is_file() and not log.is_symlink(), "missing console")
    raw = log.read_text(encoding="utf-8")
    row["primary_poi_events"] = len(minimal.POI_PRIMARY.findall(raw))
    lines = raw.splitlines()
    events = [(i, s.split(PREFIX, 1)[1]) for i, s in enumerate(lines) if PREFIX in s]
    row["helper_events"] = [message for _, message in events]
    require(row.get("stop_sent") is True and row.get("forced_kill") is False
            and row.get("exit_code") == 0 and "execution_error" not in row
            and row.get("closed_log_sha256") == paper.sha(log), "incomplete process or changed log")
    require(row.get("ready_wait_seconds", 0) >= 15, "missing startup wait")
    require(label in (*BOOTS, *MODES), "unknown phase")
    sentinel = "POI695_ACK_" + label.upper()
    ack = [i for i, s in enumerate(lines) if sentinel in s]
    stopped = [i for i, s in enumerate(lines) if s.endswith("Stopping server")]
    startup = [i for i, s in enumerate(lines) if "Done (" in s]
    require(startup and len(stopped) == len(ack) == 1 and startup[0] < ack[0] < stopped[0],
            "missing, duplicate or misplaced startup, acknowledgement or stop")
    require(len(names) == len(set(names)) == 45 and len(expected) == (48 if label in MODES else 47),
            "wrong roster size")
    full.check_boot(log, names, label == BOOTS[1])
    require("Enabling WorldEdit v" in raw, "WorldEdit did not enable")
    verify_jars(work, expected)
    if label in MODES:
        row["world"] = attest(row["helper_events"], label, world)
        require(all("[POI695MatchedTicket] " + PREFIX in lines[i] for i, _ in events)
                and events[0][0] < startup[0] < events[1][0]
                and events[-2][0] < ack[0] < stopped[0] < events[-1][0],
                "wrong event provenance or lifecycle")
    else:
        require(not events, "unexpected helper during bootstrap")
    require(row.get("complete_clean") is True and not row["primary_poi_events"]
            and not paper.POI_MARKERS.search(raw) and not full.native.BAD_LOG.search(raw),
            "completed console failed strict runtime checks")


def freeze(work, output, row):
    try:
        target = output / (row["label"] + "-stopped.zip")
        receipt = minimal.freeze_failure(work, target, row)
        with zipfile.ZipFile(target) as archive:
            files = json.loads(archive.read("capture-inventory.json"))["files"]
            require(len(files) == receipt["files"] == len(archive.infolist()) - 1,
                    "stopped archive count changed")
            for entry in files:
                data = archive.read(entry["name"])
                require(len(data) == entry["size"] and hashlib.sha256(data).hexdigest() == entry["sha256"],
                        "stopped archive digest mismatch")
        row["stopped_world"] = receipt
    except Exception as exc:
        row["retention_error"] = repr(exc)


def run_phase(work, output, java, label, names, expected, world=None):
    commands = (["poi695pair " + label] if label in MODES else ["sf doctor status", "sf doctor registry"])
    commands.append("say POI695_ACK_" + label.upper())
    row = paper.run_server(work, java, commands, label, timeout=480, ready_wait=15)
    errors = []
    try:
        audit(work, row, names, expected, world)
    except Exception as exc:
        errors.append(repr(exc))
    if label in MODES:
        try:
            region = paper.region_statuses(work / paper.WORLD_NAME, 4)
            row["regions"] = region
            require(region["central_status"] == "minecraft:full" and len(region["statuses"]) == 81,
                    "missing FULL target or incomplete status map")
        except Exception as exc:
            errors.append(repr(exc))
    row["errors"] = errors
    if errors or label in MODES:
        freeze(work, output, row)
        if "retention_error" in row:
            errors.append(row["retention_error"])
    row["accepted"] = not errors
    return row


def stage_core(template, plugins, candidate):
    jars = plugins["jar_hashes"]
    target = template / "plugins" / CORE_NAME
    verify_jars(template, jars)
    require(plugins["core_sha256"] == jars[CORE_NAME] == full.ORIGINAL_CORE_SHA, "unexpected source core")
    if candidate is not None:
        require(candidate.is_file() and not candidate.is_symlink() and paper.sha(candidate) == CANDIDATE,
                "wrong candidate JAR")
        shutil.copyfile(candidate, target)
        jars = {**jars, CORE_NAME: CANDIDATE}
        verify_jars(template, jars)
    return {**plugins, "input_core_sha256": full.ORIGINAL_CORE_SHA,
            "jar_hashes": jars, "core_sha256": jars[CORE_NAME]}


def execute(artifact, bundle, output, java, candidate=None):
    require(not output.exists() and not output.is_symlink()
            and (Path.cwd() / "build") in output.resolve().parents, "require a fresh local build directory")
    output.mkdir(parents=True)
    cases = {}
    report = {"base": BASE, "input_run": "47517682994", "seed": paper.SEED,
              "cases": cases, "outcome": "INCOMPLETE", "schema": "poi695-lifetime-v1",
              "core": "historical" if candidate is None else "candidate"}
    receipt = output / "result.json"

    def write():
        receipt.write_text(json.dumps(report, sort_keys=True, indent=2) + "\n", encoding="utf-8")

    try:
        release = java.parents[1] / "release"
        require(re.search(r'^IMPLEMENTOR_VERSION="Temurin-25\.0\.5(?:\.1)?\+2"$',
                          release.read_text(), re.M), "expected #702 Temurin 25.0.5+2 toolchain")
        report["jdk"] = {p.name: paper.sha(p) for p in (release, java, java.with_name("javac"))}
        shutil.copyfile(release, output / "jdk-release.txt")
        template = output / "template" / "full-stack-26.3"
        _, addons = full.exact_bundle(bundle)
        report["bundle_sha256"] = paper.sha(bundle)
        report["paper"] = paper.extract_paper(artifact, template)
        require(any(paper.sha(p) == PAPER_RUNTIME for p in (template / "versions").rglob("*.jar")),
                "wrong patched Paper runtime")
        report["patched_runtime_sha256"] = PAPER_RUNTIME
        plugins = full.stage_original_plugins(artifact / "runtime-state.tar.gz", template, addons)
        plugins = stage_core(template, plugins, candidate)
        names, original = plugins["required_addon_names"], plugins["jar_hashes"]
        require(original["WorldEdit-runtime.jar"] == WORLD_EDIT, "wrong WorldEdit runtime")
        report["plugins"] = plugins
        for label in BOOTS:
            cases[label] = run_phase(template, output, java, label, names, original)
            write()
            require(cases[label]["accepted"], "bootstrap failed")
        region = paper.region_statuses(template / paper.WORLD_NAME, 4)
        report["baseline_region"] = region
        require(region["histogram"] == {"NOT_SAVED": 81}, "remote baseline already generated")
        helper = output / "compiled"
        report["helper"] = compile_helper(template, helper, java)
        expected = {**original, HELPER: report["helper"]["jar_sha256"]}
        manifest = inventory(template)
        baseline = output / "baseline.json"
        baseline.write_text(json.dumps(manifest, sort_keys=True, indent=2) + "\n", encoding="utf-8")
        report["baseline_sha256"] = paper.sha(baseline)
        with_helper = {**manifest, "plugins/" + HELPER: expected[HELPER]}
        for mode in MODES:
            work = output / mode
            shutil.copytree(template, work)
            shutil.copyfile(helper / HELPER, work / "plugins" / HELPER)
            require(inventory(work) == with_helper, "clone mismatch before paired execution")
        # Collect all arms once, including after any genuine failure.
        world = None
        for mode in MODES:
            work = output / mode
            require(inventory(work) == with_helper, "clone changed before start")
            cases[mode] = run_phase(work, output, java, mode, names, expected, world)
            world = world or cases[mode].get("world")
            write()
        if all(cases[m]["accepted"] for m in MODES):
            report["outcome"] = CLEAN
        elif any(cases[m].get("primary_poi_events") for m in MODES):
            report["outcome"] = "POI_FAILURE"
        else:
            report["outcome"] = "RUNTIME_OR_EVIDENCE_FAILURE"
    except Exception as exc:
        report["setup_or_collection_error"] = repr(exc)
    finally:
        write()
    return report


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    for name in ("artifact", "bundle", "out", "java"):
        parser.add_argument("--" + name, type=Path, required=True)
    parser.add_argument("--core", choices=["historical", "candidate"], required=True)
    parser.add_argument("--candidate", type=Path)
    args = parser.parse_args()
    require((args.core == "candidate") == (args.candidate is not None), "missing or unexpected candidate")
    result = execute(args.artifact.resolve(), args.bundle.resolve(), args.out.absolute(), args.java.resolve(), args.candidate)
    print(result["core"], result.get("plugins", {}).get("core_sha256"), result["outcome"])
    for label, row in result["cases"].items():
        print(json.dumps({"phase": label, "accepted": row.get("accepted"), "wait": row.get("ready_wait_seconds"),
                          "exit_code": row.get("exit_code"), "helper": row.get("helper_events"),
                          "primary_poi_events": row.get("primary_poi_events"), "errors": row.get("errors"),
                          "console_sha256": row.get("closed_log_sha256"),
                          "statuses": row.get("regions", {}).get("histogram")}, sort_keys=True))
    if "setup_or_collection_error" in result:
        print("Setup or collection stopped", result["setup_or_collection_error"])
    return int(result["outcome"] != CLEAN)


if __name__ == "__main__":
    raise SystemExit(main())
