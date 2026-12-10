"""Measure one-shot numeric upgrades and a targeted live chunk event with WorldEdit and 45 addons."""
import cohort
import hashlib
import json
import base64
import math
import os
from pathlib import Path
import shutil
import subprocess
import sys

from resource_pack_doctor_probe import require_completed_probe_log, wait_for_native_probe, write_disposable_server_properties


def require(condition, reason):
    if not condition:
        raise RuntimeError(reason)


def summary(values):
    require(len(values) >= 10 and all(math.isfinite(x) and x > 0 for x in values), "Bad timing sample")
    vals = sorted(values)
    return {"ticks": len(vals), "over_50ms": sum(x > 50 for x in vals),
            **{name: round(vals[math.ceil(q * len(vals)) - 1], 3)
               for name, q in (("median_ms", 0.50), ("p95_ms", 0.95), ("max_ms", 1.0))}}


def sha(path):
    return hashlib.sha256(path.read_bytes()).hexdigest()


def check_journal(journal, original=None, live_world=None):
    raw = journal.read_bytes()
    records = raw.decode().splitlines()
    require(raw.endswith(b"\n"), "Incomplete physical backup record")
    expected = {(x, 90, z, slot) for x in range(16) for z in range(8) for slot in range(16)}
    if original is not None:
        require(raw.startswith(original), "Live event rewrote original before-images")
        expected.update((x, 91, 0, slot) for x in range(16) for slot in range(16))
    ids = set()
    worlds = set()
    for record in records:
        key, codec, payload = record.split("\t")
        identity = base64.b64decode(key, validate=True).decode()
        require(codec == "B" and base64.b64decode(payload, validate=True), "Bad backup payload")
        kind, world, x, y, z, slot = identity.split(":")
        require(kind == "block" and world, "Wrong backup target")
        worlds.add(world)
        coords = tuple(map(int, (x, y, z, slot)))
        require(identity == f"block:{world}:" + ":".join(map(str, coords)), "Noncanonical backup identity")
        ids.add(coords)
    require(len(worlds) == 1 and (original is None or worlds == {live_world}), "Wrong backup world")
    require(len(records) == len(expected) and ids == expected, "Incomplete physical before-images")
    return raw


def run(root):
    root.mkdir()
    src = Path(__file__).resolve().parent
    server = root / "server.jar"
    plugin = root / "plugins"
    data = plugin / "Slimefun"
    data.mkdir(parents=True)
    core = plugin / "Slimefun.jar"
    shutil.copyfile("candidate/Slimefun-Legacy-doctor.jar", core)
    shutil.copyfile("candidate/server.jar", server)
    expected = os.environ["CORE"], os.environ["SERVER_SHA"]
    require((sha(core), sha(server)) == expected, "Unexpected runtime inputs")
    require(expected[0] == cohort.CORE, "unexpected Doctor build")
    targets = cohort.provision(plugin)
    (root / "disposable-upgrade.enabled").touch(exist_ok=False)
    (root / "eula.txt").write_text("eula=true\n")
    write_disposable_server_properties(root / "server.properties", 0)
    (root / "bukkit.yml").write_text("settings:\n  allow-end: false\n")
    (data / "config.yml").write_text("options:\n  auto-update: false\n")
    (data / "configSFLAddons.yml").write_text("resource-pack:\n  enabled: false\n  ownership-mode: external\n")
    (data / "item-models.yml").write_text("STEEL_INGOT: 0\n")
    with (root / "bootstrap.log").open("x") as out:
        subprocess.run(["java", "-jar", "server.jar", "--version"], cwd=root, stdout=out, stderr=subprocess.STDOUT,
                       timeout=300, check=True)
    classes = root / "classes"
    classes.mkdir()
    cp = os.pathsep.join(map(str, [core, *sorted((root / "libraries").rglob("*.jar"))]))
    subprocess.run(["javac", "-proc:none", "--release", "21", "-cp", cp, "-d", str(classes),
                    str(src / "UpgradeLoad.java")], check=True)
    shutil.copyfile(src / "plugin.yml", classes / "plugin.yml")
    subprocess.run(["jar", "cf", str(plugin / "UpgradeLoad.jar"), "-C", str(classes), "."], check=True)
    plugins = {"Slimefun.jar": expected[0], "UpgradeLoad.jar": sha(plugin / "UpgradeLoad.jar"),
               **{a["jar"]: a["sha256"] for a in targets}}

    def check_inputs():
        require({p.name: sha(p) for p in plugin.glob("*.jar")} == plugins, "installed JARs changed")

    check_inputs()
    results = {"bundle": cohort.BUNDLE, "source": cohort.SOURCE, "inputs": plugins, "core": expected[0], "server": expected[1], "scope": "128 barrels in one chunk, 45 addons and WorldEdit, no players",
               "stacks": 2048, "quantity": 17408, "timing": {}}
    original = None
    for n, phase in enumerate(("preview", "updated", "restart", "live"), 1):
        path = root / f"boot-{n}.log"
        with path.open("x") as log:
            proc = subprocess.Popen(["java", "-Xms1G", "-Xmx3G", "-jar", "server.jar", "--nogui"], text=True,
                                    cwd=root, stdin=subprocess.PIPE, stdout=log, stderr=subprocess.STDOUT)

            def send(command):
                print(command, file=proc.stdin, flush=True)

            def wait(marker):
                wait_for_native_probe(lambda: marker in path.read_text(), proc, path, timeout=180)

            try:
                wait("Done (")
                if n == 1:
                    send("upgradeload seed")
                    wait("UPGRADE_PASS seed ")
                    send("sf doctor rp refresh scan")
                if n <= 2:
                    wait("Resource-pack Doctor pass:")
                else:
                    wait("Numeric upgrade is idle. Live repair is OFF.")
                send("upgradeload baseline")
                wait("UPGRADE_IDLE_DONE")
                if phase == "live":
                    send("upgradeload live-seed")
                    wait("UPGRADE_LIVE_OFF unchanged=256")
                    journal, = list((data / "backups/resource-pack-doctor").glob("*/items.tsv"))
                    require(journal.read_bytes() == original, "Disabled listener wrote a backup")
                    send("sf doctor rp live confirm")
                    wait("Live upgrade repair ON until /sf doctor rp off or restart.")
                    send("upgradeload live-start")
                    wait("UPGRADE_LIVE_DONE repaired=256")
                    send("sf doctor rp off")
                    wait("Live upgrade repair OFF. Existing changes, backups and one-time passes are preserved.")
                send("upgradeload " + phase)
                wait("UPGRADE_PASS " + phase + " stacks=2048 amount=17408")
                if phase == "live":
                    wait("UPGRADE_LIVE_VERIFIED stacks=256 amount=2176 live=off sweep=off")
                if n == 1:
                    send("sf doctor rp refresh confirm")
                    wait("numeric model mappings.")
                send("stop")
                require(proc.wait(timeout=90) == 0, "Server exit failed")
            finally:
                if proc.poll() is None:
                    proc.terminate()
                    proc.wait(timeout=30)
        text = path.read_text()
        check_inputs()
        require_completed_probe_log(text, path.name, strict=True)
        require(not cohort.smoke.FAILURES.search(text), "runtime error or linkage failure")
        receipts = cohort.smoke.audit_addon_log(text, targets)
        require(len(receipts) == 46, "incomplete WorldEdit/addon roster")
        results[phase + "_receipts"] = receipts
        require("Stopping server" in text and "Disabling Slimefun" in text, "Unclean shutdown")
        require(text.count("Resource-pack Doctor pass:") == int(n < 3), "Pass count changed")
        if n < 3:
            line, = [line for line in text.splitlines() if "Resource-pack Doctor pass:" in line]
            updates = 2048 if n == 2 else 0
            require(f", {updates} model overrides updated" in line and " 0 failures." in line, line)
        samples = json.loads((root / (phase + ".json")).read_text())
        if n >= 2:
            journal, = list((data / "backups/resource-pack-doctor").glob("*/items.tsv"))
            if n == 2:
                original = check_journal(journal)
                results["journal"] = sha(journal)
            elif n == 3:
                check_journal(journal)
                require(results["journal"] == sha(journal), "Idle restart modified the journal")
            else:
                require(original is not None, "Missing pre-live before-images")
                check_journal(journal, original, samples["world"])
                results["live_journal"] = sha(journal)
        require(len(samples["idle"]) == 100, "Incomplete idle sample")
        results["timing"][phase] = {"idle": summary(samples["idle"])}
        if n <= 2:
            results["timing"][phase]["pass"] = summary(samples["active"])
        else:
            require(not samples["active"], "Unexpected startup sweep")
        if phase == "live":
            for marker in ("UPGRADE_LIVE_OFF ", "UPGRADE_LIVE_DONE ", "UPGRADE_LIVE_VERIFIED "):
                require(text.count(marker) == 1, "Expected one live transition: " + marker)
            require(len(samples["live"]) > 10, "Insufficient live tick coverage")
            results["timing"][phase].update({
                "scope": "Synthetic ChunkLoadEvent sent only to the registered Doctor listener on a loaded chunk",
                "window": "dispatch through the 256th verified repair, then operator off",
                "barrels_added": 16, "stacks_added": 256, "quantity_added": 2176,
                "disabled_unchanged": True, "original_stacks_rechecked": 2048,
                "event": summary(samples["live"]),
            })
        require((sha(core), sha(server)) == expected, "Input drift")
        print(phase, results["timing"][phase], flush=True)
    (root / "metrics.json").write_text(json.dumps(results, indent=2) + "\n")


if __name__ == "__main__":
    run(Path(sys.argv[1]).resolve())
