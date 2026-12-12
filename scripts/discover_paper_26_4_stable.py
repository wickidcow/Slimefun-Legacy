#!/usr/bin/env python3
"""Compare local Paper Fill and Maven snapshots for stable 26.4. Never update pins or run a JAR."""
from __future__ import annotations

import argparse
import hashlib
import json
from pathlib import Path
import re
import sys
import xml.etree.ElementTree as ET
import zipfile

if __package__:
    from .verify_paper_26_4_final_pin import require, unique_json
else:
    from verify_paper_26_4_final_pin import require, unique_json

VERSION = "26.4"
STABLE_API = re.compile(r"26\.4\.build\.([1-9][0-9]*)-stable")
SCOPE = "PAPER_26_4_DISCOVERY_ONLY"


def read_snapshot(path):
    require(path.is_file() and not path.is_symlink(), "Expected a regular metadata file")
    with path.open("rb") as stream:
        raw = stream.read(4 * 1024 * 1024 + 1)
    require(0 < len(raw) <= 4 * 1024 * 1024, "Empty or oversized metadata")
    return raw


def newest_stable_api(raw):
    xml = raw.decode("utf-8")
    require("<!DOCTYPE" not in xml and "<!ENTITY" not in xml, "Unexpected Maven declaration")
    root = ET.fromstring(xml)
    require(root.tag == "metadata"
            and [e.text for e in root.findall("groupId")] == ["io.papermc.paper"]
            and [e.text for e in root.findall("artifactId")] == ["paper-api"]
            and len(root.findall("versioning")) == len(root.findall("versioning/versions")) == 1,
            "Expected unambiguous Paper API Maven metadata")
    versions = root.findall("versioning/versions/version")
    require(versions and all(not len(e) and (e.text or "").strip() for e in versions),
            "Invalid Maven versions")
    builds = [int(m[1]) for e in versions if (m := STABLE_API.fullmatch(e.text.strip()))]
    require(len(builds) == len(set(builds)), "Duplicate stable 26.4 API coordinate")
    return max(builds, default=None)


def stable_server(raw):
    rows = unique_json(raw)
    require(isinstance(rows, list) and 0 < len(rows) <= 4096, "Expected Paper 26.4 Fill build list")
    seen = set()
    stable = []
    for row in rows:
        require(isinstance(row, dict) and type(row.get("id")) is int and row["id"] > 0
                and row.get("channel") in ("ALPHA", "BETA", "STABLE"), "Invalid Fill build or channel")
        build = row["id"]
        require(build not in seen, "Duplicate Fill build ID")
        seen.add(build)
        downloads = row.get("downloads")
        asset = downloads.get("server:default") if isinstance(downloads, dict) else None
        name = f"paper-{VERSION}-{build}.jar"
        require(isinstance(asset, dict) and asset.get("name") == name, "Wrong Paper 26.4 launcher identity")
        if row["channel"] == "STABLE":
            stable.append(row)
    if not stable:
        return None
    row = max(stable, key=lambda item: item["id"])
    asset = row["downloads"]["server:default"]
    checksums = asset.get("checksums")
    sha = checksums.get("sha256") if isinstance(checksums, dict) else None
    size = asset.get("size")
    require(isinstance(sha, str) and re.fullmatch(r"[0-9a-f]{64}", sha)
            and type(size) is int and 0 < size <= 512 * 1024 * 1024
            and asset.get("url") == f"https://fill-data.papermc.io/v1/objects/{sha}/{asset['name']}",
            "Invalid stable launcher checksum, size or URL")
    return {"build": row["id"], "sha256": sha, "launcher_bytes": size, "url": asset["url"]}


def check_launcher(path, server):
    require(path.is_file() and not path.is_symlink() and path.stat().st_size == server["launcher_bytes"],
            "Launcher size or file type differs")
    with path.open("rb") as stream:
        require(hashlib.file_digest(stream, "sha256").hexdigest() == server["sha256"], "Launcher checksum differs")
        with zipfile.ZipFile(stream) as archive:
            names = archive.namelist()
            require(len(names) == len(set(names)) and "version.json" in names
                    and archive.getinfo("version.json").file_size <= 1024 * 1024
                    and archive.testzip() is None, "Invalid or ambiguous launcher archive")
            version = unique_json(archive.read("version.json"))
            require(isinstance(version, dict) and version.get("id") == version.get("name") == VERSION
                    and version.get("java_version") == 25 and version.get("stable") is True,
                    "Expected final Minecraft 26.4 and Java 25")


def discover(builds, maven, launcher=None):
    server = stable_server(builds)
    latest = newest_stable_api(maven)
    result = {
        "scope": SCOPE,
        "build_metadata_sha256": hashlib.sha256(builds).hexdigest(),
        "api_metadata_sha256": hashlib.sha256(maven).hexdigest(),
        "highest_stable_fill_build": server["build"] if server else None,
        "highest_stable_api_build": latest,
    }
    if not server or latest != server["build"]:
        require(launcher is None, "Cannot verify a launcher until both stable metadata sources agree")
        result["status"] = "NO_STABLE_BUILD" if not server and latest is None else "AWAITING_MATCH"
        return result
    result["status"] = "METADATA_MATCH"
    if launcher is not None:
        check_launcher(launcher, server)
        result["status"] = "LAUNCHER_MATCH"
    result["candidate"] = dict(server, api_coordinate=f"{VERSION}.build.{latest}-stable")
    return result


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--builds", type=Path, required=True)
    parser.add_argument("--maven", type=Path, required=True)
    parser.add_argument("--launcher", type=Path)
    args = parser.parse_args()
    try:
        result = discover(read_snapshot(args.builds), read_snapshot(args.maven), args.launcher)
    except (ValueError, OSError, ET.ParseError, zipfile.BadZipFile, RuntimeError) as exc:
        print(f"Invalid Paper discovery inputs: {exc}", file=sys.stderr)
        return 1
    print(json.dumps(result, indent=2))
    return 0 if "candidate" in result else 2


if __name__ == "__main__":
    raise SystemExit(main())
