#!/usr/bin/env python3
"""Stage all 45 official JARs for the matching reviewed r158/r159 source matrix."""
from __future__ import annotations

import argparse
from concurrent.futures import ThreadPoolExecutor
import hashlib
import json
import os
from pathlib import Path
import sys
import tempfile
import zipfile

from scripts import r158_official_addons as official
from scripts.stage_published_pair import load_release_lock
from scripts.runtime.paired_addon_storage.run_probe import validate_jar


def validate_directory_sets(jars: Path, metadata: Path, rows: list[dict]) -> None:
    for folder in (jars, metadata):
        if not folder.is_dir() or folder.is_symlink():
            raise ValueError("Missing or unsafe collected addon directory")
    if {p.name for p in jars.glob("*.jar")} != {row["jar"] for row in rows}:
        raise ValueError("Collected official JAR set differs from all 45 reviewed releases")
    if {p.name for p in metadata.glob("*.json")} != {row["slug"] + ".json" for row in rows}:
        raise ValueError("Collected official metadata set differs from the reviewed source matrix")


def verify_staged(jars: Path, metadata: Path, matrix: dict, lock: dict) -> None:
    official.validate_local(matrix, lock)
    validate_directory_sets(jars, metadata, lock["releases"])
    rows = []
    for pin in lock["releases"]:
        jar, meta = jars / pin["jar"], metadata / (pin["slug"] + ".json")
        if not jar.is_file() or jar.is_symlink() or not meta.is_file() or meta.is_symlink():
            raise ValueError(f"Missing or unsafe official JAR/receipt: {pin['repository']}")
        rows.append(json.loads(meta.read_text(encoding="utf-8")))
    manifest = {"bundle_revision": matrix["bundle_revision"], "pending_addon_updates": lock["pending_addon_updates"],
                "eligible_for_release": not lock["pending_addon_updates"], "addons": rows}
    official.verify_records(manifest, lock, lambda name: (jars / name).read_bytes())


def validate_source(jar: Path, meta: Path, row: dict, pair_lock: dict) -> tuple[dict, str]:
    if not jar.is_file() or jar.is_symlink() or not meta.is_file() or meta.is_symlink():
        raise ValueError(f"Required source-built JAR or metadata missing: {row['repository']}")
    rec = json.loads(meta.read_text(encoding="utf-8"))
    data = jar.read_bytes()
    digest = hashlib.sha256(data).hexdigest()
    expected = {"repository": row["repository"], "slug": row["slug"], "commit": row["source_commit"],
                "version": row["plugin_version"], "jar": row["jar"], "artifact_base": row["artifact_base"],
                "sha256": digest}
    if any(rec.get(key) != value for key, value in expected.items()) or "unpublished_pr_preview" in rec:
        raise ValueError(f"Source build identity/checksum mismatch: {row['repository']}")
    official.descriptor(data, row, published=False)
    if row["repository"] in official.PAIR_REPOSITORIES:
        # Retain the independently enforced current storage-pair staging gate.
        key = "networks" if row["slug"] == "networksexp" else "ie2"
        pin = pair_lock["addons"][key]
        if (pin["repository"] != row["repository"] or pin["source"] != row["source_commit"]
                or pin["tree"] != row["source_tree"] or pin["version"] != row["plugin_version"]
                or pin["published_artifact"]["sha256"] != row["sha256"]
                or pin["published_artifact"]["bytes"] != row["bytes"]):
            raise ValueError("Official release differs from the current published storage-pair lock")
        expected_pair = {"repository": row["repository"], "source": row["source_commit"],
                         "url": pin["published_artifact"]["url"],
                         **validate_jar(jar, pin["plugin"], pin["version"])}
        if (rec.get("published_artifact") != expected_pair
                or not official.DIGEST.fullmatch(str(rec.get("source_build_sha256", "")))):
            raise ValueError("Independent storage-pair receipt or source-build checksum missing")
        rec["storage_pair_receipt"] = rec["published_artifact"]
        digest = rec["source_build_sha256"]
    elif "published_artifact" in rec or "source_build_sha256" in rec:
        raise ValueError("Unexpected pre-staged source build; use --verify-only for existing official artifacts")
    return rec, digest


def stage(jars: Path, metadata: Path, matrix: dict, lock: dict, raw_by_repo: dict[str, bytes]) -> None:
    rows = official.validate_local(matrix, lock)
    if set(raw_by_repo) != {row["repository"] for row in rows}:
        raise ValueError("All 45 official JARs must be supplied together")
    validate_directory_sets(jars, metadata, rows)
    pair_lock = load_release_lock()
    pending = []
    for row in rows:
        raw = raw_by_repo[row["repository"]]
        official.verify_binary(raw, row)
        jar, meta = jars / row["jar"], metadata / (row["slug"] + ".json")
        rec, source_hash = validate_source(jar, meta, row, pair_lock)
        rec["source_build_sha256"] = source_hash
        rec["sha256"] = row["sha256"]
        rec["published_artifact"] = official.receipt(row)
        rec["published_api_version"] = row["api_version"]
        rec["folia_declared"] = row["folia_declared"]
        if row["repository"] in {"wickidcow/SF_CrystamaeHistoria", "wickidcow/SF_Galactifun", "wickidcow/SF_InfernalExpansion"}:
            rec["distributable_api"] = "1.21.11-R0.1-SNAPSHOT"
        if row["repository"] in official.PAIR_REPOSITORIES | {"wickidcow/SF_InfernalExpansion"}:
            rec["secondary_platforms"] = []
        if row["repository"] == "wickidcow/SF_FluffyMachines":
            if not isinstance(rec.get("distributable_api"), str) or not rec["distributable_api"]:
                raise ValueError("Missing FluffyMachines source-build distributable API target")
            rec["secondary_platforms"] = ["Folia", "Leaf"]
        # Preserve the requested platform targets; descriptor admission is separate.
        rec["platform_support_evidence"] = "Requires separate exact-source native runtime evidence"
        pending.append((jar, meta, raw, json.dumps(rec, indent=2).encode("utf-8") + b"\n"))
    # No staged build changes until every source receipt and official binary passes.
    with tempfile.TemporaryDirectory(prefix=".r158-official-", dir=jars.parent) as temp:
        folder = Path(temp)
        for index, (_, _, raw, meta) in enumerate(pending):
            (folder / f"{index}.jar").write_bytes(raw)
            (folder / f"{index}.json").write_bytes(meta)
        for index, (jar, meta, _, _) in enumerate(pending):
            os.replace(folder / f"{index}.jar", jar)
            os.replace(folder / f"{index}.json", meta)
    verify_staged(jars, metadata, matrix, lock)


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--jars", type=Path, required=True)
    parser.add_argument("--metadata", type=Path, required=True)
    parser.add_argument("--official-dir", type=Path)
    parser.add_argument("--verify-only", action="store_true")
    args = parser.parse_args()
    try:
        matrix = json.loads(official.MATRIX.read_text())
        lock = json.loads(official.lock_path(matrix.get("bundle_revision")).read_text())
        rows = official.validate_local(matrix, lock)
        if args.verify_only:
            verify_staged(args.jars, args.metadata, matrix, lock)
        else:
            def read(row):
                if args.official_dir is None:
                    return row["repository"], official.download(row)
                path = args.official_dir / row["asset"]
                if not path.is_file() or path.is_symlink() or args.official_dir.is_symlink():
                    raise ValueError("Missing or unsafe local official artifact")
                data = path.read_bytes()
                official.verify_binary(data, row)
                return row["repository"], data
            with ThreadPoolExecutor(max_workers=6) as pool:
                raw = dict(pool.map(read, rows))
            stage(args.jars, args.metadata, matrix, lock, raw)
    except (OSError, ValueError, KeyError, TypeError, RuntimeError, zipfile.BadZipFile) as exc:
        print(f"Official addon staging failed: {exc}", file=sys.stderr)
        return 1
    print(f"Verified all 45 official r{matrix['bundle_revision']} JAR bytes and source-build receipts")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
