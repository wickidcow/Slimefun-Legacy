"""Offline contracts for the minimal Paper-only synchronous chunk-ticket A/B.

No servers, external repositories, downloads or production plugins are started.
"""
from __future__ import annotations

import json
from pathlib import Path
import subprocess
import tempfile
import unittest
from unittest.mock import patch
import zipfile

import minimal_ticket_ab as m


class MinimalTicketContracts(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.addCleanup(self.tmp.cleanup)
        self.root = Path(self.tmp.name)
        self.server = self.root / "control"
        self.server.mkdir()
        (self.server / "plugins").mkdir()
        (self.server / "plugins" / m.PLUGIN_NAME).write_bytes(b"synthetic control")
        self.messages = "\n".join([
            "POI695_MINIMAL_READY",
            "POI695_MINIMAL_REQUEST_BEGIN chunk=256,256 world="
            "e068f163-c2ff-47a1-87a2-837db8683a10 seed=" + str(m.paper.SEED),
            "POI695_MINIMAL_REQUEST_COMPLETE chunk=256,256",
            "POI695_MINIMAL_TICKET_ADDED chunk=256,256",
            "POI695_MINIMAL_COMMAND_PASS",
            "Stopping server",
            "POI695_MINIMAL_TICKET_REMOVED=true",
        ]) + "\n"
        self.log = self.server / "on_demand.console.log"

    def write_log(self, text=None):
        self.log.write_text(self.messages if text is None else text, encoding="utf-8")

    def test_original_native_api_count_and_no_other_plugin_linkage(self):
        java = m.JAVA_SOURCE.read_text(encoding="utf-8")
        self.assertEqual(1, java.count("world.getChunkAt(CHUNK, CHUNK)"))
        self.assertEqual(1, java.count("heldChunk.addPluginChunkTicket(this);"))
        self.assertEqual(1, java.count("heldChunk.removePluginChunkTicket(this);"))
        self.assertIn("private static final int CHUNK = 256;", java)
        self.assertIn("ORIGINAL_SEED = -5989838413632257055L;", java)
        for forbidden in ("Slimefun", "Networks", "FluffyMachines",
                          "runTaskLater(", "getChunkAtAsync(", "setChunkForceLoaded("):
            self.assertNotIn(forbidden + "(", java)
        self.assertNotIn("import io.github.", java)
        self.assertNotIn("import com.xzavier", java)
        self.assertIn('"POI695_MINIMAL_TICKET_REMOVED=" + removed', java)
        self.assertIn('!"poi695-world".equals(world.getName())', java)

    def test_clean_receipts_require_exact_markers_shutdown_and_only_plugin(self):
        self.write_log()
        row = {"label": "on_demand", "complete_clean": True,
               "poi_or_watchdog_faults": []}
        record = m.check_minimal_receipts(self.server, row)
        self.assertTrue(record["complete_clean"])
        self.assertTrue(record["no_other_plugins"])
        self.assertTrue(record["seed_exactly_once"])
        self.assertEqual(0, record["primary_poi_errors"])
        self.assertEqual({name: 1 for name in m.REQUIRED_MARKERS},
                         record["command_receipts"])
        self.assertEqual(m.paper.sha(self.log), record["original_log_sha256"])

        self.write_log(self.messages.replace("POI695_MINIMAL_TICKET_REMOVED=true",
                                             "POI695_MINIMAL_TICKET_REMOVED=false"))
        record = m.check_minimal_receipts(self.server, row)
        self.assertFalse(record["complete_clean"])
        self.assertEqual(0, record["command_receipts"]["POI695_MINIMAL_TICKET_REMOVED=true"])
        self.write_log(self.messages + "POI695_MINIMAL_COMMAND_PASS\n")
        self.assertFalse(m.check_minimal_receipts(self.server, row)["complete_clean"])
        (self.server / "plugins" / "UnexpectedPlugin.jar").write_bytes(b"")
        self.write_log()
        self.assertFalse(m.check_minimal_receipts(self.server, row)["complete_clean"])
        self.assertFalse(m.check_minimal_receipts(self.server, row)["no_other_plugins"])

    def test_real_paper_poi_error_line_is_counted_and_fails_even_after_pass(self):
        self.write_log(self.messages
            + "[12:46:57 ERROR]: [ca.spottedleaf.moonrise.common.util.TickThread] "
              "Thread failed main thread check: Accessing poi chunk off-main, "
              "context=thread=Paper Common Worker #0\n"
              "java.lang.IllegalStateException: Thread failed main thread check: "
              "Accessing poi chunk off-main\n")
        record = m.check_minimal_receipts(self.server,
                       {"label": "on_demand", "complete_clean": True})
        self.assertEqual(1, record["primary_poi_errors"])
        self.assertFalse(record["complete_clean"])
        self.assertTrue(record["seed_exactly_once"])

    def test_classifier_keeps_all_real_errors_red_and_pregen_mandatory(self):
        passing = {"bootstrap": {"complete_clean": True},
            "on_demand": {"proven_clean": True, "plugin": {"primary_poi_errors": 0}},
            "pregeneration": {"complete_clean": True, "paced_steps_complete": 81,
                             "regions": {"histogram": {"minecraft:full": 81}},
                             "forceload_add_observed": True,
                             "forceload_remove_observed": True,
                             "forceload_clear_observed": True},
            "pre_generated": {"proven_clean": True,
                              "plugin": {"primary_poi_errors": 0}}}
        self.assertEqual("BOTH_MINIMAL_ARMS_CLEAN_DIAGNOSTIC_ONLY",
                         m.classify(passing))
        cases = json.loads(json.dumps(passing))
        cases["on_demand"]["proven_clean"] = False
        cases["on_demand"]["plugin"]["primary_poi_errors"] = 2
        self.assertEqual("GENUINE_MINIMAL_POI_FAILURE_RECORDED", m.classify(cases))
        cases = json.loads(json.dumps(passing))
        cases["pre_generated"]["proven_clean"] = False
        cases["pre_generated"]["plugin"]["primary_poi_errors"] = 1
        self.assertEqual("GENUINE_MINIMAL_POI_FAILURE_RECORDED", m.classify(cases))
        cases = json.loads(json.dumps(passing))
        cases["pregeneration"]["regions"]["histogram"] = {
            "minecraft:full": 80, "minecraft:initialize_light": 1}
        self.assertEqual("PREGENERATION_INCOMPLETE_OR_FAILED", m.classify(cases))
        cases = json.loads(json.dumps(passing))
        del cases["pre_generated"]
        self.assertEqual("PREPARED_ARM_INCOMPLETE", m.classify(cases))

    def test_freeze_stopped_world_preserves_exact_files_and_rejects_symlink(self):
        world = self.server / m.paper.WORLD_NAME
        (world / "region").mkdir(parents=True)
        (world / "level.dat").write_bytes(b"source level")
        (world / "region" / "r.8.8.mca").write_bytes(b"source region")
        (self.server / "server.properties").write_text("level-seed=42\n")
        self.write_log()
        target = self.root / "negative-world.zip"
        receipt = m.freeze_failure(self.server, target,
                                    {"label": "on_demand", "exit_code": 0})
        self.assertEqual(4, receipt["files"])
        self.assertEqual(m.paper.sha(target), receipt["sha256"])
        with zipfile.ZipFile(target) as archive:
            self.assertIsNone(archive.testzip())
            self.assertEqual(b"source level",
                             archive.read(f"{m.paper.WORLD_NAME}/level.dat"))
            inv = json.loads(archive.read("capture-inventory.json"))
            self.assertEqual(4, len(inv["files"]))
            self.assertTrue(all(len(x["sha256"]) == 64 for x in inv["files"]))
        with self.assertRaisesRegex(RuntimeError, "overwrite"):
            m.freeze_failure(self.server, target, {"label": "on_demand", "exit_code": 0})
        target.unlink()
        outside = self.root / "outside.data"
        outside.write_bytes(b"external")
        (world / "region" / "link.mca").symlink_to(outside)
        with self.assertRaisesRegex(RuntimeError, "symlink"):
            m.freeze_failure(self.server, target, {"label": "on_demand", "exit_code": 0})

    def test_compilation_is_pinned_and_uses_exact_one_java_class(self):
        runtime = self.root / "runtime"
        (runtime / "libraries").mkdir(parents=True)
        (runtime / "versions").mkdir()
        (runtime / "server.jar").write_bytes(b"pinned Paper bootstrap")
        (runtime / "libraries" / "pinned-api.jar").write_bytes(b"API")
        (runtime / "versions" / "pinned-server.jar").write_bytes(b"server")
        java = self.root / "jdk/bin/java"
        java.parent.mkdir(parents=True)
        java.write_bytes(b"fake java25")
        java.with_name("javac").write_bytes(b"fake javac")
        destination = self.root / "compile"

        def simulate_javac(command, **kwargs):
            self.assertEqual("25", command[command.index("--release") + 1])
            classes = Path(command[command.index("-d") + 1]) / "audit"
            classes.mkdir(parents=True)
            (classes / "MinimalTicketProbe.class").write_bytes(b"\xca\xfe\xba\xbe")
            return subprocess.CompletedProcess(command, 0, "success\n", "")

        with patch.object(m.subprocess, "run", side_effect=simulate_javac):
            report = m.compile_helper(runtime, destination, java)
        self.assertEqual(1, report["classes"])
        self.assertEqual(3, report["classpath_jars"])
        with zipfile.ZipFile(destination / m.PLUGIN_NAME) as archive:
            self.assertIn("poi695ticket:", archive.read("plugin.yml").decode())
        with self.assertRaisesRegex(RuntimeError, "overwrite"):
            m.compile_helper(runtime, destination, java)

    def test_no_slimefun_jar_or_exception_waiver_in_diagnostic_runner(self):
        source = Path(m.__file__).read_text(encoding="utf-8")
        self.assertIn("paper.extract_paper(artifact, template)", source)
        self.assertIn("paper.pregeneration_commands()", source)
        self.assertIn("paper.POI_MARKERS.search(data)", source)
        self.assertIn('len(list((path / "plugins").glob("*.jar"))) == 1', source)
        self.assertIn('== {"minecraft:full": 81}', source)
        self.assertIn('result["outcome"] = classify(cases)', source)
        self.assertNotIn("Slimefun-Legacy-full-stack.jar", source)
        self.assertNotIn("ignore-poi", source)
        self.assertNotIn("skip-runtime", source)
        self.assertNotIn("time.sleep(", source)
        self.assertEqual(-5989838413632257055, m.paper.SEED)


if __name__ == "__main__":
    unittest.main()
