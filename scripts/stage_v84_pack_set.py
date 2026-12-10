#!/usr/bin/env python3
"""Read-only download and exact five-asset validation for an authorized v84 pack set.

Never publish to GitHub, mutate an existing release, or substitute old pack bytes.
The committed acceptance records must already contain actual client and source evidence.
"""
from __future__ import annotations

import argparse
from contextlib import redirect_stdout
import json
import os
from pathlib import Path
import re
import shutil
import subprocess
import sys
import tempfile

if __package__:
    from . import verify_v84_pack_set as packs
    from . import verify_v84_texture_bundle as textures
else:
    import verify_v84_pack_set as packs
    import verify_v84_texture_bundle as textures

REPOSITORY = "wickidcow/SFL_RP_Official"
# The default Legacy sender uses releases/latest/download/SlimefunLegacyRP.zip.
# This compatibility name belongs to the official pack release only.
HOSTED_ALIAS = "SlimefunLegacyRP.zip"
SOURCE_ASSETS = {**packs.NAMES, "hosted_alias": HOSTED_ALIAS}
CORE = "Slimefun-Legacy4.1.84.jar"
BUNDLE = "SF_Addons_1.21.11-26.3.zip"
PIN_PATH = "compatibility/v84-pack-set.json"
TEXTURE_PATH = "compatibility/v84-texture-bundle.json"


def require(condition, message):
    if not condition:
        raise ValueError(message)


def positive(value):
    return type(value) is int and value > 0


def approved_source(manifest):
    require(manifest.get("schema") == 1 and manifest.get("release") == "4.1.84"
            and manifest.get("status") == "VERIFIED", "v84 pack set not qualified")
    evidence = manifest.get("review_evidence")
    require(isinstance(evidence, dict) and set(evidence) == packs.REVIEW
            and all(isinstance(value, str) and value.strip() for value in evidence.values()),
            "Incomplete v84 pack review evidence")
    pins = manifest["assets"]
    require(set(pins) == set(packs.NAMES), "Incomplete v84 asset pins")
    for key, name in packs.NAMES.items():
        pin = pins[key]
        require(pin.get("name") == name and positive(pin.get("size"))
                and re.fullmatch(r"[0-9a-f]{64}", str(pin.get("sha256"))) is not None,
                "Invalid v84 exact asset pin: " + key)
    require(pins["geyser"]["sha256"] != packs.LEGACY_GEYSER, "Historical Geyser carry refused")
    source = manifest.get("official_source")
    require(isinstance(source, dict) and set(source) == {
        "repository", "release_tag", "release_id", "source_commit", "asset_ids"},
        "Missing exact official v84 source")
    require(source["repository"] == REPOSITORY, "Unexpected pack source repository")
    match = re.fullmatch(r"v(\d+)\.(\d+)\.(\d+)", str(source["release_tag"]))
    require(match is not None and tuple(map(int, match.groups())) > (4, 0, 3),
            "Historical or nonstable pack source tag refused")
    require(positive(source["release_id"]) and re.fullmatch(r"[0-9a-f]{40}", str(source["source_commit"])),
            "Invalid exact official release or source commit")
    ids = source["asset_ids"]
    require(isinstance(ids, dict) and set(ids) == set(SOURCE_ASSETS)
            and all(positive(value) for value in ids.values()) and len(set(ids.values())) == len(SOURCE_ASSETS),
            "Missing or duplicate official pack asset IDs")
    return source


def verify_remote(manifest, source, release, tag_commit):
    require(release.get("id") == source["release_id"] and release.get("tag_name") == source["release_tag"]
            and release.get("draft") is False and release.get("prerelease") is False,
            "Official pack release identity or stability differs")
    require(tag_commit.get("sha") == source["source_commit"], "Official pack tag source differs")
    assets = release.get("assets")
    require(isinstance(assets, list), "Missing official assets")
    selected = {}
    for key, name in SOURCE_ASSETS.items():
        matches = [asset for asset in assets if asset.get("name") == name]
        require(len(matches) == 1, "Missing or duplicate official asset: " + name)
        row = matches[0]
        pin = manifest["assets"]["java" if key == "hosted_alias" else key]
        require(row.get("id") == source["asset_ids"][key] and row.get("state") == "uploaded"
                and row.get("size") == pin["size"] and row.get("digest") == "sha256:" + pin["sha256"],
                "Official pack asset identity differs: " + name)
        require(sum(asset.get("id") == row["id"] for asset in assets) == 1,
                "Duplicate official asset ID")
        selected[key] = {field: row[field] for field in ("id", "name", "state", "size", "digest")}
    return selected


def api(path):
    output = subprocess.check_output(["gh", "api", path], timeout=90)
    return packs.unique_json(output)


def remote_receipt(manifest, source):
    repo, tag = source["repository"], source["release_tag"]
    commit = api(f"repos/{repo}/commits/{tag}")
    tagged = verify_remote(manifest, source, api(f"repos/{repo}/releases/tags/{tag}"), commit)
    latest = verify_remote(manifest, source, api(f"repos/{repo}/releases/latest"), commit)
    require(tagged == latest, "Official latest and tagged pack assets differ")
    return tagged


def download(source, name, directory):
    subprocess.run(["gh", "release", "download", source["release_tag"], "--repo", source["repository"],
                    "--pattern", name, "--dir", str(directory)], check=True, timeout=180)


def preflight(root: Path):
    manifest = packs.unique_json((root / PIN_PATH).read_bytes())
    source = approved_source(manifest)
    lock = packs.unique_json((root / TEXTURE_PATH).read_bytes())
    # Refuse before any network activity if the older, more detailed texture
    # workstream acceptance is still pending. Never waive either review.
    textures.qualified_requirements(lock)
    require(lock["approved_pack_sha256"] == manifest["assets"]["java"]["sha256"]
            and lock["approved_model_map_sha256"] == manifest["model_map_sha256"],
            "Pack-set and texture acceptance records disagree")
    return manifest, source, lock


def stage(root: Path, dist: Path):
    manifest, source, lock = preflight(root)
    require(dist.is_dir() and not dist.is_symlink()
            and {p.name for p in dist.iterdir()} == {CORE, BUNDLE},
            "Pack staging requires exactly the two verified Java release inputs")
    for name in (CORE, BUNDLE):
        require((dist / name).is_file() and not (dist / name).is_symlink(), "Invalid release input")
    before = remote_receipt(manifest, source)
    with tempfile.TemporaryDirectory(prefix=".v84-pack-stage-", dir=dist.parent) as temporary:
        staged = Path(temporary)
        for name in (CORE, BUNDLE):
            shutil.copyfile(dist / name, staged / name)
        for name in packs.NAMES.values():
            download(source, name, staged)
        paths = {key: staged / name for key, name in packs.NAMES.items()}
        # Keep this extra download out of both the staged and final five-file layouts.
        with tempfile.TemporaryDirectory(prefix=".v84-hosted-", dir=dist.parent) as hosted:
            download(source, HOSTED_ALIAS, Path(hosted))
            alias = packs.check_file(Path(hosted) / HOSTED_ALIAS, manifest["assets"]["java"])
            require(alias == paths["java"].read_bytes(), "Hosted SlimefunLegacyRP.zip differs from Java v2")
        result = packs.verify(manifest, (root / "src/main/resources/item-models.yml").read_bytes(),
                              paths, release_dir=staged)
        java_pin = dict(manifest["assets"]["java"], release_tag=source["release_tag"], stability="stable")
        # Keep stdout a machine-readable receipt even when the texture gate logs.
        with redirect_stdout(sys.stderr):
            textures.verify(root, lock, java_pin, staged / CORE, paths["java"])
        require(remote_receipt(manifest, source) == before, "Official pack release changed during download")
        for name in (CORE, BUNDLE):
            require(packs.sha((staged / name).read_bytes()) == packs.sha((dist / name).read_bytes()),
                    "Release input changed during pack verification")
        # Link exact validated bytes without overwrite. Failure aborts the
        # release workflow; no existing asset is ever edited or replaced.
        for name in packs.NAMES.values():
            os.link(staged / name, dist / name)
        require({p.name for p in dist.iterdir()} == {CORE, BUNDLE, *packs.NAMES.values()},
                "Final v84 asset set differs")
        return {"source": source, "assets": before, "verification": result}


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--root", type=Path, required=True)
    mode = parser.add_mutually_exclusive_group(required=True)
    mode.add_argument("--dist", type=Path)
    mode.add_argument("--preflight", action="store_true")
    args = parser.parse_args()
    if args.preflight:
        preflight(args.root)
        print("Exact v84 pack acceptance records are qualified; native release gates remain required.")
    else:
        print(json.dumps(stage(args.root, args.dist), indent=2, sort_keys=True))


if __name__ == "__main__":
    main()
