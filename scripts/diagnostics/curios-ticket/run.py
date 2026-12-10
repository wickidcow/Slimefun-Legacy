#!/usr/bin/env python3
"""One empty, disposable Paper-family server. No connected-player or Folia coverage."""
import argparse
import hashlib
import json
import os
from pathlib import Path
import re
import shutil
import subprocess
import time
import zipfile

PINS = {
    "paper-26.3-273": ("2279e4e07120679c8847eee24565b37494b8189b7fd9f33767a3757f2f041364",
                       55322066, "main@f9a9898", "stable"),
    "paper-26.4-58": ("395dd5752a5f327f63ad8581fe16ba7145395342a226dccaa4c1a6c8206aab26",
                      55541254, "main@7996df6", "alpha"),
    "purpur-26.4-2663": ("f5eb2580139bdf37a5060e3d21e57261156d12bc67b591578117dbb2cd8015f6",
                         58414833, "HEAD@5b02f8e", "experimental"),
}
PREFIX = "[SharedTicketProbe] SHARED_TICKET "
LAST = "beacon-first/released native=0 stabilizer=0 beacon=0"
FAIL = re.compile(r"\[[^\]\r\n]*(?:ERROR|SEVERE|FATAL)\]|Accessing poi chunk off-main|watchdog|"
                  r"thread failed (?:main thread|region) check|SHARED_TICKET_FAIL|"
                  r"Curios chunk ticket already absent|could not release (?:Chunk Stabilizer|Beacon)|"
                  r"NoClassDefFoundError|NoSuchMethodError|Unsupported Minecraft Version", re.I)


def require(ok, reason):
    if not ok:
        raise RuntimeError(reason)


def sha(path):
    with path.open("rb") as source:
        return hashlib.file_digest(source, "sha256").hexdigest()


def audit(log, runtime, exit_code):
    require(exit_code == 0 and not FAIL.search(log), "Failed process or runtime fault in completed console")
    software, version, build = runtime.split("-")
    _, _, revision, channel = PINS[runtime]
    banners = re.findall(r"(?m)This server is running (.+?) version (.+?) \(Implementing API version (.+?)\)$", log)
    require(len(banners) == 1, "Missing or duplicate server banner")
    name, desc, api = banners[0]
    require(name == software.title() and desc.startswith(f"{version}-{build}-{revision} (")
            and api == f"{version}.build.{build}-{channel}"
            and log.count(f"[bootstrap] Loading {name} {desc} for Minecraft {version}") == 1,
            "Wrong server software, revision or API")
    require(re.findall(r"Starting Minecraft server on ([^\r\n]+)", log) == ["127.0.0.1:0"], "Unexpected bind")
    expected = ["initial native=0 stabilizer=0 beacon=0"]
    for order, s, b in (("stabilizer-first", 0, 1), ("beacon-first", 1, 0)):
        for step, native, stabilizer, beacon in (("reserve", 1, 1, 0), ("shared", 1, 1, 1),
                                                  ("one-left", 1, s, b), ("held", 1, s, b),
                                                  ("released", 0, 0, 0)):
            expected.append(f"{order}/{step} native={native} stabilizer={stabilizer} beacon={beacon}")
    expected.append("shutdown native=0 stabilizer=0 beacon=0")
    events = re.findall(r"(?m)^\[[^\]\r\n]+ INFO\]: " + re.escape(PREFIX) + r"([^\r\n]+)$", log)
    require(events == expected and log.count(PREFIX) == len(events), "Incomplete or inconsistent ticket history")
    markers = ["[Slimefun] Enabling Slimefun v", "Resonance Beacon chunk-loading policy: ALWAYS.",
               "Done (", PREFIX + events[0], PREFIX + LAST, "Stopping server",
               PREFIX + events[-1], "[Slimefun] Disabling Slimefun v", "All RegionFile I/O tasks to complete"]
    require(all(log.count(m) == 1 for m in markers), "Missing or repeated lifecycle marker")
    indices = [log.index(m) for m in markers]
    require(indices == sorted(indices), "Incorrect lifecycle order")
    return events


def stage(root, core, jdk):
    plugin = root / "plugins/Slimefun"
    plugin.mkdir(parents=True)
    with zipfile.ZipFile(core) as jar:
        require("io/github/thebusybiscuit/slimefun4/implementation/items/curios/CuriosChunkTicket.class"
                in jar.namelist(), "Missing production CuriosChunkTicket")
        cfg = jar.read("configSFLAddons.yml").decode()
    for key, old, new in (("enabled", "false", "true"), ("    chunk-loading-mode", "ONLINE", "ALWAYS")):
        cfg, count = re.subn(rf"(?m)^{key}: {old}[ \t]*$", f"{key}: {new}", cfg)
        require(count == 1, "Unexpected bundled Curios configuration")
    (plugin / "configSFLAddons.yml").write_text(cfg)
    (plugin / "config.yml").write_text("options:\n  auto-update: false\n")
    (root / "eula.txt").write_text("eula=true\n")
    (root / "server.properties").write_text(
        "server-ip=127.0.0.1\nserver-port=0\nonline-mode=false\nlevel-name=curios-proof\n"
        "pause-when-empty-seconds=-1\nview-distance=2\nsimulation-distance=2\nenable-rcon=false\n"
        "enable-query=false\nmax-players=1\ngenerate-structures=false\nlevel-type=minecraft:flat\n"
        'generator-settings={"biome":"minecraft:plains","layers":[{"block":"minecraft:bedrock","height":1}]}\n')
    with (root / "bootstrap.log").open("w") as out:
        subprocess.run([jdk / "java", "-jar", "server.jar", "--version"], cwd=root,
                       stdout=out, stderr=subprocess.STDOUT, check=True, timeout=300)
    classes = root / "classes"
    classes.mkdir()
    cp = os.pathsep.join(map(str, [core, *sorted((root / "libraries").rglob("*.jar"))]))
    subprocess.run([jdk / "javac", "-proc:none", "--release", "21", "-cp", cp, "-d", classes,
                    Path(__file__).with_name("SharedTicketProbe.java").resolve()], timeout=90, check=True)
    with zipfile.ZipFile(root / "plugins/SharedTicketProbe.jar", "x") as jar:
        for path in classes.rglob("*.class"):
            jar.write(path, path.relative_to(classes))
        jar.writestr("plugin.yml", "name: SharedTicketProbe\nversion: '1.0'\napi-version: '1.21.11'\n"
                     "main: audit.SharedTicketProbe\ndepend: [Slimefun]\n")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    for arg in ("core", "launcher", "java-home", "work-dir"):
        parser.add_argument("--" + arg, type=Path, required=True)
    parser.add_argument("--core-sha256", required=True)
    args = parser.parse_args()
    digest = sha(args.launcher)
    runtime = next((name for name, pin in PINS.items() if pin[:2] == (digest, args.launcher.stat().st_size)), None)
    require(runtime and sha(args.core) == args.core_sha256, "Unpinned core or server")
    root = args.work_dir.absolute()
    root.mkdir(parents=True, exist_ok=False)
    (root / "plugins").mkdir()
    jdk = args.java_home.resolve() / "bin"
    server = root / "server.jar"
    core = root / "plugins/Slimefun.jar"
    shutil.copyfile(args.launcher, server)
    shutil.copyfile(args.core, core)
    require((sha(server), sha(core)) == (digest, args.core_sha256), "Changed staged inputs")
    stage(root, core, jdk)
    console = root / "console.log"
    with console.open("w") as out:
        proc = subprocess.Popen([jdk / "java", "-Xms512M", "-Xmx2G", "-Dterminal.jline=false",
                                 "-Dterminal.ansi=false", "-jar", "server.jar", "--nogui"],
                                cwd=root, stdin=subprocess.PIPE, stdout=out, stderr=subprocess.STDOUT, text=True)
        try:
            deadline = time.monotonic() + 300
            while proc.poll() is None and time.monotonic() < deadline:
                log = console.read_text(errors="replace")
                if PREFIX + LAST in log or FAIL.search(log):
                    break
                time.sleep(0.5)
            require(proc.poll() is None and time.monotonic() < deadline, "Early exit or timeout")
        finally:
            if proc.poll() is None:
                try:
                    proc.stdin.write("stop\n")
                    proc.stdin.flush()
                    proc.wait(timeout=90)
                except (BrokenPipeError, subprocess.TimeoutExpired):
                    proc.kill()
                    proc.wait(timeout=20)
                    raise
            proc.stdin.close()
    events = audit(console.read_text(errors="replace"), runtime, proc.returncode)
    require((sha(server), sha(core)) == (digest, args.core_sha256), "Runtime input changed")
    evidence = {"status": "PASS", "runtime": runtime, "server_sha256": digest, "core_sha256": args.core_sha256,
                "scope": "Synthetic reservation, real Slimefun ticket, manager, release and clean shutdown. No players.",
                "console_sha256": sha(console), "events": events}
    (root / "evidence.json").write_text(json.dumps(evidence, indent=2) + "\n")
    print(json.dumps(evidence, indent=2))


if __name__ == "__main__":
    main()
