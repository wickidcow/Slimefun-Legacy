#!/usr/bin/env python3
"""Test the reviewed storage source on the previously qualified exact RC2 cohort.

The only runtime input change is the newly built core. Pin the same launcher
and 44 addon JARs, revalidate the prior green receipt and never substitute a
release or mark this diagnostic as complete gameplay or migration evidence.
"""
from __future__ import annotations

import argparse
import json
from pathlib import Path
import re
import zipfile

try:
    from .paper_26_4_addon_smoke import select_addons, unpack, digest
    from .paper_26_4_runtime_smoke import (
        audit_addon_log, audit_log, check_launcher_version, core_version, execute, require, sha,
    )
    from .paper_26_4_repaired_addon_smoke import (
        fetch_candidate, replace_exact_three, validate_lock, wait_for_source_runs,
    )
    from .paper_26_4_jeg_versioned_replay import verify_gates, JEG
    from .paper_26_4_rc2_replay import identical_roster, select_rc2, ENDPOINT
except ImportError:
    from paper_26_4_addon_smoke import select_addons, unpack, digest
    from paper_26_4_runtime_smoke import (
        audit_addon_log, audit_log, check_launcher_version, core_version, execute, require, sha,
    )
    from paper_26_4_repaired_addon_smoke import (
        fetch_candidate, replace_exact_three, validate_lock, wait_for_source_runs,
    )
    from paper_26_4_jeg_versioned_replay import verify_gates, JEG
    from paper_26_4_rc2_replay import identical_roster, select_rc2, ENDPOINT

REFERENCE = {"run_id": 47943008695, "artifact_id": 16114871942,
             "size": 45293,
             "sha256": "01a9b17c7838198e240f92a23085da3e00d7062f4f11784abc4101c7978ae87b"}
STORAGE_SOURCE = "068d581c3d138d58e00cbee398b754dba6f8e60d"
INTEGRATED_SOURCE = "766364ef097ac75b78d5a58cf8ddfda8eec6d575"
RC2_SHA = "d6a8c8f2a9856da689ff3a702c280591cc33384fef41c246f0850153ee8f214a"
RC2_PIN = {"schema": 1, "software": "Paper", "minecraft": "26.4-rc-2",
           "build": 48, "channel": "experimental", "java": 25,
           "url": f"https://fill-data.papermc.io/v1/objects/{RC2_SHA}/paper-26.4-rc-2-48.jar",
           "sha256": RC2_SHA, "metadata_channel": "ALPHA", "launcher_bytes": 55526585,
           "metadata_endpoint": ENDPOINT,
           "metadata_sha256": "749318213dc28d1786aab41df6bf2929b5606225e31d8f550526fdce1cbfcfde"}
MAX_CORE = 64 * 1024 * 1024


def reference_pass(path, original, lock):
    require(path.stat().st_size == REFERENCE["size"] and sha(path) == REFERENCE["sha256"],
            "Prior RC2 evidence archive differs")
    with zipfile.ZipFile(path) as archive:
        names = archive.namelist()
        require(len(names) == len(set(names)) and len(names) == 8
                and sum(i.file_size for i in archive.infolist()) <= 8 * 1024 * 1024
                and archive.testzip() is None, "Invalid reference archive")

        def member(suffix):
            matches = [n for n in names if n.endswith("/" + suffix)]
            require(len(matches) == 1, "Missing/duplicate RC2 evidence: " + suffix)
            return archive.read(matches[0])

        pin = json.loads(member("rc2-pin.json"))
        metadata = member("rc2-builds.json")
        require(pin == RC2_PIN
                and pin == {**select_rc2(json.loads(metadata)), "metadata_endpoint": ENDPOINT,
                            "metadata_sha256": digest(metadata)},
                "Original RC2 launcher selection differs")
        require(json.loads(member("paper-26.4-jeg-2.1.77-replay.json")) == lock,
                "Original replacement lock differs")
        evidence = json.loads(member("evidence.json"))
        admission = json.loads(member("rc2-admission.json"))
        require(evidence["result"] == "PASS"
                and evidence["scope"] == "EXPERIMENTAL_44_ADDON_SMOKE_ONLY"
                and evidence["pin"] == pin
                and evidence["core_sha256"] == original["core"]["sha256"]
                and admission == evidence["cohort"]
                and admission["full_45_qualified"] is False
                and admission["eligible_for_release"] is False,
                "Wrong prior green RC2 condition")
        require(check_launcher_version(member("bootstrap.log").decode(), pin)
                == evidence["launcher_version"], "Prior launcher receipt differs")
        require(set(evidence["boots"]) == {"first", "second"}, "Incomplete prior boots")
        for label in ("first", "second"):
            boot = evidence["boots"][label]
            raw = member(label + ".console.log")
            require(digest(raw) == boot["log_sha256"] and boot["result"] == "PASS"
                    and boot["exit_code"] == 0 and boot["forced_kill"] is False
                    and boot["doctor_status"] == "READY", "Prior completed boot receipt differs")
            log = raw.decode("utf-8")
            audit_log(log, evidence["plugin_version"], label, 0, False)
            require(audit_addon_log(log, admission["selected"]) == boot["addon_enable_receipts"],
                    "Prior addon enable/disable receipt differs")
        return admission


def verify_core(path, expected_source, original_core_sha):
    require(re.fullmatch(r"[0-9a-f]{40}", expected_source) is not None,
            "Invalid checked-out source identity")
    require(path.is_file() and not path.is_symlink() and 0 < path.stat().st_size <= MAX_CORE,
            "Invalid newly built core file")
    value = sha(path)
    require(value != original_core_sha, "Refusing unchanged older experimental core")
    with zipfile.ZipFile(path) as jar:
        names = jar.namelist()
        require(len(names) == len(set(names)) and sum(i.file_size for i in jar.infolist()) <= 512 * 1024 * 1024
                and jar.testzip() is None, "Invalid core archive")
        properties = jar.read("git.properties").decode().splitlines()
        require([l for l in properties if l.startswith("git.source.commit=")]
                == ["git.source.commit=" + expected_source], "Built core source mismatch")
    require(core_version(path) == "4.1.83", "Unexpected candidate version; do not republish it")
    return value


def replay(args):
    lock = json.loads(args.lock.read_text())
    original = json.loads(args.original_pin.read_text())
    reference = reference_pass(args.reference, original, lock)
    core_sha = verify_core(args.core, args.expected_source, original["core"]["sha256"])
    require(args.launcher.stat().st_size == RC2_PIN["launcher_bytes"]
            and sha(args.launcher) == RC2_PIN["sha256"], "Wrong RC2/48 launcher bytes")
    rows = validate_lock(lock, original)
    require(all(row["selection"] == "exact-raw-artifact" for row in rows),
            "All three replacement binaries must retain exact pins")
    jeg = next(row for row in rows if row["repository"] == JEG)
    verify_gates(lock, jeg)
    args.inputs_dir.mkdir(parents=True, exist_ok=False)
    bundle = unpack(args.bundle_artifact, original["bundle"], args.inputs_dir / "bundle.zip")
    official, excluded = select_addons(bundle, json.loads(args.matrix.read_text()), original)
    wait_for_source_runs(rows, 0)
    candidates = [fetch_candidate(row, args.inputs_dir) for row in rows]
    selected, unchanged = replace_exact_three(official, rows, candidates)
    preserved = identical_roster(reference, selected, excluded)
    strip = lambda addon: {k: v for k, v in addon.items() if k != "bytes"}
    cohort = {"scope": "EXPERIMENTAL_RC2_STORAGE_CORE_REPLAY",
              "reference": REFERENCE, "reference_core_sha256": original["core"]["sha256"],
              "candidate_core_sha256": core_sha, "candidate_source": args.expected_source,
              "reviewed_storage_source": STORAGE_SOURCE, "integrated_source": INTEGRATED_SOURCE,
              "selected": [strip(a) for a in selected], "excluded": excluded,
              "replacements": [strip(a) for a in candidates],
              "unchanged_official_repositories": unchanged,
              "unchanged_since_rc2_pass": preserved, "full_45_qualified": False,
              "eligible_for_release": False}
    (args.inputs_dir / "storage-core-admission.json").write_text(json.dumps(cohort, indent=2) + "\n")
    execute(RC2_PIN, args.launcher.resolve(), args.core.resolve(), args.work_dir.resolve(),
            "java", addons=selected, cohort=cohort)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    for name in ("lock", "original-pin", "reference", "launcher", "core", "bundle-artifact",
                 "matrix", "inputs-dir", "work-dir"):
        parser.add_argument("--" + name, type=Path, required=True)
    parser.add_argument("--expected-source", required=True)
    replay(parser.parse_args())


if __name__ == "__main__":
    main()
