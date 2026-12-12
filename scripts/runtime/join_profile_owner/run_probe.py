#!/usr/bin/env python3
"""Real cold/warm/disconnected logins against an exact-source core in a fresh native server.

Baseline mode accepts only the immutable official v83 ownership defect. It never produces PASS.
Candidate mode requires the actual production JoinListener on the native owner.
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
import time
import uuid
import zipfile

HERE = Path(__file__).resolve().parent
PLUGIN = "NativeJoinProfileOwnerProbe"
CORE_NAME = "Slimefun-Legacy.jar"
BASELINE_SOURCE = "07999236e2a66a55fb4fb510c869afc3f19194b4"
BASELINE_SHA = "1be90c31dd69f42c3508e81b5575d38c57cdc12a9aa03923cf4d6774d1dc5f73"
BASELINE_SIZE = 8930873
BASELINE_RELEASE_ID = 467160991
BASELINE_ASSET_ID = 825095974
PLAYERS = {"warm": "JoinWarmProbe", "cold": "JoinColdProbe", "disconnect": "JoinQuitProbe"}
RUNTIMES = {
    "paper-1.21.11-132": ("Paper", "1.21.11", "132", "1.21.11",
        "5ffef465eeeb5f2a3c23a24419d97c51afd7dbb4923ff42df9a3f58bba1ccfba"),
    "paper-26.3-273": ("Paper", "26.3", "273", "26.1",
        "2279e4e07120679c8847eee24565b37494b8189b7fd9f33767a3757f2f041364"),
    "folia-26.3-30": ("Folia", "26.3", "30", "26.1",
        "a49e498c4973edbd1aaac2ca72da72e06ad8d423842f6a9595fab60e33f07cab"),
}
CLASS_INPUTS = {
    "core": (CORE_NAME, "io.github.thebusybiscuit.slimefun4.implementation.Slimefun"),
    "join_listener": (CORE_NAME, "io.github.thebusybiscuit.slimefun4.implementation.listeners.JoinListener"),
    "thread_utils": (CORE_NAME, "io.github.thebusybiscuit.slimefun4.utils.ThreadUtils"),
    "player_profile": (CORE_NAME, "io.github.thebusybiscuit.slimefun4.api.player.PlayerProfile"),
    "profile_controller": (CORE_NAME, "com.xzavier0722.mc.plugin.slimefun4.storage.controller.ProfileDataController"),
    "probe": (PLUGIN + ".jar", "io.github.wickidcow.validation." + PLUGIN),
}
JOIN_CLASS = CLASS_INPUTS["join_listener"][1]
CALLBACK_THREAD = "SF-PLAYER_PROFILE-Callback-Thread"
BAD_LOG = re.compile(
    r"JOIN_PROFILE_PROBE_FAIL|JOIN_PROFILE_SHUTDOWN_FAIL|NoClassDefFoundError|NoSuchMethodError|"
    r"AbstractMethodError|IncompatibleClassChangeError|UnsupportedClassVersionError|ExceptionInInitializerError|"
    r"Exception thrown while executing write task|A error occurred in database thread|"
    r"Error occurred while (?:enabling|disabling)|Could not pass event .* to |"
    r"(?:Task #\d+|(?:Async|Entity|Global|Location) task) for .*generated an exception")


def require(condition: bool, message: str) -> None:
    if not condition:
        raise RuntimeError(message)


def digest(path: Path) -> str:
    require(path.is_file() and not path.is_symlink(), "Expected a regular file: " + str(path))
    return hashlib.sha256(path.read_bytes()).hexdigest()


def module(name: str, path: Path):
    spec = importlib.util.spec_from_file_location(name, path)
    result = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(result)
    return result


def offline_uuid(name: str) -> str:
    return str(uuid.UUID(bytes=hashlib.md5(("OfflinePlayer:" + name).encode()).digest(), version=3))


def validate_mode(mode: str, source: str, sha: str, size: int) -> None:
    require(mode in {"baseline", "candidate"}, "Unknown probe mode")
    if mode == "baseline":
        require((source, sha, size) == (BASELINE_SOURCE, BASELINE_SHA, BASELINE_SIZE),
                "Baseline is not the exact immutable official v83 core")
    else:
        require(source != BASELINE_SOURCE and sha != BASELINE_SHA, "Baseline cannot be accepted as a candidate")


def armor_hashes(value) -> bool:
    return isinstance(value, list) and len(value) == 4 and all(
        isinstance(item, str) and re.fullmatch(r"[0-9a-f]{64}", item) for item in value)


def validate_case(case: dict, name: str, mode: str) -> None:
    require(case.get("case") == name and case.get("player_name") == PLAYERS[name]
            and case.get("uuid") == offline_uuid(PLAYERS[name]), "Native player identity mismatch")
    expected_counts = {"joins": 1, "loads": 1, "observer_callbacks": 1,
                       "preload_callbacks": int(name == "warm"), "quits": int(name == "disconnect")}
    require(case.get("counts") == expected_counts
            and all(type(value) is int for value in case["counts"].values()), "Real lifecycle counters mismatch")
    for field in ("join_valid", "join_online", "profile_data_preserved"):
        require(case.get(field) is True, "Incomplete native lifecycle/data control: " + field)
    for field, expected in (("cached_at_join", name == "warm"), ("distant_region", name == "cold"),
                            ("retirement_observed", name == "disconnect")):
        require(case.get(field) is expected, "Wrong native branch: " + field)
    for field in ("initial_armor", "expected_armor", "after_armor"):
        require(armor_hashes(case.get(field)), "Incomplete native item capture: " + field)
    require(case["after_armor"] == case["expected_armor"], "Physical armor changed during join initialization")
    require((case["initial_armor"] != case["expected_armor"]) == (name == "cold"),
            "Cold replacement or unchanged positive control missing")
    thread = case.get("observer_thread")
    require(isinstance(thread, str) and bool(thread), "Real completion thread absent")
    if name != "warm":
        require(CALLBACK_THREAD in thread, "Cold controller did not complete through its real async executor")
    calls, failures = case.get("join_calls"), case.get("callback_failures")
    require(isinstance(calls, list) and isinstance(failures, list), "Production callback observations absent")
    defect = mode == "baseline" and name != "warm"
    if defect:
        observed = len(calls) == 1 and calls[0].get("owned") is False and not failures
        rejected = not calls and len(failures) == 1
        require(observed or rejected, "Expected baseline defect absent or ambiguous")
        require(case.get("status") == "EXPECTED_BASELINE_DEFECT", "Baseline defect mislabeled")
    else:
        require(case.get("status") == "PASS" and not failures, "Candidate/native positive control failed")
        if name == "disconnect":
            require(not calls and case.get("cache_empty") is True, "Disconnected callback touched armor")
        else:
            require(len(calls) == 1 and calls[0].get("owned") is True and case.get("cache_matches") is True,
                    "Production join did not initialize armor exactly once on native owner")
    for call in calls:
        require(set(call) == {"owned", "thread", "caller", "armor"}
                and type(call["owned"]) is bool and call["caller"] == JOIN_CLASS
                and isinstance(call["thread"], str) and bool(call["thread"]), "Wrong production callback witness")
        if call["owned"]:
            require(call["armor"] == case["expected_armor"], "Join callback observed stale physical armor")
        else:
            require(defect and CALLBACK_THREAD in call["thread"] and call["armor"] == [],
                    "Off-owner observation is not the pinned async baseline")
    for failure in failures:
        require(defect and failure.get("join_listener") is True
                and failure.get("type") == "java.lang.IllegalStateException"
                and isinstance(failure.get("message"), str)
                and re.search(r"(?:off[ -]thread|off owning region's thread|asynchronous|tick thread|main thread)",
                              failure["message"], re.I)
                and JOIN_CLASS + "." in failure.get("stack", "")
                and CALLBACK_THREAD in failure.get("thread", ""), "Unrecognized baseline callback exception")
    records = case.get("events")
    require(isinstance(records, list) and all(isinstance(row, dict) for row in records), "Native event order absent")
    events = {}
    for row in records:
        require(set(row) == {"sequence", "event", "thread"} and type(row["sequence"]) is int
                and row["sequence"] > 0 and isinstance(row["thread"], str) and row["thread"],
                "Invalid native event observation")
        require(row["event"] not in events, "Duplicate native event")
        events[row["event"]] = row["sequence"]
    required = {"load-event", "join-lowest", "join-monitor", "observer-callback", "verified"}
    if calls:
        required.add("join-armor-call")
    if failures:
        required.add("callback-exception")
    if name == "warm":
        required.add("preload-completed")
        ordered = ("load-event", "preload-completed", "join-lowest", "join-armor-call",
                   "join-monitor", "observer-callback", "verified")
    else:
        required |= {"load-blocked", "load-released", "release-requested"}
        require(events.get("load-event", 0) < events.get("load-blocked", 0)
                < events.get("release-requested", 0) < events.get("load-released", 0)
                < events.get("observer-callback", 0) < events.get("verified", 0), "Real load gate order incorrect")
        if name == "cold":
            required |= {"armor-replaced", "teleport-completed"}
            ordered = ("join-lowest", "join-monitor", "armor-replaced", "teleport-completed", "release-requested")
        else:
            required |= {"quit", "retirement-observed"}
            ordered = ("join-lowest", "join-monitor", "quit", "retirement-observed", "release-requested")
        witness = "join-armor-call" if calls else "callback-exception" if failures else None
        if witness:
            require(events["load-released"] < events.get(witness, 0) < events["verified"],
                    "Production witness did not follow the gated real load")
    require(set(events) == required and len(set(events.values())) == len(events), "Incomplete or extra lifecycle events")
    require(all(events[a] < events[b] for a, b in zip(ordered, ordered[1:])), "Native join lifecycle order incorrect")


def validate_result(data: dict, *, source: str, version: str, runtime: str, mode: str, token: str) -> None:
    software, minecraft, build, _, _ = RUNTIMES[runtime]
    require(type(data.get("schema")) is int and data["schema"] == 1 and data.get("token") == token
            and data.get("mode") == mode, "Native result identity mismatch")
    require(data.get("core_source") == source and data.get("core_version") == version,
            "Native result source mismatch")
    require(data.get("software") == software and data.get("minecraft") == minecraft
            and isinstance(data.get("server_version"), str)
            and data["server_version"].startswith(f"{minecraft}-{build}-")
            and data.get("folia") is (software == "Folia"), "Native runtime pin mismatch")
    require(data.get("status") == ("EXPECTED_BASELINE_DEFECT" if mode == "baseline" else "PASS"),
            "Baseline and candidate outcomes cannot be interchanged")
    require(isinstance(data.get("cases"), dict) and set(data["cases"]) == set(PLAYERS), "Native cases incomplete")
    require(isinstance(data.get("loaded_binaries"), dict) and set(data["loaded_binaries"]) == set(CLASS_INPUTS),
            "Loaded class bindings incomplete")
    sequences = []
    for name, case in data["cases"].items():
        validate_case(case, name, mode)
        sequences.extend(row["sequence"] for row in case["events"])
    require(len(sequences) == len(set(sequences)), "Event sequence reused across native cases")


def verify_loaded_binaries(data: dict, supplied: dict, work: Path) -> dict:
    """Bind actual loaded classes through Paper's original-SHA remap index, as in Supreme's reviewed probe."""
    plugins = (work / "plugins").resolve()
    evidence = work / "evidence"
    evidence.mkdir(exist_ok=True)
    bindings = {}
    for name, (filename, class_name) in CLASS_INPUTS.items():
        observed = data["loaded_binaries"][name]
        original = plugins / filename
        expected = supplied[filename]
        require(digest(original) == expected["sha256"] and original.stat().st_size == expected["size"],
                "Installed original plugin differs from supplied bytes")
        loaded = Path(observed["path"]).resolve(strict=True)
        require(loaded.is_relative_to(plugins) and observed.get("class_name") == class_name
                and type(observed.get("size")) is int and observed["size"] == loaded.stat().st_size
                and digest(loaded) == observed.get("sha256"), "Loaded plugin differs from actual source")
        binding = {"input_sha256": expected["sha256"], "loaded_sha256": observed["sha256"],
                   "class_sha256": observed["class_sha256"]}
        if loaded == original.resolve():
            require(observed["sha256"] == expected["sha256"], "Direct loaded bytes differ")
            binding["mode"] = "direct"
        else:
            remapped = plugins / ".paper-remapped"
            index_path = remapped / "index.json"
            index = json.loads(index_path.read_text())
            mappings = index.get("mappingsHash")
            require(loaded.parent == remapped.resolve() and loaded == (remapped / original.name).resolve()
                    and index.get("hashes", {}).get(expected["sha256"].upper()) == original.name
                    and isinstance(mappings, str) and re.fullmatch(r"[0-9a-fA-F]{64}", mappings),
                    "Paper remap index does not bind the supplied original")
            binding.update(mode="paper-remapped", index_sha256=digest(index_path), mappings_sha256=mappings.lower())
            shutil.copy2(index_path, evidence / "paper-remap-index.json")
        with zipfile.ZipFile(loaded) as archive:
            require(archive.testzip() is None and len(archive.namelist()) == len(set(archive.namelist())),
                    "Invalid or ambiguous loaded archive")
            content = archive.read(class_name.replace(".", "/") + ".class")
        require(hashlib.sha256(content).hexdigest() == observed["class_sha256"],
                "Actual class resource differs from its loaded JAR")
        (evidence / (name + ".class")).write_bytes(content)
        bindings[name] = binding
    return bindings


def verify_captures(data: dict, proof: Path) -> dict:
    expected = {}
    for name, case in data["cases"].items():
        groups = {"initial": case["initial_armor"],
                  "quit" if name == "disconnect" else "after": case["after_armor"]}
        if name == "cold":
            groups["replacement"] = case["expected_armor"]
        if case["join_calls"] and case["join_calls"][0]["owned"]:
            groups["join-call"] = case["join_calls"][0]["armor"]
        for label, hashes in groups.items():
            for slot, sha in enumerate(hashes):
                expected[f"{name}-{label}-slot-{slot}.bin"] = sha
    require({path.name for path in proof.glob("*.bin")} == set(expected), "Native captures missing or unexpected")
    for name, sha in expected.items():
        require(digest(proof / name) == sha, "Native armor capture checksum mismatch: " + name)
    return expected


def inspect_log(text: str, data: dict) -> dict:
    text = re.sub(r"\x1b\[[0-?]*[ -/]*[@-~]", "", text)
    require(not BAD_LOG.search(text), "Unexpected native plugin/runtime failure")
    expected_failures = {case["uuid"]: case["callback_failures"][0]
                         for case in data["cases"].values() if case["callback_failures"]}
    observed = []
    blocks = re.split(r"(?=^\[\d\d:\d\d:\d\d\b)", text, flags=re.MULTILINE)
    native_checks = 0
    environment = []
    for block in blocks:
        severe_headers = [line for line in block.splitlines() if re.search(r"\b(?:ERROR|SEVERE)\]", line)]
        callback = re.search(r"Could not invoke PlayerProfile callback for ([0-9a-f-]{36})", block)
        if callback:
            require(not severe_headers, "Unexpected severe record attached to a callback warning")
            key = callback.group(1)
            require(key in expected_failures and key not in observed, "Unexpected or duplicate callback failure")
            failure = expected_failures[key]
            require(failure["type"] + ": " + failure["message"] in block and JOIN_CLASS + "." in block,
                    "Callback log does not match the exact observed native exception")
            observed.append(key)
            continue
        if "Thread failed main thread check" in block:
            require(data["mode"] == "baseline" and JOIN_CLASS + "." in block
                    and len(severe_headers) == 1 and "Thread failed main thread check" in severe_headers[0]
                    and (CALLBACK_THREAD in block or any(name in block for name in PLAYERS.values())),
                    "Unexpected native thread violation")
            native_checks += 1
            continue
        require(not re.search(r"Cannot (?:read world|access entity state) asynchronously", block),
                "Unmatched asynchronous native access failure")
        if severe_headers:
            # Offline loopback fixtures still trigger this upstream authentication-key refresh.
            # Retain it explicitly; no plugin exception or other network error is accepted here.
            if (len(severe_headers) == 1
                    and re.search(r"^\[[^\n]*\bERROR\]: Failed to request yggdrasil public key$", severe_headers[0])
                    and "Failed to read from https://api.minecraftservices.com/publickeys" in block
                    and "java.net.UnknownHostException: api.minecraftservices.com" in block
                    and "com.mojang.authlib" in block and JOIN_CLASS not in block):
                environment.append("External api.minecraftservices.com/publickeys DNS unavailable")
            else:
                raise RuntimeError("Unexpected severe native log record: " + block[:500])
    require(set(observed) == set(expected_failures), "Native callback exception was not retained in logs")
    require(native_checks <= len(expected_failures), "Extra native thread failures")
    marker = "JOIN_PROFILE_PROBE " + data["status"] + " token=" + data["token"]
    require(text.count(marker) == 1, "Exact native completion marker absent or duplicated")
    return {"callback_failures": observed, "native_thread_checks": native_checks,
            "external_auth_key_dns_failures": len(environment), "environment": environment}


def disconnect_ready(proof: Path, client_log: Path) -> bool:
    # Paper can publish both server markers before the wire client processes its login packet.
    if not (proof / "disconnect-ready.json").is_file() or not (proof / "disconnect-gate.json").is_file():
        return False
    login = "JOIN_PROFILE_CLIENT_LOGIN " + PLAYERS["disconnect"]
    return client_log.read_text(errors="replace").splitlines().count(login) == 1


def validate_clients(text: str, wire: str) -> None:
    lines = text.splitlines()
    require(lines.count(f"JOIN_PROFILE_CLIENT_READY {wire} minecraft-protocol=1.68.0") == 1,
            "Pinned real client initialization missing")
    require(not re.search(r"JOIN_PROFILE_CLIENT_(?:ERROR|KICK|UNEXPECTED_END)", text), "Actual client failed")
    for name in PLAYERS.values():
        login, end = "JOIN_PROFILE_CLIENT_LOGIN " + name, "JOIN_PROFILE_CLIENT_END " + name
        require(lines.count(login) == 1 and lines.count(end) == 1 and lines.index(login) < lines.index(end),
                "Missing or misordered client login/normal close for " + name)


def validate_shutdown(data: dict, token: str, exit_code: int) -> None:
    require(exit_code == 0 and data == {"token": token, "server_stopping": True},
            "Native shutdown was not orderly and source-run-bound")


def compile_probe(java_home: Path, work: Path, core: Path) -> Path:
    jars = [core, *sorted((work / "libraries").rglob("*.jar")), *sorted((work / "versions").rglob("*.jar"))]
    require(len(jars) > 2, "Native compile classpath incomplete")
    classes = work / "probe-classes"
    classes.mkdir()
    result = subprocess.run([str(java_home / "bin/javac"), "--release", "21", "-encoding", "UTF-8",
                             "-cp", os.pathsep.join(map(str, jars)), "-d", str(classes),
                             str(HERE / (PLUGIN + ".java"))], capture_output=True, text=True, timeout=120)
    (work / "compile.log").write_text(result.stdout + result.stderr)
    require(result.returncode == 0, "Native join probe compilation failed; inspect compile.log")
    descriptor = f"""name: {PLUGIN}
version: 1.0.0
main: io.github.wickidcow.validation.{PLUGIN}
api-version: 1.21.11
folia-supported: true
depend: [Slimefun]
commands:
  joinprofileprobe:
    description: Prepare disposable real join ownership acceptance
"""
    entries = {"plugin.yml": descriptor.encode()}
    entries.update({path.relative_to(classes).as_posix(): path.read_bytes() for path in classes.rglob("*.class")})
    target = work / "plugins" / (PLUGIN + ".jar")
    with zipfile.ZipFile(target, "x", compression=zipfile.ZIP_DEFLATED) as archive:
        for name, content in sorted(entries.items()):
            entry = zipfile.ZipInfo(name, (1980, 1, 1, 0, 0, 0))
            entry.compress_type = zipfile.ZIP_DEFLATED
            archive.writestr(entry, content)
    return target


def write_config(work: Path, port: int) -> None:
    settings = {"server-ip": "127.0.0.1", "server-port": port, "online-mode": "false",
                "level-name": "join-profile-owner-world", "level-type": "minecraft:flat",
                "generator-settings": '{"layers":[{"block":"minecraft:bedrock","height":1},{"block":"minecraft:stone","height":2},{"block":"minecraft:grass_block","height":1}],"biome":"minecraft:plains","structures":{}}',
                "view-distance": 2, "simulation-distance": 2, "spawn-protection": 0,
                "enable-rcon": "false", "enable-query": "false", "max-players": 6,
                "pause-when-empty-seconds": -1, "enforce-secure-profile": "false", "white-list": "true"}
    (work / "server.properties").write_text("".join(f"{key}={value}\n" for key, value in settings.items()))
    (work / "eula.txt").write_text("eula=true\n")
    (work / "bukkit.yml").write_text("settings:\n  allow-end: false\n")
    (work / "whitelist.json").write_text(json.dumps([
        {"name": name, "uuid": offline_uuid(name)} for name in PLAYERS.values()]))
    (work / "config").mkdir(exist_ok=True)
    (work / "config/paper-global.yml").write_text("threaded-regions:\n  threads: 2\n")
    (work / "plugins/Slimefun").mkdir()
    (work / "plugins/Slimefun/config.yml").write_text("options:\n  auto-update: false\nstability:\n  item-doctor:\n    enabled: false\n    live-identity-monitor:\n      enabled: false\n")
    (work / "plugins/bStats").mkdir()
    (work / "plugins/bStats/config.yml").write_text("enabled: false\n")


def send(process, text: str) -> None:
    process.stdin.write(text + "\n")
    process.stdin.flush()


def wait_until(predicate, processes: list, work: Path, label: str, timeout: float = 150) -> None:
    deadline = time.monotonic() + timeout
    while time.monotonic() < deadline:
        require(all(process.poll() is None for process in processes), "Native process exited before " + label)
        require(not (work / "plugins" / PLUGIN / "failure.txt").exists(), "Native probe reported a failure")
        if predicate():
            return
        time.sleep(0.2)
    raise RuntimeError("Timed out waiting for " + label)


def run(args) -> dict:
    retirement = module("join_retirement", HERE.parent / "entity_retirement/run_probe.py")
    monitor = module("join_monitor", HERE.parent / "live_identity_monitor/run_probe.py")
    software, minecraft, build, wire, server_sha = RUNTIMES[args.runtime]
    require(args.core_metadata is not None or args.mode == "baseline", "Candidate metadata is required")
    metadata = (json.loads(args.core_metadata.read_text()) if args.core_metadata is not None else
                {"schema": 1, "source_commit": BASELINE_SOURCE, "core_sha256": BASELINE_SHA, "core_version": "4.1.83"})
    version = retirement.validate_core(args.core, metadata, args.expected_source)
    validate_mode(args.mode, args.expected_source, digest(args.core), args.core.stat().st_size)
    require(digest(args.server_jar) == server_sha, "Native server is not the exact reviewed pin")
    require((args.java_home / "bin/java").is_file() and (args.java_home / "bin/javac").is_file(), "Full JDK required")
    runtime_java_home = args.runtime_java_home or args.java_home
    require((runtime_java_home / "bin/java").is_file(), "Native runtime Java is absent")
    for name in ("package.json", "package-lock.json"):
        require(digest(args.client_dir / name) == digest(HERE.parent / "live_identity_monitor/client" / name),
                "Client dependency definition differs from the reviewed lock")
    require((args.client_dir / "node_modules/minecraft-protocol/package.json").is_file(), "Run locked npm ci first")
    client_command = ["node", str(HERE / "clients.js"), "1", wire, str(args.client_dir)]
    supported = subprocess.run(client_command, input='{"action":"stop"}\n', capture_output=True, text=True, timeout=15)
    require(supported.returncode == 0 and f"JOIN_PROFILE_CLIENT_READY {wire}" in supported.stdout,
            "Pinned client does not support the requested wire version: " + supported.stderr)
    work = args.work_dir.absolute()
    require(not work.exists() and not work.is_symlink() and work.parent.is_dir(), "Fresh disposable directory required")
    work.mkdir()
    (work / "plugins").mkdir()
    (work / "client-support.log").write_text(supported.stdout + supported.stderr)
    core = work / "plugins" / CORE_NAME
    server_jar = work / "server.jar"
    shutil.copy2(args.core, core)
    shutil.copy2(args.server_jar, server_jar)
    retirement.prepare_cache(server_jar, work, args.server_cache)
    bridges = monitor.stage_bridges(work / "plugins", args.bridge_cache) if minecraft == "26.3" else []
    with (work / "bootstrap.log").open("w") as log:
        bootstrapped = subprocess.run([str(runtime_java_home / "bin/java"), "-jar", "server.jar", "--version"],
                                     cwd=work, stdout=log, stderr=subprocess.STDOUT, timeout=240)
    require(bootstrapped.returncode == 0, "Native server bootstrap failed")
    probe = compile_probe(args.java_home, work, core)
    supplied = {path.name: {"sha256": digest(path), "size": path.stat().st_size}
                for path in (work / "plugins").glob("*.jar")}
    with socket.socket() as listener:
        listener.bind(("127.0.0.1", 0))
        port = listener.getsockname()[1]
    write_config(work, port)
    token = str(uuid.uuid4())
    properties = {"token": token, "mode": args.mode, "source": args.expected_source, "version": version,
                  "software": software, "minecraft": minecraft, "build": build}
    command = [str(runtime_java_home / "bin/java"), "-Xms512M", "-Xmx2G", "-Dterminal.jline=false", "-Dterminal.ansi=false",
               *[f"-Dsfl.join.profile.{key}={value}" for key, value in properties.items()], "-jar", "server.jar", "--nogui"]
    proof = work / "plugins" / PLUGIN
    console, client_log = work / "console.log", work / "clients.log"
    native_log = work / "logs/latest.log"
    client = None
    data = None
    with console.open("w") as output, client_log.open("w") as client_output:
        server = subprocess.Popen(command, cwd=work, stdin=subprocess.PIPE, stdout=output,
                                  stderr=subprocess.STDOUT, text=True)
        try:
            wait_until(lambda: native_log.is_file() and "Done (" in native_log.read_text(errors="replace"),
                       [server], work, "native startup", 360)
            send(server, "joinprofileprobe prepare")
            wait_until(lambda: (proof / "warm-ready.json").is_file(), [server], work, "real warm preload")
            client_command[2] = str(port)
            client = subprocess.Popen(client_command, stdin=subprocess.PIPE, stdout=client_output,
                                      stderr=subprocess.STDOUT, text=True)
            for name in ("warm", "cold", "disconnect"):
                send(client, json.dumps({"action": "connect", "name": PLAYERS[name]}))
                if name == "disconnect":
                    wait_until(lambda: disconnect_ready(proof, client_log), [server, client], work,
                               "disconnect client login and blocked profile load")
                    send(client, json.dumps({"action": "close", "name": PLAYERS[name]}))
                wait_until(lambda: (proof / (name + "-result.json")).is_file(), [server, client], work, name + " case")
            wait_until(lambda: (proof / "result.json").is_file()
                       and "JOIN_PROFILE_PROBE " in native_log.read_text(errors="replace"),
                       [server, client], work, "bound native result")
            data = json.loads((proof / "result.json").read_text())
            validate_result(data, source=args.expected_source, version=version, runtime=args.runtime, mode=args.mode, token=token)
            send(client, '{"action":"stop"}')
            require(client.wait(timeout=15) == 0, "Actual clients did not close normally")
            send(server, "stop")
            require(server.wait(timeout=120) == 0, "Native server did not stop normally")
        finally:
            if client is not None and client.poll() is None:
                client.terminate()
                client.wait(timeout=15)
            if server.poll() is None:
                try:
                    send(server, "stop")
                    server.wait(timeout=60)
                except (OSError, subprocess.TimeoutExpired):
                    server.kill()
                    server.wait(timeout=15)
            server.stdin.close()
    require(data is not None and not (proof / "failure.txt").exists(), "Native fixture did not complete")
    shutdown = json.loads((proof / "shutdown.json").read_text())
    validate_shutdown(shutdown, token, server.returncode)
    shutil.copy2(native_log, work / "native.log")
    logs = {name: inspect_log((work / name).read_text(errors="replace"), data) for name in ("console.log", "native.log")}
    validate_clients(client_log.read_text(errors="replace"), wire)
    bindings = verify_loaded_binaries(data, supplied, work)
    captures = verify_captures(data, proof)
    require(digest(core) == metadata["core_sha256"] and digest(server_jar) == server_sha, "Native inputs changed")
    for filename, expected in supplied.items():
        require(digest(work / "plugins" / filename) == expected["sha256"], "Installed fixture input changed")
    receipt_hashes = {path.name: digest(path) for path in proof.glob("*.json")}
    return {"schema": 1, "status": data["status"], "mode": args.mode, "token": token,
            "source_commit": args.expected_source, "core_sha256": digest(core), "core_size": core.stat().st_size,
            "core_version": version, "runtime": args.runtime, "server_sha256": server_sha,
            "wire_protocol": wire, "client_dependency": "minecraft-protocol@1.68.0",
            "baseline_release": {"tag": "v4.1.83", "release_id": BASELINE_RELEASE_ID, "asset_id": BASELINE_ASSET_ID,
                                 "source": BASELINE_SOURCE, "sha256": BASELINE_SHA, "size": BASELINE_SIZE},
            "client_lock_sha256": digest(args.client_dir / "package-lock.json"), "test_only_bridges": bridges,
            "sources": {path.name: digest(path) for path in (HERE / (PLUGIN + ".java"), HERE / "clients.js", Path(__file__))},
            "helpers": {name: digest(HERE.parent / name / "run_probe.py") for name in ("entity_retirement", "live_identity_monitor")},
            "supplied": supplied, "loaded_bindings": bindings, "native": data, "capture_sha256": captures,
            "receipt_sha256": receipt_hashes, "log_health": logs, "shutdown": shutdown, "normal_shutdown_exit_code": server.returncode,
            "logs": {name: digest(work / name) for name in ("console.log", "native.log", "clients.log", "compile.log", "client-support.log")}}


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__)
    for name in ("core", "server-jar", "work-dir", "java-home", "client-dir"):
        parser.add_argument("--" + name, type=Path, required=True)
    parser.add_argument("--core-metadata", type=Path)
    parser.add_argument("--runtime-java-home", type=Path,
                        help="Optional separate native runtime; probe compilation still uses --release 21")
    parser.add_argument("--expected-source", required=True)
    parser.add_argument("--runtime", choices=tuple(RUNTIMES), required=True)
    parser.add_argument("--mode", choices=("baseline", "candidate"), required=True)
    parser.add_argument("--server-cache", type=Path)
    parser.add_argument("--bridge-cache", type=Path)
    parser.add_argument("--allow-disposable-writes", action="store_true", required=True)
    args = parser.parse_args()
    for name in ("core", "core_metadata", "server_jar", "work_dir", "java_home", "runtime_java_home", "client_dir", "server_cache", "bridge_cache"):
        if getattr(args, name) is not None:
            setattr(args, name, getattr(args, name).absolute())
    evidence = run(args)
    (args.work_dir / "evidence.json").write_text(json.dumps(evidence, indent=2) + "\n")
    summary = evidence["status"] + ": real cold/warm/disconnected joins; exact source " + args.expected_source + "\n"
    (args.work_dir / (evidence["status"] + ".txt")).write_text(summary)
    print(summary, flush=True)


if __name__ == "__main__":
    main()
