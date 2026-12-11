#!/usr/bin/env python3
"""Run real Slimefun Legacy Beacon Plus policy tests in disposable Paper worlds.

ALWAYS_FIRST creates a real BlockStorage beacon and selects SINGLE.
The same world is restarted as ONLINE (zero players), OFF, ALWAYS_RESTART.
Each JVM must report an exact native Paper chunk-ticket and saved-owner result.
"""
from __future__ import annotations

import argparse
import json
import os
from pathlib import Path
import re
import shutil
import subprocess
import sys
import time
import urllib.request
import zipfile

PHASES = ("ALWAYS_FIRST", "ONLINE", "OFF", "ALWAYS_RESTART")
PASS = "BEACON_NATIVE_CHUNK_POLICY_PASS"
PLUGIN_YML = """name: BeaconTicketProbe
version: '1.0'
main: audit.BeaconTicketProbe
api-version: '1.21.11'
depend: [Slimefun]
"""


def download_server(mc: str, dest: Path, software: str) -> str:
    headers = {"User-Agent": "Slimefun-Legacy-Native-Beacon-CI/1.0"}
    url = f"https://fill.papermc.io/v3/projects/{software}/versions/{mc}/builds"
    with urllib.request.urlopen(urllib.request.Request(url, headers=headers), timeout=45) as resp:
        builds = json.load(resp)
    if not isinstance(builds, list):
        raise RuntimeError(f"Unexpected Paper builds payload: {str(builds)[:350]}")
    available = [b for b in builds if isinstance(b, dict)
                 and b.get("downloads", {}).get("server:default", {}).get("url")
                 and isinstance(b.get("id"), int)]
    if software == "folia":
        # Folia 26.2 is experimental; unlike Paper it has no STABLE build.
        # Select the latest advertised build, record its exact ID and JAR
        # digest, and never describe it as a stable target.
        selected = max(available, key=lambda b: b["id"], default=None)
    else:
        selected = next((b for b in available if b.get("channel") == "STABLE"), None)
    if not selected:
        raise RuntimeError(f"{software} {mc}: no eligible server build")
    uri = selected["downloads"]["server:default"]["url"]
    with urllib.request.urlopen(urllib.request.Request(uri, headers=headers), timeout=120) as response, \
            dest.open("wb") as out:
        shutil.copyfileobj(response, out)
    if dest.stat().st_size < 20_000_000:
        raise RuntimeError(f"{software} {mc} server download was unusually small")
    import hashlib
    digest = hashlib.sha256(dest.read_bytes()).hexdigest()
    print(f"Native server: {software} {mc} build={selected['id']} "
          f"channel={selected.get('channel', 'unknown')} SHA256={digest}", flush=True)
    return str(selected["id"])


def compile_probe(root: Path, legacy: Path, paper_api: Path, extra_classpath: str, software: str):
    classes = root / "beacon-probe-classes"
    classes.mkdir(parents=True)
    source = Path("scripts/runtime/beacon_policy/BeaconTicketProbe.java")
    subprocess.run(["javac", "--release", "21", "-cp",
                    os.pathsep.join([str(legacy), str(paper_api)]) + os.pathsep + extra_classpath,
                    "-d", str(classes), str(source)], check=True, timeout=120)
    with zipfile.ZipFile(root / "plugins" / "BeaconTicketProbe.jar", "w",
                         zipfile.ZIP_DEFLATED) as jar:
        for item in classes.rglob("*.class"):
            jar.write(item, item.relative_to(classes).as_posix())
        jar.writestr("plugin.yml", PLUGIN_YML + ("folia-supported: true\n" if software == "folia" else ""))


def set_mode(config: Path, new_mode: str):
    text = config.read_text(encoding="utf-8")
    matches = list(re.finditer(
        r"(?m)^[ \t]{4}chunk-loading-mode[ \t]*:[ \t]*(ONLINE|ALWAYS|OFF)[ \t]*(?:#.*)?$",
        text, flags=re.IGNORECASE,
    ))
    if len(matches) != 1:
        raise RuntimeError(f"Expected exactly one Beacon Plus mode entry; found {len(matches)}")
    match = matches[0]
    text = text[:match.start()] + f"    chunk-loading-mode: {new_mode}" + text[match.end():]
    config.write_text(text, encoding="utf-8")


def verify_stopped(root: Path, phase: str, software: str, log: str) -> str:
    """Require one setup, an observed game-time delay and the exact selection after shutdown."""
    starts = re.findall(
        rf"BEACON_NATIVE_CHUNK_POLICY_BEGIN {phase} world=([0-9a-f-]{{36}}) initialTier=(\d+) tick=(\d+) initialTicket=(true|false)$",
        log, re.MULTILINE)
    regionized = software == "folia"
    ticket = not regionized and phase.startswith("ALWAYS")
    results = re.findall(
        rf"{PASS} {phase} ticket={str(ticket).lower()} mode=SINGLE owner=preserved players=0 forceLoaded=false "
        rf"regionized={str(regionized).lower()} nativeTier=(\d+) elapsed=(\d+) released=(-?\d+) probeTicket=false$",
        log, re.MULTILINE)
    if ("BEACON_NATIVE_CHUNK_POLICY_FAIL" in log or len(starts) != 1 or len(results) != 1
            or log.count("BEACON_NATIVE_CHUNK_POLICY_BEGIN ") != 1 or log.count(PASS) != 1
            or log.index("BEACON_NATIVE_CHUNK_POLICY_BEGIN ") >= log.index(PASS)):
        raise RuntimeError(f"{phase} lacks an unambiguous completed observation")
    if "Accessing poi chunk off-main" in log or "Stopping server" not in log:
        raise RuntimeError(f"{phase} did not complete a normal server shutdown")
    initial_ticket = starts[0][3] == "true"
    if (phase == "ALWAYS_FIRST" or not ticket) and initial_ticket != ticket:
        raise RuntimeError(f"{phase} invalid initial Slimefun ticket")
    tier, elapsed, released = map(int, results[0])
    if not (60 <= elapsed <= 400):
        raise RuntimeError(f"{phase} invalid elapsed game ticks {elapsed}")
    if ticket:
        if tier <= 0 or released < 60 or elapsed - released < 40:
            raise RuntimeError(f"{phase} did not sustain independent native loading")
    elif released != -1:
        raise RuntimeError(f"{phase} used a probe ticket during a no-ticket observation")

    world_id = starts[0][0]
    registry = root / "plugins/Slimefun/adventurers-curios-beacons.properties"
    entries = [line for line in registry.read_text(encoding="iso-8859-1").splitlines()
               if line.strip() and not line.startswith(("#", "!"))]
    expected = f"{world_id};2056;200;2056=984c4ff4-6ff7-4d36-99a9-64d3e15400bf;SINGLE;OFF"
    if entries != [expected]:
        raise RuntimeError(f"{phase} stored beacon changed at shutdown: {entries!r}")
    return world_id


def run_phase(root: Path, phase: str, software: str, timeout: int = 330) -> str:
    log_file = root / f"{phase.lower()}.log"
    with log_file.open("w", encoding="utf-8") as output:
        process = subprocess.Popen(
            ["java", "-Xms512M", "-Xmx2G", "-jar", "paper.jar", "--nogui"],
            cwd=root, stdin=subprocess.PIPE, stdout=output, stderr=subprocess.STDOUT,
            text=True,
        )
        started = time.monotonic()
        success = False
        failed = False
        try:
            while time.monotonic() - started < timeout:
                if process.poll() is not None:
                    break
                time.sleep(2)
                log = log_file.read_text(encoding="utf-8", errors="replace")
                if "BEACON_NATIVE_CHUNK_POLICY_FAIL" in log:
                    failed = True
                    break
                if f"{PASS} {phase} " in log and "Done (" in log:
                    success = True
                    break
        finally:
            if process.poll() is None:
                try:
                    assert process.stdin is not None
                    process.stdin.write("stop\n")
                    process.stdin.flush()
                    process.wait(timeout=75)
                except (BrokenPipeError, subprocess.TimeoutExpired):
                    process.kill()
                    process.wait(timeout=20)
            if process.stdin:
                process.stdin.close()
        output.flush()
    log = log_file.read_text(encoding="utf-8", errors="replace")
    if failed or not success or process.returncode != 0:
        raise RuntimeError(f"Native Beacon phase {phase} failed: "
                           f"pass={success} exit={process.returncode}\n"
                           + "\n".join(log.splitlines()[-110:]))
    world_id = verify_stopped(root, phase, software, log)
    print(f"{phase}: native {software} ticket & stored-owner verification PASS", flush=True)
    return world_id


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--slimefun-jar", type=Path, required=True)
    parser.add_argument("--paper-api-jar", type=Path, required=True)
    parser.add_argument("--compile-classpath-file", type=Path, required=True)
    parser.add_argument("--minecraft", choices=("1.21.11", "26.2", "26.3"), required=True)
    parser.add_argument("--software", choices=("paper", "folia"), default="paper")
    args = parser.parse_args()
    if args.software == "folia" and args.minecraft != "26.2":
        raise RuntimeError("Folia native ticket safety is pinned to 26.2 until further runtime evidence")

    slimefun, api = (path.resolve(strict=True) for path in
                     (args.slimefun_jar, args.paper_api_jar))
    extra_classpath = args.compile_classpath_file.resolve(strict=True).read_text(
        encoding="utf-8").strip().splitlines()
    if not extra_classpath:
        raise RuntimeError("Expected Gradle's resolved Paper/Adventure compile classpath")
    all_dependencies = os.pathsep.join(extra_classpath)
    repo = Path.cwd().resolve()
    fixture_parent = repo / "build" / "beacon-native-policy"
    if fixture_parent.is_symlink():
        raise RuntimeError("Refusing linked native test directory")
    fixture_parent.mkdir(parents=True, exist_ok=True)
    root = fixture_parent / (args.software + "-" + args.minecraft)
    if root.exists() or root.is_symlink():
        raise RuntimeError(f"Expected fresh disposable test directory: {root}")
    root.mkdir()
    paper_build = download_server(args.minecraft, root / "paper.jar", args.software)
    (root / "plugins").mkdir()
    shutil.copyfile(slimefun, root / "plugins" / "Slimefun-Legacy.jar")
    compile_probe(root, slimefun, api, all_dependencies, args.software)
    (root / "eula.txt").write_text("eula=true\n", encoding="utf-8")
    (root / "server.properties").write_text(
        "online-mode=false\nmax-players=2\n"
        "level-name=beacon-native-world\nspawn-protection=0\n"
        "view-distance=2\nsimulation-distance=2\npause-when-empty-seconds=-1\n"
        "enable-rcon=false\nenable-query=false\n", encoding="utf-8")
    (root / "plugins" / "bStats").mkdir()
    (root / "plugins" / "bStats" / "config.yml").write_text("enabled: false\n", encoding="utf-8")
    plugin_dir = root / "plugins" / "Slimefun"
    plugin_dir.mkdir()
    config = plugin_dir / "configSFLAddons.yml"
    shutil.copyfile("src/main/resources/configSFLAddons.yml", config)
    # Fresh production installs intentionally default Adventurer's Curios OFF.
    # This isolated runtime fixture must opt in to register the REAL Beacon
    # rather than claiming an unregistered item is a runtime regression.
    config_text = config.read_text(encoding="utf-8")
    if not re.search(r"(?m)^enabled: false[ \t]*$", config_text):
        raise RuntimeError("Expected fresh Curios master switch to default OFF")
    config_text = re.sub(r"(?m)^enabled: false[ \t]*$", "enabled: true",
                         config_text, count=1)
    config.write_text(config_text, encoding="utf-8")
    world_id = None
    for phase in PHASES:
        set_mode(config, "ALWAYS" if phase.startswith("ALWAYS") else phase)
        (root / "beacon-policy-phase.txt").write_text(phase, encoding="utf-8")
        observed_world = run_phase(root, phase, args.software)
        if world_id is not None and world_id != observed_world:
            raise RuntimeError(f"{phase} used a different world")
        world_id = observed_world
    print(f"PASS native {args.software} {args.minecraft} build {paper_build}: "
          "zero-player tickets, admin mode, owner registry and restarts", flush=True)


if __name__ == "__main__":
    try:
        main()
    except Exception as error:
        print(f"BEACON_NATIVE_CHUNK_POLICY_FAIL: {error}", file=sys.stderr)
        sys.exit(1)
