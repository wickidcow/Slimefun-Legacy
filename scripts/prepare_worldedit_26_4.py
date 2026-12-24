#!/usr/bin/env python3
"""Stage and verify only the experimental Minecraft 26.4 WorldEdit CI snapshot."""
import argparse
import io
import json
from pathlib import Path
import re
from urllib.request import HTTPRedirectHandler, Request, build_opener
import zipfile

from prepare_worldedit_runtime import USER_AGENT, object_json, validate_jar

BUILD = "https://ci.enginehub.org/guestAuth/app/rest/builds/id:30836"
FILENAME = "worldedit-bukkit-7.4.7-SNAPSHOT-dist.jar"
ARTIFACT = f"{BUILD}/artifacts/metadata/{FILENAME}"
URL = f"https://ci.enginehub.org/repository/download/bt10/30836:id/{FILENAME}?branch=version/7.4.x&guest=1"
COMMIT = "1eb44536c08f6a6aec23c46882bbf43bff2e025f"
VERSION = "7.4.7-SNAPSHOT+7748-1eb4453"
ADAPTER = "com.sk89q.worldedit.bukkit.adapter.impl.v26_4.PaperweightAdapter"
SIZE = 8_028_890
# Locally calculated from matching TeamCity download and REST content responses.
SHA256 = "a7eed705e087756299b2b61a7ca3825f5f68133a4f5b6a90f51a582297e6b866"
SHA512 = ("8ab6d013da9c781001cd1344e080d0e57c28e876dcbff22dcbc6786393586657"
          "5e6374d1e736d8ff2f0e516021c97a45e3ef623adbe1d6741e9a5f7d2a1b41f3")
JAR, PROOF = "WorldEdit-runtime.jar", "worldedit-runtime.json"


class NoRedirect(HTTPRedirectHandler):
    def redirect_request(self, *args):
        raise ValueError("Unexpected EngineHub redirect")


def fetch(url):
    if url not in (BUILD, ARTIFACT, URL):
        raise ValueError("Unpinned EngineHub URL")
    limit = SIZE if url == URL else 256 * 1024
    headers = {"User-Agent": USER_AGENT, "Accept": "*/*" if url == URL else "application/json"}
    with build_opener(NoRedirect()).open(Request(url, headers=headers), timeout=60) as response:
        data = response.read(limit + 1)
        if response.status != 200 or response.geturl() != url or len(data) > limit:
            raise ValueError("Unexpected EngineHub response")
        return data


def verify_metadata():
    build = object_json(fetch(BUILD), "TeamCity build")
    artifact = object_json(fetch(ARTIFACT), "TeamCity artifact")
    expected = {"id": 30836, "buildTypeId": "bt10", "number": "7748-1eb4453",
                "status": "SUCCESS", "state": "finished", "branchName": "version/7.4.x"}
    if not isinstance(build, dict) or any(build.get(k) != v for k, v in expected.items()):
        raise ValueError("Unexpected WorldEdit build")
    revisions = build["revisions"]["revision"]
    if (build["buildType"]["projectId"] != "WorldEdit" or len(revisions) != 1
            or revisions[0]["version"] != COMMIT or revisions[0]["vcsBranchName"] != "refs/heads/version/7.4.x"):
        raise ValueError("Unexpected WorldEdit source revision")
    if (artifact["name"] != FILENAME or type(artifact["size"]) is not int or artifact["size"] != SIZE
            or artifact["content"]["href"] != f"/guestAuth/app/rest/builds/id:30836/artifacts/content/{FILENAME}"):
        raise ValueError("Unexpected WorldEdit artifact")


def inspect(payload):
    report = validate_jar(payload, {"size": SIZE, "hashes": {"sha512": SHA512}}, 25)
    if report["sha256"] != SHA256 or report["descriptor_version"] != VERSION:
        raise ValueError("Unexpected WorldEdit digest or descriptor")
    with zipfile.ZipFile(io.BytesIO(payload)) as jar:
        if ADAPTER.replace(".", "/") + ".class" not in jar.namelist():
            raise ValueError("Missing WorldEdit 26.4 Bukkit adapter")
    return dict(report, minecraft="26.4", channel="snapshot", enginehub_build=30836,
                build_type="bt10", commit=COMMIT, adapter=ADAPTER, url=URL, metadata=BUILD,
                digest_source="locally calculated", scope="experimental 26.4 dependency only")


def verify_staged(output):
    jar, proof = output / JAR, output / PROOF
    if (output.is_symlink() or any(p.is_symlink() or not p.is_file() for p in (jar, proof))
            or jar.stat().st_size != SIZE or proof.stat().st_size > 8192):
        raise ValueError("Invalid staged WorldEdit files")
    report = inspect(jar.read_bytes())
    if object_json(proof.read_bytes(), "staged provenance") != report:
        raise ValueError("Staged WorldEdit provenance mismatch")
    return report


def stage(output):
    output.mkdir(parents=True, exist_ok=True)
    paths = (output / JAR, output / PROOF)
    if output.is_symlink() or any(p.exists() or p.is_symlink() for p in paths):
        raise ValueError("Refusing to overwrite WorldEdit files")
    verify_metadata()
    payload = fetch(URL)
    report = inspect(payload)
    created = []
    try:
        for path, data in zip(paths, (payload, (json.dumps(report, indent=2) + "\n").encode())):
            with path.open("xb") as stream:
                created.append(path)
                stream.write(data)
        return verify_staged(output)
    except BaseException:
        for path in created:
            path.unlink(missing_ok=True)
        raise


def verify_boot_log(output, log, minecraft="26.4", software="paper"):
    report = verify_staged(output)
    text = log.read_text(encoding="utf-8", errors="replace")
    if len(re.findall(r"^\[\d\d:\d\d:\d\d INFO\]: \[bootstrap\] Loading ", text, re.MULTILINE)) != 1:
        raise ValueError("Expected exactly one server boot")
    running = text.split(" INFO]: Stopping server\n", 1)[0]
    if re.search(r"Error occurred while enabling|NoClassDefFoundError|NoSuchMethodError|"
                 r"AbstractMethodError|IncompatibleClassChangeError|Disabling WorldEdit", running):
        raise ValueError("WorldEdit disabled early or runtime linkage failed")
    # Match ordered console messages, not the startup plugin list or shutdown output.
    messages = re.findall(r"^\[\d\d:\d\d:\d\d INFO\]: (.+)$", running, re.MULTILINE)
    product = {"paper": "Paper", "purpur": "Purpur"}[software]
    version = re.escape(minecraft)
    expected = [
        rf"\[bootstrap\] Loading {product} {version}-\S+ .*for Minecraft {version}",
        re.escape(f"[WorldEdit] Enabling WorldEdit v{VERSION}"),
        re.escape(f"Using {ADAPTER} as the Bukkit adapter"),
        r"\[WorldEditSlimefun\] Enabling WorldEditSlimefun v\S+",
        r"\[WorldEditSlimefun\] WorldEditSlimefun enabled with WorldEdit/FAWE selection support\.",
        r"Done \(.+\)!.*",
    ]
    remaining = iter(messages)
    for pattern in expected:
        if not any(re.fullmatch(pattern, line) for line in remaining):
            raise ValueError(f"Missing or out-of-order WorldEdit boot evidence: {pattern}")
    return report


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--output", type=Path, required=True)
    parser.add_argument("--software", choices=("paper", "purpur"), default="paper")
    parser.add_argument("--minecraft", choices=("26.4", "26.4.1"), default="26.4")
    mode = parser.add_mutually_exclusive_group()
    mode.add_argument("--check-staged", action="store_true")
    mode.add_argument("--verify-log", type=Path)
    args = parser.parse_args()
    try:
        if args.verify_log:
            report = verify_boot_log(args.output, args.verify_log, args.minecraft, args.software)
        elif args.check_staged:
            report = verify_staged(args.output)
        else:
            report = stage(args.output)
    except (ValueError, OSError, KeyError, TypeError, zipfile.BadZipFile) as exc:
        parser.exit(1, f"WorldEdit 26.4 dependency validation failed: {exc}\n")
    print(json.dumps(report, indent=2))


if __name__ == "__main__":
    main()
