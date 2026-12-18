#!/usr/bin/env python3
"""Experimental Paper 26.4 two-boot smoke: pinned binary, strict final logs.

Only a newly created disposable world is used. A green result is not
client, full-addon, Folia, production-support or existing-world evidence.
"""
from __future__ import annotations

import argparse
import hashlib
import json
from pathlib import Path
import re
import shutil
import subprocess
import time
import zipfile

FAILURES = re.compile(
    r"\[(?:[^\]\r\n]*[ /])?(?:ERROR|FATAL|SEVERE)\]"
    r"|Accessing poi chunk off-main|Watchdog"
    r"|Error occurred while enabling Slimefun|Could not load .*Slimefun"
    r"|NoClassDefFoundError|NoSuchMethodError|NoSuchFieldError|UnsupportedClassVersionError"
    r"|IncompatibleClassChangeError|AbstractMethodError|VerifyError|ExceptionInInitializerError"
    r"|Thread failed (?:main thread|region) check|Unsupported Minecraft Version"
    r"|Error: Unable to recognize the server Minecraft version",
    re.IGNORECASE,
)
READY = re.compile(r"Done \([0-9.]+s\)!")
DOCTOR_STATUS = re.compile(r"Overall status:\s*(READY|ATTENTION|BLOCKED)\b")
CLEAN = re.compile(r"previous shutdown\s+Clean|Previous clean shutdown:\s*Yes", re.IGNORECASE)


def require(ok, message):
    if not ok:
        raise RuntimeError(message)


def sha(path):
    with path.open("rb") as stream:
        return hashlib.file_digest(stream, "sha256").hexdigest()


def load_pin(path):
    lock = json.loads(path.read_text(encoding="utf-8"))
    version = lock["minecraft"]
    build = lock["build"]
    digest = lock["sha256"]
    require(lock["schema"] == 1 and lock["software"] == "Paper"
            and lock["channel"] == "experimental" and lock["java"] == 25,
            "Incorrect experimental Paper runtime contract")
    require(re.fullmatch(r"26\.4(?:\.1|-(?:rc|pre)-\d+)?", version) is not None
            and type(build) is int and build > 0
            and re.fullmatch(r"[0-9a-f]{64}", digest) is not None, "Invalid Paper pin")
    require(lock["url"] == f"https://fill-data.papermc.io/v1/objects/{digest}/paper-{version}-{build}.jar",
            "Launcher URL and exact pin disagree")
    return lock


def check_launcher_version(output, pin):
    version = re.escape(pin["minecraft"])
    build = pin["build"]
    # Paper RC1 build 32 actually emits just "26.4-rc-1-32-905acab".
    # Accept that exact standalone format or the explicit matching MC suffix.
    # Do not accept a substring of a different build or a contradictory MC label.
    pattern = re.compile(
        rf"{version}-{build}(?:-[a-zA-Z0-9]+)?(?: \(MC:\s*{version}\))?"
    )
    # Count other build lines as well, so an old launcher followed by the
    # expected identity cannot satisfy the single-launcher requirement.
    identities = [line.strip() for line in output.splitlines() if re.match(r"^\d+(?:\.\d+){1,2}-", line.strip())]
    require(len(identities) == 1 and pattern.fullmatch(identities[0]),
            "Launcher did not identify exactly one pinned Paper version/build")
    declared = re.findall(r"\(MC:\s*([^\r\n)]+)\)", output)
    require(all(value.strip() == pin["minecraft"] for value in declared),
            "Launcher reported a contradictory Minecraft version")
    return identities[0]


def core_version(jar):
    with zipfile.ZipFile(jar) as archive:
        descriptor = archive.read("plugin.yml").decode("utf-8")
    match = re.search(r"(?m)^version:\s*['\"]?([0-9]+(?:\.[0-9]+){2})['\"]?\s*$", descriptor)
    require(match is not None, "Cannot identify candidate core plugin version")
    return match.group(1)


def audit_log(output, expected, label, exit_code, forced):
    require(exit_code == 0 and not forced, "Server did not stop normally")
    require(not FAILURES.search(output), "Completed server log contains a runtime error")
    lifecycle = list(re.finditer(r"\b(Enabling|Disabling) Slimefun v(\S+)", output))
    require([event.groups() for event in lifecycle] == [("Enabling", expected), ("Disabling", expected)],
            "Expected one enable and one disable of the exact candidate core")
    ready = READY.search(output)
    require(ready is not None and lifecycle[0].start() < ready.start(), "Server not ready")
    doctor = output.find("Slimefun Upgrade Readiness", ready.end())
    require(doctor >= 0, "Doctor did not execute")
    status = DOCTOR_STATUS.search(output, doctor)
    require(status is not None and status.group(1) != "BLOCKED", "Doctor missing or BLOCKED")
    marker = f"SFL_264_DOCTOR_{label.upper()}_COMPLETE"
    acknowledged = output.find(marker, status.end())
    stop = output.find("Stopping server", acknowledged + len(marker))
    require(acknowledged >= 0 and stop > acknowledged, "Missing ordered command/stop receipt")
    require(lifecycle[1].start() > stop, "Missing normal core disable")
    if label == "second":
        require(CLEAN.search(output[:stop]) is not None, "Clean prior shutdown not observed")
    return {"doctor_status": status.group(1), "previous_clean": label == "second",
            "result": "PASS", "exit_code": exit_code, "forced_kill": forced}


def run_boot(root, java, expected, label, addons=()):
    path = root / f"{label}.console.log"
    process = None
    forced = False
    with path.open("x", encoding="utf-8") as log:
        try:
            process = subprocess.Popen(
                [java, "-Xms512M", "-Xmx2G", "-Dterminal.jline=false", "-Dterminal.ansi=false",
                 "-jar", "server.jar", "--nogui"], cwd=root, stdin=subprocess.PIPE,
                stdout=log, stderr=subprocess.STDOUT, text=True)
            def send(command):
                process.stdin.write(command + "\n")
                process.stdin.flush()
            def wait_for(predicate, timeout):
                deadline = time.monotonic() + timeout
                while time.monotonic() < deadline:
                    output = path.read_text(encoding="utf-8", errors="replace")
                    require(not FAILURES.search(output), "Runtime error during " + label)
                    require(process.poll() is None, "Server exited before native receipt")
                    if predicate(output):
                        return
                    time.sleep(0.5)
                raise RuntimeError("Timed out during " + label)
            wait_for(lambda s: READY.search(s) is not None, 360)
            send("sf doctor upgrade")
            marker = f"SFL_264_DOCTOR_{label.upper()}_COMPLETE"
            send("say " + marker)
            wait_for(lambda s: marker in s and DOCTOR_STATUS.search(s) is not None, 60)
            send("stop")
            try:
                process.wait(timeout=120)
            except subprocess.TimeoutExpired:
                forced = True
                raise RuntimeError("Normal server stop timed out")
        finally:
            if process is not None and process.poll() is None:
                try:
                    process.stdin.write("stop\n")
                    process.stdin.flush()
                    process.wait(timeout=30)
                except (OSError, subprocess.TimeoutExpired):
                    forced = True
                    process.kill()
                    process.wait(timeout=30)
            if process is not None:
                process.stdin.close()
    result = audit_log(path.read_text(encoding="utf-8", errors="replace"),
                       expected, label, process.returncode, forced)
    result["log_sha256"] = sha(path)
    if addons:
        result["addon_enable_receipts"] = audit_addon_log(
            path.read_text(encoding="utf-8", errors="replace"), addons)
    return result


def audit_addon_log(output, addons):
    ready = READY.search(output)
    require(ready is not None, "Missing addon boot readiness")
    stop = output.find("Stopping server", ready.end())
    require(stop >= 0, "Missing normal shutdown")
    before_ready = output[:ready.start()]
    before_stop = output[:stop]
    after_stop = output[stop:]
    receipts = {}
    for addon in addons:
        name, version = addon["name"], addon["version"]
        key = re.escape(name)
        exact_version = re.escape(version)
        enable = rf"Enabling {key} v{exact_version}(?=\s|$)"
        disable = rf"Disabling {key} v[^\s]+"
        require(len(re.findall(enable, before_ready)) == 1
                and len(re.findall(rf"Enabling {key} v[^\s]+", output)) == 1,
                "Missing, duplicate or incorrect addon enable: " + name)
        require(not re.search(disable, before_stop), "Addon disabled before normal STOP: " + name)
        require(len(re.findall(rf"Disabling {key} v{exact_version}(?=\s|$)", after_stop)) == 1,
                "Missing exact addon disable receipt: " + name)
        receipts[name] = version
    return receipts


def check_installed_addons(plugins, addons):
    expected = {"Slimefun.jar", *(addon["jar"] for addon in addons)}
    require({p.name for p in plugins.glob("*.jar")} == expected,
            "Installed addon JAR inventory changed")
    for addon in addons:
        require(sha(plugins / addon["jar"]) == addon["sha256"],
                "Installed addon changed: " + addon["jar"])


def execute(pin, launcher, core, root, java, *, addons=(), cohort=None):
    require(launcher.is_file() and sha(launcher) == pin["sha256"], "Wrong Paper launcher bytes")
    require(core.is_file(), "Missing candidate core")
    expected = core_version(core)
    root.mkdir(parents=True, exist_ok=False)
    report = {"scope": "EXPERIMENTAL_CORE_SMOKE_ONLY", "result": "FAIL", "pin": pin,
              "core_sha256": sha(core), "plugin_version": expected, "boots": {}}
    if cohort is not None:
        report["scope"] = "EXPERIMENTAL_44_ADDON_SMOKE_ONLY"
        report["cohort"] = cohort
    try:
        shutil.copy2(launcher, root / "server.jar")
        plugins = root / "plugins"
        plugins.mkdir()
        shutil.copy2(core, plugins / "Slimefun.jar")
        for addon in addons:
            with (plugins / addon["jar"]).open("xb") as destination:
                destination.write(addon["bytes"])
        check_installed_addons(plugins, addons)
        metrics = plugins / "bStats"
        metrics.mkdir()
        (metrics / "config.yml").write_text("enabled: false\n", encoding="utf-8")
        (root / "eula.txt").write_text("eula=true\n", encoding="utf-8")
        (root / "server.properties").write_text(
            "online-mode=false\nserver-ip=127.0.0.1\nserver-port=0\nlevel-name=paper264-world\n"
            "level-type=minecraft:flat\ngenerate-structures=false\nallow-nether=false\n"
            "generator-settings=" + json.dumps({"biome": "minecraft:plains", "features": False,
                "lakes": False, "layers": [{"block": "minecraft:bedrock", "height": 1},
                {"block": "minecraft:dirt", "height": 2}, {"block": "minecraft:grass_block", "height": 1}]},
                separators=(",", ":")) + "\n"
            "max-players=1\nspawn-protection=0\nview-distance=2\nsimulation-distance=2\n"
            "pause-when-empty-seconds=-1\nenable-query=false\nenable-rcon=false\n", encoding="utf-8")
        (root / "bukkit.yml").write_text("settings:\n  allow-end: false\n", encoding="utf-8")
        with (root / "bootstrap.log").open("x", encoding="utf-8") as log:
            subprocess.run([java, "-jar", "server.jar", "--version"], cwd=root, stdout=log,
                           stderr=subprocess.STDOUT, timeout=360, check=True)
        report["launcher_version"] = check_launcher_version(
            (root / "bootstrap.log").read_text(encoding="utf-8", errors="replace"), pin)
        for label in ("first", "second"):
            require(sha(root / "server.jar") == pin["sha256"], "Launcher changed before " + label)
            check_installed_addons(plugins, addons)
            report["boots"][label] = run_boot(root, java, expected, label, addons)
            check_installed_addons(plugins, addons)
            require(sha(root / "server.jar") == pin["sha256"], "Launcher changed after " + label)
            require(sha(plugins / "Slimefun.jar") == report["core_sha256"],
                    "Installed core changed after " + label)
        require(sha(plugins / "Slimefun.jar") == report["core_sha256"], "Installed core changed")
        report["result"] = "PASS"
    except Exception as exc:
        report["failure"] = str(exc)
        raise
    finally:
        (root / "evidence.json").write_text(json.dumps(report, indent=2) + "\n", encoding="utf-8")
    print(json.dumps(report, indent=2))


def main():
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument("--pin", required=True, type=Path)
    p.add_argument("--launcher", required=True, type=Path)
    p.add_argument("--core", required=True, type=Path)
    p.add_argument("--work-dir", required=True, type=Path)
    p.add_argument("--java", default="java")
    a = p.parse_args()
    execute(load_pin(a.pin), a.launcher.resolve(), a.core.resolve(), a.work_dir.resolve(), a.java)


if __name__ == "__main__":
    main()
