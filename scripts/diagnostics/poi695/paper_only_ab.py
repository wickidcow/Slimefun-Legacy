#!/usr/bin/env python3
"""Isolated Paper-only POI #695 experiment. NEVER used as a release gate.

Two arms clone one stopped, seeded bootstrap world. Both use the same exact
pinned Paper 26.3/273 binary. One forceloads (256,256) on demand; the other
first tries to generate a 9x9 square, flushes it, removes its forced tickets,
and only if *all* 81 chunks are saved FULL runs the same one-chunk request.
Every Java exit and complete shutdown console is retained without allowlisting.
This cannot prove the original Slimefun getChunkAt caller's behavior.
"""
from __future__ import annotations

import argparse
from collections import Counter
import gzip
import hashlib
import json
from pathlib import Path
import re
import shutil
import subprocess
import tarfile
import time
import zlib

PINNED_TAR_SHA = "ce2da3730347025913119c97f1e894507f1bc2e052f07664b257475363928cfe"
PINNED_PAPER_SHA = "2279e4e07120679c8847eee24565b37494b8189b7fd9f33767a3757f2f041364"
PINNED_PAPER_BYTES = 55322066
SEED = -5989838413632257055
TARGET_CHUNK = 256
GRID_RADIUS = 4
WORLD_NAME = "poi695-world"
POI_MARKERS = re.compile(
    r"\[(?:\d\d:\d\d:\d\d\s+)?(?:ERROR|SEVERE|FATAL)\]|"
    r"Thread failed main thread check|Accessing poi chunk off-main|"
    r"Error executing task on Server|Watchdog Thread|A single server tick took|"
    r"Exception in thread|Could not load plugin|Failed to execute command", re.I
)


def sha(path: Path) -> str:
    h = hashlib.sha256()
    with path.open("rb") as reader:
        for chunk in iter(lambda: reader.read(1024 * 1024), b""):
            h.update(chunk)
    return h.hexdigest()


def require(cond: bool, msg: str) -> None:
    if not cond:
        raise RuntimeError(msg)


def extract_paper(artifact: Path, template: Path) -> dict:
    """Read ONLY pinned Paper runtime files; never restore the failed world."""
    tar_path = artifact / "runtime-state.tar.gz"
    require(tar_path.is_file(), "original stopped-world artifact is missing")
    require(sha(tar_path) == PINNED_TAR_SHA, "stopped-world digest mismatch")
    template.mkdir(parents=True, exist_ok=False)
    count = 0
    paper_seen = False
    with tarfile.open(tar_path, "r:gz") as archive:
        for entry in archive:
            name = entry.name.lstrip("./")
            if name == "runtime/server.jar":
                rel = Path("server.jar")
            elif name.startswith("runtime/libraries/") or name.startswith("runtime/versions/"):
                rel = Path(name.removeprefix("runtime/"))
            else:
                continue
            require(entry.isfile() or entry.isdir(),
                    "non-regular pinned artifact entry is forbidden")
            dest = template / rel
            require(dest.resolve().is_relative_to(template.resolve()), "unsafe archive path")
            if entry.isdir():
                dest.mkdir(parents=True, exist_ok=True)
                continue
            require(entry.size < 128 * 1024 * 1024,
                    "unbounded Paper runtime member")
            dest.parent.mkdir(parents=True, exist_ok=True)
            require(not dest.exists(), "duplicate Paper runtime member: " + str(rel))
            source = archive.extractfile(entry)
            require(source is not None, "unreadable Paper runtime member")
            with source, dest.open("xb") as output:
                shutil.copyfileobj(source, output)
            count += 1
            if rel == Path("server.jar"):
                paper_seen = True
    paper = template / "server.jar"
    require(paper_seen and paper.stat().st_size == PINNED_PAPER_BYTES
            and sha(paper) == PINNED_PAPER_SHA,
            "Paper 26.3/273 bytes differ from genuine POI failing binary")
    require(count > 2, "captured Paper runtime dependencies are incomplete")
    (template / "eula.txt").write_text("eula=true\n", encoding="utf-8")
    (template / "server.properties").write_text(
        "online-mode=false\nserver-ip=127.0.0.1\nserver-port=0\n"
        f"level-name={WORLD_NAME}\nlevel-seed={SEED}\n"
        "max-players=1\nspawn-protection=0\nview-distance=2\n"
        "simulation-distance=2\npause-when-empty-seconds=-1\n"
        "enable-query=false\nenable-rcon=false\n"
        "motd=Paper-only POI695 disposable comparison\n", encoding="utf-8"
    )
    (template / "plugins").mkdir()
    return {"paper_sha256": PINNED_PAPER_SHA, "files": count,
            "source_tar_sha256": PINNED_TAR_SHA}


def single_nbt_status(data: bytes) -> str:
    """Read one top-level Minecraft chunk Status with bounded standard NBT."""
    limit = len(data)
    pos = 0

    def read(n: int) -> bytes:
        nonlocal pos
        require(0 <= n <= limit - pos, "truncated chunk NBT")
        out = data[pos:pos + n]
        pos += n
        return out

    def i16() -> int:
        return int.from_bytes(read(2), "big")

    def i32() -> int:
        return int.from_bytes(read(4), "big", signed=True)

    def string() -> str:
        n = i16()
        require(n < 16384, "invalid NBT string")
        return read(n).decode("utf-8")

    def skip(tag: int, depth: int) -> None:
        require(depth <= 64, "NBT nesting too deep")
        if tag in (1, 2, 3, 4, 5, 6):
            read({1: 1, 2: 2, 3: 4, 4: 8, 5: 4, 6: 8}[tag])
        elif tag in (7, 11, 12):
            n = i32()
            require(n >= 0, "invalid NBT array length")
            read(n * {7: 1, 11: 4, 12: 8}[tag])
        elif tag == 8:
            string()
        elif tag == 9:
            element = read(1)[0]
            n = i32()
            require(0 <= n <= 1000000 and (element != 0 or n == 0),
                    "invalid NBT list")
            for _ in range(n):
                skip(element, depth + 1)
        elif tag == 10:
            while True:
                typ = read(1)[0]
                if typ == 0:
                    break
                string()
                skip(typ, depth + 1)
        else:
            raise RuntimeError(f"unsupported chunk NBT tag {tag}")

    require(read(1) == b"\x0a", "NBT root not a compound")
    string()
    statuses = []
    while True:
        typ = read(1)[0]
        if typ == 0:
            break
        name = string()
        if name == "Status":
            require(typ == 8, "non-string Minecraft chunk Status")
            statuses.append(string())
        else:
            skip(typ, 0)
    require(len(statuses) == 1,
            "missing/duplicate top-level Minecraft chunk Status")
    require(re.fullmatch(r"minecraft:[a-z0-9_]+", statuses[0]) is not None,
            "invalid chunk generation status")
    return statuses[0]


def region_statuses(world: Path, radius: int) -> dict:
    require(0 <= radius <= 8, "pregen radius outside bounded range")
    region = world / "dimensions/minecraft/overworld/region"
    if not region.is_dir():
        region = world / "region"
    require(region.is_dir(), "missing generated overworld region directory")
    files: dict[tuple[int, int], bytes] = {}
    result = {}
    for dx in range(-radius, radius + 1):
        for dz in range(-radius, radius + 1):
            x, z = TARGET_CHUNK + dx, TARGET_CHUNK + dz
            rx, rz = x // 32, z // 32
            key = rx, rz
            if key not in files:
                file = region / f"r.{rx}.{rz}.mca"
                files[key] = file.read_bytes() if file.is_file() else b""
            raw = files[key]
            status = "NOT_SAVED"
            if len(raw) >= 8192:
                position = 4 * ((x % 32) + 32 * (z % 32))
                sector = int.from_bytes(raw[position:position + 3], "big")
                sectors = raw[position + 3]
                if sector and sectors:
                    offset = sector * 4096
                    length = int.from_bytes(raw[offset:offset + 4], "big")
                    require(1 < length <= sectors * 4096 - 4
                            and offset + length + 4 <= len(raw),
                            "invalid region chunk record")
                    method = raw[offset + 4]
                    compressed = raw[offset + 5:offset + 4 + length]
                    if method == 1:
                        decoded = gzip.decompress(compressed)
                    elif method == 2:
                        decoded = zlib.decompress(compressed)
                    elif method == 3:
                        decoded = compressed
                    else:
                        raise RuntimeError(
                            f"unsupported Minecraft region compression {method}")
                    require(len(decoded) <= 16 * 1024 * 1024,
                            "unbounded chunk NBT")
                    status = single_nbt_status(decoded)
            result[f"{x},{z}"] = status
    return {"total": len(result),
            "histogram": dict(Counter(result.values())),
            "central_status": result[f"{TARGET_CHUNK},{TARGET_CHUNK}"],
            "statuses": result}


def audit_log(log: Path, process_code: int, forced_kill: bool,
              marker: str | None = None) -> dict:
    s = log.read_text(encoding="utf-8", errors="replace")
    errors = [line.strip()[:300] for line in s.splitlines()
              if POI_MARKERS.search(line)]
    added = bool(re.search(r"(?i)\bMarked\b.{0,180}force.load", s))
    removed = bool(re.search(r"(?i)\bUnmarked\b.{0,180}force.load", s))
    is_unloaded = bool(re.search(
        r"(?i)(?:not marked for force loading|not force loaded)", s))
    return {"exit_code": process_code,
            "forced_kill": forced_kill,
            "closed_log_sha256": sha(log),
            "forceload_add_observed": added,
            "forceload_remove_observed": removed,
            "forceload_clear_observed": is_unloaded,
            "startup": "Done (" in s,
            "shutdown": "Stopping server" in s,
            "marker_seen": marker is None or marker in s,
            "poi_or_watchdog_faults": errors[:50],
            "fault_line_count": len(errors),
            "complete_clean": process_code == 0 and not forced_kill
              and "Done (" in s and "Stopping server" in s
              and (marker is None or marker in s) and not errors}


def pregeneration_commands() -> list[str]:
    """Require one uniquely acknowledged small chunk request per main-thread turn."""
    coords = [(TARGET_CHUNK + dx, TARGET_CHUNK + dz)
              for dx in range(-GRID_RADIUS, GRID_RADIUS + 1)
              for dz in range(-GRID_RADIUS, GRID_RADIUS + 1)]
    coords.sort(key=lambda pos: (
        max(abs(pos[0] - TARGET_CHUNK), abs(pos[1] - TARGET_CHUNK)),
        pos[0], pos[1]))
    require(len(coords) == 81 and len(set(coords)) == 81,
            "the bounded 9x9 chunk grid changed")
    commands = []
    for index, (x, z) in enumerate(coords):
        px, pz = x * 16, z * 16
        commands.extend((
            f"forceload add {px} {pz}",
            f"forceload remove {px} {pz}",
            f"forceload query {px} {pz}",
            f"say POI695_STEP_{index:03d}",
        ))
    commands.extend(("save-all flush", "say POI695_PREP_DONE"))
    return commands


def run_server(work: Path, java: Path, commands: list[str],
               label: str, timeout: int = 480, *, ready_wait: int = 0) -> dict:
    log = work / (label + ".console.log")
    command = [str(java), "-Dterminal.jline=false",
               "-Dterminal.ansi=false", "-Xms512M", "-Xmx3G",
               "-jar", "server.jar", "--nogui"]
    stop_sent = False
    killed = False
    paced = any(item.startswith("say POI695_STEP_") for item in commands)
    result = {"command": command, "label": label,
              "input_commands": commands, "paced": paced,
              "paced_steps_complete": 0}
    with log.open("w", encoding="utf-8") as output:
        proc = subprocess.Popen(command, cwd=work, stdin=subprocess.PIPE,
                                stdout=output, stderr=subprocess.STDOUT,
                                text=True)
        try:
            deadline = time.monotonic() + timeout
            while time.monotonic() < deadline and proc.poll() is None:
                if "Done (" in log.read_text(encoding="utf-8",
                                            errors="replace"):
                    break
                time.sleep(1)
            else:
                raise RuntimeError("pinned Paper server did not start")
            if ready_wait:
                # This diagnostic delays only the first command, never the stop after its sentinel.
                require(ready_wait == 15, "unexpected command wait")
                ready_at = time.monotonic()
                time.sleep(ready_wait)
                result["ready_wait_seconds"] = time.monotonic() - ready_at
                require(proc.poll() is None and time.monotonic() < deadline, "bootstrap ended before first command")
            if commands:
                require(proc.stdin is not None, "missing Paper stdin")
                for item in commands:
                    proc.stdin.write(item + "\n")
                    proc.stdin.flush()
                    if item.startswith("say POI695_STEP_"):
                        # Never queue the next generating chunk until this
                        # independent console acknowledgement has completed.
                        step_marker = item.split(" ", 1)[1]
                        while time.monotonic() < deadline and proc.poll() is None:
                            if step_marker in log.read_text(
                                    encoding="utf-8", errors="replace"):
                                break
                            time.sleep(0.2)
                        else:
                            raise RuntimeError(
                                "Paper did not acknowledge individual chunk "
                                + step_marker)
                        result["paced_steps_complete"] += 1
                sentinel = next((s.split(" ", 1)[1]
                                 for s in reversed(commands)
                                 if s.startswith("say POI695_")), None)
                require(sentinel is not None,
                        "each experimental arm requires a completion sentinel")
                while time.monotonic() < deadline and proc.poll() is None:
                    if sentinel in log.read_text(encoding="utf-8",
                                                 errors="replace"):
                        break
                    time.sleep(0.2)
                else:
                    raise RuntimeError(
                        "Paper did not process all experiment commands")
            if proc.poll() is None:
                proc.stdin.write("stop\n")
                proc.stdin.flush()
                stop_sent = True
            try:
                proc.wait(timeout=90)
            except subprocess.TimeoutExpired:
                raise RuntimeError("Paper shutdown exceeded 90 seconds")
        except BaseException as exc:
            result["execution_error"] = repr(exc)
        finally:
            if proc.poll() is None:
                killed = True
                proc.kill()
                proc.wait(timeout=20)
            if proc.stdin:
                proc.stdin.close()
            result.update(audit_log(log, proc.returncode, killed,
                next((s.split(" ", 1)[1] for s in reversed(commands)
                      if s.startswith("say POI695_")), None)))
            result["stop_sent"] = stop_sent
    return result


def execute(artifact: Path, destination: Path, java: Path) -> dict:
    require(not destination.exists(),
            "refuse to overwrite existing diagnostic run")
    require(java.is_file(), "explicit Java25 executable required")
    require(destination.resolve().is_relative_to(
            (Path.cwd() / "build").resolve()),
            "experiment must stay inside repository build/ and never "
            "target a production server")
    destination.mkdir(parents=True)
    results = {"schema": "poi695-paper-only-ab-v1",
               "scope": "diagnostic-only, not Slimefun release qualification",
               "seed": SEED, "paper_build": "26.3-273",
               "world": WORLD_NAME,
               "target_chunk": f"{TARGET_CHUNK},{TARGET_CHUNK}",
               "radius": GRID_RADIUS,
               "cases": {}, "outcome": "NOT_COMPLETED"}
    try:
        template = destination / "template"
        results["inputs"] = extract_paper(artifact, template)
        bootstrap = run_server(template, java, [], "bootstrap")
        results["cases"]["bootstrap"] = bootstrap
        require(bootstrap["complete_clean"],
                "Paper-only baseline bootstrap did not exit cleanly")
        results["baseline"] = region_statuses(template / WORLD_NAME, 0)
        # Both arms start from the SAME stopped world bytes.
        on_demand = destination / "on_demand"
        prepared = destination / "pre_generated"
        shutil.copytree(template, on_demand, symlinks=True)
        shutil.copytree(template, prepared, symlinks=True)
        results["cases"]["on_demand"] = run_server(
            on_demand, java,
            ["forceload add 4096 4096", "forceload remove 4096 4096",
             "forceload query 4096 4096",
             "say POI695_ON_DEMAND_DONE"], "on_demand")
        results["cases"]["on_demand"]["regions"] = region_statuses(
            on_demand / WORLD_NAME, GRID_RADIUS)

        # Preparation is a separate, explicitly audited server boot.
        pregeneration = run_server(
            prepared, java, pregeneration_commands(), "pregeneration")
        pregeneration["regions"] = region_statuses(
            prepared / WORLD_NAME, GRID_RADIUS)
        results["cases"]["pregeneration"] = pregeneration

        receipts_ok = lambda row: (
            row["forceload_add_observed"]
            and row["forceload_remove_observed"]
            and row["forceload_clear_observed"])
        if (pregeneration["complete_clean"]
                and pregeneration["paced_steps_complete"] == 81
                and receipts_ok(pregeneration)
                and pregeneration["regions"]["histogram"]
                    == {"minecraft:full": 81}):
            results["cases"]["pre_generated"] = run_server(
                prepared, java,
                ["forceload add 4096 4096", "forceload remove 4096 4096",
                 "forceload query 4096 4096",
                 "say POI695_PRE_GENERATED_DONE"], "pre_generated")
            results["cases"]["pre_generated"]["regions"] = region_statuses(
                prepared / WORLD_NAME, GRID_RADIUS)
            results["outcome"] = "BOTH_ARMS_COMPLETED"
        else:
            results["outcome"] = "PREGENERATION_INCOMPLETE_OR_FAILED"
        results["faults_seen"] = {
            key: value["fault_line_count"]
            for key, value in results["cases"].items()}
        if results["outcome"] == "BOTH_ARMS_COMPLETED":
            if any(not value["complete_clean"]
                   for value in results["cases"].values()):
                results["outcome"] = "COMPLETED_WITH_RUNTIME_FAILURE"
            elif not all(receipts_ok(results["cases"][key])
                         for key in ("on_demand", "pregeneration",
                                     "pre_generated")):
                results["outcome"] = "COMPLETED_WITH_INVALID_COMMAND_RECEIPTS"
    except Exception as exc:
        results["outcome"] = "EXPERIMENT_INFRASTRUCTURE_FAILED"
        results["error"] = repr(exc)
    finally:
        (destination / "result.json").write_text(
            json.dumps(results, sort_keys=True, indent=2) + "\n",
            encoding="utf-8")
    return results


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--artifact", type=Path, required=True)
    parser.add_argument("--out", type=Path, required=True)
    parser.add_argument("--java", type=Path, required=True)
    args = parser.parse_args()
    result = execute(args.artifact.resolve(), args.out.resolve(),
                     args.java.resolve())
    print(json.dumps(
        {k: v for k, v in result.items() if k not in ("cases", "baseline")},
        sort_keys=True, indent=2))
    if result["outcome"] != "BOTH_ARMS_COMPLETED":
        raise SystemExit(1)


if __name__ == "__main__":
    main()
