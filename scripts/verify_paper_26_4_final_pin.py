#!/usr/bin/env python3
"""Verify exact final Minecraft 26.4 experimental inputs, without RC fallback."""
import argparse
import hashlib
import json
from pathlib import Path
import re
import xml.etree.ElementTree as ET
import zipfile

TARGET = "26.4"
SCOPE = "FINAL_MINECRAFT_EXPERIMENTAL_CORE_ONLY"


def require(ok, message):
    if not ok:
        raise ValueError(message)


def unique_json(raw):
    def pairs(entries):
        result = {}
        for key, value in entries:
            require(key not in result, "Duplicate JSON key: " + key)
            result[key] = value
        return result
    return json.loads(raw, object_pairs_hook=pairs)


def verify_pin(pin):
    require(pin.get("schema") == 1 and pin.get("software") == "Paper"
            and pin.get("minecraft") == TARGET and pin.get("channel") == "experimental"
            and pin.get("metadata_channel") in ("ALPHA", "BETA")
            and pin.get("java") == 25 and pin.get("scope") == SCOPE,
            "Wrong final Minecraft diagnostic scope")
    build, digest, size = pin.get("build"), pin.get("sha256"), pin.get("launcher_bytes")
    require(type(build) is int and build > 0 and isinstance(digest, str)
            and re.fullmatch(r"[0-9a-f]{64}", digest) is not None
            and type(size) is int and 0 < size <= 512 * 1024 * 1024, "Invalid launcher identity")
    name = f"paper-{TARGET}-{build}.jar"
    require(pin.get("url") == f"https://fill-data.papermc.io/v1/objects/{digest}/{name}",
            "Launcher URL differs from pin")
    require(pin.get("api_coordinate") == f"{TARGET}.build.{build}-{pin['metadata_channel'].lower()}",
            "API must match exact final-version build and channel")
    return name


def verify_metadata(pin, builds, maven_xml):
    name = verify_pin(pin)
    require(isinstance(builds, list) and 0 < len(builds) <= 4096
            and all(isinstance(row, dict) and type(row.get("id")) is int for row in builds),
            "Invalid Paper build metadata")
    matching = [row for row in builds if row["id"] == pin["build"]]
    require(len(matching) == 1, "Missing or ambiguous exact Paper build")
    row = matching[0]
    asset = row.get("downloads", {}).get("server:default", {})
    require(row.get("channel") == pin["metadata_channel"] and asset.get("name") == name
            and asset.get("url") == pin["url"] and asset.get("checksums", {}).get("sha256") == pin["sha256"]
            and type(asset.get("size")) is int and asset["size"] == pin["launcher_bytes"],
            "Official launcher metadata differs from pin")
    root = ET.fromstring(maven_xml)
    versions = [node.text.strip() for node in root.findall("./versioning/versions/version") if node.text]
    require(versions.count(pin["api_coordinate"]) == 1, "Exact final-version API coordinate unavailable or ambiguous")


def verify_launcher(pin, path):
    verify_pin(pin)
    require(path.is_file() and not path.is_symlink() and path.stat().st_size == pin["launcher_bytes"],
            "Wrong launcher file or size")
    with path.open("rb") as stream:
        require(hashlib.file_digest(stream, "sha256").hexdigest() == pin["sha256"], "Wrong launcher SHA-256")
    with zipfile.ZipFile(path) as archive:
        names = archive.namelist()
        require(len(names) == len(set(names)) and archive.testzip() is None, "Invalid launcher ZIP")
        version = unique_json(archive.read("version.json"))
        require(version.get("id") == TARGET and version.get("name") == TARGET
                and version.get("java_version") == 25 and version.get("stable") is True,
                "Launcher does not contain final Minecraft 26.4 metadata")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    for name in ("pin", "builds", "maven", "launcher"):
        parser.add_argument("--" + name, required=True, type=Path)
    args = parser.parse_args()
    require(args.builds.stat().st_size <= 4 * 1024 * 1024
            and args.maven.stat().st_size <= 4 * 1024 * 1024, "Oversize metadata")
    raw_builds, raw_maven = args.builds.read_bytes(), args.maven.read_bytes()
    pin = unique_json(args.pin.read_bytes())
    verify_metadata(pin, unique_json(raw_builds), raw_maven)
    verify_launcher(pin, args.launcher)
    print(json.dumps({"pin": pin, "build_metadata_sha256": hashlib.sha256(raw_builds).hexdigest(),
                      "api_metadata_sha256": hashlib.sha256(raw_maven).hexdigest(),
                      "result": "INPUTS_VERIFIED", "scope": SCOPE}, indent=2))


if __name__ == "__main__":
    main()
