#!/usr/bin/env python3
"""Measure startup on disposable modern servers. This is not release or migration evidence."""
import argparse
import hashlib
import json
import os
import re
import shutil
import subprocess
import sys
import time
import zipfile
from pathlib import Path
from urllib.error import HTTPError
from urllib.parse import quote
from urllib.request import Request, urlopen

from verify_runtime_configuration import full_stack_failures

ROOT = Path(__file__).resolve().parents[1]
AGENT = "Slimefun-Legacy-Startup/1.0 (https://github.com/wickidcow/Slimefun-Legacy)"
VALHALLA = "1.10.5"
VALHALLA_VERSION = "ZIyh3jza"
VALHALLA_SHA512 = ("f29e2bb9e4e4ed7086126a384b9c0846d046d14d0c58f83e93b637793eeaaeb3"
                   "6a89f6694a6d8f124693ad0fbc8949d373979e53e8a855fa544dce86603ab6ac")
SPARK_TIMEOUT = "Timed out waiting for world statistics"
FAMILIES = ("paper", "purpur", "leaf", "folia")


def fetch(url, limit=8 << 20):
    if not url.startswith("https://"):
        raise ValueError("HTTPS required")
    for attempt in range(3):
        try:
            with urlopen(Request(url, headers={"User-Agent": AGENT}), timeout=90) as response:
                data = response.read(limit + 1)
                if not response.url.startswith("https://") or not data or len(data) > limit:
                    raise ValueError(f"Invalid download from {url}")
                return data
        except HTTPError as exc:
            if exc.code not in (429, 500, 502, 503, 504) or attempt == 2:
                raise
            print(f"HTTP {exc.code} fetching {url}, retrying", flush=True)
            time.sleep(5 * (attempt + 1))


def install(target, url, digest, algorithm="sha256"):
    data = fetch(url, 128 << 20)
    actual = hashlib.new(algorithm, data).hexdigest()
    if actual != digest.lower():
        raise ValueError(f"Checksum mismatch for {target.name}")
    target.write_bytes(data)
    return actual


def latest_server(software, directory):
    if software == "purpur":
        api = "https://api.purpurmc.org/v2/purpur"
    else:
        host = "dl.leafmc.one" if software == "leaf" else "fill.papermc.io"
        api = f"https://{host}/v3/projects/{software}/versions"
    for version in ("26.4.1", "26.4", "26.3"):
        endpoint = f"{api}/{version}" + ("" if software == "purpur" else "/builds")
        try:
            metadata = json.loads(fetch(endpoint))
        except HTTPError as exc:
            if exc.code != 404:
                raise
            print(f"No {software} {version} download list (404)")
            continue
        if software == "purpur":
            build = int(metadata["builds"]["latest"])
            details = json.loads(fetch(f"{api}/{version}/{build}"))
            if str(details["build"]) != str(build) or details["version"] != version:
                raise ValueError("Unexpected Purpur build")
            # Purpur publishes MD5 as a transfer check. Also record the selected binary's SHA-256.
            install(directory / "server.jar", f"{api}/{version}/{build}/download", details["md5"], "md5")
        else:
            if metadata == []:
                print(f"No {software} {version} builds listed")
                continue
            record = max(metadata, key=lambda r: int(r["id"]))
            build = int(record["id"])
            binary = record["downloads"]["server:default"]
            name = f"{software}-{version}-{build}.jar"
            sha = binary["checksums"]["sha256"]
            url = (f"https://dl-data.leafmc.one/leaf/{version}/{build}/{name}" if software == "leaf"
                   else f"https://fill-data.papermc.io/v1/objects/{sha}/{name}")
            if binary["name"] != name or binary["url"] != url or not re.fullmatch("[a-f0-9]{64}", sha):
                raise ValueError("Unexpected server download metadata")
            install(directory / "server.jar", url, sha)
        digest = hashlib.sha256((directory / "server.jar").read_bytes()).hexdigest()
        print(f"Server {software} {version} build {build} sha256={digest}", flush=True)
        return version
    raise ValueError("No builds on the supported modern lines")


def stage_valhalla(plugins):
    api = "https://api.modrinth.com/v2/project/valhallammo"
    project = json.loads(fetch(api))
    if project.get("source_url") and project["source_url"].rstrip("/").lower() != "https://github.com/athlaeos/valhallammo":
        raise ValueError("Unexpected ValhallaMMO source")
    if project["slug"] != "valhallammo" or not project["title"].lower().startswith("valhallammo"):
        raise ValueError("Unexpected ValhallaMMO project")
    versions = json.loads(fetch(api + "/version"))
    version, = [v for v in versions if v["project_id"] == project["id"]
                and v["version_number"].lstrip("v") == VALHALLA and v["status"] == "listed"]
    binary, = [f for f in version["files"] if f["primary"] and f["filename"].endswith(".jar")]
    prefix = f"https://cdn.modrinth.com/data/{project['id']}/versions/{version['id']}/"
    if version["id"] != VALHALLA_VERSION or binary["hashes"]["sha512"] != VALHALLA_SHA512:
        raise ValueError("ValhallaMMO version or checksum changed")
    if not binary["url"].startswith(prefix):
        raise ValueError("Unexpected ValhallaMMO download")
    target = plugins / "ValhallaMMO.jar"
    digest = install(target, binary["url"], VALHALLA_SHA512, "sha512")
    with zipfile.ZipFile(target) as jar:
        if b"me.athlaeos.valhallammo.ValhallaMMO" not in jar.read("plugin.yml"):
            raise ValueError("Unknown ValhallaMMO main class")
    print(f"ValhallaMMO {VALHALLA} {version['id']} sha512={digest}", flush=True)


def stage_addons(plugins, software, version):
    matrix = ROOT / "compatibility/sfl-addon-release-matrix.json"
    rev = int(json.loads(matrix.read_text())["bundle_revision"])
    manifest = matrix.with_name(f"r{rev}-official-addon-releases.json")
    rows = json.loads(manifest.read_text())["releases"]
    if len(rows) != len(json.loads(matrix.read_text())["addons"]) or not rows:
        raise ValueError("Incomplete published addon manifest")
    if software == "folia":
        rows = [r for r in rows if r["folia_declared"] is True]
    else:
        helper = "prepare_worldedit_runtime.py" if version == "26.3" else "prepare_worldedit_26_4.py"
        args = [sys.executable, str(ROOT / "scripts" / helper), "--minecraft", version, "--output", str(plugins)]
        if version == "26.3":
            args.append("--allow-prerelease")
        subprocess.run(args, check=True)
    names = set()
    for row in rows:
        repo, jar = row["repository"], row["jar"]
        if not re.fullmatch(r"wickidcow/(?:SF_[A-Za-z0-9_.-]+|WorldEditSlimefun)", repo) or not re.fullmatch(r"[\w.()+-]+\.jar", jar):
            raise ValueError("Unexpected addon path")
        url = f"https://github.com/{repo}/releases/download/{quote(row['tag'], safe='')}/{quote(row['asset'], safe='')}"
        install(plugins / jar, url, row["sha256"])
        names.add(row["plugin_name"])
    if not names or len(names) != len(rows):
        raise ValueError("Empty or duplicate addon selection")
    print(f"Using {len(names)} published addon jars from r{rev}", flush=True)
    return names


def read_console(log):
    return re.sub(r"\x1b\[[0-9;]*m", "", log.read_text(errors="replace"))


def startup_report(text, expected, previous):
    failures = full_stack_failures(text)
    if failures:
        raise ValueError(f"Server reported errors: {failures[:4]}")
    for name in sorted(expected | {"Slimefun"}):
        if f"Enabling {name} v" not in text.split("Done (")[0] or f"Disabling {name} v" in text.split("Stopping server")[0]:
            raise ValueError(f"Plugin did not start: {name}")
    if previous and not re.search(r"Previous clean shutdown: Yes|previous shutdown\s+Clean", text, re.I):
        raise ValueError("Missing clean restart evidence")
    if "ValhallaMMO" in expected and f"Enabling ValhallaMMO v{VALHALLA}" not in text:
        raise ValueError("Unexpected ValhallaMMO version")
    done, = re.findall(r"Done \(([0-9.]+)s\)!", text)
    if "Stopping server" not in text or "Slimefun startup task (ms)" not in text:
        raise ValueError("Missing startup task or shutdown evidence")
    return {"seconds": float(done), "timeouts": text.count(SPARK_TIMEOUT)}


def sample_markers(samples):
    markers = {
        "legacy": "SlimefunStartupTask.run(",
        "valhalla_grid": "DynamicGridRecipe.registerRecipe(",
        "recipe_rebuild": "RecipeManager.finalizeRecipeLoading(",
        "valhalla_registry": "me.athlaeos.valhallammo.crafting.CustomRecipeRegistry.register(",
        "valhalla_smithing": "me.athlaeos.valhallammo.crafting.recipetypes.DynamicSmithingRecipe.registerRecipe(",
        "item_snapshot": "ItemSettingsSnapshot$Section.matches(",
        "world_settings": "PerWorldSettingsService.load(",
        "item_settings": "SlimefunConfigManager.sameSection(",
        "fastmachines": "net.guizhanss.fastmachines.core.recipes.loaders.RecipeLoader.load(",
        "finaltech_recipes": "io.taraxacum.finaltech.util.RecipeUtil.registerRecipeByRecipeType(",
        "finaltech_cards": "io.taraxacum.finaltech.core.interfaces.RecipeItem.registerRecipeInCard(",
        "guide_sort": "ItemGroup.sortCategoriesByTier(",
    }
    return {name: sum(method in entry for entry in samples) for name, method in markers.items()}


def timeout_observations(text, samples):
    """Correlate second-resolution console warnings with server-thread samples, without inferring causality."""
    for line in text.splitlines():
        if SPARK_TIMEOUT not in line:
            continue
        clock = re.search(r"\[(\d{2}:\d{2}:\d{2}) WARN\]", line)
        if not clock:
            yield "Spark timeout without a console timestamp, no sample correlation"
            continue
        second = clock[1]
        matching = [entry for entry in samples if f"startTime = {second}." in entry]
        counts = sample_markers(matching)
        yield f"Spark warning at {second} | server-thread samples in that second {len(matching)} (inclusive) {counts}"


def jfr_clock(event):
    match = re.search(r"startTime = (\d{2}):(\d{2}):(\d{2})\.(\d{3})", event)
    if match:
        hour, minute, second, millis = map(int, match.groups())
        return ((hour * 60 + minute) * 60 + second) * 1000 + millis
    return None


def spark_waits(parks, samples):
    """Correlate the recorded world-statistics parks, even when Spark completes before its deadline."""
    times = [(stamp, entry) for entry in samples if (stamp := jfr_clock(entry)) is not None]
    for park in parks:
        if ('eventThread = "spark-' not in park
                or 'me.lucko.spark.' not in park or 'AsyncWorldInfoProvider.getCounts(' not in park):
            continue
        start = jfr_clock(park)
        duration = re.search(r"duration = ([0-9]+(?:\.[0-9]+)?) (ms|s)\b", park)
        if start is None or not duration:
            continue
        millis = round(float(duration[1]) * (1000 if duration[2] == 's' else 1))
        if millis < 100:
            continue
        # A startup recording can cross midnight. JFR prints rounded durations, so
        # the console remains authoritative for whether a timeout actually occurred.
        within = [entry for stamp, entry in times if (stamp - start) % 86400000 < millis]
        yield (f"Spark world statistics wait ~{millis} ms | server-thread samples {len(within)} "
               f"(inclusive) {sample_markers(within)}")


def sample_counts(recording, text):
    output = subprocess.check_output(["jfr", "print", "--events", "jdk.ExecutionSample,jdk.ThreadPark",
                                      "--stack-depth", "96", str(recording)], text=True)
    events = re.split(r"(?m)(?=^jdk\.(?:ExecutionSample|ThreadPark) \{)", output)
    samples = [event for event in events if event.startswith("jdk.ExecutionSample {")
               and 'sampledThread = "Server thread"' in event]
    parks = (event for event in events if event.startswith("jdk.ThreadPark {"))
    for observation in spark_waits(parks, samples):
        print(observation)
    counts = {key: sum(method in entry for entry in samples) for key, method in (
        ("grid", "DynamicGridRecipe.registerRecipe"), ("slimefun_task", "SlimefunStartupTask.run"),
        ("recipe_manager", "RecipeManager."), ("yaml", "YamlConfiguration."),
        ("guide_name", "ItemGroup.getUnlocalizedName("), ("guide_sort", "ItemGroup.sortCategoriesByTier("))}
    print(f"Main thread samples {len(samples)} (inclusive, can overlap) {counts}", flush=True)
    for observation in timeout_observations(text, samples):
        print(observation)
    # A sample range is elapsed wall time, never an estimate of exclusive CPU time.
    for name in ("DynamicGridRecipe.registerRecipe", "SlimefunStartupTask.run"):
        stamps = [m[1] for event in samples if name in event
                  if (m := re.search(r"startTime = ([\d:.]+)", event))]
        if stamps:
            print(f"{name} first sample {stamps[0]} last sample {stamps[-1]}")


def java_command(profile, cpus):
    command = ["java", "-Xms768M", "-Xmx3G", profile, "-jar", "server.jar", "--nogui"]
    if cpus is None:
        return command
    available = sorted(os.sched_getaffinity(0))
    if len(available) < cpus or cpus < 1:
        raise ValueError("Insufficient CPU affinity for comparison")
    # Limit only the disposable server. This preserves Spark, the watchdog and actual tick processing.
    mask = ",".join(map(str, available[:cpus]))
    return ["taskset", "--cpu-list", mask, *command]


def cycle(folder, label, expected, bootstrap=False, cpus=None):
    log = folder / (label + ".log")
    profile = f"-XX:StartFlightRecording=settings=profile,filename={label}.jfr,dumponexit=true"
    with log.open("w") as out:
        proc = subprocess.Popen(java_command(profile, cpus),
                                cwd=folder, stdout=out, stderr=subprocess.STDOUT, stdin=subprocess.PIPE, text=True)
        try:
            deadline = time.monotonic() + 420
            while proc.poll() is None and "Done (" not in read_console(log):
                if time.monotonic() >= deadline:
                    subprocess.run(["jcmd", str(proc.pid), "Thread.print"], timeout=20, check=False)
                    raise TimeoutError(f"{label} startup exceeded 420 seconds")
                time.sleep(1)
            if proc.poll() is None:
                proc.stdin.write("sf doctor status\nsf doctor registry\n")
                proc.stdin.flush()
                time.sleep(8)
                proc.stdin.write("stop\n")
                proc.stdin.flush()
            status = proc.wait(timeout=90)
        finally:
            if proc.poll() is None:
                proc.terminate()
                try:
                    proc.wait(timeout=15)
                except subprocess.TimeoutExpired:
                    proc.kill()
                    proc.wait()
            proc.stdin.close()

    text = read_console(log)
    if (bootstrap and (folder / "config/leaf-loader.yml").is_file()
            and "leaf-loader.yml with the default settings." in text
            and "Check it first, then start the server again." in text
            and "Enabling Slimefun" not in text and "Done (" not in text and not full_stack_failures(text)):
        print("Leaf loader wrote its initial settings. Starting the first measured boot.")
        log.rename(folder / "leaf-bootstrap.log")
        return cycle(folder, label, expected)
    if status != 0:
        raise RuntimeError(f"{label} server exited with {status}")
    for line in text.splitlines():
        if any(token in line for token in (SPARK_TIMEOUT, "Slimefun startup task (ms)", "Done (",
                                            "Enabling ValhallaMMO", "previous shutdown", "Previous clean shutdown")):
            print(line)
    result = startup_report(text, expected, label != "first")
    print(label, result, flush=True)
    if result["timeouts"]:
        print(f"::warning::{label} recorded {result['timeouts']} Spark world-statistics timeout(s)")
    sample_counts(folder / f"{label}.jfr", text)
    return result


def model_snapshot(folder):
    path = folder / "plugins/Slimefun/item-models.yml"
    if not path.is_file() or path.stat().st_size == 0:
        raise ValueError("Missing item model map")
    return path.stat().st_mtime_ns, hashlib.sha256(path.read_bytes()).hexdigest()


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("software", choices=FAMILIES)
    parser.add_argument("jar", type=Path)
    parser.add_argument("directory", type=Path)
    args = parser.parse_args()
    folder = args.directory.resolve()
    folder.mkdir(parents=True, exist_ok=False)
    plugins = folder / "plugins"
    (plugins / "bStats").mkdir(parents=True)
    (plugins / "bStats/config.yml").write_text("enabled: false\n")
    (folder / "eula.txt").write_text("eula=true\n")
    (folder / "server.properties").write_text(
        "server-ip=127.0.0.1\nserver-port=0\nonline-mode=false\nview-distance=2\nsimulation-distance=2\n"
        "max-players=1\nenable-query=false\nenable-rcon=false\npause-when-empty-seconds=-1\n")
    shutil.copyfile(args.jar, plugins / "Slimefun.jar")
    version = latest_server(args.software, folder)
    names = stage_addons(plugins, args.software, version)
    cycle(folder, "first", names, bootstrap=args.software == "leaf")
    before = model_snapshot(folder)

    def restart(label, cpus=None):
        result = cycle(folder, label, names, cpus=cpus)
        if before != model_snapshot(folder):
            raise ValueError(f"{label} replaced or modified item-models.yml")
        return result

    control = restart("control")
    if args.software == "folia":
        print("Folia runs declared addons only. No ValhallaMMO support is inferred.")
        return

    limited_cpu = args.software in ("paper", "leaf")
    if limited_cpu:
        limited_control = restart("limited-control", cpus=2)
    stage_valhalla(plugins)
    names.add("ValhallaMMO")
    restart("install")
    warm = restart("valhalla")
    if limited_cpu:
        limited = restart("limited-valhalla", cpus=2)
        print(f"{args.software.title()} two-CPU comparison: control={limited_control} ValhallaMMO={limited}")
    print(f"Warm comparison {args.software} {version}: control={control} ValhallaMMO={warm}")


if __name__ == "__main__":
    main()
