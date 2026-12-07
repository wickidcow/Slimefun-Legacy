#!/usr/bin/env python3
"""A bounded replay of the previously qualified official r160 addon bytes on 26.4.

This deliberately excludes WorldEditSlimefun, not its release obligation.
No replacement dependency, mutable latest-release fallback, or new addon build.
"""
import argparse
import hashlib
import io
import json
from pathlib import Path
import re
import zipfile

try:
    from .paper_26_4_runtime_smoke import execute, load_pin, require, sha
    from .download_candidate_bundle import verify_bundle
except ImportError:
    from paper_26_4_runtime_smoke import execute, load_pin, require, sha
    from download_candidate_bundle import verify_bundle


def digest(data):
    return hashlib.sha256(data).hexdigest()


def unpack(archive_path, pin, target):
    require(archive_path.stat().st_size <= 64 * 1024 * 1024, "Oversized artifact")
    require(sha(archive_path) == pin["outer_sha256"], "Outer artifact SHA256 differs")
    with zipfile.ZipFile(archive_path) as archive:
        require(archive.namelist() == [pin["filename"]], "Unexpected artifact contents")
        require(archive.getinfo(pin["filename"]).file_size <= 64 * 1024 * 1024,
                "Oversized artifact member")
        raw = archive.read(pin["filename"])
    require(digest(raw) == pin["sha256"], "Inner artifact SHA256 differs")
    with target.open("xb") as out:
        out.write(raw)
    return target


def descriptor(raw):
    with zipfile.ZipFile(io.BytesIO(raw)) as archive:
        require(archive.testzip() is None, "Addon JAR CRC failure")
        name = next((name for name in ("plugin.yml", "paper-plugin.yml", "paper-plugin.yaml")
                     if name in archive.namelist()), None)
        require(name is not None, "Addon descriptor missing")
        data = archive.read(name).decode("utf-8-sig")
    def field(key):
        matches = re.findall(r"(?mi)^" + key + r":\s*([^\r\n]+)$", data)
        require(len(matches) == 1, "Missing or duplicate descriptor " + key)
        return matches[0].split("#", 1)[0].strip().strip("'\"")
    name, version = field("name"), field("version")
    require(re.fullmatch(r"[A-Za-z][A-Za-z0-9_.-]{0,90}", name) is not None
            and re.fullmatch(r"[0-9A-Za-z][0-9A-Za-z_.+-]{0,90}", version) is not None,
            "Unsafe addon descriptor identity")
    return name, version


def select_addons(bundle, matrix, pin):
    manifest = verify_bundle(bundle, matrix, pin["core_source_commit"])
    require(manifest.get("bundle_revision") == pin["bundle_revision"]
            and len(manifest["addons"]) == 45, "Expected exact 45-addon revision")
    addons, excluded, names = [], [], {"slimefun"}
    with zipfile.ZipFile(bundle) as archive:
        for row in manifest["addons"]:
            jar = row["jar"]
            require("/" not in jar and "\\" not in jar and jar != "Slimefun.jar",
                    "Unsafe addon filename")
            require(0 < archive.getinfo(jar).file_size <= 64 * 1024 * 1024,
                    "Invalid addon JAR size")
            raw = archive.read(jar)
            require(digest(raw) == row["sha256"], "Addon SHA256 differs")
            name, version = descriptor(raw)
            require(name.casefold() not in names, "Duplicate plugin identity")
            names.add(name.casefold())
            identity = {"jar": jar, "repository": row["repository"], "name": name,
                        "version": version, "sha256": row["sha256"], "commit": row["commit"]}
            if row["repository"] == pin["excluded_repository"]:
                require(name == "WorldEditSlimefun", "Wrong explicitly excluded addon")
                excluded.append(identity)
            else:
                addons.append({**identity, "bytes": raw})
    require(len(addons) == 44 and len(excluded) == 1, "Unexpected cohort cardinality")
    return addons, excluded


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    for name in ("pin", "runtime-pin", "launcher", "core-artifact", "bundle-artifact",
                 "matrix", "work-dir", "inputs-dir"):
        parser.add_argument("--" + name, type=Path, required=True)
    args = parser.parse_args()
    pin = json.loads(args.pin.read_text())
    require(pin["schema"] == 1 and pin["scope"] == "experimental-44-addon-cohort"
            and pin["excluded_repository"] == "wickidcow/WorldEditSlimefun",
            "Unexpected cohort lock")
    args.inputs_dir.mkdir(parents=True, exist_ok=False)
    core = unpack(args.core_artifact, pin["core"], args.inputs_dir / "core.jar")
    bundle = unpack(args.bundle_artifact, pin["bundle"], args.inputs_dir / "bundle.zip")
    with zipfile.ZipFile(core) as jar:
        metadata = jar.read("git.properties").decode()
    require("git.source.commit=" + pin["core_source_commit"] in metadata.splitlines(),
            "Wrong core artifact source")
    addons, excluded = select_addons(bundle, json.loads(args.matrix.read_text()), pin)
    cohort = {"lock": pin, "selected": [{k: v for k, v in a.items() if k != "bytes"} for a in addons],
              "excluded": excluded, "full_45_qualified": False}
    execute(load_pin(args.runtime_pin), args.launcher.resolve(), core.resolve(),
            args.work_dir.resolve(), "java", addons=addons, cohort=cohort)


if __name__ == "__main__":
    main()
