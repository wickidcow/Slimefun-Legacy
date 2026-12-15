#!/usr/bin/env python3
"""Stage the five v84 addon pin files for review outside the checkout.

Run from the repository root with python3 -m scripts.prepare_v84_r161 --output /new/path.
Missing publications keep r161 on hold. This never activates a revision or publishes a bundle.
"""
from __future__ import annotations

import argparse
from dataclasses import dataclass
import hashlib
import json
from pathlib import Path
import tempfile
from urllib.error import HTTPError
import zipfile

from scripts import r158_official_addons as official

ROOT = official.ROOT
MATRIX = "compatibility/sfl-addon-release-matrix.json"
LOCK = "compatibility/r160-official-addon-releases.json"
DISTRIBUTION = "scripts/published_storage_pair_lock.json"
NATIVE = "scripts/runtime/paired_addon_storage/release-lock.json"
BASELINE = {
    MATRIX: "86475945477916d682c337d0a87d522f7baa557fa6bc91ace4f339e2fca31908",
    LOCK: "e81c05247e3c030e68c2bd42fde73d78b2d34e597b76ca420196c9d3e8cc27ec",
    DISTRIBUTION: "d241584e02acd9ee7101f4516ffb6fc871e1c14306692d36a58d8dd01c8d01fe",
    NATIVE: "73247ec243a219514ad6655a1780e9c80dc3618f1d23e403bb4f0222dcb9249d",
}
NETWORKS = "wickidcow/SF_NetworksExp"
MAGIC = "wickidcow/SF_MagicExpansion"


@dataclass(frozen=True)
class Qualified:
    version: str
    source: str
    tree: str
    size: int
    digest: str
    published_ids: tuple[int, int] | None = None


# The two held rows identify tested artifacts, never release/asset IDs. A merge
# can have a new commit ID, but both its complete tree and raw JAR must match.
QUALIFIED = {
    NETWORKS: Qualified(
        "1.0.71", "95cd17f501789accbb220de0167e5bdf90c6aeeb",
        "44672b43368d59b39d164e9f0274555921273124", 1932100,
        "b2f04a094db65f81d8878b3c3c747bfe0401dd52c19e160152b59d4adb7712fa"),
    MAGIC: Qualified(
        "1.1.24", "86ca6fd11ca898d7ad717611a726f3aa6c546635",
        "ff78519575296f9eb0ecfe260e78aa39347768d9", 2100968,
        "06d3017a872f72d75fdb7daac258f2eab782bae10c71fa2036fc5bc0640dadc2"),
    "wickidcow/SF_AlchimiaVitae": Qualified(
        "1.0.8", "4ef4a5e8bc5d3e15dd3eda8e84e3266104f60705",
        "c063c306b9fb650b9175c885668d4494ef3b9477", 84970,
        "8e5ace5f38c007078051064ade7fe2d76be49374cd4c13a5f3793e9e9e76bbb6",
        (480726322, 876010211)),
    "wickidcow/SF_Galactifun": Qualified(
        "1.0.10", "e06bc9efc2f3c069c47f90a5c706d086d47c6de7",
        "6fe7d38c379bd3b6cf3a2a567e70552dc9b72e67", 1522423,
        "97239f8c111ac3420c136b2a84204cd27ab44c3798591eb6a56a62dbc47d6002",
        (468633392, 830200430)),
    "wickidcow/SF_JustEnoughGuide": Qualified(
        "2.1.77", "fe45eaab3d4be604c29c4cc448516c7e9358ba50",
        "9f65376cb2c83793b7d89083ae2cf81726b494f8", 5391220,
        "d7bec135ae3dcd982a8daee9a0ed8e9950bca91a8d277bcff97562e3b73d4b74",
        (473038547, 847895037)),
}


# Default-branch commits and GitHub release/asset IDs checked after publication.
# Keep the original PR identities above for offline staging regressions.
RELEASED_MERGES = {
    NETWORKS: ("411416714c0d257a54193610f20f72067258bf09", 483478459, 885859534),
    MAGIC: ("9ce15aa334de195ef2f26bda3f762cb4faf682d8", 483468822, 885829859),
}


def published_source(repo: str) -> str:
    """Resolve the published commit from the checked-in lock independently of the tested bundle."""
    pin = QUALIFIED[repo]
    lock = json.loads(official.lock_path(161).read_bytes())
    matrix = (official.MATRIX if official.CURRENT_REVISION == 161
              else ROOT / "scripts/fixtures/r161-addon-release-matrix.json")
    rows = official.validate_local(json.loads(matrix.read_bytes()), lock, require_complete=True)
    row = next((r for r in rows if r["repository"] == repo), None)
    if row is None:
        raise ValueError(f"Missing r161 release: {repo}")
    source = row["source_commit"]
    identity = RELEASED_MERGES.get(repo)
    if identity is None:
        identity = (pin.source, *pin.published_ids)
    if ((source, row["release_id"], row["asset_id"]) != identity
            or lock["bundle_revision"] != 161 or row["plugin_version"] != pin.version
            or row["release_target"] != source or row["source_tree"] != pin.tree
            or row["bytes"] != pin.size or row["sha256"] != pin.digest
            or row["asset"] != row["jar"]):
        raise ValueError(f"Unexpected r161 release source or asset: {repo}")
    return source


def baseline() -> dict[str, bytes]:
    files = {}
    for name, digest in BASELINE.items():
        path = ROOT / name
        raw = path.read_bytes()
        if path.resolve() != path or hashlib.sha256(raw).hexdigest() != digest:
            raise ValueError(f"Changed r160 baseline: {name}")
        files[name] = raw
    return files


def successor(previous: dict, pin: Qualified) -> dict:
    repo = previous["repository"]
    tag = "v" + pin.version
    jar = official.canonical_name(repo, previous["artifact_base"], pin.version)
    source, ids = pin.source, pin.published_ids
    if ids is None:
        prefix = f"https://api.github.com/repos/{repo}"
        try:
            release = official.read_json(f"{prefix}/releases/tags/{tag}")
            ref = official.read_json(f"{prefix}/git/ref/tags/{tag}")
        except HTTPError as exc:
            if exc.code == 404:
                raise ValueError(f"Missing official publication for {repo} {tag}") from exc
            raise
        source = ref["object"]["sha"]
        if not isinstance(source, str) or not official.SHA.fullmatch(source):
            raise ValueError(f"Invalid source for {repo}")
        assets = [asset for asset in release["assets"] if asset.get("name") == jar]
        if len(assets) != 1:
            raise ValueError(f"Expected one official asset for {repo} {tag}")
        ids = release["id"], assets[0]["id"]
    if (any(type(value) is not int or value <= 0 for value in ids)
            or ids[0] == previous["release_id"] or ids[1] == previous["asset_id"]
            or source == previous["source_commit"]):
        raise ValueError(f"Invalid or reused release identity for {repo}")
    return previous | {
        "plugin_version": pin.version, "tag": tag, "asset": jar, "jar": jar,
        "source_commit": source, "source_tree": pin.tree, "release_target": source,
        "release_id": ids[0], "asset_id": ids[1], "bytes": pin.size, "sha256": pin.digest,
    }


def storage_pin(row: dict) -> dict:
    receipt = official.receipt(row)
    return {
        "repository": row["repository"], "source": row["source_commit"], "tree": row["source_tree"],
        "plugin": row["plugin_name"], "version": row["plugin_version"], "jar": "build/libs/" + row["jar"],
        "published_artifact": {key: receipt[key] for key in ("url", "bytes", "sha256")},
    }


def review_files() -> dict[str, bytes]:
    files = baseline()
    matrix, lock = json.loads(files[MATRIX]), json.loads(files[LOCK])
    distribution, native = json.loads(files[DISTRIBUTION]), json.loads(files[NATIVE])
    rows = official.validate_local(matrix, lock, require_complete=True)
    before = {row["repository"]: row for row in rows}
    expected_pair = {"networks": storage_pin(before[NETWORKS]),
                     "ie2": storage_pin(before["wickidcow/SF_InfinityExpansion2"])}
    if (distribution["addons"] != expected_pair or native["addons"] != expected_pair
            or native["distribution_lock_path"] != DISTRIBUTION):
        raise ValueError("Inconsistent published/native r160 storage pair")

    updates = {repo: successor(before[repo], pin) for repo, pin in QUALIFIED.items()}
    unchanged = [row for row in rows if row["repository"] not in updates]
    all_pins = [*updates.values(), *unchanged]
    if (len(unchanged) != 40 or any(len({row[key] for row in all_pins}) != 45
                                   for key in ("jar", "release_id", "asset_id"))):
        raise ValueError("Expected five successors and forty unchanged, distinct publications")

    # Re-read official tags, commits, trees, stable releases and asset identities
    # and check the actual downloaded bytes, descriptors and Java 21 bytecode.
    # No caller-supplied release metadata or local candidate JARs are accepted.
    for row in all_pins:
        official.download(row)
    # The two new identities are learned at runtime. Confirm they are still
    # stable after the other 43 downloads and before returning any files.
    for repo in (NETWORKS, MAGIC):
        official.verify_remote_metadata(updates[repo])

    matrix["bundle_revision"] = lock["bundle_revision"] = 161
    lock["releases"] = [updates.get(row["repository"], row) for row in rows]
    for source in matrix["addons"]:
        if source["repository"] in updates:
            source["source_commit"] = updates[source["repository"]]["source_commit"]
    for pair in (distribution, native):
        pair["addons"]["networks"] = storage_pin(updates[NETWORKS])

    def encode(data):
        return (json.dumps(data, indent=2, ensure_ascii=False) + "\n").encode()

    return {
        "scripts/fixtures/r160-addon-release-matrix.json": files[MATRIX],
        MATRIX: encode(matrix),
        "compatibility/r161-official-addon-releases.json": encode(lock),
        DISTRIBUTION: encode(distribution),
        NATIVE: encode(native),
    }


def stage(output: Path) -> None:
    output = output.absolute()
    if (output != output.resolve() or output.is_relative_to(ROOT) or output.exists()
            or output.is_symlink() or not output.parent.is_dir()):
        raise ValueError("Choose a new path outside the checkout under an existing real directory")
    files = review_files()
    with tempfile.TemporaryDirectory(prefix=".r161-review-", dir=output.parent) as temp:
        staging = Path(temp) / "files"
        for name, raw in files.items():
            path = staging / name
            path.parent.mkdir(parents=True, exist_ok=True)
            path.write_bytes(raw)
        baseline()  # Refuse concurrent edits during the 45 downloads.
        if output.exists() or output.is_symlink():
            raise ValueError("Output already exists")
        staging.rename(output)


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--output", type=Path, required=True)
    args = parser.parse_args()
    try:
        stage(args.output)
    except (OSError, ValueError, KeyError, TypeError, zipfile.BadZipFile) as exc:
        parser.exit(1, f"r161 HOLD: {exc}\n")
    print("Staged five review files only. r160 remains active. Runtime qualification remains required.")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
