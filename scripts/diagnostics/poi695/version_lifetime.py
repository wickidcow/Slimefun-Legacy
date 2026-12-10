"""#695 diagnostic only. Fresh default worlds. No Slimefun, addons or released assets."""
from __future__ import annotations

import argparse
import hashlib
import json
import os
from pathlib import Path
import re
import shutil
import subprocess
import zipfile

import matched_ticket_ab as matched
from chunk_status import region_statuses

paper = matched.paper
require = paper.require
OUTPUT = Path("build/poi695-version")
FIXTURE = "d337630b263cdc770f2922fb5af04b816cf04a45"
HELPER = {
    "class_sha256": "2a79f63e757fe0d79ad86cacaf118d8a204f0cfab6a4c3b28d5985179da1ee13",
    "jar_sha256": "6f67edf1c10bf8980795ecec64f8d277db4ae7ea986c5863cca9d5408da78945",
    "source_sha256": "3c18631374a928132ea5763a84f400d35c2ad3232c22abefb7ede54dc2ac0b49",
}
JDK = {
    "java": "119be7dc09c11c805f4face21d268d4b05f807a56d5c6fca1956fc35f6d2c35b",
    "javac": "beece0dfdfa2b16143618ef6ccf5a3ff49114cd9cf217331fc858e8befc4bca2",
    "release": "ecaa39a00171ea6cad126f37360a6584bfc7ed17b5cbefe5257e111cace484db",
}
PINS = {
    "paper-26.3-273": {
        "channel": "STABLE", "bytes": 55322066, "revision": "f9a9898",
        "sha256": "2279e4e07120679c8847eee24565b37494b8189b7fd9f33767a3757f2f041364",
    },
    "paper-26.4-58": {
        "channel": "ALPHA", "bytes": 55541254, "revision": "7996df6",
        "sha256": "395dd5752a5f327f63ad8581fe16ba7145395342a226dccaa4c1a6c8206aab26",
    },
    "purpur-26.4-2663": {
        "channel": "EXPERIMENTAL", "bytes": 58414833, "md5": "4be6f63d384e206d3995deb814ee454b",
        "sha256": "f5eb2580139bdf37a5060e3d21e57261156d12bc67b591578117dbb2cd8015f6",
    },
}


def endpoints(runtime):
    software, version, build = runtime.split("-")
    if software == "paper":
        return (f"https://fill.papermc.io/v3/projects/paper/versions/{version}/builds",
                f"https://fill-data.papermc.io/v1/objects/{PINS[runtime]['sha256']}/{runtime}.jar")
    base = f"https://api.purpurmc.org/v2/purpur/{version}/{build}"
    return base, base + "/download"


def check_metadata(runtime, data):
    software, version, build = runtime.split("-")
    pin = PINS[runtime]
    if software == "paper":
        require(isinstance(data, list) and all(isinstance(r, dict) and type(r.get("id")) is int
                                               for r in data), "invalid Fill response")
        rows = [r for r in data if r["id"] == int(build)]
        require(len(rows) == 1 and rows[0]["channel"] == pin["channel"], "wrong or ambiguous Paper build")
        asset = rows[0]["downloads"]["server:default"]
        require(asset["name"] == runtime + ".jar" and asset["url"] == endpoints(runtime)[1]
                and asset["checksums"]["sha256"] == pin["sha256"] and asset["size"] == pin["bytes"],
                "Paper launcher metadata changed")
    else:
        require(data["project"] == "purpur" and data["version"] == version and str(data["build"]) == build
                and data["result"] == "SUCCESS" and data["metadata"]["type"] == "experimental"
                and data["md5"] == pin["md5"] and data.get("sha256", pin["sha256"]) == pin["sha256"],
                "Purpur launcher metadata changed")


def download(url, path):
    subprocess.run(["bash", "-c", 'source scripts/runtime_download.sh && runtime_download "$1" "$2"',
                    "fetch", url, str(path)], check=True, timeout=600)


def check_server(root, runtime):
    jar, pin = root / "server.jar", PINS[runtime]
    require(jar.is_file() and not jar.is_symlink() and jar.stat().st_size == pin["bytes"]
            and paper.sha(jar) == pin["sha256"], "launcher differs from the reviewed bytes")
    if "md5" in pin:
        with jar.open("rb") as source:
            require(hashlib.file_digest(source, "md5").hexdigest() == pin["md5"], "Purpur checksum mismatch")


def stage(runtime, template, output):
    meta, url = endpoints(runtime)
    file = output / "upstream.json"
    download(meta, file)
    require(0 < file.stat().st_size <= 4194304, "invalid metadata size")
    check_metadata(runtime, json.loads(file.read_bytes()))
    template.mkdir()
    (template / "plugins").mkdir()
    download(url, template / "server.jar")
    check_server(template, runtime)
    with zipfile.ZipFile(template / "server.jar") as archive:
        require(archive.testzip() is None and len(set(archive.namelist())) == len(archive.namelist()),
                "invalid launcher archive")
    # Same default terrain, structures, seed and loopback configuration as #701.
    (template / "eula.txt").write_text("eula=true\n")
    (template / "server.properties").write_text(
        "online-mode=false\nserver-ip=127.0.0.1\nserver-port=0\n"
        f"level-name={paper.WORLD_NAME}\nlevel-seed={paper.SEED}\n"
        "max-players=1\nspawn-protection=0\nview-distance=2\nsimulation-distance=2\n"
        "pause-when-empty-seconds=-1\nenable-query=false\nenable-rcon=false\n"
        "motd=Paper-only POI695 disposable comparison\n")
    return {"url": url, "metadata_url": meta, "metadata_sha256": paper.sha(file), **PINS[runtime]}


def faults(text):
    return [line for line in text.splitlines() if paper.POI_MARKERS.search(line)
            or matched.full.native.BAD_LOG.search(line) or re.search(r"\b(ERROR|FATAL|SEVERE)\]", line)]


def check_reference(prior):
    log = prior / "ticket/ticket.console.log"
    result = prior / "result.json"
    require(paper.sha(result) == "5fa4d380649db416fac43741fb95227d58356b0ccff47350cd4d5ee57a8df72a",
            "wrong historical job receipt")
    original = json.loads(result.read_text())
    case = original["cases"]["ticket"]
    old = paper.audit_log(log, case["exit_code"], case["forced_kill"], "POI695_ACK_TICKET")
    text = log.read_text()
    require(original["outcome"] == "POI_FAILURE" and case["accepted"] is False
            and old["closed_log_sha256"] == case["closed_log_sha256"]
            and old["exit_code"] == 0 and not old["forced_kill"] and not old["complete_clean"]
            and text.index("POI695_PAIR PASS ticket") < text.index("Stopping server")
            < text.index("POI695_PAIR REMOVE true") < text.index("Accessing poi chunk off-main")
            and len(matched.minimal.POI_PRIMARY.findall(text)) == 2 and faults(text),
            "the historical negative was lost or accepted")
    require(original["helper"] == HELPER and paper.sha(prior / "compiled" / matched.HELPER) == HELPER["jar_sha256"]
            and paper.sha(matched.HERE / "MatchedTicketProbe.java") == HELPER["source_sha256"],
            "wrong historical helper")
    return {"run_id": 48539219104, "artifact_id": 16401774034, "original_result_sha256": paper.sha(result),
            "rejected": True, "primary_poi_events": 2, "closed_log_sha256": paper.sha(log),
            "fault_lines": faults(text), "exit_code": 0}


def identity(text, runtime):
    software, version, build = runtime.split("-")
    pin = PINS[runtime]
    banners = re.findall(r"(?m)This server is running (.+?) version (.+?) \(Implementing API version (.+?)\)$", text)
    require(len(banners) == 1, "missing or duplicate server identity")
    name, desc, api = banners[0]
    require(name == software.title() and desc.startswith(f"{version}-{build}-")
            and api == f"{version}.build.{build}-{pin['channel'].lower()}", "wrong software, build or API")
    if "revision" in pin:
        require(desc.startswith(f"{version}-{build}-main@{pin['revision']} ("), "wrong Paper source")
    require(text.count(f"[bootstrap] Loading {name} {desc} for Minecraft {version}") == 1
            and text.count("Starting Minecraft server on 127.0.0.1:0") == 1, "wrong bootstrap or bind")
    return {"software": name, "build": desc, "api": api}


def audit(text, row, runtime, world, loaded=None):
    label = row["label"]
    arm = label in matched.MODES
    require(arm or label in matched.BOOTS, "unknown phase")
    lines = text.splitlines()
    events = [(i, s.split(matched.PREFIX, 1)[1]) for i, s in enumerate(lines) if matched.PREFIX in s]
    row["helper_events"] = [message for _, message in events]
    row["fault_lines"] = faults(text)
    row["primary_poi_events"] = len(matched.minimal.POI_PRIMARY.findall(text))
    row["identity"] = identity(text, runtime)
    row["workers"] = [s for s in lines if "worker threads" in s]
    require(row["stop_sent"] is True and row["forced_kill"] is False and row["exit_code"] == 0
            and "execution_error" not in row and row["ready_wait_seconds"] >= 15, "incomplete run")
    counts = re.findall(r"\[PluginInitializerManager\] Initialized (\d+) plugins?\b", text)
    if loaded is not None:
        loaded.audit_plugins(text, row, counts, arm)
    else:
        # With no plugins some versions emit no count. The filesystem and enable
        # log are also checked on both sides of every boot.
        require(counts == ["1"] if arm else counts in ([], ["0"]), "wrong initialized plugin count")
        plugins = re.findall(r"(?m)\] Enabling (\S+) v\S+\s*$", text)
        require(plugins == (["POI695MatchedTicket"] if arm else []), "unexpected enabled plugins")

    def only(fragment):
        positions = [i for i, line in enumerate(lines) if fragment in line]
        require(len(positions) == 1, "missing or duplicate " + fragment)
        return positions[0]

    ready = only("Done (")
    ack = only("POI695_ACK_" + label.upper())
    stop = only("Stopping server")
    saved = only("Halted I/O scheduler for world 'minecraft:overworld'")
    require(ready < ack < stop < saved < only("All RegionFile I/O tasks to complete")
            < only("Awaiting termination of I/O pool"), "wrong shutdown sequence")
    if arm:
        row["world"] = matched.attest(row["helper_events"], label, world)
        require(all("[POI695MatchedTicket] " + matched.PREFIX in lines[i] for i, _ in events)
                and only("Enabling POI695MatchedTicket v1.0.0") < events[0][0] < ready < events[1][0]
                and events[-2][0] < ack < stop < only("Disabling POI695MatchedTicket v1.0.0")
                < events[-1][0] < saved, "wrong helper provenance or timing")
    else:
        require(not events, "helper ran during bootstrap")
    require(row["complete_clean"] is True and not row["fault_lines"] and row["primary_poi_events"] == 0,
            "completed log failed strict runtime checks")


def phase(work, output, java, runtime, label, world=None, loaded=None):
    arm = label in matched.MODES
    plugins = {matched.HELPER: HELPER["jar_sha256"]} if arm else {}
    if loaded is not None:
        plugins.update(loaded.jars)
    check_server(work, runtime)
    matched.verify_jars(work, plugins)
    bootstrap = ["sf doctor upgrade"] if loaded is not None else []
    commands = (["poi695pair " + label] if arm else bootstrap) + ["say POI695_ACK_" + label.upper()]
    row = paper.run_server(work, java, commands, label, timeout=480, ready_wait=15)
    errors = row["errors"] = []
    try:
        log = work / (label + ".console.log")
        require(log.is_file() and not log.is_symlink() and paper.sha(log) == row["closed_log_sha256"],
                "closed console changed")
        audit(log.read_text(), row, runtime, world, loaded)
    except Exception as exc:
        errors.append(repr(exc))
    try:
        check_server(work, runtime)
        matched.verify_jars(work, plugins)
        status = region_statuses(work / paper.WORLD_NAME, 4, runtime)
        row["regions"] = status
        require(status["total"] == len(status["statuses"]) == 81, "incomplete position grid")
        if arm:
            require(status["central_status"] == "minecraft:full", "remote target was not saved FULL")
        else:
            require(status["histogram"] == {"NOT_SAVED": 81}, "remote control already generated")
    except Exception as exc:
        errors.append(repr(exc))
    if arm or errors:
        if any(p.suffix.lower() == ".jar" for p in (work / paper.WORLD_NAME).rglob("*")):
            row["retention_error"] = "refusing to capture a JAR in world data"
        else:
            matched.freeze(work, output, row)
        if "retention_error" in row:
            errors.append(row["retention_error"])
    row["accepted"] = not errors
    return row


def execute(runtime, java, *, loaded=None):
    output = (OUTPUT if loaded is None else Path("build/poi695-loaded")).absolute()
    require(output.resolve() == output and not output.exists() and not output.is_symlink(),
            "require a fresh disposable output under build")
    output.mkdir(parents=True)
    cases = {}
    report = {"schema": "poi695-version-control-v1", "fixture": FIXTURE, "runtime": runtime,
              "seed": paper.SEED, "target": [256, 256], "scope": "matched helper only, no addons or Slimefun",
              "cases": cases, "outcome": "INCOMPLETE"}
    if loaded is not None:
        report.update(schema="poi695-loaded-control-v1", scope="matched helper with Slimefun and 44 addons")
    receipt = output / "result.json"

    def save():
        receipt.write_text(json.dumps(report, indent=2, sort_keys=True) + "\n")

    try:
        report["negative_control"] = check_reference(Path("prior"))
        release = java.parents[1] / "release"
        report["jdk"] = {p.name: paper.sha(p) for p in (release, java, java.with_name("javac"))}
        require(report["jdk"] == JDK, "JDK differs from the historical run")
        shutil.copyfile(release, output / "jdk-release.txt")
        template = output / "template"
        report["launcher"] = stage(runtime, template, output)
        if loaded is not None:
            report["cohort"] = loaded.install(template)
        save()
        for label in matched.BOOTS:
            cases[label] = phase(template, output, java, runtime, label, loaded=loaded)
            save()
            require(cases[label]["accepted"], "unusable bootstrap")
        patched = [p for p in (template / "versions").rglob("*.jar") if ".paper-remapped" not in p.parts]
        require(len(patched) == 1, "ambiguous patched server")
        report["patched_runtime_sha256"] = paper.sha(patched[0])
        if runtime == "paper-26.3-273":
            require(report["patched_runtime_sha256"] == matched.PAPER_RUNTIME, "wrong historical runtime")
        if loaded is not None:
            require(report["patched_runtime_sha256"] == loaded.PATCHED[runtime], "different patched control")
        compiled = output / "compiled"
        report["helper"] = matched.compile_helper(template, compiled, java)
        require(report["helper"] == HELPER, "compiled helper must match the historical control byte for byte")
        manifest = matched.inventory(template)
        baseline = output / "baseline.json"
        baseline.write_text(json.dumps(manifest, sort_keys=True, indent=2) + "\n")
        report["baseline_sha256"] = paper.sha(baseline)
        report["baseline_region"] = cases[matched.BOOTS[-1]]["regions"]
        expected = {**manifest, "plugins/" + matched.HELPER: HELPER["jar_sha256"]}
        for mode in matched.MODES:
            work = output / mode
            shutil.copytree(template, work)
            shutil.copyfile(compiled / matched.HELPER, work / "plugins" / matched.HELPER)
            require(matched.inventory(work) == expected, "incomplete initial clone")
        uid = None
        for mode in matched.MODES:
            work = output / mode
            try:
                require(matched.inventory(work) == expected, "changed clone before command")
                row = phase(work, output, java, runtime, mode, uid, loaded)
                uid = uid or row.get("world")
            except Exception as exc:
                row = {"label": mode, "accepted": False, "errors": [repr(exc)]}
            cases[mode] = row
            save()
        if any(row.get("primary_poi_events") for row in cases.values()):
            report["outcome"] = "POI_FAILURE"
        elif all(row["accepted"] for row in cases.values()):
            report["outcome"] = matched.CLEAN
        else:
            report["outcome"] = "RUNTIME_OR_EVIDENCE_FAILURE"
    except Exception as exc:
        report["setup_or_collection_error"] = repr(exc)
    finally:
        save()
    print(json.dumps(report, sort_keys=True, indent=2))
    return int(report["outcome"] != matched.CLEAN)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("runtime", choices=tuple(PINS))
    args = parser.parse_args()
    raise SystemExit(execute(args.runtime, (Path(os.environ["JAVA_HOME"]) / "bin/java").resolve()))
