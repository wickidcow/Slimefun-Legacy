#!/usr/bin/env python3
"""Replay the original 26.4 failure with exactly three reviewed addon replacements.

Never modify the canonical official archive or admit these unpublished binaries
into a release. A missing/failed source run is a preflight failure, not a native
result. All other 41 selected addon JARs and the original core stay identical.
"""
from __future__ import annotations

import argparse
import io
import json
from pathlib import Path
import re
import subprocess
import time
import zipfile

try:
    from .paper_26_4_addon_smoke import descriptor, digest, select_addons, unpack
    from .paper_26_4_runtime_smoke import execute, load_pin, require
except ImportError:
    from paper_26_4_addon_smoke import descriptor, digest, select_addons, unpack
    from paper_26_4_runtime_smoke import execute, load_pin, require

TARGETS = {
    "wickidcow/SF_FluffyMachines": "FluffyMachines",
    "wickidcow/SF_JustEnoughGuide": "JustEnoughGuide",
    "wickidcow/SF_NetworksExp": "Networks",
}
MAX_RAW = 64 * 1024 * 1024
MAX_EXPANDED = 256 * 1024 * 1024
WORKFLOW = ".github/workflows/build.yml"


def valid_sha(value):
    return isinstance(value, str) and re.fullmatch(r"[0-9a-f]{64}", value) is not None


def validate_lock(lock, original):
    require(lock["schema"] == 1 and lock["scope"] == "experimental-44-repaired-replay",
            "Unexpected replacement lock")
    require(original["scope"] == "experimental-44-addon-cohort"
            and original["excluded_repository"] == "wickidcow/WorldEditSlimefun",
            "Wrong original cohort")
    require(lock["source_bundle"] == {
        "core_source_commit": original["core_source_commit"],
        "bundle_sha256": original["bundle"]["sha256"],
        "core_sha256": original["core"]["sha256"],
    }, "Original core or bundle identity changed")
    require(lock["original_negative"]["run_id"] == 47722741731
            and lock["original_negative"]["artifact_id"] == 16018396445
            and lock["original_negative"]["sha256"] ==
            "accc28314d06fec45943c5dff09b02803738f6b42409e4d863b4653f3ced769d",
            "Missing preserved native negative")
    rows = lock["replacements"]
    require(len(rows) == 3 and {r["repository"] for r in rows} == set(TARGETS),
            "Replacement roster must contain exactly the three reviewed addons")
    for row in rows:
        require(row["plugin"] == TARGETS[row["repository"]]
                and valid_sha(row["old_sha256"])
                and re.fullmatch(r"[0-9a-f]{40}", row["source"]) is not None
                and type(row["run_id"]) is int and row["run_id"] > 0
                and row["attempt"] == 1, "Invalid source lock")
        for key in ("jar", "old_jar"):
            require(re.fullmatch(r"[A-Za-z0-9_.+-]+\.jar", row[key]) is not None,
                    "Unsafe replacement JAR name")
        require(row["parser_class"].endswith("/MinecraftReleaseVersion.class"),
                "Missing expected parser class identity")
        values = (row["artifact_id"], row["sha256"], row["size"])
        if row["selection"] == "resolve-only-from-exact-successful-run":
            require(row["repository"] == "wickidcow/SF_FluffyMachines"
                    and values == (None, None, None),
                    "Only the not-yet-created Fluffy raw artifact may be resolved")
        else:
            require(row["selection"] == "exact-raw-artifact"
                    and type(values[0]) is int and values[0] > 0
                    and valid_sha(values[1]) and type(values[2]) is int
                    and 0 < values[2] <= MAX_RAW, "Incomplete raw artifact pin")
    return rows


def verify_source_run(run, row):
    require(run.get("id") == row["run_id"]
            and run.get("head_sha") == row["source"]
            and run.get("run_attempt") == row["attempt"]
            and run.get("repository", {}).get("full_name") == row["repository"]
            and run.get("head_repository", {}).get("full_name") == row["repository"]
            and run.get("path") == WORKFLOW
            and run.get("event") == "pull_request",
            "Wrong repository, source, workflow, trigger or run attempt")
    if run.get("status") != "completed":
        return False
    require(run.get("conclusion") == "success",
            "Exact source CI failed; no artifact fallback: " + row["repository"])
    return True


def verify_artifact_list(payload, row):
    artifacts = payload.get("artifacts", [])
    require(payload.get("total_count") == len(artifacts), "Incomplete artifact listing")
    matches = [a for a in artifacts if a.get("name") == row["jar"]]
    require(len(matches) == 1, "Expected one exact raw JAR artifact")
    artifact = matches[0]
    source = artifact.get("workflow_run", {})
    require(source.get("id") == row["run_id"] and source.get("head_sha") == row["source"],
            "Artifact provenance differs from reviewed source run")
    size = artifact.get("size_in_bytes")
    sha = artifact.get("digest", "")
    identifier = artifact.get("id")
    require(type(identifier) is int and identifier > 0 and artifact.get("expired") is False
            and type(size) is int and 0 < size <= MAX_RAW
            and isinstance(sha, str) and sha.startswith("sha256:")
            and valid_sha(sha[7:]), "Invalid, expired or unbounded raw artifact")
    if row["selection"] == "exact-raw-artifact":
        require(identifier == row["artifact_id"] and sha == "sha256:" + row["sha256"]
                and size == row["size"], "Previously reviewed raw artifact changed")
    return {"artifact_id": identifier, "sha256": sha[7:], "size": size}


def gh_json(endpoint):
    response = subprocess.run(["gh", "api", endpoint], capture_output=True, check=True, timeout=90)
    return json.loads(response.stdout)


def wait_for_source_runs(rows, timeout):
    pending = list(rows)
    deadline = time.monotonic() + timeout
    while pending:
        remaining = []
        for row in pending:
            run = gh_json(f"repos/{row['repository']}/actions/runs/{row['run_id']}")
            if not verify_source_run(run, row):
                remaining.append(row)
        pending = remaining
        if pending:
            require(time.monotonic() < deadline,
                    "Exact source CI still pending; no native replay was attempted")
            print("Waiting only for exact source runs: " +
                  ", ".join(str(row["run_id"]) for row in pending), flush=True)
            time.sleep(min(15, max(0, deadline - time.monotonic())))


def verify_candidate(raw, row, receipt):
    require(len(raw) == receipt["size"] and digest(raw) == receipt["sha256"],
            "Raw candidate size or SHA256 mismatch")
    require(digest(raw) != row["old_sha256"], "Replacement is identical to failed old JAR")
    with zipfile.ZipFile(io.BytesIO(raw)) as jar:
        infos = jar.infolist()
        names = [info.filename for info in infos]
        require(len(names) == len(set(names)) and len(names) <= 100000
                and sum(info.file_size for info in infos) <= MAX_EXPANDED,
                "Invalid or unbounded raw plugin archive")
        require(all(not n.startswith(("/", "\\")) and ".." not in n.replace("\\", "/").split("/")
                    for n in names), "Unsafe raw plugin archive path")
        require("plugin.yml" in names and row["parser_class"] in names,
                "Missing raw plugin descriptor or corrected parser class")
        parser = jar.read(row["parser_class"])
        require(len(parser) >= 8 and parser[:4] == b"\xca\xfe\xba\xbe"
                and int.from_bytes(parser[6:8], "big") <= 65,
                "Parser class is not compatible with Java 21")
        require(jar.testzip() is None, "Raw candidate CRC failure")
    name, version = descriptor(raw)
    require((name, version) == (row["plugin"], row["version"]),
            "Replacement descriptor does not match reviewed identity")
    return {**receipt, "repository": row["repository"], "commit": row["source"],
            "run_id": row["run_id"], "attempt": row["attempt"],
            "name": name, "version": version, "jar": row["jar"], "bytes": raw,
            "parser_sha256": digest(parser)}


def fetch_candidate(row, directory):
    run = gh_json(f"repos/{row['repository']}/actions/runs/{row['run_id']}")
    require(verify_source_run(run, row), "Exact source CI not green")
    payload = gh_json(f"repos/{row['repository']}/actions/runs/{row['run_id']}/artifacts?per_page=100")
    receipt = verify_artifact_list(payload, row)
    path = directory / row["jar"]
    with path.open("xb") as stream:
        subprocess.run(["gh", "api",
                        f"repos/{row['repository']}/actions/artifacts/{receipt['artifact_id']}/zip"],
                       stdout=stream, check=True, timeout=180)
    require(path.stat().st_size == receipt["size"], "Downloaded raw artifact size differs")
    raw = path.read_bytes()
    return verify_candidate(raw, row, receipt)


def replace_exact_three(original, rows, candidates):
    require(len(original) == 44 and len({x["repository"] for x in original}) == 44,
            "Original selection is not the exact 44-addon cohort")
    require(len(rows) == len(candidates) == 3
            and {row["repository"] for row in rows} == set(TARGETS)
            and {c["repository"] for c in candidates} == set(TARGETS),
            "Replacement roster differs")
    old = {x["repository"]: x for x in original}
    new = {x["repository"]: x for x in candidates}
    for row in rows:
        repo = row["repository"]
        a, b = old.get(repo), new[repo]
        require(a is not None and a["jar"] == row["old_jar"] and a["name"] == row["plugin"]
                and a["version"] == row["old_version"] and a["sha256"] == row["old_sha256"]
                and digest(a["bytes"]) == a["sha256"], "Old failed addon identity differs")
        require(b["name"] == row["plugin"] and b["jar"] == row["jar"]
                and b["version"] == row["version"] and b["commit"] == row["source"]
                and digest(b["bytes"]) == b["sha256"] and b["sha256"] != a["sha256"],
                "New candidate identity differs")
    selected = [new.get(a["repository"], a) for a in original]
    require(len({x["jar"] for x in selected}) == len({x["name"].casefold() for x in selected}) == 44,
            "Replacement causes a JAR or plugin identity collision")
    unchanged = [a["repository"] for a, b in zip(original, selected) if a is b]
    require(len(unchanged) == 41, "Unchanged official addon count differs")
    return selected, unchanged


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    for name in ("lock", "original-pin", "runtime-pin", "launcher", "core-artifact",
                 "bundle-artifact", "matrix", "inputs-dir", "work-dir"):
        parser.add_argument("--" + name, type=Path, required=True)
    parser.add_argument("--wait-seconds", type=int, default=1200)
    args = parser.parse_args()
    require(0 <= args.wait_seconds <= 1800, "Source wait is outside bound")
    lock = json.loads(args.lock.read_text())
    original_pin = json.loads(args.original_pin.read_text())
    rows = validate_lock(lock, original_pin)
    args.inputs_dir.mkdir(parents=True, exist_ok=False)
    core = unpack(args.core_artifact, original_pin["core"], args.inputs_dir / "core.jar")
    bundle = unpack(args.bundle_artifact, original_pin["bundle"], args.inputs_dir / "bundle.zip")
    with zipfile.ZipFile(core) as jar:
        require("git.source.commit=" + original_pin["core_source_commit"]
                in jar.read("git.properties").decode().splitlines(), "Wrong original core source")
    original, excluded = select_addons(bundle, json.loads(args.matrix.read_text()), original_pin)
    wait_for_source_runs(rows, args.wait_seconds)
    candidates = [fetch_candidate(row, args.inputs_dir) for row in rows]
    selected, unchanged = replace_exact_three(original, rows, candidates)
    strip = lambda addon: {k: v for k, v in addon.items() if k != "bytes"}
    cohort = {"scope": "EXPERIMENTAL_44_REPAIRED_REPLAY", "lock": lock,
              "selected": [strip(a) for a in selected], "excluded": excluded,
              "replacements": [strip(a) for a in candidates],
              "unchanged_official_repositories": unchanged,
              "full_45_qualified": False, "eligible_for_release": False}
    (args.inputs_dir / "replacement-admission.json").write_text(
        json.dumps(cohort, indent=2) + "\n", encoding="utf-8")
    execute(load_pin(args.runtime_pin), args.launcher.resolve(), core.resolve(),
            args.work_dir.resolve(), "java", addons=selected, cohort=cohort)


if __name__ == "__main__":
    main()
