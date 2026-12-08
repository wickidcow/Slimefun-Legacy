#!/usr/bin/env python3
"""Resolve a final-Minecraft-26.4 diagnostic pair from official Paper metadata.

Never substitute an RC, another Minecraft version, or an unpinned launcher.
An ALPHA/BETA Paper build remains experimental even on final Minecraft 26.4.
"""
import argparse
import json
from pathlib import Path
import re
import xml.etree.ElementTree as ET

VERSION = "26.4"
CHANNELS = {"ALPHA", "BETA", "STABLE"}


def require(ok, message):
    if not ok:
        raise ValueError(message)


def unique_json(raw):
    def pairs(entries):
        result = {}
        for key, value in entries:
            require(key not in result, "Duplicate metadata key: " + key)
            result[key] = value
        return result
    return json.loads(raw, object_pairs_hook=pairs)


def resolve(builds, maven_xml):
    require(isinstance(builds, list) and bool(builds), "No final 26.4 build metadata")
    seen = set()
    for row in builds:
        require(isinstance(row, dict), "Invalid build record")
        number = row.get("id")
        require(type(number) is int and number > 0 and number not in seen, "Invalid or duplicate build ID")
        seen.add(number)
        require(row.get("channel") in CHANNELS, "Unrecognized Paper channel")
    stable = [row for row in builds if row["channel"] == "STABLE"]
    selected = max(stable or builds, key=lambda row: row["id"])
    number, channel = selected["id"], selected["channel"]
    asset = selected.get("downloads", {}).get("server:default", {})
    digest = asset.get("checksums", {}).get("sha256")
    size = asset.get("size")
    name = f"paper-{VERSION}-{number}.jar"
    require(isinstance(digest, str) and re.fullmatch(r"[0-9a-f]{64}", digest), "Missing launcher SHA-256")
    require(type(size) is int and size > 0, "Invalid launcher size")
    url = f"https://fill-data.papermc.io/v1/objects/{digest}/{name}"
    require(asset.get("name") == name and asset.get("url") == url, "Wrong Minecraft version or launcher URL")
    root = ET.fromstring(maven_xml)
    versions = [node.text.strip() for node in root.findall("./versioning/versions/version") if node.text]
    base = f"{VERSION}.build.{number}"
    allowed = {base, base + "-stable"} if channel == "STABLE" else {base + "-" + channel.lower()}
    matches = set(versions) & allowed
    require(len(matches) == 1, "No unambiguous API coordinate for the exact selected final 26.4 build")
    return {
        "schema": 1, "software": "Paper", "minecraft": VERSION, "build": number,
        "channel": "stable" if channel == "STABLE" else "experimental", "java": 25,
        "metadata_channel": channel, "url": url, "sha256": digest, "launcher_bytes": size,
        "api_coordinate": matches.pop(), "scope": "FINAL_MINECRAFT_CORE_DIAGNOSTIC_ONLY",
    }


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--builds", type=Path, required=True)
    parser.add_argument("--maven", type=Path, required=True)
    parser.add_argument("--pin", type=Path, required=True)
    args = parser.parse_args()
    pin = resolve(unique_json(args.builds.read_bytes()), args.maven.read_bytes())
    with args.pin.open("x", encoding="utf-8") as output:
        json.dump(pin, output, indent=2)
        output.write("\n")


if __name__ == "__main__":
    main()
