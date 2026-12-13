#!/usr/bin/env python3
"""Fail-closed v84 CI dependency-resolution guards; no network or builds."""

from pathlib import Path
import re
import unittest

from scripts.compile_addon_paper_26_3 import is_transient_gradle_resolution_failure

ROOT = Path(__file__).resolve().parents[1]
BASELINE = ".github/workflows/compatibility-ci.yml"
COMPILE = ".github/workflows/paper-26.3-addon-compile.yml"


def only_job(text: str, name: str, successor: str | None = None) -> str:
    marker = "\n  " + name + ":\n"
    if text.count(marker) != 1:
        raise ValueError("Missing or duplicated CI job: " + name)
    tail = text.split(marker, 1)[1]
    if successor is None:
        next_job = re.search(r"\n  [a-z][a-z0-9-]*:\n", tail)
        return tail[:next_job.start()] if next_job else tail
    following = "\n  " + successor + ":\n"
    if tail.count(following) != 1:
        raise ValueError("Missing next CI job: " + successor)
    return tail.split(following, 1)[0]


def checked_ci(compatibility: str, compile_source: str) -> None:
    job = only_job(compatibility, "build-baseline-slimefun", "build-legacy-floor-slimefun")
    required = (
        "needs: [prepare-release-baselines, build-slimefun]",
        "runs-on: ubuntu-latest",
        "timeout-minutes: 30",
        "working-directory: baseline-source",
        "ref: ${{ github.sha }}",
        "path: compatibility-tools",
        "scripts/run_gradle_with_repository_retry.py",
        "scripts/compile_addon_paper_26_3.py",
        "ref: ${{ needs.prepare-release-baselines.outputs.previous_ref }}",
        "path: baseline-source",
        'RETRY_TOOL="$GITHUB_WORKSPACE/compatibility-tools/scripts/run_gradle_with_repository_retry.py"',
        '--log "$RUNNER_TEMP/legacy-baseline-retry/spotless.log" -- ./gradlew spotlessApply --no-daemon',
        '--log "$RUNNER_TEMP/legacy-baseline-retry/build.log" -- ./gradlew clean build --no-daemon',
        "name: slimefun-baseline-jar",
        "baseline-source/build/libs/Slimefun-*.jar",
        "name: compatibility-baseline-retry-logs",
        "if: always()",
    )
    for field in required:
        expected = 2 if field == "scripts/run_gradle_with_repository_retry.py" else 1
        if job.count(field) != expected:
            raise ValueError("Historical baseline dependency gate changed: " + field)
    if "continue-on-error:" in job or "--offline" in job:
        raise ValueError("The previous-stable baseline must remain a strict live compile gate")
    if not (job.index("path: compatibility-tools") < job.index("path: baseline-source")
            < job.index("python3 -B \"$RETRY_TOOL\"")):
        raise ValueError("Separate current retry helper from untouched historical checkout")

    addon = only_job(compile_source, "compile-addons")
    for field in (
        "needs: [detect-paper-api, build-core-candidate, prepare-addon-matrix]",
        "fail-fast: false",
        "max-parallel: 2",
        "cache: gradle",
        "source_commit",
        "name: Primary 26.3 compile -",
        "python3 preflight-tools/scripts/compile_addon_paper_26_3.py",
    ):
        if addon.count(field) != 1:
            raise ValueError("Primary maintained-addon compile protection changed: " + field)
    if "continue-on-error:" in addon or "--offline" in addon or "skipTests" in addon:
        raise ValueError("Do not bypass real addon compilation or resolution")


class DependencyCiGuardsTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.compat = (ROOT / BASELINE).read_text(encoding="utf-8")
        cls.addon = (ROOT / COMPILE).read_text(encoding="utf-8")

    def test_real_source_strictly_gates_historical_baseline_and_addon_compile(self):
        checked_ci(self.compat, self.addon)

    def test_baseline_failure_gate_cannot_be_bypassed(self):
        for previous, replacement in (
            ("needs: [prepare-release-baselines, build-slimefun]", "needs: prepare-release-baselines"),
            ("ref: ${{ github.sha }}", "ref: master"),
            ("ref: ${{ needs.prepare-release-baselines.outputs.previous_ref }}", "ref: master"),
            ("path: baseline-source", "path: compatibility-tools"),
            ("-- ./gradlew clean build --no-daemon", "-- ./gradlew assemble --no-daemon"),
            ("-- ./gradlew spotlessApply --no-daemon", "-- ./gradlew help --no-daemon"),
            ("name: slimefun-baseline-jar", "name: missing-previous-stable-jar"),
        ):
            with self.subTest(previous=previous):
                baseline = only_job(self.compat, "build-baseline-slimefun", "build-legacy-floor-slimefun")
                self.assertEqual(baseline.count(previous), 1)
                marker = "\n  build-baseline-slimefun:\n"
                mutated = self.compat.replace(
                    marker + baseline, marker + baseline.replace(previous, replacement, 1), 1
                )
                with self.assertRaises(ValueError):
                    checked_ci(mutated, self.addon)

    def test_baseline_does_not_accept_skipped_or_offline_comparison(self):
        needle = "    runs-on: ubuntu-latest\n    timeout-minutes: 30"
        section = only_job(self.compat, "build-baseline-slimefun", "build-legacy-floor-slimefun")
        self.assertIn(needle, section)
        prefix = "\n  build-baseline-slimefun:\n"
        for insertion in ("\n    continue-on-error: true", "\n    --offline"):
            with self.subTest(insertion=insertion), self.assertRaises(ValueError):
                checked_ci(self.compat.replace(prefix, prefix + insertion, 1), self.addon)

    def test_addon_probe_still_compiles_against_exact_candidate(self):
        before, marker, addon_body = self.addon.partition("\n  compile-addons:\n")
        self.assertTrue(marker, "The negative control must select the actual addon job")
        for old, new in (
            ("max-parallel: 2", "max-parallel: 4"),
            ("cache: gradle", "cache: none"),
            ("fail-fast: false", "fail-fast: true"),
        ):
            self.assertIn(old, addon_body)
            with self.subTest(setting=old), self.assertRaises(ValueError):
                checked_ci(self.compat, before + marker + addon_body.replace(old, new, 1))

    def test_429_is_only_a_resolution_retry_not_source_failure(self):
        self.assertTrue(is_transient_gradle_resolution_failure(
            "Could not resolve all artifacts for configuration 'classpath'. "
            "Could not HEAD artifact.pom: Received status code 429 from server: Too Many Requests"))
        self.assertFalse(is_transient_gradle_resolution_failure(
            "Compilation failed: cannot find symbol in addon source (network 429 was mentioned in a comment)"))
        self.assertFalse(is_transient_gradle_resolution_failure("Could not resolve all artifacts: artifact absent"))
        self.assertFalse(is_transient_gradle_resolution_failure("One warning: 429; BUILD FAILED"))


if __name__ == "__main__":
    unittest.main()
