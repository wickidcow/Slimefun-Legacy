#!/usr/bin/env python3
"""Read-only download and exact five-asset validation for an authorized v84 pack set.

Never publish to GitHub, mutate an existing release, or substitute old pack bytes.
The committed records must identify the approved source and the scope of client review.
"""
from __future__ import annotations

import argparse
from contextlib import redirect_stdout
import json
from pathlib import Path
import shutil
import subprocess
import sys
import tempfile

if __package__:
    from . import promote_v84_assets as promotion
    from . import verify_v84_staged_receipt as staged_receipt
    from . import verify_v84_pack_set as packs
    from . import verify_v84_texture_bundle as textures
else:
    import promote_v84_assets as promotion
    import verify_v84_staged_receipt as staged_receipt
    import verify_v84_pack_set as packs
    import verify_v84_texture_bundle as textures

REPOSITORY = packs.metadata.REPOSITORY
# The default Legacy sender uses releases/latest/download/SlimefunLegacyRP.zip.
# This compatibility name belongs to the official pack release only.
HOSTED_ALIAS = packs.metadata.HOSTED_ALIAS
SOURCE_ASSETS = {**packs.NAMES, "hosted_alias": HOSTED_ALIAS}
# The owner added this separate Bedrock download after v4.0.4 shipped. It is NOT a qualified input.
# Pin its identity so the original release remains reproducible without accepting arbitrary extra files.
EXCLUDED_GEYSER = {
    "id": 944215492, "name": "SlimefunLegacyRP_Geyser_v1.0.22.zip", "state": "uploaded",
    "size": 2897625, "digest": "sha256:4abf07a57b347403e6dd6093ea89200af296ac9faa9330ed4d38afb3e0240524",
}
CORE = packs.core_name("4.1.84")
BUNDLE = packs.bundle_name("4.1.84")
PIN_PATH = "compatibility/v84-pack-set.json"
TEXTURE_PATH = "compatibility/v84-texture-bundle.json"


def require(condition, message):
    if not condition:
        raise ValueError(message)


def approved_source(manifest):
    return packs.metadata.approved_source(manifest, packs.NAMES, packs.REVIEW, packs.LEGACY_GEYSER)


def verify_remote(manifest, source, release, tag_commit):
    require(type(release.get("id")) is int and release["id"] == source["release_id"]
            and release.get("tag_name") == source["release_tag"]
            and release.get("draft") is False and release.get("prerelease") is False,
            "Official pack release identity or stability differs")
    require(tag_commit.get("sha") == source["source_commit"], "Official pack tag source differs")
    assets = release.get("assets")
    require(isinstance(assets, list) and all(isinstance(asset, dict) for asset in assets),
            "Missing or malformed official assets")
    selected = {}
    for key, name in SOURCE_ASSETS.items():
        matches = [asset for asset in assets if asset.get("name") == name]
        require(len(matches) == 1, "Missing or duplicate official asset: " + name)
        row = matches[0]
        pin = manifest["assets"]["java" if key == "hosted_alias" else key]
        require(type(row.get("id")) is int and row["id"] == source["asset_ids"][key]
                and row.get("state") == "uploaded" and type(row.get("size")) is int
                and row["size"] == pin["size"] and row.get("digest") == "sha256:" + pin["sha256"],
                "Official pack asset identity differs: " + name)
        require(sum(asset.get("id") == row["id"] for asset in assets) == 1,
                "Duplicate official asset ID")
        selected[key] = {field: row[field] for field in ("id", "name", "state", "size", "digest")}
    extra = [asset for asset in assets if asset.get("name") not in SOURCE_ASSETS.values()]
    if extra:
        require(source.get("repository") == REPOSITORY and source["release_id"] == 483447474
                and source["release_tag"] == "v4.0.4"
                and source["source_commit"] == "fbd36540992e7ea725c8c9c2b6f5b67793e0a419"
                and len(extra) == 1
                and all(type(extra[0].get(field)) is type(value) and extra[0][field] == value
                        for field, value in EXCLUDED_GEYSER.items()),
                "Unexpected additional official pack asset")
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
    primary = manifest["slimefun_mcpack"]
    packs.member_review.preflight_review(manifest.get("geyser_member_review"),
                                         manifest["assets"]["geyser"]["sha256"],
                                         primary["path"], primary["sha256"])
    lock = packs.unique_json((root / TEXTURE_PATH).read_bytes())
    # Refuse before any network activity if the older, more detailed texture
    # workstream acceptance is still pending. Never waive either review.
    textures.qualified_requirements(lock)
    require(lock["approved_pack_sha256"] == manifest["assets"]["java"]["sha256"]
            and lock["approved_model_map_sha256"] == manifest["model_map_sha256"],
            "Pack-set and texture acceptance records disagree")
    return manifest, source, lock


def stage(root: Path, dist: Path, *, core_version="4.1.84"):
    core = packs.core_name(core_version)
    bundle = packs.bundle_name(core_version)
    manifest, source, lock = preflight(root)
    require(dist.is_dir() and not dist.is_symlink()
            and {p.name for p in dist.iterdir()} == {core, bundle},
            "Pack staging requires exactly the two verified Java release inputs")
    for name in (core, bundle):
        require((dist / name).is_file() and not (dist / name).is_symlink(), "Invalid release input")
    before = remote_receipt(manifest, source)
    with tempfile.TemporaryDirectory(prefix=".v84-pack-stage-", dir=dist.parent) as temporary:
        staged = Path(temporary)
        for name in (core, bundle):
            shutil.copyfile(dist / name, staged / name)
        expected = {name: promotion.fingerprint(staged / name) for name in (core, bundle)}
        expected.update({pin["name"]: pin["sha256"] for pin in manifest["assets"].values()})
        for name in packs.NAMES.values():
            download(source, name, staged)
        paths = {key: staged / name for key, name in packs.NAMES.items()}
        # Keep this extra download out of both the staged and final five-file layouts.
        with tempfile.TemporaryDirectory(prefix=".v84-hosted-", dir=dist.parent) as hosted:
            download(source, HOSTED_ALIAS, Path(hosted))
            alias = packs.check_file(Path(hosted) / HOSTED_ALIAS, manifest["assets"]["java"])
            require(alias == paths["java"].read_bytes(), "Hosted SlimefunLegacyRP.zip differs from Java v2")
        result = packs.verify(manifest, (root / "src/main/resources/item-models.yml").read_bytes(),
                              paths, release_dir=staged, core_version=core_version)
        java_pin = dict(manifest["assets"]["java"], release_tag=source["release_tag"], stability="stable")
        # Keep stdout a machine-readable receipt even when the texture gate logs.
        with redirect_stdout(sys.stderr):
            textures.verify(root, lock, java_pin, staged / core, paths["java"])
        require(remote_receipt(manifest, source) == before, "Official pack release changed during download")
        # Refuse input drift, verify actual final digests, and roll back only
        # our own newly linked files if local promotion fails.
        promotion.promote(staged, dist, (core, bundle), packs.NAMES.values(), expected)
        return {"source": source, "assets": before, "verification": result, "file_sha256": expected}


def verify_staged_receipt(root: Path, dist: Path, receipt_path: Path, *, core_version="4.1.84"):
    core = packs.core_name(core_version)
    bundle = packs.bundle_name(core_version)
    manifest, source, _ = preflight(root)
    receipt = packs.unique_json(receipt_path.read_bytes())
    pins = {pin["name"]: pin["sha256"] for pin in manifest["assets"].values()}
    staged_receipt.verify(dist, receipt, source, pins, (core, bundle),
                          lambda: remote_receipt(manifest, source))


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--root", type=Path, required=True)
    parser.add_argument("--core-version", choices=packs.REVIEWED_CORE_VERSIONS, default="4.1.84")
    mode = parser.add_mutually_exclusive_group(required=True)
    mode.add_argument("--dist", type=Path)
    mode.add_argument("--preflight", action="store_true")
    parser.add_argument("--verify-receipt", type=Path, help="Recheck the successful staging receipt before publishing")
    args = parser.parse_args()
    if args.verify_receipt is not None:
        if args.dist is None:
            parser.error("--verify-receipt requires --dist")
        verify_staged_receipt(args.root, args.dist, args.verify_receipt, core_version=args.core_version)
        print("All five staged release assets and official source still match.")
    elif args.preflight:
        preflight(args.root)
        print("Exact v84 pack acceptance records are qualified; native release gates remain required.")
    else:
        print(json.dumps(stage(args.root, args.dist, core_version=args.core_version), indent=2, sort_keys=True))


if __name__ == "__main__":
    main()
