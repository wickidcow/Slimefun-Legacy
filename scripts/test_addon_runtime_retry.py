"""Run the runtime addon entry point with deterministic Gradle process results."""
import contextlib
import io
import os
import subprocess
import textwrap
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

    def test_runtime_gradle_cache_follows_the_verified_addon_checkout(self):
        root = Path(__file__).resolve().parents[1]
        workflow = (root / ".github/workflows/addon-runtime-smoke.yml").read_text(encoding="utf-8")
        producer, consumer = workflow.split("  build-slimefun:\n", 1)[1].split("  addons:\n", 1)
        self.assertIn("          cache: gradle\n", producer)
        self.assertNotIn("cache-dependency-path:", producer)
        self.assertEqual(1, consumer.count("      - name: Clone exact addon source\n"))
        self.assertLess(consumer.index("Clone exact addon source"), consumer.index("actions/setup-java@v5"))
        self.assertIn("cache: ${{ steps.addon_source.outputs.cache }}", consumer)
        self.assertIn("cache-dependency-path: build/runtime-gradle-source.txt", consumer)
        self.assertLess(consumer.index("actions/setup-java@v5"), consumer.index("scripts/build_addon_against_slimefun.py"))

        # Exercise the actual post-clone check and cache selector with no network.
        start = consumer.index('          if [[ -n "$EXPECTED_COMMIT"')
        body = textwrap.dedent(consumer[start:consumer.index("      - uses:", start)])
        def select(repo, sha, marker, expected=""):
            with tempfile.TemporaryDirectory() as tmp:
                base = Path(tmp)
                (base / "addon").mkdir()
                (base / "addon" / marker).touch()
                env = dict(os.environ, RUNNER_TEMP=tmp, GITHUB_OUTPUT=str(base / "outputs"),
                           ADDON_REPOSITORY=repo, ACTUAL_COMMIT=sha, EXPECTED_COMMIT=expected)
                proc = subprocess.run(["bash", "-euc", body], env=env, cwd=tmp, capture_output=True)
                key = base / "build/runtime-gradle-source.txt"
                outputs = base / "outputs"
                return (proc.returncode, key.read_bytes() if key.exists() else None,
                        outputs.read_text() if outputs.exists() else "")

        first = select("wickidcow/SF_FastMachines", "a" * 40, "build.gradle.kts", "a" * 40)
        self.assertEqual((0, "cache=gradle\n"), (first[0], first[2]))
        self.assertTrue(first[1])
        self.assertEqual(first, select("wickidcow/SF_FastMachines", "a" * 40, "build.gradle"))
        self.assertNotEqual(first[1], select("wickidcow/SF_JustEnoughGuide", "a" * 40, "build.gradle.kts")[1])
        self.assertNotEqual(first[1], select("wickidcow/SF_FastMachines", "b" * 40, "build.gradle.kts")[1])
        self.assertEqual((0, None, ""), select("wickidcow/SF_BetterChests", "a" * 40, "pom.xml"))
        self.assertEqual((1, None, ""), select("wickidcow/SF_FastMachines", "a" * 40, "build.gradle", "b" * 40))

    def test_transient_retry_repeats_the_same_build(self):
        self.run_case([UNAVAILABLE], 2, True)
        self.run_case([UNAVAILABLE] * 3, 3, False)

    def test_compiler_and_test_failures_stop_immediately(self):
        self.run_case(["Compilation failed at line 429"], 1, False)
        self.run_case([UNAVAILABLE, "There were failing tests"], 2, False)
        self.run_case([UNAVAILABLE + "\nUnresolved reference"], 1, False)


if __name__ == "__main__":
    unittest.main()
