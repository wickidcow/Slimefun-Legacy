"""Run the runtime addon entry point with deterministic Gradle process results."""
import contextlib
import io
from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch

import build_addon_against_slimefun as runtime
import compile_addon_paper_26_3 as compiler

UNAVAILABLE = "Could not GET 'https://repo.maven.apache.org/maven2/example'. Received status code 429"


class RuntimeRetryTest(unittest.TestCase):
    def run_case(self, failures, expected_attempts, success):
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp)
            source = root / "source"
            source.mkdir()
            (source / "build.gradle.kts").touch()
            (source / "gradlew").touch()
            candidate = root / "core.jar"
            candidate.write_bytes(b"candidate")
            output = root / "runtime"
            calls = []

            def attempt(command, *, cwd, env, log):
                calls.append((list(command), cwd, env["SLIMEFUN_COMPATIBILITY_JAR"]))
                if len(calls) <= len(failures):
                    log.write(failures[len(calls) - 1] + "\n")
                    return 1
                libs = cwd / "build/libs"
                libs.mkdir(parents=True)
                (libs / "addon.jar").write_bytes(b"success")
                return 0

            with (patch("sys.argv", ["probe", str(source), str(candidate), str(output)]),
                  patch.object(compiler, "stream_command", side_effect=attempt),
                  patch.object(runtime.compatibility, "stage_maintained_jeg", return_value=None),
                  patch("time.sleep") as sleep, contextlib.redirect_stdout(io.StringIO()),
                  contextlib.redirect_stderr(io.StringIO())):
                result = runtime.main()
            self.assertEqual(0 if success else 1, result)
            self.assertEqual(expected_attempts, len(calls))
            self.assertEqual([calls[0]] * expected_attempts, calls)
            self.assertEqual(str(candidate.resolve()), calls[0][2])
            self.assertEqual([30, 60][:expected_attempts - 1], [c.args[0] for c in sleep.call_args_list])
            self.assertEqual(success, (output / "addon.jar").exists())
            self.assertEqual(expected_attempts - 1, (output / "report/runtime.log").read_text().count(
                "Transient Gradle repository resolution failure"))

    def test_runtime_consumers_use_the_seed_producers_maven_version(self):
        root = Path(__file__).resolve().parents[1]
        workflow = (root / ".github/workflows/addon-runtime-smoke.yml").read_text(encoding="utf-8")
        triggers, jobs = workflow.split("jobs:\n", 1)
        for path in ("install_maven_3_10.sh", "test_install_maven_3_10.py",
                     "prime_maven_install_plugin.py", "test_prime_maven_install_plugin.py",
                     "maven_jacoco_seed.py", "test_maven_jacoco_seed.py"):
            self.assertIn(f"      - 'scripts/{path}'\n", triggers)
        producer, consumer = jobs.split("  build-slimefun:\n", 1)[1].split("  addons:\n", 1)
        install = "        run: bash scripts/install_maven_3_10.sh\n"
        for job, goal in ((producer, "prepare"), (consumer, "restore")):
            self.assertEqual(1, job.count(install))
            self.assertLess(job.index(install), job.index(f"scripts/prime_maven_install_plugin.py {goal} "))
        self.assertLess(consumer.index("scripts/prime_maven_install_plugin.py restore "),
                        consumer.index("scripts/build_addon_against_slimefun.py"))

    def test_transient_retry_repeats_the_same_build(self):
        self.run_case([UNAVAILABLE], 2, True)
        self.run_case([UNAVAILABLE] * 3, 3, False)

    def test_compiler_and_test_failures_stop_immediately(self):
        self.run_case(["Compilation failed at line 429"], 1, False)
        self.run_case([UNAVAILABLE, "There were failing tests"], 2, False)
        self.run_case([UNAVAILABLE + "\nUnresolved reference"], 1, False)


if __name__ == "__main__":
    unittest.main()
