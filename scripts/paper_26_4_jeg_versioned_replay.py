#!/usr/bin/env python3
"""Requalify the versioned JEG 2.1.77 artifact against the passing RC1 cohort.

Do not alter the original negative or passing receipt. The only runtime input
difference permitted relative to the passing 44-addon cohort is JEG's JAR.
"""
from __future__ import annotations

import argparse
import io
import json
from pathlib import Path
import zipfile

try:
    from .paper_26_4_addon_smoke import select_addons, unpack, digest
    from .paper_26_4_runtime_smoke import audit_addon_log, audit_log, execute, load_pin, require, sha
    from .paper_26_4_repaired_addon_smoke import (
        fetch_candidate, gh_json, replace_exact_three, validate_lock, wait_for_source_runs,
    )
except ImportError:
    from paper_26_4_addon_smoke import select_addons, unpack, digest
    from paper_26_4_runtime_smoke import audit_addon_log, audit_log, execute, load_pin, require, sha
    from paper_26_4_repaired_addon_smoke import (
        fetch_candidate, gh_json, replace_exact_three, validate_lock, wait_for_source_runs,
    )

JEG = "wickidcow/SF_JustEnoughGuide"
REQUIRED_PATHS = {
    ".github/workflows/build.yml",
    ".github/workflows/resource-expansion-parity.yml",
    ".github/workflows/offline-profile-listener.yml",
    ".github/workflows/pinyin-startup-runtime.yml",
    ".github/workflows/offline-profile-runtime.yml",
}


def gate(run, expected, source):
    require(run.get("id") == expected["id"]
            and run.get("path") == expected["path"]
            and run.get("head_sha") == source
            and run.get("event") == "pull_request"
            and run.get("run_attempt") == 1
            and run.get("repository", {}).get("full_name") == JEG
            and run.get("head_repository", {}).get("full_name") == JEG
            and run.get("status") == "completed"
            and run.get("conclusion") == "success",
            "Exact JEG source gate is not qualified: " + expected["path"])


def verify_gates(lock, row):
    gates = lock["jeg_source_gates"]
    require(len(gates) == 5 and {g["path"] for g in gates} == REQUIRED_PATHS
            and len({g["id"] for g in gates}) == 5,
            "Incomplete or duplicate JEG gate roster")
    require(next(g for g in gates if g["path"] == ".github/workflows/build.yml")["id"]
            == row["run_id"], "JEG build gate differs from candidate source")
    for expected in gates:
        gate(gh_json(f"repos/{JEG}/actions/runs/{expected['id']}"), expected, row["source"])


def index_addons(rows):
    result = {row["repository"]: row for row in rows}
    require(len(rows) == len(result) == 44, "Expected 44 distinct addons")
    require(len({row["name"].casefold() for row in rows}) == 44
            and len({row["jar"] for row in rows}) == 44, "Duplicate plugin or JAR identity")
    return result


def previous_pass(path, lock, runtime_pin):
    pin = lock["previous_pass"]
    require(path.stat().st_size == pin["size"] and sha(path) == pin["sha256"],
            "Prior qualified evidence archive changed")
    with zipfile.ZipFile(path) as archive:
        names = archive.namelist()
        require(len(names) == len(set(names)) and len(names) <= 32
                and sum(i.file_size for i in archive.infolist()) <= 8 * 1024 * 1024
                and archive.testzip() is None, "Invalid prior evidence archive")

        def member(suffix):
            matches = [n for n in names if n.endswith("/" + suffix)]
            require(len(matches) == 1, "Missing/duplicate prior evidence: " + suffix)
            return archive.read(matches[0])

        evidence = json.loads(member("evidence.json"))
        admission = json.loads(member("replacement-admission.json"))
        require(evidence["result"] == "PASS"
                and evidence["scope"] == "EXPERIMENTAL_44_ADDON_SMOKE_ONLY"
                and evidence["pin"] == runtime_pin
                and evidence["core_sha256"] == lock["source_bundle"]["core_sha256"]
                and evidence["cohort"] == admission
                and admission["eligible_for_release"] is False
                and admission["full_45_qualified"] is False,
                "Prior pass is not the reviewed experimental cohort")
        old = index_addons(admission["selected"])
        require(old[JEG]["sha256"] == pin["old_jeg_sha256"]
                and old[JEG]["artifact_id"] == pin["old_jeg_artifact_id"]
                and old[JEG]["commit"] == pin["old_jeg_source"]
                and old[JEG]["run_id"] == pin["old_jeg_run_id"]
                and old[JEG]["version"] == "2.1.76", "Wrong prior JEG identity")
        require(set(evidence["boots"]) == {"first", "second"}, "Incomplete prior boots")
        for label in ("first", "second"):
            boot = evidence["boots"][label]
            raw = member(label + ".console.log")
            require(digest(raw) == boot["log_sha256"] and boot["result"] == "PASS"
                    and boot["exit_code"] == 0 and boot["forced_kill"] is False,
                    "Prior boot evidence changed")
            log = raw.decode("utf-8")
            audit_log(log, evidence["plugin_version"], label, 0, False)
            require(audit_addon_log(log, admission["selected"]) == boot["addon_enable_receipts"],
                    "Prior exact enable/disable receipts changed")
        return admission


def compare_roster(old, selected, excluded):
    before = index_addons(old["selected"])
    after = index_addons(selected)
    require(set(before) == set(after) and old["excluded"] == excluded,
            "Addon roster or excluded dependency changed")
    keys = ("repository", "name", "version", "jar", "sha256", "commit")
    differences = [repo for repo in before if
                   tuple(before[repo].get(k) for k in keys) !=
                   tuple(after[repo].get(k) for k in keys)]
    require(differences == [JEG], "Expected only the versioned JEG runtime input to change")
    require(after[JEG]["name"] == before[JEG]["name"]
            and after[JEG]["version"] == "2.1.77"
            and after[JEG]["jar"] == "SF_JustEnoughGuide2.1.77.jar"
            and after[JEG]["sha256"] != before[JEG]["sha256"],
            "Wrong new JEG identity")
    return sorted(set(before) - {JEG})


def compare_jeg_jars(old_raw, new_raw):
    with zipfile.ZipFile(io.BytesIO(old_raw)) as old, zipfile.ZipFile(io.BytesIO(new_raw)) as new:
        before, after = old.namelist(), new.namelist()
        require(len(before) == len(set(before)) and len(after) == len(set(after))
                and set(before) == set(after)
                and sum(i.file_size for i in old.infolist()) <= 256 * 1024 * 1024
                and sum(i.file_size for i in new.infolist()) <= 256 * 1024 * 1024
                and old.testzip() is None and new.testzip() is None,
                "Versioned candidate archive inventory differs")
        differences = sorted(name for name in before if old.read(name) != new.read(name))
        require(differences == ["plugin.yml"], "Version-only rebuild changed other JAR contents")
        original = old.read("plugin.yml")
        require(original.count(b"\nversion: 2.1.76\n") == 1
                and original.replace(b"\nversion: 2.1.76\n", b"\nversion: 2.1.77\n")
                == new.read("plugin.yml"), "Unexpected plugin descriptor change")
        return {"unchanged_classes": sum(name.endswith(".class") for name in before),
                "entries": len(before), "changed_entries": differences}


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    for name in ("lock", "original-pin", "runtime-pin", "previous-evidence", "old-jeg",
                 "launcher", "core-artifact", "bundle-artifact", "matrix", "inputs-dir", "work-dir"):
        parser.add_argument("--" + name, type=Path, required=True)
    args = parser.parse_args()
    lock = json.loads(args.lock.read_text())
    original_pin = json.loads(args.original_pin.read_text())
    runtime_pin = load_pin(args.runtime_pin)
    rows = validate_lock(lock, original_pin)
    require(all(row["selection"] == "exact-raw-artifact" for row in rows),
            "All three replacement artifacts must be explicitly pinned")
    old = previous_pass(args.previous_evidence, lock, runtime_pin)
    jeg = next(row for row in rows if row["repository"] == JEG)
    verify_gates(lock, jeg)
    pin = lock["previous_pass"]
    require(args.old_jeg.stat().st_size == pin["old_jeg_size"]
            and sha(args.old_jeg) == pin["old_jeg_sha256"], "Prior qualified JEG bytes changed")
    args.inputs_dir.mkdir(parents=True, exist_ok=False)
    core = unpack(args.core_artifact, original_pin["core"], args.inputs_dir / "core.jar")
    bundle = unpack(args.bundle_artifact, original_pin["bundle"], args.inputs_dir / "bundle.zip")
    with zipfile.ZipFile(core) as jar:
        require("git.source.commit=" + original_pin["core_source_commit"]
                in jar.read("git.properties").decode().splitlines(), "Wrong original core source")
    original, excluded = select_addons(bundle, json.loads(args.matrix.read_text()), original_pin)
    wait_for_source_runs(rows, 0)
    candidates = [fetch_candidate(row, args.inputs_dir) for row in rows]
    selected, unchanged = replace_exact_three(original, rows, candidates)
    preserved = compare_roster(old, selected, excluded)
    new_jeg = next(row for row in candidates if row["repository"] == JEG)
    parity = compare_jeg_jars(args.old_jeg.read_bytes(), new_jeg["bytes"])
    strip = lambda addon: {k: v for k, v in addon.items() if k != "bytes"}
    cohort = {"scope": "EXPERIMENTAL_JEG_2_1_77_VERSIONED_REPLAY",
              "lock": lock, "selected": [strip(a) for a in selected], "excluded": excluded,
              "replacements": [strip(a) for a in candidates],
              "unchanged_official_repositories": unchanged,
              "unchanged_since_repaired_pass": preserved, "jeg_jar_parity": parity,
              "full_45_qualified": False, "eligible_for_release": False}
    (args.inputs_dir / "versioned-admission.json").write_text(
        json.dumps(cohort, indent=2) + "\n", encoding="utf-8")
    execute(runtime_pin, args.launcher.resolve(), core.resolve(), args.work_dir.resolve(),
            "java", addons=selected, cohort=cohort)


if __name__ == "__main__":
    main()
