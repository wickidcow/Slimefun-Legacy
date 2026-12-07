#!/usr/bin/env python3
"""Replay the exact RC1-qualified 44-addon condition on an official RC2 build.

Select once from the exact 26.4-rc-2 Paper downloads endpoint, retain that
metadata and the selected immutable launcher digest, and never fall back to
another Minecraft version or retry a failed native boot. Original RC1 inputs
and results stay immutable. This is experimental startup/restart only.
"""
from __future__ import annotations

import argparse
import json
from pathlib import Path
import re
import zipfile

try:
    from .paper_26_4_addon_smoke import select_addons, unpack, digest
    from .paper_26_4_runtime_smoke import audit_addon_log, audit_log, check_launcher_version, execute, load_pin, require, sha
    from .paper_26_4_repaired_addon_smoke import (
        fetch_candidate, replace_exact_three, validate_lock, wait_for_source_runs,
    )
    from .paper_26_4_jeg_versioned_replay import verify_gates, JEG
except ImportError:
    from paper_26_4_addon_smoke import select_addons, unpack, digest
    from paper_26_4_runtime_smoke import audit_addon_log, audit_log, check_launcher_version, execute, load_pin, require, sha
    from paper_26_4_repaired_addon_smoke import (
        fetch_candidate, replace_exact_three, validate_lock, wait_for_source_runs,
    )
    from paper_26_4_jeg_versioned_replay import verify_gates, JEG

TARGET = "26.4-rc-2"
ENDPOINT = "https://fill.papermc.io/v3/projects/paper/versions/" + TARGET + "/builds"
REFERENCE = {
    "run_id": 47731282240,
    "artifact_id": 16021842936,
    "size": 45188,
    "sha256": "2c9a233d9a47745e9bf49b0c8fef99d9aa7f2b023bd78e5ab6a92e1061e384fc",
}
MAX_METADATA = 4 * 1024 * 1024
MAX_LAUNCHER = 512 * 1024 * 1024


def select_rc2(payload):
    require(isinstance(payload, list) and 0 < len(payload) <= 4096,
            "No official RC2 build list; do not substitute another line")
    require(all(isinstance(b, dict) and type(b.get("id")) is int and b["id"] > 0
                for b in payload), "Malformed RC2 build identities")
    require(len({b["id"] for b in payload}) == len(payload), "Duplicate RC2 build IDs")
    # The RC line is explicitly experimental. A stable/final release is a
    # separately reviewed target, not a fallback for this experiment.
    eligible = [b for b in payload if b.get("channel") in ("ALPHA", "BETA")]
    require(bool(eligible), "No explicitly experimental RC2 Paper build")
    selected = max(eligible, key=lambda b: b["id"])
    build = selected["id"]
    download = selected.get("downloads", {}).get("server:default", {})
    digest_value = download.get("checksums", {}).get("sha256")
    require(isinstance(digest_value, str) and re.fullmatch(r"[0-9a-f]{64}", digest_value),
            "Newest RC2 build lacks a SHA256")
    url = f"https://fill-data.papermc.io/v1/objects/{digest_value}/paper-{TARGET}-{build}.jar"
    require(download.get("url") == url, "Newest RC2 URL does not bind exact version/build/hash")
    size = download.get("size")
    require(type(size) is int and 0 < size <= MAX_LAUNCHER, "Missing or invalid RC2 launcher size")
    return {"schema": 1, "software": "Paper", "minecraft": TARGET,
            "build": build, "channel": "experimental", "java": 25,
            "url": url, "sha256": digest_value,
            "metadata_channel": selected["channel"], "launcher_bytes": size}


def write_selection(metadata, output):
    require(metadata.stat().st_size <= MAX_METADATA, "Oversize Paper metadata")
    raw = metadata.read_bytes()
    pin = select_rc2(json.loads(raw))
    pin["metadata_endpoint"] = ENDPOINT
    pin["metadata_sha256"] = digest(raw)
    with output.open("x", encoding="utf-8") as stream:
        json.dump(pin, stream, indent=2)
        stream.write("\n")
    print("Selected exact experimental Paper RC2 build", pin["build"], pin["sha256"], flush=True)


def reference_pass(path, rc1_pin, lock):
    require(path.stat().st_size == REFERENCE["size"] and sha(path) == REFERENCE["sha256"],
            "Previous RC1 evidence archive changed")
    with zipfile.ZipFile(path) as archive:
        names = archive.namelist()
        require(len(names) == len(set(names)) and len(names) <= 32
                and sum(i.file_size for i in archive.infolist()) <= 8 * 1024 * 1024
                and archive.testzip() is None, "Invalid RC1 evidence archive")

        def member(suffix):
            matches = [n for n in names if n.endswith("/" + suffix)]
            require(len(matches) == 1, "Missing/duplicate reference evidence: " + suffix)
            return archive.read(matches[0])

        evidence = json.loads(member("evidence.json"))
        admission = json.loads(member("versioned-admission.json"))
        require(evidence["result"] == "PASS"
                and evidence["scope"] == "EXPERIMENTAL_44_ADDON_SMOKE_ONLY"
                and evidence["pin"] == rc1_pin and rc1_pin["minecraft"] == "26.4-rc-1"
                and evidence["core_sha256"] == lock["source_bundle"]["core_sha256"]
                and evidence["cohort"] == admission and admission["lock"] == lock
                and admission["full_45_qualified"] is False
                and admission["eligible_for_release"] is False,
                "Previous evidence is not the exact passing RC1 condition")
        require(check_launcher_version(member("bootstrap.log").decode(), rc1_pin)
                == evidence["launcher_version"], "Previous launcher receipt changed")
        require(set(evidence["boots"]) == {"first", "second"}, "Incomplete prior native boots")
        for label in ("first", "second"):
            boot = evidence["boots"][label]
            raw = member(label + ".console.log")
            require(digest(raw) == boot["log_sha256"] and boot["result"] == "PASS"
                    and boot["exit_code"] == 0 and boot["forced_kill"] is False
                    and boot["doctor_status"] == "READY", "Reference boot evidence changed")
            log = raw.decode("utf-8")
            audit_log(log, evidence["plugin_version"], label, 0, False)
            require(audit_addon_log(log, admission["selected"]) == boot["addon_enable_receipts"],
                    "Reference addon enable/disable receipt changed")
        return admission


def identical_roster(reference, selected, excluded):
    def index(rows):
        result = {row["repository"]: row for row in rows}
        require(len(result) == len(rows) == 44
                and len({r["name"].casefold() for r in rows}) == 44
                and len({r["jar"] for r in rows}) == 44, "Expected 44 unique addon identities")
        return result
    old, new = index(reference["selected"]), index(selected)
    require(set(old) == set(new) and reference["excluded"] == excluded,
            "RC2 addon roster or explicit exclusion differs from RC1")
    keys = ("repository", "name", "version", "jar", "sha256", "commit")
    for repo in old:
        require(all(old[repo].get(k) == new[repo].get(k) for k in keys)
                and digest(new[repo]["bytes"]) == old[repo]["sha256"],
                "RC2 addon binary or source changed: " + repo)
    return sorted(old)


def replay(args):
    lock = json.loads(args.lock.read_text())
    original_pin = json.loads(args.original_pin.read_text())
    rc1_pin = load_pin(args.rc1_pin)
    pin = load_pin(args.runtime_pin)
    require(pin["minecraft"] == TARGET, "Wrong RC2 target")
    require(args.metadata.stat().st_size <= MAX_METADATA, "Oversize RC2 metadata")
    raw = args.metadata.read_bytes()
    chosen = select_rc2(json.loads(raw))
    require(pin == {**chosen, "metadata_endpoint": ENDPOINT, "metadata_sha256": digest(raw)}
            and args.launcher.stat().st_size == pin["launcher_bytes"]
            and sha(args.launcher) == pin["sha256"], "RC2 selection or launcher bytes changed")
    rows = validate_lock(lock, original_pin)
    require(all(row["selection"] == "exact-raw-artifact" for row in rows),
            "RC2 must reuse all three exact qualified replacement JARs")
    reference = reference_pass(args.reference, rc1_pin, lock)
    jeg = next(row for row in rows if row["repository"] == JEG)
    verify_gates(lock, jeg)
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
    preserved = identical_roster(reference, selected, excluded)
    strip = lambda addon: {k: v for k, v in addon.items() if k != "bytes"}
    cohort = {"scope": "EXPERIMENTAL_RC2_EXACT_RC1_COHORT_REPLAY",
              "reference": REFERENCE, "reference_pin": rc1_pin, "selected": [strip(a) for a in selected],
              "excluded": excluded, "replacements": [strip(a) for a in candidates],
              "unchanged_official_repositories": unchanged,
              "unchanged_since_rc1_pass": preserved, "full_45_qualified": False,
              "eligible_for_release": False}
    (args.inputs_dir / "rc2-admission.json").write_text(json.dumps(cohort, indent=2) + "\n")
    execute(pin, args.launcher.resolve(), core.resolve(), args.work_dir.resolve(), "java",
            addons=selected, cohort=cohort)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    sub = parser.add_subparsers(dest="command", required=True)
    select = sub.add_parser("select")
    select.add_argument("metadata", type=Path)
    select.add_argument("output", type=Path)
    run = sub.add_parser("replay")
    for name in ("lock", "original-pin", "rc1-pin", "runtime-pin", "metadata", "reference",
                 "launcher", "core-artifact", "bundle-artifact", "matrix", "inputs-dir", "work-dir"):
        run.add_argument("--" + name, type=Path, required=True)
    args = parser.parse_args()
    if args.command == "select":
        write_selection(args.metadata, args.output)
    else:
        replay(args)


if __name__ == "__main__":
    main()
