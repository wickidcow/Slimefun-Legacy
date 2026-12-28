import unittest
from pathlib import Path
from tempfile import TemporaryDirectory
from unittest.mock import patch

import modern_startup as startup


class TestStartupReport(unittest.TestCase):
    log = """[Slimefun] Enabling Slimefun v4
[Networks] Enabling Networks v1
Slimefun startup task (ms): prepare=25, registry=350, worlds and listeners=10
Done (12.125s)! For help, type "help"
Previous clean shutdown: Yes
Stopping server
Disabling Networks v1
"""

    def test_warning_samples_do_not_attribute_other_seconds_or_other_threads(self):
        log = "\n".join(f"[{stamp} WARN]: [spark] {startup.SPARK_TIMEOUT}"
                        for stamp in ("23:59:59", "00:00:00", "00:00:01"))
        events = """
jdk.ExecutionSample {
  startTime = 23:59:59.999
  sampledThread = "Server thread"
  SlimefunStartupTask.run()
}
jdk.ExecutionSample {
  startTime = 00:00:00.002
  sampledThread = "Server thread"
  RecipeManager.finalizeRecipeLoading()
  DynamicGridRecipe.registerRecipe()
}
jdk.ExecutionSample {
  startTime = 00:00:00.003
  sampledThread = "Worker"
  SlimefunStartupTask.run()
}
"""
        with patch.object(startup.subprocess, "check_output", return_value=events), patch("builtins.print") as out:
            startup.sample_counts(Path("example.jfr"), log)
        warnings = [call.args[0] for call in out.call_args_list if call.args[0].startswith("Spark warning")]
        self.assertEqual(3, len(warnings))
        self.assertIn("'legacy': 1, 'valhalla_grid': 0", warnings[0])
        self.assertIn("'legacy': 0, 'valhalla_grid': 1, 'recipe_rebuild': 1", warnings[1])
        self.assertIn("in that second 0", warnings[2])
        self.assertIn("without a console timestamp",
                      next(startup.timeout_observations(startup.SPARK_TIMEOUT, [])))

    def test_smithing_and_registry_samples_are_visible_outside_grid_registration(self):
        line = f"[02:47:49 WARN]: [spark] {startup.SPARK_TIMEOUT}"
        events = [
            "startTime = 02:47:49.010 me.athlaeos.valhallammo.crafting.CustomRecipeRegistry.register() "
            "me.athlaeos.valhallammo.crafting.recipetypes.DynamicSmithingRecipe.registerRecipe()",
            "startTime = 02:47:49.032 another.plugin.CustomRecipeRegistry.register()",
            "startTime = 02:47:49.071 SlimefunStartupTask.run() SlimefunConfigManager.sameSection()",
            "startTime = 02:47:49.073 io.taraxacum.finaltech.util.RecipeUtil.registerRecipeByRecipeType() "
            "io.taraxacum.finaltech.core.interfaces.RecipeItem.registerRecipeInCard()",
        ]
        report, = startup.timeout_observations(line, events)
        self.assertIn("'valhalla_grid': 0", report)
        self.assertIn("'valhalla_registry': 1", report)
        self.assertIn("'valhalla_smithing': 1", report)
        self.assertIn("'item_settings': 1", report)
        self.assertIn("'finaltech_recipes': 1", report)
        self.assertIn("'finaltech_cards': 1", report)

    def test_world_wait_includes_earlier_work_and_excludes_other_threads_and_boundaries(self):
        events = """
jdk.ThreadPark {
  startTime = 23:59:57.000
  duration = 5.00 s
  eventThread = "spark-monitoring-1-thread-3"
  me.lucko.spark.paper.common.platform.world.AsyncWorldInfoProvider.getCounts()
}
jdk.ExecutionSample {
  startTime = 23:59:56.999
  sampledThread = "Server thread"
  DynamicGridRecipe.registerRecipe()
}
jdk.ExecutionSample {
  startTime = 23:59:57.000
  sampledThread = "Server thread"
  SlimefunStartupTask.run()
  ItemSettingsSnapshot$Section.matches()
}
jdk.ExecutionSample {
  startTime = 00:00:01.999
  sampledThread = "Server thread"
  DynamicGridRecipe.registerRecipe()
}
jdk.ExecutionSample {
  startTime = 00:00:01.800
  sampledThread = "Worker"
  DynamicGridRecipe.registerRecipe()
}
jdk.ExecutionSample {
  startTime = 00:00:02.000
  sampledThread = "Server thread"
  DynamicGridRecipe.registerRecipe()
}
"""
        with patch.object(startup.subprocess, "check_output", return_value=events), patch("builtins.print") as out:
            startup.sample_counts(Path("example.jfr"), "")
        report, = [c.args[0] for c in out.call_args_list if c.args[0].startswith("Spark world statistics wait")]
        self.assertIn("~5000 ms | server-thread samples 2", report)
        self.assertIn("'legacy': 1, 'valhalla_grid': 1", report)
        self.assertIn("'item_snapshot': 1", report)
        self.assertNotIn("timeout", report)

    def test_successful_wait_ignores_other_parks_and_unreadable_durations(self):
        event = ('startTime = 02:03:04.000 duration = 239 ms eventThread = "spark-monitoring-1-thread-3" '
                 'me.lucko.spark.paper.common.platform.world.AsyncWorldInfoProvider.getCounts()')
        parks = [event.replace("239 ms", t) for t in ("unknown", "5 us", "10 ms")]
        parks.extend([event.replace("spark-monitoring", "Worker"), event.replace("getCounts", "other"), event])
        report, = startup.spark_waits(parks, [])
        self.assertIn("~239 ms | server-thread samples 0", report)

    def leaf_boots(self, snapshots):
        calls = []

        def boot(folder, label, names, **options):
            calls.append((label, options.get("cpus"), "ValhallaMMO" in names))

        with TemporaryDirectory() as d:
            folder = Path(d)
            jar = folder / "test.jar"
            jar.write_bytes(b"fixture")
            with (patch.object(startup.sys, "argv", ["startup", "leaf", str(jar), str(folder / "server")]),
                  patch.object(startup, "stage_addons", return_value={"Networks"}),
                  patch.object(startup, "latest_server", return_value="26.3"),
                  patch.object(startup, "stage_valhalla"),
                  patch.object(startup, "cycle", side_effect=boot),
                  patch.object(startup, "model_snapshot", side_effect=snapshots),
                  patch("builtins.print")):
                startup.main()
        return calls

    def test_leaf_compares_two_cpu_restarts_with_and_without_valhalla(self):
        self.assertEqual(self.leaf_boots(["stable"] * 6), [
            ("first", None, False), ("control", None, False), ("limited-control", 2, False),
            ("install", None, True), ("valhalla", None, True), ("limited-valhalla", 2, True),
        ])

    def test_leaf_detects_a_model_rewrite_even_if_next_restart_would_restore_it(self):
        with self.assertRaisesRegex(ValueError, "install .*item-models"):
            self.leaf_boots(["stable"] * 3 + ["changed", "stable", "stable"])

    def test_warnings_remain_visible(self):
        log = self.log.replace("Done", startup.SPARK_TIMEOUT + "\nDone") + startup.SPARK_TIMEOUT
        self.assertEqual({"seconds": 12.125, "timeouts": 2}, startup.startup_report(log, {"Networks"}, True))

    def test_incomplete_evidence_fails(self):
        for marker in ("Stopping server", "Previous clean shutdown: Yes", "Enabling Networks",
                       "Slimefun startup task (ms)", "Done ("):
            with self.subTest(marker=marker), self.assertRaises(ValueError):
                startup.startup_report(self.log.replace(marker, ""), {"Networks"}, True)
        for line in ("[13:11:12 ERROR]: failed", "Disabling Networks v1", "Watchdog"):
            with self.subTest(line=line), self.assertRaises(ValueError):
                startup.startup_report(line + "\n" + self.log, {"Networks"}, True)

    def test_absent_metadata_cannot_silently_change_server_build(self):
        with patch.object(startup, "fetch", side_effect=TimeoutError) as fetch:
            with self.assertRaises(TimeoutError):
                startup.latest_server("paper", Path("."))
            fetch.assert_called_once()

    def test_reject_corrupt_input_before_staging(self):
        with TemporaryDirectory() as directory, patch.object(startup, "fetch", return_value=b"wrong bytes"):
            dest = Path(directory) / "plugin.jar"
            with self.assertRaises(ValueError):
                startup.install(dest, "https://example.invalid/plugin.jar", "0" * 64)
            self.assertFalse(dest.exists())

    def test_limit_applies_only_to_the_server_and_uses_allowed_cpu_ids(self):
        with patch.object(startup.os, "sched_getaffinity", return_value={7, 3, 8}, create=True):
            plain = startup.java_command("record", None)
            self.assertEqual("java", plain[0])
            self.assertEqual(["taskset", "--cpu-list", "3,7", *plain], startup.java_command("record", 2))
            with self.assertRaises(ValueError):
                startup.java_command("record", 4)
