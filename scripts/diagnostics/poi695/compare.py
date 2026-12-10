"""Isolate #695 on disposable Paper/Purpur servers. No changes to release probes."""
import hashlib
import json
import os
from pathlib import Path
import re
import shutil
import subprocess
import sys
import time
import zipfile

import run_probe as policy

PINS = {
    "paper-26.3-273": ("main@f9a9898", "stable"),
    "purpur-26.4-2663": ("HEAD@5b02f8e", "experimental"),
}
ARMS = ("helper-off", "helper-on", "beacon-off", "beacon-on")
SEED = -5989838413632257055
PROBE = Path("scripts/runtime/beacon_policy/BeaconTicketProbe.java")
PROBE_SHA = "70a2d9a5e9f8598c0cc7d3cfed6309acb3d3d9fd1c22edf4caae08ebb38a6d32"
HELPER = Path(__file__).with_name("OperatorControl.java")
HELPER_YML = """name: OperatorControl
version: '1.0'
main: audit.OperatorControl
api-version: '1.21.11'
"""
ERROR = re.compile(
    r"\[[^\]\r\n]*(?:ERROR|SEVERE|FATAL)\]|Accessing poi chunk off-main|watchdog|"
    r"thread failed (?:main thread|region) check|BEACON_NATIVE_CHUNK_POLICY_FAIL|"
    r"POI695_CONTROL_FAIL|ticket already absent|could not (?:acquire|release) Resonance Beacon|"
    r"could not load Resonance Beacon chunk", re.I)


def require(ok, reason):
    if not ok:
        raise RuntimeError(reason)


def sha(path):
    with path.open("rb") as handle:
        return hashlib.file_digest(handle, "sha256").hexdigest()


def tree_digest(root):
    items = []
    for path in sorted(root.rglob("*")):
        require(not path.is_symlink(), "linked template entry")
        if path.is_file():
            items.append((str(path.relative_to(root)), sha(path)))
    return hashlib.sha256(json.dumps(items).encode()).hexdigest()


def adapt_probe():
    # Change only the unrelated operator fixture in an ephemeral copy.
    require(sha(PROBE) == PROBE_SHA, "different Beacon fixture")
    source = PROBE.read_text()
    setter = "world.setChunkForceLoaded(EXTERNAL_X, EXTERNAL_Z, true);"
    check = "require(world.isChunkForceLoaded(EXTERNAL_X, EXTERNAL_Z),"
    require(source.count(setter) == source.count(check) == 1, "fixture drift")
    return source.replace(setter, "OperatorControl.observe(world, phase, this, true);").replace(
        check, 'if (!phase.equals("ALWAYS_FIRST")) OperatorControl.observe(world, phase, this, true);\n'
        '                require(world.isChunkForceLoaded(EXTERNAL_X, EXTERNAL_Z)\n'
        '                        == "beacon-on".equals(System.getProperty("poi695.arm")),')


def build_plugin(root, deps, core=None):
    name = "BeaconTicketProbe" if core else "OperatorControl"
    classes = root / ("classes-" + name)
    classes.mkdir()
    sources = [HELPER]
    libraries = list(deps)
    if core:
        probe = root / PROBE.name
        probe.write_text(adapt_probe())
        sources.append(probe)
        libraries.append(core)
    subprocess.run(["javac", "-proc:none", "--release", "21", "-cp", os.pathsep.join(map(str, libraries)),
                    "-d", classes, *sources], timeout=120, check=True)
    path = root / (name + ".jar")
    with zipfile.ZipFile(path, "x", zipfile.ZIP_DEFLATED) as jar:
        for item in classes.rglob("*.class"):
            jar.write(item, item.relative_to(classes).as_posix())
        jar.writestr("plugin.yml", policy.PLUGIN_YML if core else HELPER_YML)
    return path


def verify(log, runtime, arm, phase, code):
    # Called only on the closed console, including all output *after* stop.
    error = ERROR.search(log)
    require(not error, "console error: " + (error.group() if error else ""))
    require(code == 0, f"server exit {code}")
    software, version, build = runtime.split("-")
    revision, channel = PINS[runtime]
    require(log.count(f"This server is running {software.title()} version {version}-{build}-{revision} (") == 1
            and log.count(f"(Implementing API version {version}.build.{build}-{channel})") == 1,
            "wrong server identity")
    template = arm == "template"
    require((template and phase == "initial") or (arm in ARMS and phase in policy.PHASES), "unknown boot")
    beacon = arm.startswith("beacon-")
    markers = ["Starting Minecraft server on 127.0.0.1:0"]
    if beacon:
        markers.append("Enabling Slimefun v4.1.83")
    else:
        require("Enabling Slimefun" not in log and "Disabling Slimefun" not in log, "unexpected core")
    markers.append("Done (")
    require(log.count("POI695_CONTROL_PASS") == int(not template)
            and log.count(policy.PASS) == int(beacon), "wrong receipt count")
    if not template:
        present = str(arm.endswith("-on")).lower()
        markers.append(f"POI695_CONTROL_PASS {arm} {phase} x=144 z=144 present={present} seed={SEED} players=0")
    if beacon:
        ticket = str(phase.startswith("ALWAYS")).lower()
        markers.append(f"{policy.PASS} {phase} ticket={ticket} mode=SINGLE owner=preserved "
                       "players=0 forceLoaded=false regionized=false")
    markers.append("Stopping server")
    if beacon:
        markers.append("Disabling Slimefun v4.1.83")
    markers.append("All RegionFile I/O tasks to complete")
    require(all(log.count(marker) == 1 for marker in markers), "missing or duplicate marker")
    positions = [log.index(marker) for marker in markers]
    require(positions == sorted(positions), "wrong marker order")


def run_phase(folder, evidence, runtime, arm, phase, row):
    path = evidence / f"{arm}-{phase}.log"
    target = "Done (" if arm == "template" else (
        f"{policy.PASS} {phase} " if arm.startswith("beacon-") else f"POI695_CONTROL_PASS {arm} {phase} ")
    start = time.monotonic()
    with path.open("x") as output:
        proc = subprocess.Popen(["java", "-Xms512M", "-Xmx2G", f"-Dpoi695.arm={arm}",
                                 "-jar", "paper.jar", "--nogui"], cwd=folder, stdin=subprocess.PIPE,
                                stdout=output, stderr=subprocess.STDOUT, text=True)
        try:
            while proc.poll() is None and time.monotonic() - start < 330:
                log = path.read_text(errors="replace")
                if target in log and "Done (" in log:
                    row["ready_seconds"] = round(time.monotonic() - start, 3)
                    # Same short, fixed delay for all arms, including the native-only pair.
                    time.sleep(0.25)
                    break
                if ERROR.search(log):
                    break
                time.sleep(0.1)
        finally:
            if proc.poll() is None:
                try:
                    proc.stdin.write("stop\n")
                    proc.stdin.flush()
                    row["stop_seconds"] = round(time.monotonic() - start, 3)
                    proc.wait(timeout=90)
                except (BrokenPipeError, subprocess.TimeoutExpired):
                    row["forced"] = True
                    proc.kill()
                    proc.wait(timeout=20)
            proc.stdin.close()
    log = path.read_text(errors="replace")
    row.update(exit_code=proc.returncode, elapsed_seconds=round(time.monotonic() - start, 3),
               log_sha256=sha(path), poi_off_main=bool(re.search("Accessing poi chunk off-main", log, re.I)))
    verify(log, runtime, arm, phase, proc.returncode)
    require("ready_seconds" in row and "stop_seconds" in row and not row.get("forced"),
            "unexpected exit or timeout")


def setup_template(folder, evidence, runtime, row):
    folder.mkdir()
    shutil.copyfile("candidate/server.jar", folder / "paper.jar")
    with (evidence / "bootstrap.log").open("x") as out:
        subprocess.run(["java", "-jar", "paper.jar", "--version"], cwd=folder, stdout=out,
                       stderr=subprocess.STDOUT, check=True, timeout=300)
    require(not ERROR.search((evidence / "bootstrap.log").read_text(errors="replace")), "bootstrap error")
    (folder / "eula.txt").write_text("eula=true\n")
    (folder / "server.properties").write_text(
        "server-ip=127.0.0.1\nserver-port=0\nonline-mode=false\nmax-players=2\n"
        f"level-name=beacon-native-world\nlevel-seed={SEED}\nlevel-type=minecraft:normal\ngenerate-structures=true\n"
        "spawn-protection=0\nview-distance=2\nsimulation-distance=2\npause-when-empty-seconds=-1\n"
        "enable-rcon=false\nenable-query=false\n")
    metrics = folder / "plugins/bStats"
    metrics.mkdir(parents=True)
    (metrics / "config.yml").write_text("enabled: false\n")
    run_phase(folder, evidence, runtime, "template", "initial", row)
    require((folder / "beacon-native-world/level.dat").is_file(), "missing saved world")
    require(not list((folder / "plugins").glob("*.jar")), "nonempty template plugin directory")
    row["tree_sha256"] = tree_digest(folder)


def run_arm(root, runtime, arm, core, plugin, report):
    folder = root / arm
    row = report["arms"][arm]
    shutil.copytree(root / "template", folder)
    row["tree_sha256"] = tree_digest(folder)
    require(row["tree_sha256"] == report["template"]["tree_sha256"], "template changed")
    plugins = folder / "plugins"
    shutil.copyfile(plugin, plugins / plugin.name)
    expected = {plugin.name: sha(plugin)}
    beacon = arm.startswith("beacon-")
    if beacon:
        shutil.copyfile(core, plugins / "Slimefun-Legacy.jar")
        expected["Slimefun-Legacy.jar"] = report["core"]
        config = plugins / "Slimefun/configSFLAddons.yml"
        config.parent.mkdir()
        with zipfile.ZipFile(core) as jar:
            cfg = jar.read(config.name).decode()
        cfg, n = re.subn(r"(?m)^enabled: false[ \t]*$", "enabled: true", cfg)
        require(n == 1, "expected default disabled")
        config.write_text(cfg)
    row["plugins"] = expected

    def check_inputs():
        require({p.name: sha(p) for p in plugins.glob("*.jar")} == expected, "wrong active plugins")
        require(sha(folder / "paper.jar") == report["server"], "modified server")

    check_inputs()
    for phase in policy.PHASES:
        if beacon:
            policy.set_mode(config, "ALWAYS" if phase.startswith("ALWAYS") else phase)
        (folder / "beacon-policy-phase.txt").write_text(phase)
        boot = row["phases"][phase] = {}
        run_phase(folder, root / "evidence", runtime, arm, phase, boot)
        check_inputs()
        boot["passed"] = True
        print(f"PASS {runtime} {arm} {phase}", flush=True)


def main(runtime, root):
    require(runtime in PINS, "unrecognized server")
    root.mkdir(exist_ok=False)
    evidence = root / "evidence"
    evidence.mkdir()
    core = Path("candidate/Slimefun.jar")
    report = dict(runtime=runtime, seed=SEED, server=sha(Path("candidate/server.jar")), core=sha(core),
                  helper=sha(HELPER), original_probe=sha(PROBE), template={}, arms={}, passed=False)
    require((report["server"], report["core"]) == (os.environ["DIGEST"], os.environ["CORE"]), "bad inputs")
    try:
        template = root / "template"
        setup_template(template, evidence, runtime, report["template"])
        deps = sorted((template / "libraries").rglob("*.jar"))
        helper = build_plugin(root, deps)
        beacon = build_plugin(root, deps, core)
        report["adapted_probe"] = sha(root / PROBE.name)
        for arm in ARMS:
            row = report["arms"][arm] = dict(phases={}, passed=False)
            try:
                run_arm(root, runtime, arm, core, beacon if arm.startswith("beacon-") else helper, report)
                row["passed"] = True
            except Exception as exc:
                # Continue independent copies for diagnosis. Never retry or waive a failed boot.
                row["error"] = str(exc)
                print(f"FAIL {runtime} {arm}: {exc}", flush=True)
        require(all(report["arms"][arm]["passed"] for arm in ARMS), "one or more controls failed")
        report["passed"] = True
    finally:
        (evidence / "result.json").write_text(json.dumps(report, indent=2) + "\n")


if __name__ == "__main__":
    main(sys.argv[1], Path(sys.argv[2]).resolve())
