"""Use the unchanged BeaconTicketProbe + four original modes in disposable pinned servers."""
import hashlib
import json
import os
from pathlib import Path
import re
import shutil
import subprocess
import sys
import zipfile

import run_probe as policy

PINS = {
    "paper-26.3-273": ("main@f9a9898", "stable"),
    "paper-26.4-58": ("main@7996df6", "alpha"),
    "purpur-26.4-2663": ("HEAD@5b02f8e", "experimental"),
    "folia-26.3-30": ("ver/26.3.x@4e39ccd", "stable"),
}


def require(ok, reason):
    if not ok:
        raise RuntimeError(reason)


def sha(p):
    return hashlib.sha256(p.read_bytes()).hexdigest()


def verify(text, runtime, phase):
    software, version, build = runtime.split("-")
    revision, channel = PINS[runtime]
    require(text.count(f"This server is running {software.title()} version {version}-{build}-{revision} (") == 1
            and text.count(f"(Implementing API version {version}.build.{build}-{channel})") == 1,
            "wrong server identity")
    require(not re.search(r"\[[^\]\r\n]*(?:ERROR|SEVERE|FATAL)\]|Accessing poi chunk off-main|watchdog|"
                          r"thread failed (?:main thread|region) check|BEACON_NATIVE_CHUNK_POLICY_FAIL|"
                          r"ticket already absent|could not (?:acquire|release) Resonance Beacon|"
                          r"could not load Resonance Beacon chunk", text, re.I), "runtime error")
    folia = software == "folia"
    expected = phase.startswith("ALWAYS") and not folia
    receipt = (f"{policy.PASS} {phase} ticket={str(expected).lower()} mode=SINGLE owner=preserved "
               f"players=0 forceLoaded=false regionized={str(folia).lower()}")
    seq = ["Starting Minecraft server on 127.0.0.1:0", "Enabling Slimefun v4.1.83", "Done (", receipt,
           "Stopping server", "Disabling Slimefun v4.1.83", "All RegionFile I/O tasks to complete"]
    require(text.count(policy.PASS) == 1 and all(text.count(s) == 1 for s in seq), "missing or duplicate marker")
    positions = [text.index(s) for s in seq]
    require(sorted(positions) == positions, "wrong marker order")
    return receipt


def main(runtime, root):
    root.mkdir(exist_ok=False)
    legacy = root / "plugins/Slimefun-Legacy.jar"
    legacy.parent.mkdir()
    server = root / "paper.jar"
    shutil.copyfile("candidate/server.jar", server)
    shutil.copyfile("candidate/Slimefun.jar", legacy)
    inputs = (sha(server), sha(legacy))
    require(inputs == (os.environ["DIGEST"], os.environ["CORE"]), "bad inputs")
    with (root / "bootstrap.log").open("x") as out:
        subprocess.run(["java", "-jar", "paper.jar", "--version"], cwd=root, stdout=out,
                       stderr=subprocess.STDOUT, check=True, timeout=300)
    deps = sorted((root / "libraries").rglob("*.jar"))
    policy.compile_probe(root, legacy, deps[0], os.pathsep.join(map(str, deps[1:])), runtime.split("-")[0])
    (root / "eula.txt").write_text("eula=true\n")
    (root / "server.properties").write_text(
        "server-ip=127.0.0.1\nserver-port=0\nonline-mode=false\nmax-players=2\n"
        "level-name=beacon-native-world\nspawn-protection=0\n"
        "view-distance=2\nsimulation-distance=2\npause-when-empty-seconds=-1\n"
        "enable-rcon=false\nenable-query=false\n")
    # The separate ordinary terrain run still owns generation and shutdown validation.
    # Isolate persistence here while retaining the independent force-loaded chunk.
    generator = {"biome": "minecraft:plains", "lakes": False, "features": False, "layers": [
        {"block": "minecraft:bedrock", "height": 1},
        {"block": "minecraft:dirt", "height": 2},
        {"block": "minecraft:grass_block", "height": 1}]}
    with (root / "server.properties").open("a") as properties:
        properties.write("level-type=minecraft:flat\ngenerate-structures=false\ngenerator-settings="
                         + json.dumps(generator, separators=(",", ":")) + "\n")
    metrics = root / "plugins/bStats"
    metrics.mkdir()
    (metrics / "config.yml").write_text("enabled: false\n")
    config = root / "plugins/Slimefun/configSFLAddons.yml"
    config.parent.mkdir()
    with zipfile.ZipFile(legacy) as jar:
        cfg = jar.read(config.name).decode()
    cfg, n = re.subn(r"(?m)^enabled: false[ \t]*$", "enabled: true", cfg)
    require(n == 1, "expected default disabled")
    config.write_text(cfg)
    rows = {}
    for phase in policy.PHASES:
        policy.set_mode(config, "ALWAYS" if phase.startswith("ALWAYS") else phase)
        (root / "beacon-policy-phase.txt").write_text(phase)
        policy.run_phase(root, phase)
        log = root / (phase.lower() + ".log")
        require(inputs == (sha(server), sha(legacy)), "modified input")
        rows[phase] = dict(receipt=verify(log.read_text(), runtime, phase), log_sha256=sha(log))
        (root / "evidence.json").write_text(json.dumps(dict(runtime=runtime, inputs=inputs, phases=rows), indent=2))


if __name__ == "__main__":
    main(sys.argv[1], Path(sys.argv[2]).resolve())
