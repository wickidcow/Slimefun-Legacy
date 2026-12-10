"""Offline adversarial cases for the isolated Paper #695 comparison."""
import json
from pathlib import Path
import shutil
import subprocess
import tempfile
import unittest
from unittest.mock import patch
import zipfile

import matched_ticket_ab as pair

WORLD = "01234567-1234-5678-9abc-0123456789ab"
START = "[12:00:00 INFO]: "
LOGGER = START + "[POI695MatchedTicket] POI695_PAIR "
POI = "[12:00:03 ERROR]: [ca.spottedleaf.moonrise.common.util.TickThread] Thread failed main thread check: Accessing poi chunk off-main"


class PairedChecks(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.root = Path(temp.name)
        self.work = self.root / "server"
        plugins = self.work / "plugins"
        plugins.mkdir(parents=True)
        (self.work / "server.properties").write_text("level-name=poi695-world\n")
        world = self.work / pair.paper.WORLD_NAME
        world.mkdir()
        (world / "level.dat").write_bytes(b"synthetic stopped world")
        self.names = ["Fixture%02d" % n for n in range(45)]
        for name in self.names + ["Slimefun-Legacy-full-stack", "WorldEdit-runtime", "POI695MatchedTicket"]:
            (plugins / (name + ".jar")).write_bytes(name.encode())
        self.pins = {p.name: pair.paper.sha(p) for p in plugins.glob("*.jar")}

    def console(self, mode):
        return "\n".join([
            START + "[Slimefun] Enabling Slimefun v4.1.83",
            START + "[WorldEdit] Enabling WorldEdit v7",
            *(START + "Enabling " + n + " v1" for n in self.names),
            LOGGER + "READY", START + "Done (2s)!",
            LOGGER + f"BEGIN {mode} world={WORLD} seed=-5989838413632257055",
            LOGGER + "FIRST 256,256",
            LOGGER + ("SECOND 256,256" if mode == "lookup" else "ADD true"),
            *([LOGGER + "RELEASE true"] if mode == "release" else []),
            LOGGER + "PASS " + mode, START + "[Server] POI695_ACK_" + mode.upper(),
            START + "Stopping server",
            LOGGER + {"lookup": "NO_PLUGIN_TICKET", "ticket": "REMOVE true", "release": "DISABLED_RELEASED"}[mode], ""])

    def receipt(self, mode, raw):
        log = self.work / (mode + ".console.log")
        log.write_text(raw)
        return {**pair.paper.audit_log(log, 0, False), "stop_sent": True, "ready_wait_seconds": 15.01, "label": mode}

    def check(self, mode, raw, **changes):
        row = {**self.receipt(mode, raw), **changes}
        pair.audit(self.work, row, self.names, self.pins, WORLD)

    def test_all_clean(self):
        for mode in pair.MODES:
            self.check(mode, self.console(mode))

    def test_candidate_requires_both_pins_and_only_changes_one_plugin(self):
        original = self.pins[pair.CORE_NAME]
        meta = {"core_sha256": original, "jar_hashes": self.pins}
        candidate = self.root / "new.jar"
        candidate.write_bytes(b"new core")
        with self.assertRaisesRegex(RuntimeError, "source core"):
            pair.stage_core(self.work, meta, candidate)
        with patch.object(pair.full, "ORIGINAL_CORE_SHA", original):
            with self.assertRaisesRegex(RuntimeError, "wrong candidate"):
                pair.stage_core(self.work, meta, candidate)
            self.assertEqual(self.pins, pair.stage_core(self.work, meta, None)["jar_hashes"])
            with patch.object(pair, "CANDIDATE", pair.paper.sha(candidate)):
                actual = pair.stage_core(self.work, meta, candidate)
                self.assertEqual(original, actual["input_core_sha256"])
                self.assertEqual(original, self.pins[pair.CORE_NAME])
                self.assertEqual(pair.CANDIDATE, actual["core_sha256"])
                self.assertEqual({**self.pins, pair.CORE_NAME: pair.CANDIDATE}, actual["jar_hashes"])
                pair.verify_jars(self.work, actual["jar_hashes"])

    def test_release_must_be_successful_once_before_pass(self):
        raw = self.console("release")
        for old, change in [("ADD true", "ADD false"), ("RELEASE true", "RELEASE false"),
                            ("RELEASE true", "RELEASE true\n" + LOGGER + "RELEASE true"),
                            ("DISABLED_RELEASED", "REMOVE true"), ("DISABLED_RELEASED", "NO_PLUGIN_TICKET")]:
            with self.subTest(old=old, change=change), self.assertRaises(RuntimeError):
                self.check("release", raw.replace(old, change))
        lines = raw.splitlines()
        idx = next(i for i, line in enumerate(lines) if line.endswith("RELEASE true"))
        lines[idx], lines[idx+1] = lines[idx+1], lines[idx]
        with self.assertRaises(RuntimeError):
            self.check("release", "\n".join(lines))

    def test_evidence_mismatch(self):
        mutations = [
            ("ADD true", "ADD false"), ("REMOVE true", "REMOVE false"),
            ("ADD true", "SECOND 256,256"), ("FIRST 256,256", "FIRST 256,255"),
            ("FIRST 256,256", "FIRST 256,256\n" + LOGGER + "FIRST 256,256"),
            ("ADD true", "ADD true\n" + LOGGER + "NO_PLUGIN_TICKET"),
            ("BEGIN ticket", "BEGIN lookup"), ("-5989838413632257055", "1"),
            (WORLD, WORLD[::-1]), ("Enabling Fixture34 v1", "failed"),
            ("Enabling WorldEdit v7", "missing"), ("Slimefun v4.1.83", "Slimefun v4.1.84"),
            ("POI695_ACK_TICKET", "POI695_ACK_LOOKUP"),
            ("[POI695MatchedTicket]", "[Other]"), ("Stopping server", "no shutdown"),
        ]
        for old, replacement in mutations:
            with self.subTest(old=old, new=replacement), self.assertRaises((RuntimeError, ValueError)):
                self.check("ticket", self.console("ticket").replace(old, replacement))
        for other in ("ADD true", "REMOVE true", "SECOND 256,256"):
            with self.assertRaises(RuntimeError):
                self.check("lookup", self.console("lookup").replace("NO_PLUGIN_TICKET", other))

    def test_misordered_stopping_and_ticket(self):
        for bad, good in [("ADD true", "PASS ticket"), ("REMOVE true", "Stopping server"),
                          ("PASS ticket", "POI695_ACK_TICKET")]:
            lines = self.console("ticket").splitlines()
            i, j = [next(n for n, s in enumerate(lines) if s.endswith(k)) for k in (bad, good)]
            lines[i], lines[j] = lines[j], lines[i]
            with self.assertRaises(RuntimeError):
                self.check("ticket", "\n".join(lines))

    def test_process_refusals(self):
        for key, value in (("ready_wait_seconds", 14.99), ("exit_code", 1), ("forced_kill", True), ("stop_sent", False),
                           ("execution_error", "timeout"), ("closed_log_sha256", "wrong"),
                           ("complete_clean", False)):
            with self.subTest(key=key), self.assertRaises(RuntimeError):
                self.check("lookup", self.console("lookup"), **{key: value})
        for line in [POI, "[JustEnoughGuide] Plugin JustEnoughGuide v2.1.76 generated an exception while executing task 265",
                     "java.lang.IllegalArgumentException: Plugin cannot be null", "java.lang.IllegalStateException: later", "[Worker #0/ERROR]: unrelated failure"]:
            with self.assertRaises(RuntimeError):
                self.check("lookup", self.console("lookup") + line + "\n", complete_clean=True)

    def test_post_stop_negative_keeps_the_actual_world_and_log(self):
        for mode in pair.MODES:
            raw = self.console(mode) + POI + "\njava.lang.IllegalStateException: paired\n"
            with patch.object(pair.paper, "run_server", return_value=self.receipt(mode, raw)), \
                    patch.object(pair.paper, "region_statuses", side_effect=ValueError("bad NBT")):
                row = pair.run_phase(self.work, self.root, None, mode, self.names, self.pins)
            self.assertFalse(row["accepted"])
            self.assertEqual(1, row["primary_poi_events"])
            self.assertEqual(2, len(row["errors"]))
            with zipfile.ZipFile(row["stopped_world"]["path"]) as archive:
                self.assertEqual(raw, archive.read(mode + ".console.log").decode())
                self.assertEqual(b"synthetic stopped world", archive.read("poi695-world/level.dat"))

    def test_retention_failure_preserves_rejection(self):
        row = self.receipt("lookup", self.console("lookup") + POI)
        with patch.object(pair.paper, "run_server", return_value=row), \
                patch.object(pair.minimal, "freeze_failure", side_effect=OSError("disk")):
            result = pair.run_phase(self.work, self.root, None, "lookup", self.names, self.pins)
        self.assertFalse(result["accepted"])
        self.assertEqual(1, result["primary_poi_events"])
        self.assertIn("disk", result["retention_error"])

    def test_clone_inventory_detects_changes_outside_level_dat(self):
        before = pair.inventory(self.work)
        config = self.work / "server.properties"
        config.write_text("other")
        self.assertNotEqual(before, pair.inventory(self.work))
        (self.work / "link").symlink_to(config)
        with self.assertRaises(RuntimeError):
            pair.inventory(self.work)

    def test_unexpected_missing_and_modified_jars(self):
        path = self.work / "plugins" / "Fixture01.jar"
        path.write_bytes(b"wrong")
        with self.assertRaisesRegex(RuntimeError, "JAR"):
            self.check("lookup", self.console("lookup"))
        path.unlink()
        with self.assertRaisesRegex(RuntimeError, "JAR"):
            self.check("lookup", self.console("lookup"))
        path.write_bytes(b"Fixture01")
        (self.work / "plugins" / "Extra.jar").touch()
        with self.assertRaisesRegex(RuntimeError, "JAR"):
            self.check("lookup", self.console("lookup"))

    def test_no_reuse(self):
        with self.assertRaises(RuntimeError):
            pair.execute(None, None, self.work, None)

    def test_full_pair_runs_once_per_mode_and_never_erases_a_failure(self):
        jdk = self.root / "jdk"
        (jdk / "bin").mkdir(parents=True)
        (jdk / "release").write_text('IMPLEMENTOR_VERSION="Temurin-25.0.5.1+2"\n')
        for exe in ("java", "javac"):
            (jdk / "bin" / exe).touch()
        bundle = self.root / "inputs"
        bundle.touch()
        (self.work / "plugins" / pair.HELPER).unlink()
        pins = {name: sha for name, sha in self.pins.items() if name != pair.HELPER}
        calls = []

        def extract(_, template):
            shutil.copytree(self.work, template)
            (template / "versions").mkdir()
            (template / "versions" / "server.jar").touch()

        def compile_stub(template, target, java):
            target.mkdir()
            (target / pair.HELPER).write_bytes(b"POI695MatchedTicket")
            return {"jar_sha256": self.pins[pair.HELPER]}

        def run(work, java, commands, label, timeout, *, ready_wait):
            self.assertEqual(ready_wait, 15)
            calls.append(label)
            if label in pair.MODES:
                self.assertEqual(commands, ["poi695pair " + label, "say POI695_ACK_" + label.upper()])
                raw = self.console(label)
                if label == failure:
                    raw += POI + "\n"
            else:
                raw = self.console("lookup").split(LOGGER)[0]
                raw += "Previous clean shutdown: Yes\nDone (1s)\n" + commands[-1][4:] + "\nStopping server\n"
            log = work / (label + ".console.log")
            log.write_text(raw)
            return {**pair.paper.audit_log(log, 0, False), "stop_sent": True, "ready_wait_seconds": 15.01, "label": label}

        def statuses(world, radius):
            if world.parent.name not in pair.MODES:
                return {"histogram": {"NOT_SAVED": 81}}
            return {"statuses": {str(i): "minecraft:full" for i in range(81)}, "central_status": "minecraft:full"}

        with patch.object(Path, "cwd", return_value=self.root), \
                patch.object(pair.full, "exact_bundle", return_value=({}, {})), \
                patch.object(pair.paper, "extract_paper", side_effect=extract), \
                patch.object(pair.full, "stage_original_plugins",
                             return_value={"required_addon_names": self.names, "jar_hashes": pins,
                                           "core_sha256": pins[pair.CORE_NAME]}), \
                patch.object(pair.full, "ORIGINAL_CORE_SHA", pins[pair.CORE_NAME]), \
                patch.object(pair, "WORLD_EDIT", pins["WorldEdit-runtime.jar"]), \
                patch.object(pair, "PAPER_RUNTIME", pair.paper.sha(bundle)), \
                patch.object(pair, "compile_helper", side_effect=compile_stub), \
                patch.object(pair.paper, "run_server", side_effect=run), \
                patch.object(pair.paper, "region_statuses", side_effect=statuses):
            for failure in ("neither", *pair.MODES):
                calls.clear()
                out = self.root / "build" / failure
                report = pair.execute(self.root, bundle, out, jdk / "bin" / "java")
                self.assertEqual(calls, [*pair.BOOTS, *pair.MODES], report)
                self.assertEqual(report, json.loads((out / "result.json").read_text()))
                for mode in pair.MODES:
                    self.assertIn("stopped_world", report["cases"][mode])
                if failure == "neither":
                    self.assertEqual(pair.CLEAN, report["outcome"])
                else:
                    self.assertEqual("POI_FAILURE", report["outcome"])
                    self.assertIn("stopped_world", report["cases"][failure])

    def test_compiled_helper_call_counts_and_boolean_failures(self):
        # API doubles record the internal lookup in pinned CraftWorld on successful addition.
        java = Path(shutil.which("java")).resolve()
        sources = {
            "command/Command": "public class Command {}",
            "command/CommandSender": "public interface CommandSender {}",
            "plugin/java/JavaPlugin": """
                import org.bukkit.command.*;
                public class JavaPlugin {
                  public java.util.logging.Logger getLogger(){return java.util.logging.Logger.getGlobal();}
                  public void onEnable(){} public void onDisable(){}
                  public boolean onCommand(CommandSender s,Command c,String l,String[] a){return false;}
                }""",
            "Bukkit": """public class Bukkit {
              public static World world=new World();
              public static boolean isPrimaryThread(){return true;}
              public static java.util.List<World> getWorlds(){return java.util.List.of(world);}
            }""",
            "World": """public class World {
              public String getName(){return "poi695-world";}
              public long getSeed(){return -5989838413632257055L;}
              public java.util.UUID getUID(){return new java.util.UUID(1,1);}
              public Chunk getChunkAt(int x,int z){System.out.print("L"); return new Chunk();}
            }""",
            "Chunk": """public class Chunk {
              public int getX(){return 256;} public int getZ(){return 256;}
              public World getWorld(){return Bukkit.world;}
              public boolean addPluginChunkTicket(Object p) {
                System.out.print("A"); if(Boolean.getBoolean("failAdd"))return false;
                Bukkit.world.getChunkAt(256,256); return true;
              }
              public boolean removePluginChunkTicket(Object p){
                System.out.print("R"); return !Boolean.getBoolean("failRemove");
              }
            }""",
            "Exercise": """public class Exercise {
              public static void main(String[] args) {
                var p=new audit.MatchedTicketProbe();
                p.onEnable(); p.onCommand(null,null,"",args); p.onDisable();
              }
            }"""}
        paths = []
        for name, source in sources.items():
            dest = self.root / (name + ".java")
            dest.parent.mkdir(parents=True, exist_ok=True)
            package = ("org.bukkit." + name.rpartition("/")[0].replace("/", ".")).rstrip(".")
            dest.write_text("package " + package + ";\n" + source)
            paths.append(dest)
        subprocess.run([java.with_name("javac"), "--release", "25", "-d", self.root,
                        pair.HERE / "MatchedTicketProbe.java", *paths], check=True, timeout=30)
        for mode, prop, trace, last in [
                ("lookup", "none", "LL", "NO_PLUGIN_TICKET"),
                ("release", "none", "LALR", "DISABLED_RELEASED"),
                ("release", "failAdd", "LA", "MISSING_TICKET"),
                ("release", "failRemove", "LALRR", "REMOVE false"),
                ("ticket", "none", "LALR", "REMOVE true"),
                ("ticket", "failAdd", "LA", "MISSING_TICKET"),
                ("ticket", "failRemove", "LALR", "REMOVE false")]:
            r = subprocess.run([java, "-XX:-UsePerfData", "-D" + prop + "=true", "-cp", self.root,
                                "org.bukkit.Exercise", mode], text=True, capture_output=True,
                               check=True, timeout=30)
            self.assertEqual(trace, r.stdout)
            events = [s.split(pair.PREFIX)[1] for s in r.stderr.splitlines() if pair.PREFIX in s]
            self.assertEqual(last, events[-1])
            if prop == "none":
                pair.attest(events, mode)
            else:
                with self.assertRaises(RuntimeError):
                    pair.attest(events, mode)
