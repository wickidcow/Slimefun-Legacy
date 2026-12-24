"""Verify the experimental 26.4 family against the reviewed launchers and exact addon set."""
import argparse
import hashlib
import json
from pathlib import Path
import re

from paper_26_4_runtime_smoke import load_pin
from prepare_worldedit_runtime import object_json
from verify_runtime_configuration import full_stack_failures

PINS = Path(__file__).resolve().parents[1] / "compatibility/resource-pack-doctor-runtimes.json"
# Full-stack builds are independent of the historical numeric Doctor replay pins.
# Each tuple contains the reviewed build, byte count and launcher SHA-256.
PURPUR = {
    "26.4": ("2667", 58579711, "0a0720b1cb2f372c6f4c9019b390e5eb38fbfa30a222c6e79798ccd571733b03"),
    "26.4.1": ("2668", 58582959, "2c5b990c0524a3d28fc93987fc6880c65f06d44568416aeb71a317497fd3e886"),
}


def paper_pin(path=PINS):
    label = "paper-26.4-64-alpha"
    data = object_json(path.read_bytes(), "server pins")
    rows = [row for row in data["additional_numeric_runtimes"] if row["label"] == label]
    if len(rows) != 1:
        raise ValueError("Missing or ambiguous 26.4 runtime pin")
    row = rows[0]
    sha = row["sha256"]
    url = f"https://fill-data.papermc.io/v1/objects/{sha}/paper-26.4-64.jar"
    if (row["url"] != url or row["java"] != "25" or row["experimental"] is not True
            or not re.fullmatch("[0-9a-f]{64}", sha) or type(row["size"]) is not int or row["size"] <= 0):
        raise ValueError("Unexpected 26.4 server pin")
    return row


def profile(software, minecraft):
    if software == "purpur" and minecraft in PURPUR:
        build, size, sha = PURPUR[minecraft]
        return "Purpur", build, "experimental", {
            "label": f"purpur-{minecraft}-{build}-experimental",
            "url": f"https://api.purpurmc.org/v2/purpur/{minecraft}/{build}/download",
            "size": size, "sha256": sha, "java": "25", "experimental": True,
        }
    if software == "paper" and minecraft == "26.4":
        return "Paper", "64", "alpha", paper_pin()
    if software != "paper" or minecraft != "26.4.1":
        raise ValueError("No reviewed launcher for this runtime")
    row = load_pin(PINS.with_name("paper-26.4.1-build73.json"))
    if (row["minecraft"], row["build"], row["metadata_channel"]) != (minecraft, 73, "ALPHA"):
        raise ValueError("Unexpected Paper 26.4.1 build")
    return "Paper", "73", "alpha", dict(row, size=row["launcher_bytes"])


def digest(path):
    if path.is_symlink() or not path.is_file():
        raise ValueError("Unverified runtime input " + path.name)
    return hashlib.sha256(path.read_bytes()).hexdigest()


def inspect_stack(root, server):
    launcher = root / "server.jar"
    if launcher.stat().st_size != server["size"] or digest(launcher) != server["sha256"]:
        raise ValueError("Launcher digest or size mismatch")
    plugins = root / "plugins"
    manifest = root / "bundle/SF_ADDON_MANIFEST.json"
    records = object_json(manifest.read_bytes(), "addon manifest")["addons"]
    names = {}
    for line in (root / "expected-addons.txt").read_text(encoding="utf-8").splitlines():
        file, name = line.split("\t")
        if not name or name.casefold() in {v.casefold() for v in names.values()} or file in names:
            raise ValueError("Duplicate addon name or file")
        names[file] = name
    if (len(records) != 45 or len(names) != 45 or {r["jar"] for r in records} != set(names)
            or (root / "dependency-gated-addons.txt").read_bytes()):
        raise ValueError("All 45 manifest addons must be required")
    for row in records:
        file = row["jar"]
        if Path(file).name != file or not file.endswith(".jar") or digest(plugins / file) != row["sha256"]:
            raise ValueError("Installed addon differs from manifest")
    core = "Slimefun-Legacy-full-stack.jar"
    provider = "WorldEdit-runtime.jar"
    if {p.name for p in plugins.glob("*.jar")} != set(names) | {core, provider}:
        raise ValueError("Unexpected top-level plugin set")
    return {"server": server, "core_sha256": digest(plugins / core), "provider_sha256": digest(plugins / provider),
            "manifest_sha256": digest(manifest), "addons": names}


def verify_boot(text, software, addons, second, minecraft="26.4"):
    name, build, _, _ = profile(software, minecraft)
    if full_stack_failures(text):
        raise ValueError("Configuration, runtime or shutdown failure")
    lines = re.findall(r"^\[\d\d:\d\d:\d\d INFO\]: (.+)$", text, re.M)
    if lines.count("Stopping server") != 1:
        raise ValueError("Missing or duplicate clean stop")
    live = lines[:lines.index("Stopping server")]
    starts = [line for line in live if line.startswith("[bootstrap] Loading ")]
    if (len(starts) != 1 or not starts[0].startswith(f"[bootstrap] Loading {name} {minecraft}-{build}-")
            or not starts[0].endswith(f"for Minecraft {minecraft}")):
        raise ValueError("Wrong runtime or mixed boot logs")
    if sum(line.startswith("Done (") for line in live) != 1:
        raise ValueError("Missing or duplicate startup")
    required = ["Pending database writes: 0", "Currently failing machines: 0"]
    if second:
        required.append("Previous clean shutdown: Yes")
    for expected in required:
        prefix = expected.split(":", 1)[0] + ":"
        if [line for line in live if line.startswith(prefix)] != [expected]:
            raise ValueError(f"Missing or conflicting Doctor evidence: {expected}")
    for plugin in ["Slimefun", "WorldEdit", *addons]:
        if (sum(f"] Enabling {plugin} v" in line for line in live) != 1
                or any(f"] Disabling {plugin} v" in line for line in live)):
            raise ValueError(f"Missing, duplicate or disabled plugin: {plugin}")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("root", type=Path)
    parser.add_argument("software", choices=("paper", "purpur"))
    parser.add_argument("--minecraft", choices=("26.4", "26.4.1"), default="26.4")
    mode = parser.add_mutually_exclusive_group()
    mode.add_argument("--pin", action="store_true")
    mode.add_argument("--log", type=Path)
    args = parser.parse_args()
    _, build, channel, server = profile(args.software, args.minecraft)
    if args.pin:
        print(build, channel, server["url"], sep="\t")
        return
    inputs = inspect_stack(args.root, server)
    proof = args.root / "stack-inputs.json"
    if args.log is None:
        with proof.open("x", encoding="utf-8") as stream:
            json.dump(inputs, stream, sort_keys=True, indent=2)
        return
    if proof.is_symlink() or object_json(proof.read_bytes(), "initial stack") != inputs:
        raise ValueError("Installed stack changed during test")
    if args.log not in (args.root / "first.normalized.log", args.root / "second.normalized.log"):
        raise ValueError("Expected the corresponding disposable boot log")
    verify_boot(args.log.read_text(encoding="utf-8"), args.software, inputs["addons"].values(),
                args.log.name == "second.normalized.log", args.minecraft)


if __name__ == "__main__":
    main()
