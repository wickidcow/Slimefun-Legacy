"""Disposable numeric join test. Never points at an existing world.
For native 26.4 use --native-26-4, a pinned Paper or Purpur template and native_26_4.py.
The default 26.3 test uses the bridged clients below.
Prerequisites: Paper #273 template (server.jar + cache + libraries + versions produced by --version), JDK 25,
reviewed live_identity_monitor/client directory copied here with npm ci --ignore-scripts --no-audit --no-fund,
and ViaVersion and ViaBackwards 5.12.3 in bridges/. Only operates on the loopback host.
"""

import argparse
import hashlib
import json
import os
import re
import shutil
import socket
import subprocess
import sys
import time
import zipfile
from contextlib import contextmanager
from itertools import pairwise
from pathlib import Path

HERE = Path(__file__).resolve().parent
parser = argparse.ArgumentParser(description=__doc__)
parser.add_argument("repo", type=Path)
parser.add_argument("java_home", type=Path)
parser.add_argument("source", help="Exact git.source.commit in the core JAR")
parser.add_argument("core", type=Path)
parser.add_argument("template", type=Path)
parser.add_argument("trial", type=Path)
parser.add_argument("--mid-flight", action="store_true", help="Rotate after the first slot changes commit")
parser.add_argument("--native-26-4", action="store_true", help="Use native loopback protocol 778 without Via")
args = parser.parse_args()
REPO, JAVA, SOURCE, CORE, SERVER, ROOT = (
    args.repo,
    args.java_home,
    args.source,
    args.core,
    args.template,
    args.trial,
)
MID_FLIGHT = args.mid_flight
NATIVE = args.native_26_4
JAVA, CORE, SERVER, ROOT = [p.resolve() for p in (JAVA, CORE, SERVER, ROOT)]
HELPERS = REPO / "scripts/runtime/live_identity_monitor"
sys.path.insert(0, str(HELPERS))
import run_probe as monitor


def require(test, reason):
    if not test:
        raise RuntimeError(reason)


def sha(p):
    return hashlib.sha256(p.read_bytes()).hexdigest()


def setup():
    require(re.fullmatch("[a-f0-9]{40}", SOURCE), "Expected pinned source hash")
    with zipfile.ZipFile(CORE) as archive:
        require(archive.namelist().count("git.properties") == 1, "Core requires exactly one git.properties")
        # The shaded core emits canonical key=value entries, one per line. Reject ambiguous
        # duplicate, escaped, folded or alternate source declarations.
        source_values = []
        for line in archive.read("git.properties").decode("latin-1").splitlines():
            if not line.strip() or line.lstrip().startswith(("#", "!")):
                continue
            key, sep, value = line.partition("=")
            require(
                sep and re.fullmatch(r"[A-Za-z0-9_.-]+", key) and not value.endswith("\\"),
                "Noncanonical git.properties",
            )
            if key == "git.source.commit":
                source_values.append(value)
        require(source_values == [SOURCE], "Expected exactly one matching git.source.commit")
    if NATIVE:
        matrix = json.loads((REPO / "compatibility/resource-pack-doctor-runtimes.json").read_text())
        launcher = SERVER / "server.jar"
        digest = sha(launcher)
        matches = [
            row for row in matrix["additional_numeric_runtimes"]
            if re.fullmatch(r"(paper-26[.]4-[0-9]+-alpha|purpur-26[.]4-[0-9]+-experimental)", row["label"])
            and row.get("experimental") is True and row["sha256"] == digest and row["size"] == launcher.stat().st_size
        ]
        require(len(matches) == 1, "Missing or ambiguous 26.4 launcher pin")
        evidence["runtime"] = matches[0]["label"]
        require(sha(HERE / "native_26_4.py") == sha(REPO / "scripts/runtime/numeric_player_upgrade/native_26_4.py"),
                "Unexpected native client")
    else:
        evidence["runtime"] = "Paper 26.3 build 273"
        require(
            sha(SERVER / "server.jar") == "2279e4e07120679c8847eee24565b37494b8189b7fd9f33767a3757f2f041364",
            "Paper mismatch",
        )
        for name in ("clients.js", "package.json", "package-lock.json"):
            require(sha(HERE / "client" / name) == sha(HELPERS / "client" / name), "Unexpected client " + name)
    ROOT.mkdir(exist_ok=False)
    for name in ("server.jar", "libraries", "versions", "cache"):
        src, dst = SERVER / name, ROOT / name
        if src.is_dir():
            shutil.copytree(src, dst)
        else:
            shutil.copy2(src, dst)
    (ROOT / "eula.txt").write_text("eula=true\n")
    with socket.socket() as listener:
        listener.bind(("127.0.0.1", 0))
        port = listener.getsockname()[1]
    monitor.write_server_config(ROOT, port)
    plugins = ROOT / "plugins"
    sf = plugins / "Slimefun"
    sf.mkdir(parents=True)
    evidence["test_only_bridges"] = [] if NATIVE else monitor.stage_bridges(plugins, HERE / "bridges")
    if NATIVE:
        (plugins / "bStats").mkdir()
        (plugins / "bStats/config.yml").write_text("enabled: false\n")
    shutil.copy2(CORE, plugins / "Slimefun.jar")
    require(sha(plugins / "Slimefun.jar") == evidence["core_sha256"], "Core changed during setup")
    (sf / "config.yml").write_text(
        "options:\n  auto-update: false\nstability:\n  item-doctor:\n    enabled: false\n"
    )
    (sf / "configSFLAddons.yml").write_text("resource-pack:\n  enabled: false\n  ownership-mode: external\n")
    (sf / "item-models.yml").write_text("STEEL_INGOT: 0\nBRONZE_INGOT: 99123\n")
    fixture = plugins / "NumericJoinProbe"
    fixture.mkdir()
    (fixture / "disposable.enabled").touch()
    if MID_FLIGHT:
        (fixture / "mid-flight.enabled").touch()
    classes = ROOT / "classes"
    classes.mkdir()
    cp = [CORE, *sorted((ROOT / "libraries").rglob("*.jar"))]
    subprocess.run(
        [
            JAVA / "bin/javac",
            "--release",
            "21",
            "-cp",
            os.pathsep.join(map(str, cp)),
            "-d",
            classes,
            HERE / "NumericJoinProbe.java",
        ],
        check=True,
    )
    if NATIVE:
        descriptor = (HERE / "plugin.yml").read_text()
        dependencies = "depend: [Slimefun, ViaVersion, ViaBackwards]"
        require(descriptor.count(dependencies) == 1, "Unexpected probe dependencies")
        (classes / "plugin.yml").write_text(descriptor.replace(dependencies, "depend: [Slimefun]"))
    else:
        shutil.copy2(HERE / "plugin.yml", classes / "plugin.yml")
    subprocess.run([JAVA / "bin/jar", "cf", plugins / "NumericJoinProbe.jar", "-C", classes, "."], check=True)
    evidence["server_sha256"] = sha(SERVER / "server.jar")
    evidence["probe_sha256"] = sha(plugins / "NumericJoinProbe.jar")
    return port


def command(p, text):
    p.stdin.write(text + "\n")
    p.stdin.flush()


def wait(p, marker, timeout=130, client=None):
    end = time.monotonic() + timeout
    while time.monotonic() < end:
        output = log.read_text(errors="replace")
        require(
            "NUMERIC_JOIN_FAIL" not in output and "Error occurred while enabling" not in output,
            "Native fixture error",
        )
        require(
            p.poll() is None and (client is None or client.poll() is None),
            "Process exited waiting for " + marker,
        )
        if marker in output:
            return
        time.sleep(0.15)
    raise TimeoutError(marker)


@contextmanager
def boot(index):
    global log
    log = ROOT / f"console-{index}.log"
    print("Boot", index, flush=True)
    with log.open("w") as out:
        p = subprocess.Popen(
            [
                JAVA / "bin/java",
                "-Xms384M",
                "-Xmx1060M",
                "-XX:ActiveProcessorCount=3",
                "-Dterminal.jline=false",
                "-Dterminal.ansi=false",
                "-jar",
                "server.jar",
                "--nogui",
            ],
            cwd=ROOT,
            stdin=subprocess.PIPE,
            stdout=out,
            stderr=subprocess.STDOUT,
            text=True,
        )
        try:
            wait(p, "Done (")
            time.sleep(4)
            yield p
        finally:
            if p.poll() is None:
                command(p, "stop")
                try:
                    p.wait(timeout=90)
                except subprocess.TimeoutExpired:
                    p.kill()
                    p.wait()
                    raise
    output = log.read_text(errors="replace")
    require(p.returncode == 0 and "All RegionFile I/O tasks to complete" in output, "Shutdown missing")
    require(
        output.count("Resource-pack Doctor pass:") == (1 if index < 3 else 0), "Unexpected number of sweeps"
    )
    require(
        not re.search(
            r"NUMERIC_JOIN_FAIL|Exception in thread|\bSEVERE\]|\bFATAL\]|Server thread dump|Thread failed main thread check|Could not pass event|generated an exception|NoSuchMethodError|NoClassDefFoundError|Error occurred while disabling",
            output,
        ),
        "Server failure",
    )
    if NATIVE:
        software, version, build, _ = evidence["runtime"].split("-")
        require("moved too quickly!" not in output and "DecoderException" not in output,
                "Native position or protocol error")
        require(f"This server is running {software.title()} version {version}-{build}-" in output,
                "Unexpected running 26.4 server")
    errors = [line for line in output.splitlines() if " ERROR]" in line]
    for line in errors:
        require(
            "PaperVersionFetcher" in line or "Error obtaining version information" in line,
            "Unexpected server error: " + line,
        )
    evidence["boots"].append(
        {
            "boot": index,
            "console_sha256": sha(log),
            "native_sha256": sha(ROOT / "logs/latest.log"),
            "paper_version_fetch_errors": len(errors),
        }
    )


def journal():
    paths = list((ROOT / "plugins/Slimefun/backups").glob("resource-pack-doctor/*/items.tsv"))
    require(len(paths) <= 1, "Expected at most one journal")
    return sha(paths[0]) if paths else None


def check(p, stage):
    before = journal()
    command(p, "numericjoinprobe " + stage)
    wait(p, "NUMERIC_JOIN_ARMED " + stage, timeout=20)
    path = ROOT / (stage + ".client.log")
    with path.open("w") as out:
        executable = [sys.executable, "-B", HERE / "native_26_4.py"] if NATIVE else ["node", HERE / "client/clients.js"]
        client = subprocess.Popen(
            [*executable, str(port)], cwd=ROOT, stdout=out, stderr=subprocess.STDOUT
        )
        try:
            wait(p, "NUMERIC_JOIN_PASS " + stage + " ", timeout=60, client=client)
        finally:
            if client.poll() is None:
                client.terminate()
                try:
                    client.wait(timeout=15)
                except subprocess.TimeoutExpired:
                    client.kill()
                    client.wait()
                    raise
    require(client.returncode == 0, "Client exit")
    clientlog = path.read_text(errors="replace")
    require(not re.search("LIVE_MONITOR_CLIENT_(ERROR|KICK|ENDED)", clientlog), "Client failed")
    for name in monitor.PLAYERS:
        wait(p, "QUIT_NATIVE " + stage + " " + name, timeout=15)
        require(clientlog.count("LIVE_MONITOR_CLIENT_LOGIN " + name) == 1, "Client login absent")
        if NATIVE:
            require(clientlog.count("NATIVE_POSITION " + name) == 1, "Native position acknowledgement absent")
    output = log.read_text(errors="replace")
    joins = [int(v) for v in re.findall(r"JOIN_NATIVE " + stage + r" DoctorProbe[AB] tick=(\d+)", output)]
    require(len(joins) == 2, "Missing server login")
    expected = 124 if stage not in ("seed", "disabled", "rotated") else 0
    matches = re.findall(
        r"NUMERIC_JOIN_PASS " + stage + r" players=2 stacks=128 items=4160 changed=(\d+) backups=(\d+)",
        output,
    )
    require(len(matches) == 1, "Missing results")
    changed, backup = map(int, matches[0])
    marker = {"stage": stage, "changed": changed, "backups": backup}
    interrupted = MID_FLIGHT and stage == "rotated"
    require(0 < changed <= 16 if interrupted else changed == expected, "Unexpected update total")
    allowance = 16 if MID_FLIGHT and stage not in ("seed", "disabled") else 0
    require(changed <= backup <= changed + allowance, "Unexpected backup count")
    if interrupted or stage == "live":
        require(before != journal() and journal() is not None, "Missing live journal update")
    else:
        require(before == journal(), "Unexpected journal change")
    trace = ROOT / "plugins/NumericJoinProbe" / (stage + ".ticks")
    samples = [
        (int(t), float(d), int(c)) for t, d, c in (line.split() for line in trace.read_text().splitlines())
    ]
    counters = [c for _, _, c in samples]
    require(len(samples) >= 110, "Short sample")
    if interrupted or stage == "live":
        start = 0 if interrupted else evidence["checks"][-1]["summary"]["changed"]
        require(counters[0] == start and counters[-1] == changed, "Live repair count mismatch")
        deltas = [b - a for a, b in pairwise(counters)]
        require(min(deltas) >= 0 and max(deltas) <= 16, "Missed per-tick live bound")
    else:
        require(
            set(counters) == ({124} if stage in ("repeat", "closed") else {0}),
            "Counter changed outside repair or reported errors",
        )
        deltas = [0]
    if interrupted:
        require(
            output.count("NUMERIC_PAUSE commits=") == 1 and sum(d > 0 for d in deltas) == 1,
            "Expected exactly one group of commits before generation replacement",
        )
    elif stage == "rotated":
        require(
            output.count("NUMERIC_WINDOW_ROTATED offset=") == 1,
            "Expected exactly one delayed generation replacement",
        )
    require(all(b[0] == a[0] + 1 for a, b in pairwise(samples)), "Nonconsecutive tick offsets")
    require(all(0 <= v < 1000000 for _, v, _ in samples), "Invalid timings")
    # ServerTickEndEvent values are whole-server milliseconds, including non-Doctor work.
    timings = [v for off, v, _ in samples if 15 <= off <= 95 + max(joins) - min(joins)]
    record = {
        "stage": stage,
        "summary": marker,
        "journal_sha256": journal(),
        "ticks_sha256": sha(trace),
        "clients_sha256": sha(path),
        "joins": joins,
        "max_updates_per_tick": max(deltas),
        "ticks_with_updates": sum(n > 0 for n in deltas),
        "sample_count": len(timings),
        "worst_ms": max(timings),
        "over50": sum(d > 50 for d in timings),
    }
    print(record, flush=True)
    evidence["checks"].append(record)


evidence = {
    "source": SOURCE,
    "mid_flight": MID_FLIGHT,
    "core_sha256": sha(CORE),
    "boots": [],
    "checks": [],
    "client": "26.4 native protocol 778, loopback only" if NATIVE else "26.1 via ViaVersion and ViaBackwards 5.12.3",
    "files": {
        name: sha(HERE / name)
        for name in (
            "NumericJoinProbe.java",
            "plugin.yml",
            "run_numeric_join.py",
            *(("native_26_4.py",) if NATIVE else ("client/clients.js", "client/package-lock.json")),
        )
    },
}
port = setup()
with boot(1) as p:
    check(p, "seed")
    command(p, "sf doctor rp refresh scan")
    wait(p, "Resource-pack Doctor pass:")
    command(p, "sf doctor rp refresh confirm")
    wait(p, "numeric model mappings.")
with boot(2) as p:
    wait(p, "Resource-pack Doctor pass:")
    check(p, "disabled")
    command(p, "sf doctor rp live confirm")
    wait(p, "Live upgrade repair ON until")
    check(p, "rotated")
    check(p, "live")
    check(p, "repeat")
    command(p, "sf doctor rp off")
    wait(p, "Live upgrade repair OFF. Existing changes")
    check(p, "closed")
    command(p, "sf doctor rp live confirm")
    time.sleep(2)
    require(log.read_text().count("Live upgrade repair ON until") >= 2, "Failed to re-enable")
with boot(3) as p:
    wait(p, "Numeric upgrade is idle. Live repair is OFF.")
    check(p, "restart")
require(evidence["core_sha256"] == sha(ROOT / "plugins/Slimefun.jar"), "Core changed")
require(evidence["server_sha256"] == sha(ROOT / "server.jar"), "Server changed")
require(evidence["probe_sha256"] == sha(ROOT / "plugins/NumericJoinProbe.jar"), "Probe changed")
require(
    len({row["journal_sha256"] for row in evidence["checks"][3:]}) == 1, "Live journal changed on restart"
)
require(
    all(sha(HERE / name) == value for name, value in evidence["files"].items()),
    "Harness source changed during validation",
)
for bridge in evidence["test_only_bridges"]:
    require(sha(ROOT / "plugins" / (bridge["name"] + "-5.12.3.jar")) == bridge["sha256"], "Bridge changed")
evidence["status"] = "PASS"
(ROOT / "evidence.json").write_text(json.dumps(evidence, indent=2) + "\n")
print("PASS", ROOT, flush=True)
