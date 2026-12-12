#!/usr/bin/env python3
"""Two real clients, native source observations, guarded repair and two orderly JVM boots.

Uses an unchanged exact-source core. Via5.12.3 is an explicitly pinned test-only
wire26.1 -> native26.3 bridge, following reviewed SlimeTinker3fd20d42 provenance.
After independent read-only assertions, a separate disposable chest phase checks
automatic open repair callbacks and Knowledge Tome profile completions. It does not turn source observation into producer,
crash, shop or addon proof.
"""
from __future__ import annotations

import argparse
import hashlib
import importlib.util
import json
import os
from pathlib import Path
import re
import shutil
import socket
import subprocess
import sys
import time
import urllib.request
import uuid
import zipfile

HERE = Path(__file__).resolve().parent
PLUGIN = "NativeLiveIdentityMonitorProbe"
PLAYERS = ("DoctorProbeA", "DoctorProbeB")
BRIDGES = {
    "ViaVersion": "f7ee2e4f5bc9fd3fa93f4f5ae7e8a2292eb8adf8a0fbdbffbf880833bb4d7259",
    "ViaBackwards": "181f3aadbd172ddc1819e2114d0c2aeccc640f2f1adf6d92144bfbedf1a96e83",
}
CASES = {"persisted_baseline_region_0", "persisted_baseline_region_1", "disabled", "players",
         "container_0", "container_1", "machine_0", "machine_1", "drop_0", "drop_1",
         "replacement", "cancelled_spawn", "retirement", "live_unload"}
SOURCE_CASES = {"players": ("PLAYER_STORAGE", -1), "container_0": ("ACCESSED_CONTAINER", 0),
                "container_1": ("ACCESSED_CONTAINER", 1), "machine_0": ("MACHINE_MENU", 0),
                "machine_1": ("MACHINE_MENU", 1), "drop_0": ("DROPPED_ITEM", 0),
                "drop_1": ("DROPPED_ITEM", 1), "replacement": ("ACCESSED_CONTAINER", 0),
                "retirement": ("DROPPED_ITEM", 1)}
OBSERVATIONS = frozenset({"EMPTY", "NOT_SLIMEFUN", "UNKNOWN_ID", "MATCH", "PRESENTATION_ONLY_CANDIDATE",
                          "BLANK_LORE_LAYOUT_DIFFERENCE", "OTHER_DIFFERENCE", "UNAVAILABLE"})
EXPECTED_CLASSIFICATIONS = {
    "players": {"MATCH", "PRESENTATION_ONLY_CANDIDATE", "OTHER_DIFFERENCE", "UNKNOWN_ID"},
    "container_0": {"MATCH", "PRESENTATION_ONLY_CANDIDATE", "OTHER_DIFFERENCE", "UNKNOWN_ID"},
    "container_1": {"MATCH", "PRESENTATION_ONLY_CANDIDATE", "OTHER_DIFFERENCE", "UNKNOWN_ID"},
    "machine_0": {"OTHER_DIFFERENCE"}, "machine_1": {"OTHER_DIFFERENCE"},
    "drop_0": {"OTHER_DIFFERENCE"}, "drop_1": {"OTHER_DIFFERENCE"},
    "retirement": {"OTHER_DIFFERENCE"}, "replacement": {"UNKNOWN_ID"},
    "live_unload": {"OTHER_DIFFERENCE"},
}
AUTOMATIC_REPAIR_FACTS = frozenset({
    "closed_view_bytes_preserved", "replaced_view_bytes_preserved", "replacement_view_repaired",
    "disabled_service_bytes_preserved", "disabled_open_setting_bytes_preserved",
    "current_view_presentation_repaired", "exact_nonpresentation_bytes_and_quantity_preserved",
    "registered_template_bytes_preserved", "zero_repair_failures",
})
KNOWLEDGE_TOME_FACTS = frozenset({
    "uncached_database_callback_exercised", "survival_exact_one_item_and_metadata_preserved",
    "cached_owner_transfer_preserved", "replacement_typed_bytes_preserved",
    "missing_initiating_tome_does_not_grant", "creative_research_without_consumption",
    "creative_offhand_transfer_preserved",
    "competing_uses_single_tome_conserved", "registered_template_bytes_preserved",
    "research_events_on_player_owner",
    "direct_tome_research_calls_on_player_owner",
})
BAD_RUNTIME = re.compile(
    r"LIVE_IDENTITY_MONITOR_FAIL|LIVE_MONITOR_SHUTDOWN_FAIL|Thread failed main thread check|"
    r"Cannot read world asynchronously|Cannot access entity state asynchronously|"
    r"Could not invoke PlayerProfile callback|"
    r"Error occurred while (?:enabling|disabling) (?:Slimefun|NativeLiveIdentityMonitorProbe)|"
    r"Could not pass event .* to (?:Slimefun|NativeLiveIdentityMonitorProbe)|"
    r"(?:Task #\d+|(?:Async|Entity|Global|Location) task) for (?:Slimefun|NativeLiveIdentityMonitorProbe)"
    r"\b[^\r\n]*generated an exception|NoClassDefFoundError|NoSuchMethodError")


def require(condition: bool, message: str) -> None:
    if not condition:
        raise RuntimeError(message)


def digest(path: Path) -> str:
    return hashlib.sha256(path.read_bytes()).hexdigest()


def fixture_identity_hashes(proof: Path, expected: dict[str, str] | None = None) -> dict[str, str]:
    paths = sorted(proof.glob("*.uuid"))
    require({path.name for path in paths} == {"drop-0.uuid", "drop-1.uuid"},
            "Persisted dropped-item identity files are incomplete or unexpected")
    identities = set()
    hashes = {}
    for path in paths:
        require(path.is_file() and not path.is_symlink(), "Persisted dropped-item identity is not a regular file")
        value = path.read_bytes()
        require(re.fullmatch(rb"[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}", value)
                is not None, "Persisted dropped-item identity is not a canonical UUID")
        identities.add(value)
        hashes[path.name] = hashlib.sha256(value).hexdigest()
    require(len(identities) == 2, "Persisted dropped-item identities are not distinct")
    if expected is not None:
        require(hashes == expected, "The restart replaced original dropped-item identities")
    return hashes


def retirement_helpers():
    path = HERE.parent / "entity_retirement/run_probe.py"
    spec = importlib.util.spec_from_file_location("live_monitor_retirement_helpers", path)
    module = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(module)
    return module


def validate_source_stats(stats: dict, name: str) -> None:
    require(isinstance(stats, dict), "Source counters absent: " + name)
    minimum = 2 if name == "players" else 1
    require(type(stats.get("completedPasses")) is int and stats["completedPasses"] >= minimum,
            "Actual source pass did not complete: " + name)
    require(type(stats.get("schedulingFailures")) is int and stats["schedulingFailures"] == 0
            and type(stats.get("capacityRejections")) is int and stats["capacityRejections"] == 0,
            "Source work was rejected or omitted: " + name)
    counts = stats.get("observations", {})
    require(isinstance(counts, dict) and bool(counts) and set(counts) <= OBSERVATIONS
            and all(type(value) is int and value >= 0 for value in counts.values()),
            "Source observation counters invalid: " + name)
    require(all(counts.get(expected, 0) >= minimum for expected in EXPECTED_CLASSIFICATIONS[name]),
            "Seeded native classification missing: " + name)
    require(counts.get("UNAVAILABLE", 0) == 0, "Native item comparison unavailable: " + name)


def validate_result(data: dict, *, source: str, version: str, software: str, build: str,
                    token: str, phase: str) -> None:
    require(data.get("schema") == 1 and data.get("status") == "PASS"
            and data.get("token") == token and data.get("phase") == phase,
            "Native phase identity or status mismatch")
    require(data.get("core_source") == source and data.get("core_version") == version,
            "Loaded core identity mismatch")
    require(data.get("software") == software
            and data.get("server_version", "").startswith(f"26.3-{build}-")
            and data.get("folia") is (software == "Folia"), "Native platform mismatch")
    require(data.get("two_connected_players") is True
            and data.get("distinct_regions") is (software == "Folia"), "Native player ownership evidence absent")
    require(type(data.get("native_open_events")) is int and data["native_open_events"] >= 7
            and type(data.get("native_spawn_events")) is int and data["native_spawn_events"] >= 6,
            "Actual native event evidence absent")
    require(data.get("stopped_sessions") == 11, "Stop/start source sessions did not settle")
    cases = data.get("cases", {})
    require(set(cases) == CASES, "Missing or unexpected native case")
    for index in range(2):
        row = cases[f"persisted_baseline_region_{index}"]
        require(row.get("verified") is True and row.get("phase") == phase
                and row.get("player_chest_machine") is True, "Persisted fixture baseline incomplete")
    require(cases["disabled"].get("native_open_and_spawn") is True
            and cases["disabled"].get("zero_observations") is True, "Disabled listener proof missing")
    require(cases["cancelled_spawn"].get("native_event") is True
            and cases["cancelled_spawn"].get("zero_admission") is True, "Cancelled source admitted")
    for name, (kind, region) in SOURCE_CASES.items():
        row = cases[name]
        require(row.get("source") == kind and row.get("region") == region
                and row.get("native_bytes_preserved") is True, "Source or byte proof mismatch: " + name)
        stats = row.get("stats", {})
        validate_source_stats(stats, name)
        if name in ("replacement", "retirement"):
            require(type(stats.get("unavailableTargets")) is int and stats["unavailableTargets"] >= 1,
                    "Retired/replaced native source was not rejected")
        if kind == "MACHINE_MENU":
            require(row.get("dirty_sequence_unchanged") is True and row.get("database_row_unchanged") is True,
                    "Machine mutation/persistence evidence absent")
    unload = cases["live_unload"]
    require(unload.get("source") == "DROPPED_ITEM"
            and unload.get("unload_event") is True and unload.get("load_event") is True
            and type(unload.get("absent_ticks")) is int and unload["absent_ticks"] >= 60
            and unload.get("other_player_work_progressed") is True
            and unload.get("native_bytes_preserved") is True, "Real native unload/reload evidence incomplete")
    validate_source_stats(unload.get("stats", {}), "live_unload")
    automatic = data.get("automatic_open_repair", {})
    require(isinstance(automatic, dict) and set(automatic) == AUTOMATIC_REPAIR_FACTS
            and all(automatic[fact] is True for fact in AUTOMATIC_REPAIR_FACTS),
            "Native automatic open repair ownership/preservation proof incomplete")
    tome = data.get("knowledge_tome_transfer", {})
    require(isinstance(tome, dict) and set(tome) == KNOWLEDGE_TOME_FACTS
            and all(tome[fact] is True for fact in KNOWLEDGE_TOME_FACTS),
            "Native Knowledge Tome callback/quantity proof incomplete")


def validate_logs(output: str, clients: str, *, phase: str, token: str) -> None:
    require(BAD_RUNTIME.search(output) is None, "Native ownership, plugin or fixture failure logged")
    require(output.count(f"LIVE_IDENTITY_MONITOR_PASS phase={phase} token={token}") == 1,
            "Missing, duplicate or wrong-boot native completion marker")
    require(not re.search(r"LIVE_MONITOR_CLIENT_(?:ERROR|ENDED|KICK)", clients), "Native client failed")
    for name in PLAYERS:
        require(clients.count("LIVE_MONITOR_CLIENT_LOGIN " + name) == 1,
                "Missing or duplicate actual client login")
        require(output.count(f"LIVE_MONITOR_PLAYER_READY {name} phase={phase}") == 1,
                "Actual owner-local player preparation missing")


def fetch(url: str) -> bytes:
    request = urllib.request.Request(url, headers={"User-Agent":
        "Slimefun-Legacy-Native-Monitor/1.0 (https://github.com/wickidcow/Slimefun-Legacy)"})
    for attempt in range(4):
        try:
            with urllib.request.urlopen(request, timeout=60) as response:
                return response.read()
        except Exception:
            if attempt == 3:
                raise
            time.sleep(2 ** attempt)


def stage_bridges(plugins: Path, cache: Path | None) -> list[dict]:
    result = []
    for name, expected in BRIDGES.items():
        filename = f"{name}-5.12.3.jar"
        url = f"https://github.com/ViaVersion/{name}/releases/download/5.12.3/{filename}"
        target = plugins / filename
        if cache is None:
            target.write_bytes(fetch(url))
        else:
            source = cache / filename
            require(source.is_file() and not source.is_symlink(), "Pinned test bridge cache is incomplete")
            shutil.copy2(source, target)
        require(digest(target) == expected, "Pinned test-only bridge checksum mismatch")
        with zipfile.ZipFile(target) as jar:
            require(jar.testzip() is None and re.search(rb"(?m)^folia-supported:\s*true\s*$", jar.read("plugin.yml")),
                    "Test-only bridge lacks native Folia admission")
        result.append({"name": name, "version": "5.12.3", "sha256": expected, "url": url})
    return result


def compile_probe(java_home: Path, work: Path, core: Path) -> Path:
    jars = [core, *sorted((work / "libraries").rglob("*.jar")), *sorted((work / "versions").rglob("*.jar"))]
    require(len(jars) > 2, "Native runtime classpath incomplete")
    classes = work / "probe-classes"
    classes.mkdir()
    result = subprocess.run([str(java_home / "bin/javac"), "--release", "21", "-encoding", "UTF-8",
                             "-cp", os.pathsep.join(map(str, jars)), "-d", str(classes),
                             *map(str, sorted(HERE.glob("*.java")))],
                            capture_output=True, text=True, timeout=120)
    (work / "compile.log").write_text(result.stdout + result.stderr)
    require(result.returncode == 0, "Native source fixture compilation failed; inspect compile.log")
    descriptor = f"""name: {PLUGIN}
version: 1.0.0
main: io.github.wickidcow.validation.NativeLiveIdentityMonitorProbe
api-version: 1.21.11
folia-supported: true
depend: [Slimefun]
commands:
  livemonitorprobe:
    description: Disposable native read-only source observation acceptance
"""
    entries = {"plugin.yml": descriptor.encode()}
    entries.update({path.relative_to(classes).as_posix(): path.read_bytes() for path in classes.rglob("*.class")})
    target = work / "plugins" / f"{PLUGIN}.jar"
    with zipfile.ZipFile(target, "x", compression=zipfile.ZIP_DEFLATED) as jar:
        for name, content in sorted(entries.items()):
            info = zipfile.ZipInfo(name, (1980, 1, 1, 0, 0, 0))
            info.compress_type = zipfile.ZIP_DEFLATED
            jar.writestr(info, content)
    return target


def wait_until(predicate, processes: list, log: Path, label: str, timeout: int = 180) -> None:
    deadline = time.monotonic() + timeout
    while time.monotonic() < deadline:
        require(all(process.poll() is None for process in processes), "Native process exited: " + label)
        output = log.read_text(errors="replace") if log.exists() else ""
        require(BAD_RUNTIME.search(output) is None, "Native failure before " + label)
        if predicate():
            return
        time.sleep(0.25)
    raise TimeoutError("Native fixture timed out: " + label)


def boot(args, work: Path, phase: str, token: str, version: str, port: int) -> dict:
    proof = work / "plugins" / PLUGIN
    log_path = work / f"{phase}-console.log"
    clients_path = work / f"{phase}-clients.log"
    properties = {"token": token, "phase": phase, "source": args.expected_source, "version": version,
                  "software": args.software, "build": args.build}
    command = [str(args.java_home / "bin/java"), "-Xms512M", "-Xmx2G", "-Dterminal.jline=false",
               "-Dterminal.ansi=false", *[f"-Dsfl.live.monitor.{key}={value}" for key, value in properties.items()],
               "-jar", "server.jar", "--nogui"]
    client = None
    with log_path.open("w") as log, clients_path.open("w") as client_log:
        server = subprocess.Popen(command, cwd=work, stdin=subprocess.PIPE,
                                  stdout=log, stderr=subprocess.STDOUT, text=True)
        try:
            wait_until(lambda: "Done (" in log_path.read_text(errors="replace"), [server], log_path, "startup", 360)
            client = subprocess.Popen(["node", str(args.client_dir / "clients.js"), str(port)],
                                      stdout=client_log, stderr=subprocess.STDOUT, text=True)
            wait_until(lambda: all(f"LIVE_MONITOR_PLAYER_READY {name} phase={phase}"
                                   in log_path.read_text(errors="replace") for name in PLAYERS),
                       [server, client], log_path, "two owner-local real players", 120)
            server.stdin.write("livemonitorprobe\n")
            server.stdin.flush()
            result_file = proof / f"{phase}-result.json"
            wait_until(result_file.is_file, [server, client], log_path, "source acceptance", 360)
            data = json.loads(result_file.read_text())
            validate_result(data, source=args.expected_source, version=version, software=args.software,
                            build=args.build, token=token, phase=phase)
            client.terminate()
            require(client.wait(timeout=15) == 0, "Actual clients did not finish normally")
            server.stdin.write("stop\n")
            server.stdin.flush()
            require(server.wait(timeout=120) == 0, "Native server shutdown was not orderly")
        except Exception:
            print(log_path.read_text(errors="replace")[-18000:], file=sys.stderr)
            print(clients_path.read_text(errors="replace")[-4000:], file=sys.stderr)
            raise
        finally:
            if client is not None and client.poll() is None:
                client.terminate()
                client.wait(timeout=15)
            if server.poll() is None:
                try:
                    server.stdin.write("stop\n")
                    server.stdin.flush()
                    server.wait(timeout=60)
                except (OSError, subprocess.TimeoutExpired):
                    server.kill()
                    server.wait(timeout=15)
    output = log_path.read_text(errors="replace")
    clients = clients_path.read_text(errors="replace")
    validate_logs(output, clients, phase=phase, token=token)
    native = work / "logs/latest.log"
    require(native.is_file(), "Native file log missing")
    native_copy = work / f"{phase}-native.log"
    shutil.copy2(native, native_copy)
    validate_logs(native_copy.read_text(errors="replace"), clients, phase=phase, token=token)
    shutdown_file = proof / f"{phase}-shutdown.json"
    require(shutdown_file.is_file(), "Normal shutdown receipt missing")
    shutdown = json.loads(shutdown_file.read_text())
    require(shutdown.get("token") == token and shutdown.get("phase") == phase
            and shutdown.get("server_stopping") is True, "Wrong-boot normal shutdown receipt")
    require(not list(proof.glob("*-failure.txt")), "Native fixture recorded a failure")
    return {"phase": phase, "result": data, "shutdown": shutdown,
            "result_sha256": digest(result_file), "console_sha256": digest(log_path),
            "native_log_sha256": digest(native_copy), "clients_sha256": digest(clients_path),
            "shutdown_sha256": digest(shutdown_file), "normal_shutdown_exit_code": server.returncode}


def write_server_config(work: Path, port: int) -> None:
    # Folia 26.3 rechecks capacity after counting pending logins. Keep headroom
    # for both real clients; the loopback bind and exact whitelist limit access.
    settings = {"server-ip": "127.0.0.1", "server-port": port, "online-mode": "false",
                "level-name": "live-identity-probe-world", "level-type": "minecraft:flat",
                "generator-settings": '{"layers":[{"block":"minecraft:bedrock","height":1},{"block":"minecraft:stone","height":2},{"block":"minecraft:grass_block","height":1}],"biome":"minecraft:plains","structures":{}}',
                "view-distance": 2, "simulation-distance": 2, "spawn-protection": 0, "difficulty": "peaceful",
                "enable-rcon": "false", "enable-query": "false", "max-players": 4,
                "pause-when-empty-seconds": -1, "enforce-secure-profile": "false", "white-list": "true"}
    (work / "server.properties").write_text("".join(f"{key}={value}\n" for key, value in settings.items()))
    (work / "bukkit.yml").write_text("settings:\n  allow-end: false\n")
    (work / "whitelist.json").write_text(json.dumps([
        {"name": name, "uuid": str(uuid.UUID(bytes=hashlib.md5(("OfflinePlayer:" + name).encode()).digest(), version=3))}
        for name in PLAYERS]))


def run(args) -> dict:
    helpers = retirement_helpers()
    metadata = json.loads(args.core_metadata.read_text())
    version = helpers.validate_core(args.core, metadata, args.expected_source)
    require(args.server_jar.is_file() and not args.server_jar.is_symlink()
            and re.fullmatch(r"[0-9a-f]{64}", args.server_sha256)
            and digest(args.server_jar) == args.server_sha256, "Native server checksum mismatch")
    require(args.java_home.joinpath("bin/java").is_file() and args.java_home.joinpath("bin/javac").is_file(),
            "A full native JDK is required")
    require(args.client_dir.joinpath("node_modules/minecraft-protocol/package.json").is_file(),
            "Install the checked-in client lock with npm ci --ignore-scripts first")
    for name in ("clients.js", "package.json", "package-lock.json"):
        require(args.client_dir.joinpath(name).is_file()
                and digest(args.client_dir / name) == digest(HERE / "client" / name),
                "Prepared client does not match the reviewed source and lock")
    work = args.work_dir.absolute()
    require(not work.exists() and not work.is_symlink() and work.parent.is_dir(),
            "Refusing existing fixture or missing parent")
    work.mkdir()
    plugins = work / "plugins"
    plugins.mkdir()
    core = plugins / "Slimefun-Legacy-live-monitor.jar"
    shutil.copy2(args.core, core)
    server = work / "server.jar"
    shutil.copy2(args.server_jar, server)
    helpers.prepare_cache(server, work, args.server_cache)
    bridges = stage_bridges(plugins, args.bridge_cache)
    with (work / "bootstrap.log").open("w") as log:
        result = subprocess.run([str(args.java_home / "bin/java"), "-jar", "server.jar", "--version"],
                                cwd=work, stdout=log, stderr=subprocess.STDOUT, timeout=240)
    require(result.returncode == 0, "Native launcher bootstrap failed")
    probe = compile_probe(args.java_home, work, core)
    probe_sha256 = digest(probe)
    (work / "eula.txt").write_text("eula=true\n")
    (work / "config").mkdir(exist_ok=True)
    (work / "config/paper-global.yml").write_text("threaded-regions:\n  threads: 2\n")
    (plugins / "Slimefun").mkdir()
    (plugins / "Slimefun/config.yml").write_text(
        "options:\n  auto-update: false\nstability:\n  item-doctor:\n    enabled: false\n"
        "    live-identity-monitor:\n      enabled: false\n")
    (plugins / "bStats").mkdir()
    (plugins / "bStats/config.yml").write_text("enabled: false\n")
    with socket.socket() as listener:
        listener.bind(("127.0.0.1", 0))
        port = listener.getsockname()[1]
    write_server_config(work, port)
    token = str(uuid.uuid4())
    seed = boot(args, work, "seed", token, version, port)
    require(probe.is_file() and not probe.is_symlink() and digest(probe) == probe_sha256,
            "Installed native probe changed during seed boot")
    baseline_paths = sorted((plugins / PLUGIN).glob("*.bin"))
    require(len(baseline_paths) == 10 and all(path.stat().st_size > 0 for path in baseline_paths),
            "Persisted baseline evidence is incomplete")
    baseline = {path.name: digest(path) for path in baseline_paths}
    identities = fixture_identity_hashes(plugins / PLUGIN)
    restart = boot(args, work, "restart", token, version, port)
    require(probe.is_file() and not probe.is_symlink() and digest(probe) == probe_sha256,
            "Installed native probe changed during restart boot")
    require(baseline == {path.name: digest(path) for path in (plugins / PLUGIN).glob("*.bin")},
            "The restart replaced original baseline evidence")
    fixture_identity_hashes(plugins / PLUGIN, identities)
    require(digest(core) == metadata["core_sha256"] and digest(server) == args.server_sha256,
            "Installed native artifacts changed")
    for name, expected in BRIDGES.items():
        require(digest(plugins / f"{name}-5.12.3.jar") == expected, "Test-only protocol bridge changed")
    return {"schema": 1, "status": "PASS", "source_commit": args.expected_source,
            "core_version": version, "core_sha256": metadata["core_sha256"],
            "server_sha256": args.server_sha256, "probe_sha256": probe_sha256,
            "software": args.software, "minecraft": "26.3", "build": args.build,
            "client_protocol": "26.1", "client_dependency": "minecraft-protocol@1.68.0",
            "client_lock_sha256": digest(HERE / "client/package-lock.json"),
            "test_only_protocol_bridge": bridges, "fixture_baseline_sha256": baseline,
            "fixture_identity_sha256": identities,
            "boots": [seed, restart],
            "limits": "Disposable native read-only source observations, then isolated automatic open repair and Knowledge Tome callback cases. Tome source research is injected through the documented asynchronous profile-load event; its database callback, recipient inventory and unlock path are native. Ordinary restart and one live dropped-item chunk unload/load. Entity merging is disabled. Does not certify historical producer/transport coverage, crash recovery, every addon, remote physical-container admission, global profile concurrency, or real server/shop migration."}


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__)
    for name in ("core", "core-metadata", "server-jar", "work-dir", "java-home"):
        parser.add_argument("--" + name, type=Path, required=True)
    parser.add_argument("--expected-source", required=True)
    parser.add_argument("--server-sha256", required=True)
    parser.add_argument("--server-cache", type=Path)
    parser.add_argument("--bridge-cache", type=Path)
    parser.add_argument("--client-dir", type=Path, default=HERE / "client",
                        help="Optional prepared copy of the exact checked-in client and dependency lock")
    parser.add_argument("--software", choices=("Paper", "Folia"), required=True)
    parser.add_argument("--build", required=True)
    parser.add_argument("--allow-disposable-writes", action="store_true", required=True)
    args = parser.parse_args()
    args.core = args.core.absolute()
    args.core_metadata = args.core_metadata.absolute()
    args.server_jar = args.server_jar.absolute()
    args.java_home = args.java_home.absolute()
    args.client_dir = args.client_dir.absolute()
    evidence = run(args)
    (args.work_dir / "evidence.json").write_text(json.dumps(evidence, indent=2) + "\n")
    (args.work_dir / "PASS.txt").write_text(
        "Native live identity monitor PASS: two clients, all four source kinds, unchanged native item bytes, "
        "real unload/load, guarded automatic open repair and Knowledge Tome callbacks, normal two-JVM restart. Exact source: "
        + args.expected_source + "\n")
    print((args.work_dir / "PASS.txt").read_text(), flush=True)


if __name__ == "__main__":
    main()
