"""Fail-closed Paper 26.2 smoke retry contract; native server gates remain unchanged."""
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
WORKFLOW = ROOT / ".github/workflows/runtime-smoke.yml"


def require(condition, message):
    if not condition:
        raise AssertionError(message)


def verify(source):
    old_format = "\n          ./gradlew spotlessApply --no-daemon"
    old_build = "\n          ./gradlew clean shadowJar --no-daemon"
    require(old_format not in source and old_build not in source, "Unbounded Gradle calls remain")
    wrapper = "python3 scripts/run_gradle_with_repository_retry.py --log "
    require(source.count(wrapper) == 2, "Expected one bounded format and one bounded JAR build")
    format_cmd = wrapper + "build-retry-logs/paper262-format.log -- ./gradlew spotlessApply --no-daemon"
    build_cmd = wrapper + "build-retry-logs/paper262-build.log -- ./gradlew clean shadowJar --no-daemon"
    require(source.count(format_cmd) == 1 and source.count(build_cmd) == 1, "Original Gradle args drifted")
    start = source.index("Build production Slimefun JAR")
    require(source.index("Verify Slimefun Legacy invariants") < start, "Original source gate skipped")
    require(source.index("Validate bounded Gradle retry and exact smoke commands") < start, "Cheap preflight missing")
    require(source.index(format_cmd) < source.index(build_cmd), "Format and build order changed")
    require(source.index("Boot-test stable Paper 26.2 twice") > source.index(build_cmd), "Runtime probe lost")
    require(source.count("python3 -m unittest scripts.test_runtime_smoke_bounded_retry -v") == 1, "Source tests not invoked")
    require("build-retry-logs/*.log" in source, "Retain bounded repository evidence")
    require("scripts/run_gradle_with_repository_retry.py" in source.split("  push:", 1)[1], "Retry helper changes must trigger workflow")
    return True


class RuntimeSmokeRetryContract(unittest.TestCase):
    def setUp(self):
        self.source = WORKFLOW.read_text(encoding="utf-8")

    def test_exact_commands_remain_bounded(self):
        self.assertTrue(verify(self.source))

    def test_unbounded_calls_cannot_be_reintroduced(self):
        for old in ("\n          ./gradlew spotlessApply --no-daemon", "\n          ./gradlew clean shadowJar --no-daemon"):
            with self.subTest(old=old), self.assertRaises(AssertionError):
                verify(self.source + old)

    def test_source_gate_and_retries_cannot_be_omitted(self):
        for before,after in (
            ("Verify Slimefun Legacy invariants", "No invariants"),
            ("Validate bounded Gradle retry and exact smoke commands", "No tests"),
            ("build-retry-logs/paper262-build.log", "build-retry-logs/other.log"),
            ("-- ./gradlew clean shadowJar --no-daemon", "-- ./gradlew clean test shadowJar --no-daemon"),
            ("Boot-test stable Paper 26.2 twice", "No runtime test"),
        ):
            with self.subTest(before=before), self.assertRaises((AssertionError, ValueError)):
                verify(self.source.replace(before, after))


if __name__ == "__main__":
    unittest.main()
