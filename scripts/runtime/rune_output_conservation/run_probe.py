#!/usr/bin/env python3
"""Verify the shared rune output commit on a fresh, pinned native server.

The fixture has no player clients and makes no claim about the drop handler,
ritual delay, moving-region gameplay or arbitrary third-party transactions.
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
PLUGIN = "NativeRuneOutputProbe"
MODES = ("cancelled", "accepted_one", "accepted_many", "remove_listener")
CASES = {ritual + "_" + mode: (ritual, mode)
         for ritual in ("enchantment", "soulbound") for mode in MODES}
BAD_LOG = re.compile(
    r"RUNE_OUTPUT_PROBE (?:FAIL|unexpected failure)|NoClassDefFoundError|NoSuchMethodError|"
    r"Thread failed main thread check|Cannot (?:read world|access entity state) asynchronously|"
    r"Error occurred while (?:enabling|disabling) (?:Slimefun|NativeRuneOutputProbe)|"
    r"Could not pass event .* to (?:Slimefun|NativeRuneOutputProbe)|"
    r"(?:Task #\d+|(?:Async|Entity|Global|Location) task) for (?:Slimefun|NativeRuneOutputProbe)"
    r"\b[^\r\n]*generated an exception")


def require(condition: bool, message: str) -> None:
    if not condition:
        raise RuntimeError(message)


def digest(path: Path) -> str:
    require(path.is_file() and not path.is_symlink(), "Expected an ordinary fixture file: " + str(path))
    return hashlib.sha256(path.read_bytes()).hexdigest()


def helpers():
    path = HERE.parent / "entity_retirement/run_probe.py"
    spec = importlib.util.spec_from_file_location("rune_native_helpers", path)
    module = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(module)
    return module


def expected_captures() -> set[str]:
    names = set()
    for name, (_, mode) in CASES.items():
        suffixes = ["rune-before", "target-before"]
        if mode == "cancelled":
            suffixes += ["rune-after", "target-after"]
        else:
            suffixes += ["output"]
            if mode != "accepted_one":
                suffixes += ["rune-after"]
        names.update(name + "-" + suffix + ".bin" for suffix in suffixes)
    return names


def validate_result(data: dict, *, source: str, version: str, software: str,
                    minecraft: str, build: str, token: str) -> None:
    require(data.get("schema") == 1 and data.get("status") == "PASS"
            and data.get("token") == token and data.get("failures") == [], "Native result identity/status mismatch")
    require(data.get("core_source") == source and data.get("core_version") == version,
            "Loaded core identity mismatch")
    require(data.get("software") == software and data.get("minecraft") == minecraft
            and data.get("server_version", "").startswith(f"{minecraft}-{build}-")
            and data.get("folia") is (software == "Folia"), "Native platform mismatch")
    require(data.get("scope") == "native_shared_rune_output_transaction", "Native proof scope mismatch")
    ticket = data.get("chunk_ticket")
    require(isinstance(ticket, dict) and ticket.get("world") == "rune-output-probe-world"
            and all(type(ticket.get(axis)) is int and ticket[axis] == 0 for axis in ("x", "z"))
            and ticket.get("acquired") is True and ticket.get("released_before_result") is True,
            "Native rune chunk ticket acquisition or release missing")
    cases = data.get("cases", {})
    require(isinstance(cases, dict) and set(cases) == set(CASES), "Missing or unexpected native case")
    identities = set()
    for name, (ritual, mode) in CASES.items():
        row = cases[name]
        cancelled = mode == "cancelled"
        amount = 1 if mode == "accepted_one" else 3
        require(row.get("ritual") == ritual and row.get("mode") == mode
                and row.get("completed") is True and row.get("owned") is True,
                "Incomplete or foreign native case: " + name)
        for key, expected in (("runes_before", amount), ("runes_after", amount if cancelled else amount - 1),
                              ("spawn_events", 1), ("valid_outputs", 0 if cancelled else 1)):
            require(type(row.get(key)) is int and row[key] == expected, "Native quantity/event mismatch: " + name + ":" + key)
        require(row.get("native_cancelled_event") is cancelled
                and row.get("target_removed") is (not cancelled)
                and row.get("rune_removed") is (amount == 1), "Native entity outcome mismatch: " + name)
        require(row.get("input_bytes_preserved" if cancelled else "output_bytes_preserved") is True,
                "Native item bytes were not preserved: " + name)
        for key in ("target_uuid", "rune_uuid"):
            value = row.get(key, "")
            require(isinstance(value, str) and re.fullmatch(
                r"[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}", value) is not None
                and value not in identities, "Original input identity missing/duplicated: " + name)
            identities.add(value)
        if mode == "remove_listener":
            require(type(row.get("native_remove_events")) is int and row["native_remove_events"] == 1
                    and row.get("listener_change_preserved") is True, "Removal-listener change overwritten: " + name)
    captures = data.get("captures", {})
    require(isinstance(captures, dict) and set(captures) == expected_captures()
            and all(isinstance(value, str) and re.fullmatch(r"[0-9a-f]{64}", value) for value in captures.values()),
            "Native capture manifest incomplete")
    for ritual in ("enchantment", "soulbound"):
        for entity in ("rune", "target"):
            prefix = ritual + "_cancelled-" + entity
            require(captures[prefix + "-before.bin"] == captures[prefix + "-after.bin"],
                    "Cancelled native input capture changed")


def validate_captures(proof: Path, captures: dict[str, str]) -> None:
    require(set(captures) == expected_captures() and {p.name for p in proof.glob("*.bin")} == set(captures),
            "Native capture files are incomplete or unexpected")
    for name, expected in captures.items():
        path = proof / name
        require(path.stat().st_size > 0 and digest(path) == expected, "Native capture bytes changed: " + name)


def compile_probe(java_home: Path, work: Path, core: Path) -> Path:
    jars = [core, *sorted((work / "libraries").rglob("*.jar")), *sorted((work / "versions").rglob("*.jar"))]
    require(len(jars) > 2, "Native server classpath incomplete")
    classes = work / "probe-classes"
    classes.mkdir()
    result = subprocess.run([str(java_home / "bin/javac"), "--release", "21", "-encoding", "UTF-8",
                             "-proc:none", "-cp", os.pathsep.join(map(str, jars)), "-d", str(classes),
                             str(HERE / "NativeRuneOutputProbe.java")], capture_output=True, text=True, timeout=120)
    (work / "compile.log").write_text(result.stdout + result.stderr)
    require(result.returncode == 0, "Native rune probe compilation failed; inspect compile.log")
    descriptor = ("name: NativeRuneOutputProbe\nversion: 1.0.0\n"
                  "main: io.github.wickidcow.validation.NativeRuneOutputProbe\n"
                  "api-version: 1.21.11\nfolia-supported: true\ndepend: [Slimefun]\n"
                  "commands:\n  runeoutputprobe:\n    description: Disposable native rune output proof\n")
    target = work / "plugins" / (PLUGIN + ".jar")
    entries = {"plugin.yml": descriptor.encode()}
    entries.update({path.relative_to(classes).as_posix(): path.read_bytes() for path in classes.rglob("*.class")})
    with zipfile.ZipFile(target, "x", compression=zipfile.ZIP_DEFLATED) as jar:
        for name, content in sorted(entries.items()):
            entry = zipfile.ZipInfo(name, (1980, 1, 1, 0, 0, 0))
            entry.compress_type = zipfile.ZIP_DEFLATED
            jar.writestr(entry, content)
    return target


def output(native_log: Path, console: Path) -> str:
    texts = [console.read_text(errors="replace")]
    if native_log.is_file():
        texts.append(native_log.read_text(errors="replace"))
    require(not any(BAD_LOG.search(text) for text in texts), "Native rune probe recorded a runtime failure")
    return "\n".join(texts)


def wait(process, native_log: Path, console: Path, predicate, label: str, timeout: int) -> None:
    deadline = time.monotonic() + timeout
    while process.poll() is None and time.monotonic() < deadline:
        if predicate(output(native_log, console)):
            require(process.poll() is None and time.monotonic() < deadline, "Late native completion: " + label)
            return
        time.sleep(0.2)
    raise RuntimeError("Native rune probe timed out: " + label)


def run(args) -> dict:
    common = helpers()
    metadata = json.loads(args.core_metadata.read_text())
    version = common.validate_core(args.core, metadata, args.expected_source)
    require(re.fullmatch(r"[0-9a-f]{64}", args.server_sha256) is not None
            and digest(args.server_jar) == args.server_sha256, "Native server checksum mismatch")
    java_home = args.java_home.resolve(strict=True)
    runtime_home = (args.runtime_java_home or args.java_home).resolve(strict=True)
    require((java_home / "bin/javac").is_file() and (runtime_home / "bin/java").is_file(), "Native JDK/runtime missing")
    work = args.work_dir.absolute()
    require(not work.exists() and not work.is_symlink() and work.parent.is_dir(), "Refusing existing native fixture")
    source_hash = digest(HERE / "NativeRuneOutputProbe.java")
    work.mkdir()
    plugins = work / "plugins"
    plugins.mkdir()
    core = plugins / "Slimefun-Legacy-rune-probe.jar"
    shutil.copy2(args.core, core)
    shutil.copy2(args.server_jar, work / "server.jar")
    common.prepare_cache(work / "server.jar", work, args.server_cache)
    java = runtime_home / "bin/java"
    with (work / "bootstrap.log").open("w") as log:
        initialized = subprocess.run([str(java), "-jar", "server.jar", "--version"], cwd=work,
                                     stdout=log, stderr=subprocess.STDOUT, timeout=240)
    require(initialized.returncode == 0, "Native launcher initialization failed")
    probe = compile_probe(java_home, work, core)
    probe_hash = digest(probe)
    shutil.copy2(HERE / "NativeRuneOutputProbe.java", work / "NativeRuneOutputProbe.java")
    (work / "eula.txt").write_text("eula=true\n")
    with socket.socket() as listener:
        listener.bind(("127.0.0.1", 0))
        port = listener.getsockname()[1]
    settings = {"server-ip": "127.0.0.1", "server-port": port, "online-mode": "false",
                "level-name": "rune-output-probe-world", "level-type": "minecraft:flat",
                "generator-settings": '{"layers":[{"block":"minecraft:bedrock","height":1},{"block":"minecraft:stone","height":2},{"block":"minecraft:grass_block","height":1}],"biome":"minecraft:plains","structures":{}}',
                "view-distance": 2, "simulation-distance": 2, "spawn-protection": 0,
                "enable-rcon": "false", "enable-query": "false", "max-players": 1,
                "white-list": "true", "pause-when-empty-seconds": -1}
    (work / "server.properties").write_text("".join(f"{key}={value}\n" for key, value in settings.items()))
    (work / "whitelist.json").write_text("[]\n")
    (work / "bukkit.yml").write_text("settings:\n  allow-end: false\n")
    (work / "config").mkdir(exist_ok=True)
    (work / "config/paper-global.yml").write_text("threaded-regions:\n  threads: 2\n")
    (plugins / "Slimefun").mkdir()
    (plugins / "Slimefun/config.yml").write_text("options:\n  auto-update: false\nstability:\n  item-doctor:\n    enabled: false\n")
    (plugins / "bStats").mkdir()
    (plugins / "bStats/config.yml").write_text("enabled: false\n")
    token = str(uuid.uuid4())
    properties = {"token": token, "source": args.expected_source, "version": version,
                  "software": args.software, "minecraft": args.minecraft, "build": args.build}
    command = [str(java), "-Xms256M", "-Xmx1G", "-Dterminal.jline=false", "-Dterminal.ansi=false",
               *[f"-Dsfl.native.rune.{key}={value}" for key, value in properties.items()], "-jar", "server.jar", "--nogui"]
    console, native_log = work / "console.log", work / "logs/latest.log"
    native_log.unlink(missing_ok=True)
    proof = plugins / PLUGIN
    evidence = proof / "result.json"
    with console.open("w") as log:
        process = subprocess.Popen(command, cwd=work, stdin=subprocess.PIPE, stdout=log,
                                   stderr=subprocess.STDOUT, text=True)
        try:
            wait(process, native_log, console, lambda text: "Done (" in text, "startup", 300)
            process.stdin.write("runeoutputprobe\n")
            process.stdin.flush()
            wait(process, native_log, console, lambda text: evidence.is_file() and "RUNE_OUTPUT_PROBE PASS" in text,
                 "eight shared transaction cases", 90)
        finally:
            common.stop(process)
    try:
        data = json.loads(evidence.read_text())
        validate_result(data, source=args.expected_source, version=version, software=args.software,
                        minecraft=args.minecraft, build=args.build, token=token)
        validate_captures(proof, data["captures"])
        shutdown = proof / "normal-shutdown.json"
        completion = json.loads(shutdown.read_text())
        common.validate_completion(completion, token, process.returncode)
        output(native_log, console)
        require(native_log.is_file() and "RUNE_OUTPUT_PROBE PASS" in native_log.read_text(), "Native file log proof missing")
        require(digest(core) == metadata["core_sha256"] and digest(work / "server.jar") == args.server_sha256
                and digest(probe) == probe_hash and digest(HERE / "NativeRuneOutputProbe.java") == source_hash
                and digest(work / "NativeRuneOutputProbe.java") == source_hash, "Native inputs changed during execution")
        return {"schema": 1, "status": "PASS", "source_commit": args.expected_source,
                "core_sha256": metadata["core_sha256"], "core_version": version, "server_sha256": args.server_sha256,
                "probe_sha256": probe_hash, "probe_source_sha256": source_hash, "native": data,
                "normal_shutdown": completion, "normal_shutdown_exit_code": process.returncode,
                "console_sha256": digest(console), "native_log_sha256": digest(native_log),
                "native_result_sha256": digest(evidence), "normal_shutdown_sha256": digest(shutdown),
                "limits": "Native shared commit and controlled spawn/removal listeners only; no player/drop-handler/delay, moving-region, historical-data or general third-party transaction claim."}
    except Exception as failure:
        if getattr(args, "retain_stopped_failure", False):
            # This block runs only after common.stop returned and the console
            # stream closed. Capture the original failure without rerunning it.
            try:
                spec = importlib.util.spec_from_file_location(
                    "rune_failure_capture", HERE / "capture_failure.py")
                capture = importlib.util.module_from_spec(spec)
                spec.loader.exec_module(capture)
                capture.retain_without_masking(
                    work, repo_root=HERE.parents[2], java=java, process=process,
                    failure=failure, expected={"core": metadata,
                        "server_sha256": args.server_sha256, "probe_sha256": probe_hash,
                        "probe_source_sha256": source_hash, "software": args.software,
                        "minecraft": args.minecraft, "build": args.build,
                        "source_commit": args.expected_source})
            except Exception as secondary:
                print("Rune stopped failure retention could not initialize: " + str(secondary), flush=True)
        raise


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    for name in ("core", "core-metadata", "server-jar", "java-home", "work-dir"):
        parser.add_argument("--" + name, type=Path, required=True)
    parser.add_argument("--runtime-java-home", type=Path)
    parser.add_argument("--server-cache", type=Path)
    parser.add_argument("--expected-source", required=True)
    parser.add_argument("--server-sha256", required=True)
    parser.add_argument("--software", choices=("Paper", "Folia"), required=True)
    parser.add_argument("--minecraft", choices=("1.21.11", "26.3"), required=True)
    parser.add_argument("--build", required=True)
    parser.add_argument("--allow-disposable-writes", action="store_true", required=True)
    parser.add_argument("--retain-stopped-failure", action="store_true")
    args = parser.parse_args()
    require(re.fullmatch(r"[1-9][0-9]*", args.build) is not None, "Native build must be a positive integer")
    report = run(args)
    (args.work_dir / "verification.json").write_text(json.dumps(report, indent=2) + "\n")
    print(json.dumps(report, indent=2))
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
