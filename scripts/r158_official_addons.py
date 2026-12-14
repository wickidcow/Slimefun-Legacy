#!/usr/bin/env python3
"""Exact published source and raw-byte contracts for reviewed r158-r161 bundles.

The historical r156/r157 locks remain separate. A successful check here proves
artifact provenance, not combined gameplay or Folia acceptance.
"""
from __future__ import annotations

import argparse
import hashlib
import io
import json
import os
from pathlib import Path
import re
import sys
import tempfile
import time
import urllib.error
import urllib.request
import zipfile

ROOT = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(ROOT))
from scripts.verify_addon_bytecode import inspect_jar

MATRIX = ROOT / "compatibility/sfl-addon-release-matrix.json"
CURRENT_REVISION = 161
REVIEWED_REVISIONS = (158, 159, 160, 161)
LOCK = ROOT / "compatibility/r161-official-addon-releases.json"
SHA = re.compile(r"[0-9a-f]{40}\Z")
DIGEST = re.compile(r"[0-9a-f]{64}\Z")
PAIR_REPOSITORIES = {"wickidcow/SF_NetworksExp", "wickidcow/SF_InfinityExpansion2"}


def lock_path(revision: int, configuration: Path | None = None) -> Path:
    """Select only an explicitly reviewed revision; never reuse the current lock for history."""
    if type(revision) is not int or revision not in REVIEWED_REVISIONS:
        raise ValueError("Expected a reviewed r158, r159, r160 or r161 official release lock")
    if configuration is None and revision == CURRENT_REVISION:
        return LOCK
    return (configuration or ROOT / "compatibility") / f"r{revision}-official-addon-releases.json"


def canonical_name(repository: str, base: str, version: str) -> str:
    if repository == "wickidcow/SF_DracFun2":
        return f"SFL_DracFun-Reborn{version}.jar"
    if repository == "wickidcow/WorldEditSlimefun":
        return f"SF_SFWorldEdit{version}_(1.21.11-26.3).jar"
    return f"SF_{base}{version}.jar"


def validate_local(matrix: dict, lock: dict, require_complete: bool = False) -> list[dict]:
    revision = matrix.get("bundle_revision")
    if (matrix.get("schema") != 1 or type(revision) is not int or revision not in REVIEWED_REVISIONS
            or lock.get("schema") != 1 or type(lock.get("bundle_revision")) is not int
            or lock["bundle_revision"] != revision):
        raise ValueError("Expected matching reviewed r158/r159/r160/r161 source and official release locks")
    sources, rows = matrix.get("addons"), lock.get("releases")
    if not isinstance(sources, list) or len(sources) != 45 or not isinstance(rows, list) or len(rows) != 45:
        raise ValueError("Exactly 45 source pins and official release records are required")
    by_repo = {row.get("repository"): row for row in sources}
    if len(by_repo) != 45 or len({row.get("repository") for row in rows}) != 45:
        raise ValueError("Duplicate source or official release repository")
    if set(by_repo) != {row.get("repository") for row in rows}:
        raise ValueError("Official releases do not match the complete source matrix")
    if len({row.get("slug") for row in rows}) != 45 or len({row.get("jar") for row in rows}) != 45:
        raise ValueError("Duplicate official release slug or canonical JAR name")
    pending = lock.get("pending_addon_updates")
    if not isinstance(pending, list) or matrix.get("pending_addon_updates") != pending:
        raise ValueError("Pending addon update status must be explicit and consistent")
    seen_pending = set()
    for update in pending:
        if (not isinstance(update, dict) or set(update) != {"repository", "target_version", "reason"}
                or update["repository"] not in by_repo or update["repository"] in seen_pending
                or not re.fullmatch(r"\d+(?:\.\d+)+", str(update["target_version"]))
                or not isinstance(update["reason"], str) or not update["reason"].strip()):
            raise ValueError("Invalid or duplicate pending addon update")
        seen_pending.add(update["repository"])
    # R161 cannot treat a source/byte-perfect, but behaviorally unqualified,
    # published AlchimiaVitae 1.0.8 as a release-ready successor. Clearing
    # both pending lists is not sufficient to waive this existing safety hold.
    av = next((row for row in rows if row.get("repository") == "wickidcow/SF_AlchimiaVitae"), None)
    if av is None:
        raise ValueError("Reviewed addon roster is missing AlchimiaVitae")
    if revision == 161 and av.get("plugin_version") == "1.0.8" and not any(
            row["repository"] == "wickidcow/SF_AlchimiaVitae" and row["target_version"] == "1.0.9"
            for row in pending):
        raise ValueError("Unqualified AlchimiaVitae 1.0.8 must remain pending for native-verified 1.0.9")
    if require_complete and pending:
        raise ValueError("Release candidate is incomplete: " + ", ".join(sorted(seen_pending)))
    for row in rows:
        repo = row["repository"]
        source = by_repo[repo]
        if (not re.fullmatch(r"wickidcow/(?:SF_[A-Za-z0-9_]+|WorldEditSlimefun)", repo)
                or not SHA.fullmatch(str(row.get("source_commit", "")))
                or not SHA.fullmatch(str(row.get("source_tree", "")))
                or source.get("source_commit") != row["source_commit"]
                or source.get("slug") != row.get("slug")
                or not re.fullmatch(r"[a-z0-9]+", str(row.get("slug", "")))):
            raise ValueError(f"Official source/slug mismatch: {repo}")
        version = row.get("plugin_version")
        base = source.get("artifact_base", repo.rsplit("/", 1)[1].removeprefix("SF_"))
        if (not isinstance(version, str) or not re.fullmatch(r"\d+(?:\.\d+)+", version)
                or row.get("tag") != "v" + version or row.get("artifact_base") != base
                or row.get("jar") != canonical_name(repo, base, version)
                or not re.fullmatch(r"[A-Za-z0-9_.-]+\.jar", str(row.get("asset", "")))):
            raise ValueError(f"Official version or canonical asset mismatch: {repo}")
        if (type(row.get("bytes")) is not int or not 1_000 <= row["bytes"] <= 20_000_000
                or not DIGEST.fullmatch(str(row.get("sha256", "")))
                or type(row.get("release_id")) is not int or row["release_id"] <= 0
                or type(row.get("asset_id")) is not int or row["asset_id"] <= 0
                or row.get("release_target") not in (row["source_commit"], "main", "master")):
            raise ValueError(f"Invalid immutable release identity: {repo}")
        if (row.get("descriptor") not in ("plugin.yml", "paper-plugin.yml", "paper-plugin.yaml")
                or not isinstance(row.get("plugin_name"), str) or not row["plugin_name"]
                or not re.fullmatch(r"[A-Za-z_$][A-Za-z0-9_$.]*", str(row.get("main_class", "")))
                or not re.fullmatch(r"1\.(?:1[3-9]|2[01])(?:\.\d+)?", str(row.get("api_version", "")))
                or type(row.get("folia_declared")) is not bool):
            raise ValueError(f"Invalid published plugin descriptor pin: {repo}")
        if repo in PAIR_REPOSITORIES | {"wickidcow/SF_InfernalExpansion"} and row["folia_declared"]:
            raise ValueError(f"Addon has no reviewed Folia admission: {repo}")
    return rows


def descriptor(data: bytes, row: dict, published: bool = True) -> None:
    with zipfile.ZipFile(io.BytesIO(data)) as archive:
        names = archive.namelist()
        if len(names) != len(set(names)) or archive.testzip() is not None:
            raise ValueError("Corrupt or ambiguous addon JAR")
        expected = {"name": row["plugin_name"], "version": row["plugin_version"], "main": row["main_class"]}
        if published:
            expected["api-version"] = row["api_version"]
        content = archive.read(row["descriptor"]).decode("utf-8")
        for key, value in expected.items():
            fields = re.findall(rf"(?m)^{re.escape(key)}:\s*['\"]?([^'\"\r\n#]+?)['\"]?\s*(?:#.*)?$", content)
            if fields != [value]:
                raise ValueError(f"Published/source descriptor mismatch for {row['repository']}: {key}")
        if published:
            declarations = re.findall(r"(?mi)^folia-supported:\s*(true|false)\s*(?:#.*)?$", content)
            if len(declarations) > 1 or (declarations == ["true"]) != row["folia_declared"]:
                raise ValueError("Folia declaration differs from the reviewed published descriptor")
        main = archive.read(row["main_class"].replace(".", "/") + ".class")
        if len(main) < 8 or main[:4] != bytes.fromhex("cafebabe"):
            raise ValueError("Published/source addon main class is invalid")
        if published and row["repository"] in {"wickidcow/SF_FluffyMachines", "wickidcow/SF_InfernalExpansion"}:
            if int.from_bytes(main[6:8], "big") != 65:
                raise ValueError("FluffyMachines and InfernalExpansion retain exact Java 21 main bytecode")


def verify_binary(data: bytes, row: dict) -> None:
    if len(data) != row["bytes"] or hashlib.sha256(data).hexdigest() != row["sha256"]:
        raise ValueError(f"Official addon bytes differ from the immutable pin: {row['repository']}")
    descriptor(data, row)
    with tempfile.TemporaryDirectory(prefix="sfl-r158-bytecode-") as temp:
        path = Path(temp) / row["asset"]
        path.write_bytes(data)
        report = inspect_jar(path, 21)
    if report["result"] != "PASS":
        raise ValueError(f"Official addon exceeds Java 21 or uses preview bytecode: {row['repository']}")


def receipt(row: dict) -> dict:
    return {key: row[key] for key in ("tag", "source_commit", "source_tree", "release_id", "asset_id", "sha256", "bytes")} | {
        "url": f"https://github.com/{row['repository']}/releases/download/{row['tag']}/{row['asset']}",
        "verified_download": True,
    }


def read_json(url: str) -> dict:
    headers = {"Accept": "application/vnd.github+json", "User-Agent": "Slimefun-Legacy-r158-provenance"}
    if token := os.getenv("GH_TOKEN", "").strip():
        headers["Authorization"] = f"Bearer {token}"
    request = urllib.request.Request(url, headers=headers)
    for attempt in range(3):
        try:
            with urllib.request.urlopen(request, timeout=45) as response:
                raw = response.read(2_000_001)
            if len(raw) > 2_000_000:
                raise ValueError("Oversized GitHub provenance response")
            return json.loads(raw)
        except urllib.error.HTTPError as exc:
            if exc.code not in (429, 500, 502, 503, 504) or attempt == 2:
                raise
            time.sleep(2 ** attempt)
    raise RuntimeError("GitHub provenance request did not complete")


def verify_remote_metadata(row: dict, get_json=read_json) -> None:
    repo, tag, source = row["repository"], row["tag"], row["source_commit"]
    prefix = f"https://api.github.com/repos/{repo}"
    ref = get_json(f"{prefix}/git/ref/tags/{tag}")
    if ref.get("object") != {"sha": source, "type": "commit", "url": f"{prefix}/git/commits/{source}"}:
        raise ValueError(f"Official tag source changed: {repo}")
    commit = get_json(f"{prefix}/git/commits/{source}")
    if commit.get("sha") != source or commit.get("tree", {}).get("sha") != row["source_tree"]:
        raise ValueError(f"Official source tree changed: {repo}")
    release = get_json(f"{prefix}/releases/tags/{tag}")
    if (release.get("id") != row["release_id"] or release.get("tag_name") != tag
            or release.get("target_commitish") != row["release_target"]
            or release.get("draft") is not False or release.get("prerelease") is not False):
        raise ValueError(f"Official release identity or state changed: {repo}")
    assets = [asset for asset in release.get("assets", []) if asset.get("name") == row["asset"]]
    if len(assets) != 1:
        raise ValueError(f"Official JAR asset is missing or ambiguous: {repo}")
    asset = assets[0]
    if (asset.get("id") != row["asset_id"] or asset.get("size") != row["bytes"]
            or asset.get("digest") != "sha256:" + row["sha256"] or asset.get("state") != "uploaded"
            or asset.get("browser_download_url") != receipt(row)["url"]):
        raise ValueError(f"Official asset identity or digest changed: {repo}")


def download(row: dict) -> bytes:
    verify_remote_metadata(row)
    request = urllib.request.Request(receipt(row)["url"], headers={"User-Agent": "Slimefun-Legacy-r158-provenance"})
    with urllib.request.urlopen(request, timeout=60) as response:
        raw = response.read(row["bytes"] + 1)
    verify_binary(raw, row)
    return raw


def verify_records(manifest: dict, lock: dict, read_jar, require_complete: bool = False) -> None:
    revision = manifest.get("bundle_revision")
    if type(revision) is not int or revision not in REVIEWED_REVISIONS:
        raise ValueError("Official records require a reviewed matching bundle revision")
    matrix = {"schema": 1, "bundle_revision": revision, "pending_addon_updates": manifest.get("pending_addon_updates"),
              "addons": [{"repository": row.get("repository"), "slug": row.get("slug"),
                          "artifact_base": row.get("artifact_base"), "source_commit": row.get("commit")}
                         for row in manifest.get("addons", [])]}
    rows = validate_local(matrix, lock, require_complete)
    if manifest["pending_addon_updates"] and manifest.get("eligible_for_release") is not False:
        raise ValueError("An incomplete addon candidate must remain explicitly release-ineligible")
    if require_complete and manifest.get("eligible_for_release") is False:
        raise ValueError("An explicitly release-ineligible bundle cannot be published")
    by_repo = {row["repository"]: row for row in manifest["addons"]}
    for pin in rows:
        rec = by_repo[pin["repository"]]
        if (rec.get("jar") != pin["jar"] or rec.get("version") != pin["plugin_version"]
                or rec.get("sha256") != pin["sha256"] or rec.get("published_artifact") != receipt(pin)
                or not DIGEST.fullmatch(str(rec.get("source_build_sha256", "")))
                or rec.get("published_api_version") != pin["api_version"]
                or rec.get("folia_declared") is not pin["folia_declared"]
                or "unpublished_pr_preview" in rec):
            raise ValueError(f"Official raw-release receipt or source-build proof is missing: {pin['repository']}")
        if pin["repository"] in {"wickidcow/SF_CrystamaeHistoria", "wickidcow/SF_Galactifun", "wickidcow/SF_InfernalExpansion"}:
            if rec.get("distributable_api") != "1.21.11-R0.1-SNAPSHOT":
                raise ValueError("Previously gated universal addons must retain the baseline distributable API")
        if pin["repository"] in PAIR_REPOSITORIES | {"wickidcow/SF_InfernalExpansion"}:
            if rec.get("secondary_platforms") != []:
                raise ValueError("Unadmitted storage pair/Infernal addon cannot assert secondary-platform support")
        if pin["repository"] == "wickidcow/SF_FluffyMachines":
            if (rec.get("secondary_platforms") != ["Folia", "Leaf"]
                    or not isinstance(rec.get("distributable_api"), str)
                    or not rec["distributable_api"]):
                raise ValueError("FluffyMachines must retain its distributable target and secondary validation targets")
        data = read_jar(pin["jar"])
        verify_binary(data, pin)
        if pin["repository"] in PAIR_REPOSITORIES:
            with zipfile.ZipFile(io.BytesIO(data)) as archive:
                classes = sum(name.endswith(".class") for name in archive.namelist())
            expected_pair = {"repository": pin["repository"], "source": pin["source_commit"],
                             "url": receipt(pin)["url"], "bytes": pin["bytes"], "sha256": pin["sha256"],
                             "plugin": pin["plugin_name"], "version": pin["plugin_version"], "classes": classes}
            if rec.get("storage_pair_receipt") != expected_pair:
                raise ValueError("Independent storage-pair receipt must survive final packaging")


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--remote", action="store_true")
    parser.add_argument("--require-complete", action="store_true")
    args = parser.parse_args()
    try:
        matrix = json.loads(MATRIX.read_text())
        lock = json.loads(lock_path(matrix.get("bundle_revision")).read_text())
        rows = validate_local(matrix, lock, args.require_complete)
        if args.remote:
            for row in rows:
                download(row)
    except (OSError, ValueError, KeyError, TypeError, RuntimeError, zipfile.BadZipFile) as exc:
        print(f"Official addon provenance failed: {exc}", file=sys.stderr)
        return 1
    print(f"r{matrix['bundle_revision']} official source/asset locks verified: {len(rows)} addons")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
