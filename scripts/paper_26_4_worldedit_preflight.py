#!/usr/bin/env python3
"""Review an official version-matched WorldEdit provider for the pinned 26.4 RC.

Separate from production dependency pins and the passing 44-addon condition.
Only the original core, original WorldEditSlimefun and a verified official
provider are loaded. Missing upstream support means NOT_TESTED, never PASS.
"""
from __future__ import annotations

import argparse
import json
from pathlib import Path
from urllib.parse import quote, urlencode
import zipfile

try:
    from . import prepare_worldedit_runtime as worldedit
    from .paper_26_4_addon_smoke import descriptor, digest, select_addons, unpack
    from .paper_26_4_runtime_smoke import execute, load_pin, require
except ImportError:
    import prepare_worldedit_runtime as worldedit
    from paper_26_4_addon_smoke import descriptor, digest, select_addons, unpack
    from paper_26_4_runtime_smoke import execute, load_pin, require

TARGET = "26.4-rc-1"
EXCLUDED = "wickidcow/WorldEditSlimefun"


def discover_provider(target, evidence):
    require(target == TARGET, "Review a new WorldEdit target explicitly")
    project = worldedit.object_json(worldedit.request_bytes(
        worldedit.API + "/project/worldedit", 1024 * 1024,
        allowed_host="api.modrinth.com"), "project")
    project_id = worldedit.validate_project(project)
    query = urlencode({"game_versions": json.dumps([target])})
    versions = worldedit.object_json(worldedit.request_bytes(
        f"{worldedit.API}/project/{quote(project_id)}/version?{query}",
        4 * 1024 * 1024, allowed_host="api.modrinth.com"), "versions")
    evidence["project_id"] = project_id
    evidence["queried_game_version"] = target
    # Use the existing audited project/loader/version/timestamp selector.
    # Only its explicit no-matching-version result is treated as unavailable.
    try:
        selected = worldedit.select_version(versions, project_id, target,
                                             allow_prerelease=True)
    except ValueError as exc:
        if str(exc) != f"No allowed Bukkit WorldEdit build explicitly supports Minecraft {target}":
            raise
        evidence["status"] = "NO_EXPLICITLY_SUPPORTED_PROVIDER"
        evidence["native_test"] = "NOT_EXECUTED"
        return None
    artifact = worldedit.select_file(selected)
    payload = worldedit.request_bytes(artifact["url"], worldedit.MAX_DOWNLOAD,
                                      allowed_host="cdn.modrinth.com")
    # Validate the selected artifact once. Do not fall back to older versions
    # when checksums, Java compatibility, or plugin metadata do not match.
    verified = worldedit.validate_jar(payload, artifact, 25)
    evidence.update({
        "status": "VERIFIED_PROVIDER_CANDIDATE",
        "native_test": "NOT_EXECUTED",
        "provider": {
            **verified,
            "version_id": selected["id"],
            "version_number": selected.get("version_number"),
            "channel": selected["version_type"],
            "published": selected["date_published"],
            "game_versions": selected["game_versions"],
            "loaders": selected["loaders"],
            "filename": artifact["filename"],
            "url": artifact["url"],
        },
    })
    return {"name": "WorldEdit", "version": verified["descriptor_version"],
            "jar": "WorldEdit-runtime.jar", "sha256": verified["sha256"],
            "repository": "EngineHub/WorldEdit", "bytes": payload}


def original_bridge(bundle, matrix, original):
    selected, excluded = select_addons(bundle, matrix, original)
    require(len(selected) == 44 and len(excluded) == 1
            and excluded[0]["repository"] == EXCLUDED
            and excluded[0]["name"] == "WorldEditSlimefun",
            "Wrong original WorldEditSlimefun identity")
    bridge = excluded[0]
    with zipfile.ZipFile(bundle) as archive:
        raw = archive.read(bridge["jar"])
    require(digest(raw) == bridge["sha256"]
            and descriptor(raw) == (bridge["name"], bridge["version"]),
            "WorldEditSlimefun bytes/descriptor changed")
    return {**bridge, "bytes": raw}


def write_report(path, report):
    path.write_text(json.dumps(report, indent=2, sort_keys=True) + "\n", encoding="utf-8")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    for name in ("original-pin", "runtime-pin", "launcher", "core-artifact",
                 "bundle-artifact", "matrix", "inputs-dir", "work-dir"):
        parser.add_argument("--" + name, type=Path, required=True)
    args = parser.parse_args()
    runtime_pin = load_pin(args.runtime_pin)
    require(runtime_pin["minecraft"] == TARGET and runtime_pin["build"] == 32,
            "Only owner-selected RC1 build 32 is admitted")
    original = json.loads(args.original_pin.read_text())
    require(original["scope"] == "experimental-44-addon-cohort"
            and original["excluded_repository"] == EXCLUDED,
            "Wrong original cohort")
    args.inputs_dir.mkdir(parents=True, exist_ok=False)
    proof_path = args.inputs_dir / "worldedit-admission.json"
    proof = {"schema": 1, "scope": "EXPERIMENTAL_WORLDEDIT_PAIR_ONLY",
             "status": "PREFLIGHT_INCOMPLETE", "native_test": "NOT_EXECUTED",
             "full_45_qualified": False, "eligible_for_release": False}
    try:
        core = unpack(args.core_artifact, original["core"], args.inputs_dir / "core.jar")
        bundle = unpack(args.bundle_artifact, original["bundle"], args.inputs_dir / "bundle.zip")
        with zipfile.ZipFile(core) as jar:
            require("git.source.commit=" + original["core_source_commit"]
                    in jar.read("git.properties").decode().splitlines(), "Wrong original core source")
        bridge = original_bridge(bundle, json.loads(args.matrix.read_text()), original)
        proof["bridge"] = {k: v for k, v in bridge.items() if k != "bytes"}
        provider = discover_provider(runtime_pin["minecraft"], proof)
        if provider is None:
            raise RuntimeError("No version-matched official WorldEdit provider; pair NOT_TESTED")
        proof["native_test"] = "STARTING"
        write_report(proof_path, proof)
        execute(runtime_pin, args.launcher.resolve(), core.resolve(),
                args.work_dir.resolve(), "java", addons=[provider, bridge],
                cohort=proof.copy(), cohort_scope="EXPERIMENTAL_WORLDEDIT_PAIR_SMOKE_ONLY")
        proof["native_test"] = "PASS"
        proof["status"] = "EXPERIMENTAL_PAIR_SMOKE_PASS"
    except Exception as exc:
        if proof["native_test"] == "STARTING":
            proof["native_test"] = "FAILED_OR_INCOMPLETE"
        proof["failure"] = str(exc)
        raise
    finally:
        write_report(proof_path, proof)


if __name__ == "__main__":
    main()
