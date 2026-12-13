"""Keep dependency retries confined to Gradle before native server tests."""
from pathlib import Path
import re
import unittest

ROOT = Path(__file__).resolve().parents[1]
BEACON = ROOT / ".github/workflows/native-beacon-chunk-policy.yml"
PREFLIGHT = ROOT / ".github/workflows/paper-26.3-preflight.yml"
WRAPPER = "scripts/run_gradle_with_repository_retry.py"
HELPERS = (WRAPPER, "scripts/compile_addon_paper_26_3.py", "scripts/test_beacon_preflight_retry.py")


class NativeBuildRetryTest(unittest.TestCase):
    def test_native_jobs_watch_their_retry_dependencies(self):
        for workflow in (BEACON, PREFLIGHT):
            paths = workflow.read_text(encoding="utf-8").split("  pull_request:", 1)[1].split("    paths:", 1)[1]
            paths = re.split(r"\n  \w", paths, 1)[0]
            for path in HELPERS:
                with self.subTest(workflow=workflow.name, path=path):
                    self.assertIn("      - '" + path + "'", paths.splitlines())

    def test_beacon_build_retry_leaves_native_run_single_shot(self):
        body = BEACON.read_text(encoding="utf-8")
        task = "./gradlew --no-daemon test shadowJar writeCompatibilityCompileClasspath"
        command = f'python3 {WRAPPER} --log "$RUNNER_TEMP/beacon-core.log" -- {task}'
        probe = "python3 scripts/runtime/beacon_policy/run_probe.py"
        self.assertEqual(body.count(WRAPPER + " --log"), 1)
        self.assertEqual(body.count(command), 1)
        self.assertEqual(body.count(probe), 1)
        self.assertLess(body.index(command), body.index(probe))

    def test_preflight_preserves_detected_api_and_all_gameplay_tests(self):
        body = PREFLIGHT.read_text(encoding="utf-8")
        api = '-PpaperApiVersion="$PAPER_API_VERSION"'
        expected = [
            ("compile", f"./gradlew clean compileJava {api} --no-daemon"),
            ("gameplay", f"./gradlew test {api} \\"),
            ("format", "./gradlew spotlessApply --no-daemon"),
            ("build", f"./gradlew clean shadowJar {api} --no-daemon"),
        ]
        self.assertEqual(body.count(WRAPPER + " --log"), len(expected))
        for label, task in expected:
            command = f'python3 {WRAPPER} --log "$RUNNER_TEMP/preflight-{label}.log" -- {task}'
            self.assertEqual(body.count(command), 1, label)
        self.assertEqual(body.count('bash -lc "$ADDON_COMPILE_COMMAND"'), 1)
        self.assertGreaterEqual(body.count("--tests io.github."), 10)
        smoke = body.split("  paper-runtime-smoke:", 1)[1]
        self.assertEqual(smoke.count("bash scripts/paper_26_3_runtime_smoke.sh"), 1)
        self.assertLess(smoke.index("preflight-format.log"), smoke.index("preflight-build.log"))
        self.assertLess(smoke.index("preflight-build.log"), smoke.index("bash scripts/paper_26_3_runtime_smoke.sh"))


if __name__ == "__main__":
    unittest.main()
