#!/usr/bin/env python3
"""Native Supreme output regression with a separately bound candidate core.

The upstream release-pair witness stays unchanged. Baseline mode accepts only
its exact known first-delivery failure; candidate mode requires full restart
and independent native physical-stack guards.
"""
from __future__ import annotations

import argparse
import gzip
import hashlib
import importlib.util
import io
import json
import os
from pathlib import Path
import re
import shutil
import struct
import subprocess
import time
import uuid
import zipfile

HERE = Path(__file__).resolve().parent
PRODUCER = "SupremeNativeTechProbe"
BINDING = "SupremeCandidateBindings"
PRODUCER_COMMIT = "3f1b6b46850181abb2d76ce23efabdc2fa9af690"
PRODUCER_BLOB = "c591d0ff27f01b32aa29318b1f8686d92cf5af2c"
PRODUCER_SHA = "812bfb884835b49d8349c7b1268e590fc98c87cf12e9863854e5ad19d8461be0"
BASELINE_SOURCE = "07999236e2a66a55fb4fb510c869afc3f19194b4"
BASELINE_SHA = "1be90c31dd69f42c3508e81b5575d38c57cdc12a9aa03923cf4d6774d1dc5f73"
BASELINE_SIZE = 8930873
ADDON_SOURCE = "88f423b1e4df9673b4be46d4f71401b76257fcbf"
ADDON_SHA = "43d43853e3884eb19b41e07bf3a32107a57aed5f3f618c2984c67b01c059b80b"
ADDON_SIZE = 488789
RUNTIMES = {
    "paper-1.21.11-132": ("1.21.11", "132", 21,
        "5ffef465eeeb5f2a3c23a24419d97c51afd7dbb4923ff42df9a3f58bba1ccfba"),
    "paper-26.3-273": ("26.3", "273", 25,
        "2279e4e07120679c8847eee24565b37494b8189b7fd9f33767a3757f2f041364"),
}
VARIANTS = ("rich_name", "rich_lore", "pdc_value", "pdc_type", "identical")
GUARDS = {path + "_" + variant for path in ("menu", "service") for variant in VARIANTS}
REPRESENTATIONS = {name for variant in ("template", "clone", "wrapper", "plain")
                   for name in ("held_" + variant, variant + "_held")}
CLASS_INPUTS = {
    "core": ("Slimefun-Legacy.jar", "io.github.thebusybiscuit.slimefun4.implementation.Slimefun"),
    "menu": ("Slimefun-Legacy.jar", "me.mrCookieSlime.Slimefun.api.inventory.DirtyChestMenu"),
    "service": ("Slimefun-Legacy.jar", "io.github.thebusybiscuit.slimefun4.core.services.ItemStackService"),
    "wrapper": ("Slimefun-Legacy.jar", "io.github.thebusybiscuit.slimefun4.utils.itemstack.ItemStackWrapper"),
    "addon": ("Supreme.jar", "com.github.relativobr.supreme.machine.tech.SafeTechGenerator"),
    "producer_probe": (PRODUCER + ".jar", "audit.SupremeNativeTechProbe"),
    "binding_probe": (BINDING + ".jar", "audit.SupremeCandidateBindings"),
}
BASELINE_FAILURE = ("java.lang.AssertionError: same-ID distinct output changed on first delivery: "
                    "slot=40 amount=8 freshSimilar=false;")
BAD_LOG = re.compile(
    r"NoClassDefFoundError|NoSuchMethodError|AbstractMethodError|IncompatibleClassChangeError|"
    r"UnsupportedClassVersionError|ExceptionInInitializerError|ClassNotFoundException|"
    r"SUPREME_CANDIDATE_BINDINGS_FAIL|Thread failed main thread check|"
    r"Cannot (?:read world|access entity state) asynchronously|"
    r"Exception thrown while executing write task|A error occurred in database thread|"
    r"Error occurred while (?:enabling|disabling) (?:Slimefun|Supreme|SupremeNativeTechProbe|SupremeCandidateBindings)|"
    r"Could not pass event .* to (?:Slimefun|Supreme|SupremeNativeTechProbe|SupremeCandidateBindings)|"
    r"(?:Task #\d+|(?:Async|Entity|Global|Location) task) for "
    r"(?:Slimefun|Supreme|SupremeNativeTechProbe|SupremeCandidateBindings)\b[^\r\n]*generated an exception")


def require(ok: bool, message: str) -> None:
    if not ok:
        raise RuntimeError(message)


def digest(path: Path) -> str:
    require(path.is_file() and not path.is_symlink(), "Expected a regular evidence file: " + str(path))
    return hashlib.sha256(path.read_bytes()).hexdigest()


def helpers():
    spec = importlib.util.spec_from_file_location("supreme_retirement_helpers",
                                                 HERE.parent / "entity_retirement/run_probe.py")
    module = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(module)
    return module


def decode_item(path: Path) -> dict:
    """Decode bounded native GZIP/NBT while preserving every tag's type."""
    with gzip.GzipFile(fileobj=io.BytesIO(path.read_bytes())) as compressed:
        raw = compressed.read(1024 * 1024 + 1)
    require(0 < len(raw) <= 1024 * 1024, "Native item capture is empty/oversized")
    source = io.BytesIO(raw)

    def take(size: int) -> bytes:
        value = source.read(size)
        require(len(value) == size, "Truncated native NBT")
        return value

    def number(fmt: str):
        return struct.unpack(">" + fmt, take(struct.calcsize(">" + fmt)))[0]

    def text():
        return take(number("H")).decode("utf-8")

    def payload(tag: int, depth: int):
        require(depth <= 64, "Native NBT nesting exceeds limit")
        if tag in range(1, 7):
            return number({1: "b", 2: "h", 3: "i", 4: "q", 5: "f", 6: "d"}[tag])
        if tag == 8:
            return text()
        if tag in (7, 11, 12):
            length = number("i")
            require(0 <= length <= 1024 * 1024, "Invalid native NBT array")
            return tuple(number({7: "b", 11: "i", 12: "q"}[tag]) for _ in range(length))
        if tag == 9:
            element = number("B")
            length = number("i")
            require(0 <= length <= 65536 and 0 <= element <= 12, "Invalid native NBT list")
            return (element, tuple(payload(element, depth + 1) for _ in range(length)))
        if tag == 10:
            result = {}
            while True:
                element = number("B")
                if element == 0:
                    return result
                name = text()
                require(name not in result, "Duplicate native NBT field")
                result[name] = (element, payload(element, depth + 1))
        raise RuntimeError("Unknown native NBT tag: " + str(tag))

    require(number("B") == 10, "Native item root is not a compound")
    text()
    result = payload(10, 0)
    require(source.read() == b"", "Trailing native NBT bytes")
    require(result.get("count", (None,))[0] == 3, "Native item count is not an INT")
    return result


def metadata(tree: dict) -> dict:
    return {key: value for key, value in tree.items() if key != "count"}


def validate_producer(proof: Path, *, baseline: bool, restarted: bool = False) -> dict:
    state = (proof / "delivery-state.txt").read_text()
    rows = re.findall(r"^slot=(\d+) amount=(\d+) freshSimilar=(true|false)$", state, re.MULTILINE)
    require(state == "".join(f"slot={s} amount={n} freshSimilar={same}\n" for s, n, same in rows),
            "Unexpected native delivery receipt text")
    require(len({slot for slot, _, _ in rows}) == len(rows), "Duplicate delivery slot")
    before = decode_item(proof / "distinct-before.bin")
    fresh = decode_item(proof / "fresh-reference-before.bin")
    require(before["count"] == (3, 3) and fresh["count"] == (3, 1)
            and metadata(before) != metadata(fresh), "Native negative-control preimage mismatch")
    if baseline:
        require(not restarted and rows == [("40", "8", "false")], "Expected baseline quantity failure absent")
        require((proof / "seed.fail").read_text().strip() == BASELINE_FAILURE
                and {path.name for path in proof.glob("*.fail")} == {"seed.fail"}
                and not list(proof.glob("*.pass")), "Unexpected baseline failure")
        after = decode_item(proof / "delivery-slot-40.bin")
        require(after["count"] == (3, 8) and metadata(after) == metadata(before),
                "Baseline did not reproduce exact metadata assimilation")
        expected = {"distinct-before.bin", "fresh-reference-before.bin", "delivery-slot-40.bin"}
    else:
        require(len(rows) == 2 and rows[0] == ("40", "3", "false")
                and rows[1][1:] == ("5", "true"), "Candidate delivery identity/quantities mismatch")
        require((proof / "seed.pass").read_text() == "PASS\n" and not list(proof.glob("*.fail"))
                and {path.name for path in proof.glob("*.pass")} == (
                    {"seed.pass", "verify.pass"} if restarted else {"seed.pass"}),
                "Candidate producer did not pass")
        expected = {"distinct-before.bin", "fresh-reference-before.bin", "actual-carbonado.bin",
                    "cheat-reference.bin"}
        for slot, amount, similar in rows:
            target = before if similar == "false" else fresh
            for prefix in ("delivery-slot-", "slot-") + (("restart-slot-",) if restarted else ()):
                name = prefix + slot + ".bin"
                expected.add(name)
                tree = decode_item(proof / name)
                require(tree["count"] == (3, int(amount)) and metadata(tree) == metadata(target),
                        "Actual/native restart output changed: " + name)
        actual = decode_item(proof / "actual-carbonado.bin")
        cheat = decode_item(proof / "cheat-reference.bin")
        require(actual["count"] == (3, 5) and metadata(actual) == metadata(fresh)
                and cheat == fresh, "Actual output does not match fresh registered reference")
        if restarted:
            require((proof / "verify.pass").read_text() == "PASS\n", "Missing producer restart success")
    require({p.name for p in proof.glob("*.bin")} == expected, "Missing/unexpected producer capture")
    return {"case": "supreme_tech_generator_actual_output_restart",
            "outcome": "EXPECTED_BASELINE_DEFECT" if baseline else "PASS",
            "fresh_quantity": 0 if baseline else 5, "distinct_quantity": 8 if baseline else 3,
            "restart": restarted, "capture_sha256": {name: digest(proof / name) for name in sorted(expected)}}


def validate_bindings(data: dict, *, token: str, phase: str, mode: str,
                      source: str, version: str, runtime: str) -> None:
    minecraft, build, major, _ = RUNTIMES[runtime]
    require(type(data.get("schema")) is int and data["schema"] == 1
            and data.get("status") == "PASS" and data.get("token") == token
            and data.get("phase") == phase and data.get("mode") == mode, "Foreign/incomplete native receipt")
    require(type(data.get("pid")) is int and data["pid"] > 0, "Missing actual JVM PID")
    require(data.get("core_source") == source and data.get("core_version") == version
            and data.get("addon_version") == "1.0.22", "Loaded plugin source/version mismatch")
    require(data.get("software") == "Paper" and data.get("minecraft") == minecraft
            and data.get("server_version", "").startswith(f"{minecraft}-{build}-")
            and "beta" not in data.get("server_version", "").lower()
            and data.get("java_version", "").startswith(str(major) + "."), "Wrong native runtime")
    require(isinstance(data.get("loaded_binaries"), dict) and set(data["loaded_binaries"]) == set(CLASS_INPUTS),
            "Missing loaded class identities")
    representations = data.get("representations")
    require(isinstance(representations, list) and len(representations) == len(REPRESENTATIONS)
            and {row.get("name") for row in representations} == REPRESENTATIONS,
            "Missing/duplicate stack representation control")
    for row in representations:
        require(row.get("full_meta_equal") is True and row.get("service_similar") is True
                and row.get("inputs_unchanged") is True,
                "Matching native/registered/wrapped representation was rejected")
        left, right = row.get("left_class", ""), row.get("right_class", "")
        held = left if row["name"].startswith("held_") else right
        other = right if row["name"].startswith("held_") else left
        kind = row["name"].replace("held_", "").replace("_held", "")
        expected = ("io.github.thebusybiscuit.slimefun4.utils.itemstack.ItemStackWrapper" if kind == "wrapper"
                    else "org.bukkit.inventory.ItemStack" if kind == "plain"
                    else "io.github.thebusybiscuit.slimefun4.api.items.SlimefunItemStack")
        require(held.endswith(".CraftItemStack") and other == expected, "Wrong stack representation fixture")
        require(("raw_native_result" in row) != ("raw_native_exception" in row),
                "Ambiguous raw platform observation")
        require(type(row["raw_native_result"]) is bool if "raw_native_result" in row
                else row["raw_native_exception"] == "java.lang.ClassCastException",
                "Unexpected raw platform observation")
    guards = data.get("guards")
    captures = data.get("captures")
    require(isinstance(guards, list) and isinstance(captures, dict), "Missing native guards")
    if mode == "baseline":
        require(guards == [] and captures == {}, "Baseline unexpectedly claims candidate guard coverage")
        return
    require(len(guards) == len(GUARDS) and {row.get("name") for row in guards} == GUARDS,
            "Missing/duplicate physical identity guard")
    expected_captures = set()
    for row in guards:
        name = row["name"]
        same = name.endswith("_identical")
        require(row.get("passed") is True and row.get("native_similar") is same
                and row.get("fits") is same and row.get("fit_all") is same
                and row.get("wrapper_forward") is same and row.get("wrapper_reverse") is same,
                "Native capacity/identity guard failed")
        for key, value in (("existing_before", 3), ("incoming_before", 5),
                           ("existing_after", 8 if same else 3), ("remainder", 0 if same else 5)):
            require(type(row.get(key)) is int and row[key] == value, "Native guard quantity mismatch")
        suffixes = ["existing-before", "incoming-before", "existing-after"] + ([] if same else ["remainder"])
        expected_captures.update(phase + "-" + name + "-" + suffix + ".bin" for suffix in suffixes)
    require(set(captures) == expected_captures
            and all(isinstance(value, str) and re.fullmatch(r"[0-9a-f]{64}", value) for value in captures.values()),
            "Missing/invalid native guard capture digest")


def validate_guard_captures(proof: Path, data: dict) -> None:
    captures = data["captures"]
    for name, expected in captures.items():
        require(digest(proof / name) == expected, "Native guard capture changed: " + name)
    for row in data["guards"]:
        prefix = data["phase"] + "-" + row["name"] + "-"
        before = decode_item(proof / (prefix + "existing-before.bin"))
        incoming = decode_item(proof / (prefix + "incoming-before.bin"))
        after = decode_item(proof / (prefix + "existing-after.bin"))
        require(before["count"] == (3, 3) and incoming["count"] == (3, 5), "Wrong guard preimage counts")
        if row["name"].endswith("_identical"):
            require(metadata(before) == metadata(incoming) == metadata(after)
                    and after["count"] == (3, 8), "Ordinary native merge changed metadata")
        else:
            remainder = decode_item(proof / (prefix + "remainder.bin"))
            require(before == after and incoming == remainder and metadata(before) != metadata(incoming),
                    "Rejected native stacks lost metadata")


def validate_shutdown(data: dict, shutdown: dict, *, pid: int, token: str, phase: str, mode: str) -> None:
    require(type(data.get("pid")) is int and data["pid"] == pid, "Native receipt came from a different process")
    require(type(shutdown.get("schema")) is int
            and shutdown == {"schema": 1, "token": token, "phase": phase, "mode": mode,
                             "pid": pid, "server_stopping": True}, "Wrong-boot shutdown receipt")


def validate_readiness(data: dict, *, pid: int, token: str, phase: str, mode: str) -> None:
    fixed = {"schema": 1, "token": token, "phase": phase, "mode": mode, "pid": pid,
             "active_plugin_workers": 0, "zero_worker_samples": 20, "interval_ticks": 1}
    require(set(data) == set(fixed) | {"waited_ticks"}
            and all(data.get(key) == value and type(data[key]) is type(value) for key, value in fixed.items())
            and type(data["waited_ticks"]) is int and 20 <= data["waited_ticks"] <= 1800,
            "Missing/foreign native shutdown readiness")


def verify_loaded_binaries(data: dict, supplied: dict, work: Path) -> dict:
    """Verify actual loaded JARs/classes, including Paper's original-hash remap index."""
    plugins = (work / "plugins").resolve()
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
                and digest(loaded) == observed.get("sha256"), "Loaded plugin JAR differs from observed source")
        row = {"input_sha256": expected["sha256"], "loaded_sha256": observed["sha256"],
               "class_sha256": observed["class_sha256"]}
        if loaded == original.resolve():
            require(observed["sha256"] == expected["sha256"], "Direct runtime bytes differ")
            row["mode"] = "direct"
        else:
            remapped = plugins / ".paper-remapped"
            index_path = remapped / "index.json"
            index = json.loads(index_path.read_text())
            mapped = index.get("hashes", {}).get(expected["sha256"].upper())
            mappings = index.get("mappingsHash")
            require(loaded.parent == remapped.resolve() and mapped == original.name
                    and loaded == (remapped / original.name).resolve()
                    and isinstance(mappings, str) and re.fullmatch(r"[0-9A-Fa-f]{64}", mappings) is not None,
                    "Paper remap index does not bind the supplied original")
            row.update(mode="paper-remapped", index_sha256=digest(index_path), mappings_sha256=mappings.lower())
            shutil.copy2(index_path, work / "evidence" / (data["phase"] + "-paper-remap-index.json"))
        with zipfile.ZipFile(loaded) as archive:
            require(archive.testzip() is None and len(archive.namelist()) == len(set(archive.namelist())),
                    "Invalid/ambiguous loaded plugin archive")
            class_bytes = archive.read(class_name.replace(".", "/") + ".class")
        require(hashlib.sha256(class_bytes).hexdigest() == observed["class_sha256"],
                "Loaded class resource differs from its actual JAR")
        (work / "evidence" / (data["phase"] + "-" + name + ".class")).write_bytes(class_bytes)
        bindings[name] = row
    return bindings


def inspect_log(path: Path, *, baseline: bool) -> dict:
    content = re.sub(r"\x1b\[[0-?]*[ -/]*[@-~]", "", path.read_text(errors="replace"))
    require(not BAD_LOG.search(content), "Unexpected plugin/runtime failure; inspect " + path.name)
    count = content.count("SUPREME_NATIVE_TECH_FAIL")
    require(count == int(baseline), "Unexpected producer failure count")
    if baseline:
        require(content.count(BASELINE_FAILURE) == 1, "Expected baseline failure missing/duplicated")
    lines = content.splitlines()
    environment = []
    for index, line in enumerate(lines):
        if not re.search(r"\b(?:ERROR|SEVERE)\]", line):
            continue
        if baseline and "[SupremeNativeTechProbe]" in line and "SUPREME_NATIVE_TECH_FAIL" in line:
            continue
        if re.search(r"\bERROR\]: Failed to request yggdrasil public key$", line):
            end = index + 1
            while end < len(lines) and not re.match(r"^\[\d\d:\d\d:\d\d\b", lines[end]):
                end += 1
            trace = "\n".join(lines[index + 1:end])
            require("Failed to read from https://api.minecraftservices.com/publickeys" in trace
                    and "java.net.UnknownHostException: api.minecraftservices.com" in trace,
                    "Unexpected authentication service failure")
            environment.append("External api.minecraftservices.com/publickeys DNS unavailable")
            continue
        raise RuntimeError("Unexpected native server/plugin error: " + line)
    return {"external_auth_key_dns_failures": len(environment), "environment_notes": sorted(set(environment))}


def compile_probes(args, work: Path, core: Path, addon: Path) -> dict:
    original = HERE / (PRODUCER + ".java")
    require(digest(original) == PRODUCER_SHA, "Pinned upstream producer probe changed")
    classes = work / "probe-classes"
    classes.mkdir()
    jars = [core, addon, *sorted((work / "libraries").rglob("*.jar")),
            *sorted((work / "versions").rglob("*.jar"))]
    require(len(jars) > 3, "Native compile classpath incomplete")
    result = subprocess.run([str(args.java_home / "bin/javac"), "--release", "21", "-encoding", "UTF-8",
                             "-cp", os.pathsep.join(map(str, jars)), "-d", str(classes), str(original),
                             str(HERE / (BINDING + ".java"))], capture_output=True, text=True, timeout=180)
    (work / "compile.log").write_text(result.stdout + result.stderr)
    require(result.returncode == 0, "Native probe compilation failed; inspect compile.log")
    supplied = {}
    for plugin in (PRODUCER, BINDING):
        descriptor = (f"name: {plugin}\nmain: audit.{plugin}\nversion: '1'\napi-version: '1.21.11'\n"
                      + ("depend: [Slimefun, Supreme]\n" if plugin == PRODUCER
                         else f"depend: [Slimefun, Supreme, {PRODUCER}]\n"))
        entries = {"plugin.yml": descriptor.encode()}
        for path in (classes / "audit").glob(plugin + "*.class"):
            entries[path.relative_to(classes).as_posix()] = path.read_bytes()
        require("audit/" + plugin + ".class" in entries, "Compiled probe class missing")
        target = work / "plugins" / (plugin + ".jar")
        with zipfile.ZipFile(target, "x", compression=zipfile.ZIP_DEFLATED) as archive:
            for name, contents in sorted(entries.items()):
                entry = zipfile.ZipInfo(name, (1980, 1, 1, 0, 0, 0))
                entry.compress_type = zipfile.ZIP_DEFLATED
                archive.writestr(entry, contents)
        supplied[target.name] = {"sha256": digest(target), "size": target.stat().st_size}
        shutil.copy2(HERE / (plugin + ".java"), work / "evidence" / (plugin + ".java"))
        shutil.copy2(target, work / "evidence" / target.name)
    return supplied


def boot(args, work: Path, supplied: dict, token: str, phase: str, version: str) -> dict:
    proof = work / "plugins" / PRODUCER
    binding = work / "plugins" / BINDING
    baseline = args.mode == "baseline"
    log_path = work / ("console-" + phase + ".log")
    properties = {"token": token, "mode": args.mode, "phase": phase,
                  "source": args.expected_source, "version": version}
    command = [str(args.runtime_java_home / "bin/java"), "-Xms256M", "-Xmx1536M",
               "-Dterminal.jline=false", "-Dterminal.ansi=false",
               "-Dsupreme.native.probe=disposable", "-Dsupreme.native.phase=" + phase,
               *["-Dsupreme.candidate." + key + "=" + value for key, value in properties.items()],
               "-jar", "server.jar", "--nogui"]
    with log_path.open("w") as output:
        process = subprocess.Popen(command, cwd=work, stdin=subprocess.PIPE,
                                   stdout=output, stderr=subprocess.STDOUT, text=True)
        try:
            deadline = time.monotonic() + 360
            while time.monotonic() < deadline:
                require(process.poll() is None, "Native server exited before fixture completion")
                require(not list(binding.glob("*-bindings-failure.json")), "Native binding/guard failed")
                failure = proof / (phase + ".fail")
                if failure.exists():
                    require(baseline and phase == "seed" and failure.read_text().strip() == BASELINE_FAILURE,
                            "Unexpected producer failure: " + failure.read_text())
                done = failure.exists() if baseline else (proof / (phase + ".pass")).is_file()
                if done and (binding / (phase + "-bindings.json")).is_file() \
                        and (binding / (phase + "-ready.json")).is_file():
                    break
                time.sleep(0.25)
            else:
                raise TimeoutError("Native Supreme fixture timed out")
        finally:
            helpers().stop(process)
    require(process.returncode == 0, "Native server shutdown was not normal")
    data_path = binding / (phase + "-bindings.json")
    data = json.loads(data_path.read_text())
    validate_bindings(data, token=token, phase=phase, mode=args.mode,
                      source=args.expected_source, version=version, runtime=args.runtime)
    ready_path = binding / (phase + "-ready.json")
    ready = json.loads(ready_path.read_text())
    validate_readiness(ready, pid=process.pid, token=token, phase=phase, mode=args.mode)
    shutdown_path = binding / (phase + "-shutdown.json")
    shutdown = json.loads(shutdown_path.read_text())
    validate_shutdown(data, shutdown, pid=process.pid, token=token, phase=phase, mode=args.mode)
    console_health = inspect_log(log_path, baseline=baseline)
    native_log = work / "logs/latest.log"
    require(native_log.is_file(), "Native server log absent")
    native_health = inspect_log(native_log, baseline=baseline)
    require(console_health == native_health, "Console/native error receipts disagree")
    shutil.copy2(native_log, work / (phase + "-native.log"))
    content = log_path.read_text(errors="replace")
    require(content.count("SUPREME_CANDIDATE_BINDINGS_PASS " + phase) == 1, "Binding marker missing/duplicated")
    require(content.count("SUPREME_CANDIDATE_SHUTDOWN_READY " + phase) == 1, "Shutdown readiness marker absent/duplicated")
    if not baseline:
        require(content.count("SUPREME_NATIVE_TECH_" + phase.upper() + "_PASS") == 1,
                "Producer marker missing/duplicated")
    validate_guard_captures(binding, data)
    binaries = verify_loaded_binaries(data, supplied, work)
    return {"phase": phase, "native": data, "loaded_bindings": binaries, "log_health": native_health,
            "normal_shutdown_exit_code": process.returncode, "shutdown": shutdown,
            "shutdown_readiness": ready, "shutdown_readiness_sha256": digest(ready_path),
            "receipt_sha256": digest(data_path), "shutdown_sha256": digest(shutdown_path),
            "console_sha256": digest(log_path), "native_log_sha256": digest(work / (phase + "-native.log"))}


def run(args) -> dict:
    require(args.allow_disposable_writes, "Disposable fixture authorization is required")
    require(args.runtime in RUNTIMES, "Unknown pinned native runtime")
    core, addon, server = (path.absolute() for path in (args.core, args.addon, args.server_jar))
    if args.mode == "baseline":
        require(args.expected_source == BASELINE_SOURCE and digest(core) == BASELINE_SHA
                and core.stat().st_size == BASELINE_SIZE, "Published v83 baseline mismatch")
        metadata_in = {"schema": 1, "source_commit": BASELINE_SOURCE,
                       "core_sha256": BASELINE_SHA, "core_version": "4.1.83"}
    else:
        require(args.core_metadata is not None, "Candidate source metadata is required")
        metadata_in = json.loads(args.core_metadata.read_text())
    version = helpers().validate_core(core, metadata_in, args.expected_source)
    require(digest(addon) == ADDON_SHA and addon.stat().st_size == ADDON_SIZE, "Official Supreme 1.0.22 mismatch")
    require(digest(server) == RUNTIMES[args.runtime][3], "Pinned Paper launcher mismatch")
    require(args.java_home.joinpath("bin/javac").is_file()
            and args.runtime_java_home.joinpath("bin/java").is_file(), "Compile/runtime JDK unavailable")
    work = args.work_dir.absolute()
    require(not work.exists() and not work.is_symlink() and work.parent.is_dir(),
            "Refusing existing fixture or missing parent")
    work.mkdir()
    (work / "plugins").mkdir()
    (work / "evidence").mkdir()
    shutil.copy2(server, work / "server.jar")
    for source, name in ((core, "Slimefun-Legacy.jar"), (addon, "Supreme.jar")):
        shutil.copy2(source, work / "plugins" / name)
    supplied = {name: {"sha256": digest(work / "plugins" / name),
                      "size": (work / "plugins" / name).stat().st_size}
                for name in ("Slimefun-Legacy.jar", "Supreme.jar")}
    helpers().prepare_cache(server, work, args.server_cache)
    with (work / "bootstrap.log").open("w") as log:
        result = subprocess.run([str(args.runtime_java_home / "bin/java"), "-jar", "server.jar", "--version"],
                                cwd=work, stdout=log, stderr=subprocess.STDOUT, timeout=240)
    require(result.returncode == 0, "Pinned native launcher bootstrap failed")
    supplied.update(compile_probes(args, work, core, addon))
    with zipfile.ZipFile(addon) as archive:
        config = archive.read("config.yml").decode()
    for old, new in (("  base-time-tech-generator: 1800", "  base-time-tech-generator: 3"),
                     ("  tech-generator-max-amount: 64", "  tech-generator-max-amount: 5")):
        require(config.count(old) == 1, "Published fixture config anchor changed")
        config = config.replace(old, new)
    (work / "plugins/Supreme").mkdir()
    (work / "plugins/Supreme/config.yml").write_text(config)
    (work / "eula.txt").write_text("eula=true\n")
    (work / "server.properties").write_text(
        "online-mode=false\nserver-ip=127.0.0.1\nserver-port=0\n"
        "level-name=disposable-supreme-native\nlevel-type=minecraft:flat\n"
        'generator-settings={"layers":[{"block":"minecraft:bedrock","height":1},'
        '{"block":"minecraft:stone","height":2},{"block":"minecraft:grass_block","height":1}],'
        '"biome":"minecraft:plains"}\n'
        "generate-structures=false\nview-distance=2\nsimulation-distance=2\n"
        "spawn-protection=0\nmax-players=1\npause-when-empty-seconds=-1\n")
    (work / "bukkit.yml").write_text("settings:\n  allow-end: false\n")
    token = str(uuid.uuid4())
    seed = boot(args, work, supplied, token, "seed", version)
    proof = work / "plugins" / PRODUCER
    result = validate_producer(proof, baseline=args.mode == "baseline")
    retained = {str(path.relative_to(work)): digest(path)
                for folder in (proof, work / "plugins" / BINDING) for path in folder.glob("*.bin")}
    boots = [seed]
    if args.mode == "candidate":
        verify = boot(args, work, supplied, token, "verify", version)
        require(seed["native"]["pid"] != verify["native"]["pid"], "Restart reused the same JVM")
        require(all(digest(work / name) == expected for name, expected in retained.items()),
                "Restart replaced original native capture bytes")
        result = validate_producer(proof, baseline=False, restarted=True)
        boots.append(verify)
    require(digest(work / "server.jar") == RUNTIMES[args.runtime][3], "Installed server changed")
    output = {"schema": 1, "status": result["outcome"], "source_commit": args.expected_source,
              "core_version": version, "core_sha256": digest(core), "addon_source": ADDON_SOURCE,
              "addon_sha256": ADDON_SHA, "server_sha256": RUNTIMES[args.runtime][3], "runtime": args.runtime,
              "mode": args.mode, "upstream_probe_commit": PRODUCER_COMMIT, "upstream_probe_blob": PRODUCER_BLOB,
              "upstream_probe_sha256": PRODUCER_SHA, "binding_source_sha256": digest(HERE / (BINDING + ".java")),
              "runner_sha256": digest(Path(__file__)),
              "shared_helper_sha256": digest(HERE.parent / "entity_retirement/run_probe.py"), "supplied": supplied,
              "retained_seed_sha256": retained, "producer": result, "boots": boots,
              "limits": "Controlled native registered Supreme CARBONADO generator, configured fixture cycle/output, "
              "physical metadata guards and normal restart. Synthetic distinct items; no authentic AlbionMC history, "
              "connected-client cheat UI, full Cargo route, crash recovery, other generators or Folia claim."}
    (work / "evidence/manifest.json").write_text(json.dumps(output, indent=2) + "\n")
    shutil.copy2(HERE / "run_probe.py", work / "evidence/run_probe.py")
    shutil.copy2(HERE.parent / "entity_retirement/run_probe.py", work / "evidence/entity_retirement_helpers.py")
    return output


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    for name in ("core", "addon", "server-jar", "work-dir", "java-home", "runtime-java-home"):
        parser.add_argument("--" + name, type=Path, required=True)
    parser.add_argument("--core-metadata", type=Path)
    parser.add_argument("--expected-source", required=True)
    parser.add_argument("--runtime", choices=RUNTIMES, required=True)
    parser.add_argument("--mode", choices=("candidate", "baseline"), default="candidate")
    parser.add_argument("--server-cache", type=Path)
    parser.add_argument("--allow-disposable-writes", action="store_true")
    result = run(parser.parse_args())
    print(json.dumps({"status": result["status"], "runtime": result["runtime"],
                      "source_commit": result["source_commit"], "producer": result["producer"]}, indent=2))


if __name__ == "__main__":
    main()
