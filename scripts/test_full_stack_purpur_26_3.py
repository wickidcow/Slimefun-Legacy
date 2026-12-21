#!/usr/bin/env python3
"""Offline regression checks for pinned Purpur 26.3 with the canonical addon bundle.

The tests do not download server builds, mutate worlds, or claim runtime success.
Actual compatibility requires the separate GitHub Actions double-boot lane.
"""

from __future__ import annotations

import os
from pathlib import Path
import subprocess
import sys
import tempfile
import unittest


ROOT = Path(__file__).resolve().parents[1]
HARNESS = ROOT / "scripts" / "full_stack_runtime_smoke.sh"
WORKFLOW = ROOT / ".github" / "workflows" / "paper-26.3-full-stack.yml"


def probe(software: str, version: str) -> subprocess.CompletedProcess[str]:
    env = os.environ.copy()
    env.update({
        "SERVER_SOFTWARE": software,
        "SERVER_MINECRAFT_VERSION": version,
        "PURPUR_SMOKE_BUILD": "2646",
    })
    # Existing/unsupported lanes exit before attempting any downloads because
    # the supplied JAR and addon bundle do not exist.
    return subprocess.run(
        [
            "bash", str(HARNESS),
            str(ROOT / "missing-purpur-full-stack.jar"),
            str(ROOT / "missing-purpur-addon-bundle.zip"),
        ],
        env=env,
        capture_output=True,
        text=True,
        check=False,
        timeout=10,
    )


class PurpurFullStackContractTests(unittest.TestCase):
    @classmethod
    def setUpClass(cls) -> None:
        cls.source = HARNESS.read_text(encoding="utf-8")
        cls.workflow = WORKFLOW.read_text(encoding="utf-8")

    def test_paper_patch_creates_missing_parent_but_refuses_existing_run(self) -> None:
        with tempfile.TemporaryDirectory() as folder:
            root = Path(folder)
            # A deliberately invalid ZIP stops the real harness before any download.
            source = root / "fixture"
            source.write_bytes(b"offline")
            work = root / "build" / "full-stack-26.4.1"
            env = dict(os.environ, SERVER_MINECRAFT_VERSION="26.4.1", SERVER_SOFTWARE="paper",
                       SFL_EXPERIMENTAL_26_4="true", PURPUR_SMOKE_BUILD="", WORLDEDIT_RUNTIME_VERSION_ID="")
            command = ["bash", str(HARNESS), str(source), str(source), str(work)]
            result = subprocess.run(command, env=env, capture_output=True, text=True, timeout=10)
            self.assertNotEqual(0, result.returncode)
            evidence = work / "plugins" / "bStats" / "config.yml"
            self.assertTrue(evidence.is_file(), result.stderr)
            evidence.write_bytes(b"earlier run")
            result = subprocess.run(command, env=env, capture_output=True, text=True, timeout=10)
            self.assertNotEqual(0, result.returncode)
            self.assertEqual(b"earlier run", evidence.read_bytes())

    def test_bash_syntax(self) -> None:
        result = subprocess.run(
            ["bash", "-n", str(HARNESS)], capture_output=True, text=True, check=False,
        )
        self.assertEqual(0, result.returncode, result.stderr)

    def test_complete_log_is_checked_after_the_process_exits_on_every_version(self) -> None:
        cycle = self.source.split('run_cycle() {', 1)[1].split('run_cycle first false', 1)[0]
        check = cycle.index('verify_runtime_configuration.py" "$normalized" --full-stack')
        self.assertLess(cycle.index('wait "$pid" || status=$?'), check)
        self.assertLess(cycle.index('normalize_log "$console" "$normalized"'), check)
        self.assertLess(check, cycle.index('if [[ "$MC_VERSION" == "26.4" || "$MC_VERSION" == "26.4.1" ]]'))

    def test_successful_exit_cannot_mask_shutdown_errors(self) -> None:
        check = ROOT / 'scripts' / 'verify_runtime_configuration.py'
        start = '[12:00:01 INFO]: Done (3s)!\n[12:00:04 INFO]: Stopping the server\n'
        stop = '[12:00:05 INFO]: Stopping server\n'
        with tempfile.TemporaryDirectory() as directory:
            log = Path(directory) / 'first.normalized.log'

            def verify(text):
                log.write_text(text, encoding='utf-8')
                result = subprocess.run([sys.executable, str(check), str(log), '--full-stack'],
                                        capture_output=True, text=True, timeout=10)
                self.assertEqual(text, log.read_text(encoding='utf-8'))
                return result

            self.assertEqual(0, verify(start + stop).returncode)
            for error in ('Accessing poi chunk off-main', 'Thread failed main thread check',
                          'Thread failed region check', '[12:00:05 ERROR]: late task',
                          '[12:00:05 FATAL]: worker', 'Watchdog', 'Error occurred while disabling Slimefun'):
                for text in (start + error + '\n' + stop, start + stop + error + '\n'):
                    with self.subTest(text=text):
                        result = verify(text)
                        self.assertEqual(1, result.returncode)
                        self.assertIn(error, result.stderr)
            for text in (start, stop + start, start + stop + stop):
                with self.subTest(text=text):
                    self.assertEqual(1, verify(text).returncode)

    def test_all_existing_paper_versions_remain_accepted(self) -> None:
        for version in ("1.21.11", "26.2", "26.3"):
            with self.subTest(version=version):
                result = probe("paper", version)
                self.assertNotEqual(0, result.returncode)
                self.assertNotIn("Unsupported full-stack", result.stderr)

    def test_purpur_26_3_is_the_only_new_software_version_pair(self) -> None:
        result = probe("purpur", "26.3")
        self.assertNotEqual(0, result.returncode)
        self.assertNotIn("Unsupported full-stack", result.stderr)
        for software, version in (
            ("purpur", "26.2"), ("purpur", "26.4"),
            ("folia", "26.3"), ("leaf", "26.3"), ("paper", "26.4"), ("paper", "26.4.1"), ("purpur", "26.4.1"),
        ):
            with self.subTest(software=software, version=version):
                invalid = probe(software, version)
                self.assertNotEqual(0, invalid.returncode)
                self.assertIn("Unsupported full-stack", invalid.stderr)

    def test_purpur_build_is_explicitly_pinned_and_api_verified(self) -> None:
        self.assertIn('PURPUR_SMOKE_BUILD: \'2646\'', self.workflow)
        self.assertIn("PURPUR_SMOKE_BUILD:?", self.source)
        self.assertIn("any(.builds.all[]?; tostring == $build)", self.source)
        self.assertIn('https://api.purpurmc.org/v2/purpur/26.3', self.source)
        self.assertIn("SERVER_CHANNEL=\"pinned-experimental\"", self.source)
        self.assertIn('Software: ${SOFTWARE_NAME}', self.source)

    def test_reuses_exact_addon_artifacts_without_release_fallback(self) -> None:
        self.assertIn("needs: [build-core, fetch-bundle]", self.workflow)
        self.assertIn("name: full-stack-core", self.workflow)
        self.assertIn("name: full-stack-addon-bundle", self.workflow)
        self.assertIn("bundle/SF_Addons_1.21.11-26.3.zip", self.workflow)
        self.assertIn('SF_ADDON_MANIFEST.json', self.source)
        self.assertIn('expected-addons.txt', self.source)
        self.assertIn('dependency-gated-addons.txt', self.source)
        self.assertIn('run_cycle first false\nrun_cycle second true', self.source)

    def test_retains_existing_paper_matrix_and_purpur_evidence(self) -> None:
        self.assertIn("minecraft: ['1.21.11', '26.2', '26.3', '26.4.1']", self.workflow)
        self.assertIn("Full stack experimental Purpur 26.3 build 2646", self.workflow)
        self.assertIn("name: full-stack-runtime-purpur-26.3", self.workflow)
        self.assertIn('verify_runtime_configuration.py', self.source)
        self.assertIn('--verify-log "$normalized"', self.source)
        self.assertIn("Clean shutdown persistence: observed on second boot", self.source)
        self.assertIn('bundle/bundle-source.txt', self.workflow)


if __name__ == "__main__":
    unittest.main()
