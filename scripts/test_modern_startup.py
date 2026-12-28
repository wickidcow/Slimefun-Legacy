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
