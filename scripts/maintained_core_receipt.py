#!/usr/bin/env python3
"""Bind the maintained-addon compile candidate to the actual checkout and bytes."""
import argparse
import hashlib
import json
import re
import zipfile
from pathlib import Path

RECEIPT = "core-receipt.json"


def candidate(directory):
    jars = sorted(p for p in directory.glob("Slimefun-*.jar")
                  if not p.name.endswith(("-sources.jar", "-javadoc.jar")))
    if len(jars) != 1 or jars[0].is_symlink() or not jars[0].is_file():
        raise ValueError("Expected exactly one regular Slimefun candidate JAR")
    return jars[0]


def describe(directory, source, api):
    if re.fullmatch(r"[0-9a-f]{40}", source) is None or not api or api != api.strip():
        raise ValueError("Invalid expected core source or Paper API")
    jar = candidate(directory)
    with zipfile.ZipFile(jar) as archive:
        entries = [i for i in archive.infolist() if i.filename == "git.properties"]
        if len(entries) != 1 or entries[0].file_size > 16384:
            raise ValueError("Expected one bounded git.properties in candidate")
        properties = archive.read(entries[0]).decode("utf-8")
        for key in ("git.source.commit", "git.commit.id"):
            values = re.findall(r"^\s*" + re.escape(key) + r"\s*[=:]\s*(\S+)\s*$",
                                properties, re.MULTILINE)
            if values != [source]:
                raise ValueError(f"Candidate {key} does not uniquely match checkout")
    with jar.open("rb") as stream:
        digest = hashlib.file_digest(stream, "sha256").hexdigest()
    return {"schema": 1, "source_commit": source, "paper_api_version": api,
            "jar": jar.name, "size": jar.stat().st_size, "sha256": digest}


def stage(directory, source, api):
    receipt = describe(directory, source, api)
    with (directory / RECEIPT).open("x", encoding="utf-8") as stream:
        json.dump(receipt, stream, indent=2, sort_keys=True)
        stream.write("\n")
    return directory / receipt["jar"]


def unique_object(pairs):
    result = {}
    for key, value in pairs:
        if key in result:
            raise ValueError(f"Duplicate receipt key: {key}")
        result[key] = value
    return result


def verify(directory, source, api):
    path = directory / RECEIPT
    if path.is_symlink() or not path.is_file() or path.stat().st_size > 4096:
        raise ValueError("Missing or invalid core receipt")
    receipt = json.loads(path.read_text(encoding="utf-8"), object_pairs_hook=unique_object)
    expected = describe(directory, source, api)
    # Comparing canonical JSON also rejects Boolean values masquerading as integers.
    if json.dumps(receipt, sort_keys=True) != json.dumps(expected, sort_keys=True):
        raise ValueError("Core artifact does not match exact source/API/byte receipt")
    if {p.name for p in directory.iterdir()} != {RECEIPT, expected["jar"]}:
        raise ValueError("Unexpected file in downloaded core artifact")
    return directory / expected["jar"]


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("operation", choices=("stage", "verify"))
    parser.add_argument("directory", type=Path)
    parser.add_argument("source")
    parser.add_argument("api")
    args = parser.parse_args()
    try:
        action = stage if args.operation == "stage" else verify
        print(action(args.directory, args.source, args.api))
    except (OSError, ValueError, zipfile.BadZipFile) as exc:
        parser.exit(1, f"Core candidate receipt failed: {exc}\n")


if __name__ == "__main__":
    main()
