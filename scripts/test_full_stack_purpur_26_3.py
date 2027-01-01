#!/usr/bin/env python3
"""Offline regression checks for pinned Purpur builds with the canonical addon bundle.

The tests do not download server builds, mutate worlds, or claim runtime success.
Actual compatibility requires the separate GitHub Actions double-boot lane.
"""

from __future__ import annotations

import hashlib
import json
import os
from pathlib import Path
import subprocess
import sys
import tempfile
import textwrap
import unittest
import zipfile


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


class PublishedBundleTests(unittest.TestCase):
    """Run the workflow's real download step against an offline release."""

    ASSET = "SFLAddons_1.21.11-26.4.1.zip"
    TARGET = Path("bundle/SF_Addons_1.21.11-26.3.zip")

    def setUp(self):
        temporary = tempfile.TemporaryDirectory()
        self.addCleanup(temporary.cleanup)
        self.root = Path(temporary.name)
        with zipfile.ZipFile(self.root / self.ASSET, "w") as bundle:
            bundle.writestr("fixture", "release")
        self.data = (self.root / self.ASSET).read_bytes()
        self.asset = {"name": self.ASSET, "state": "uploaded",
                      "digest": "sha256:" + hashlib.sha256(self.data).hexdigest()}
        self.release = {"tag_name": "v4.1.91", "draft": False, "prerelease": False, "assets": [self.asset]}
        source = WORKFLOW.read_text().split("- name: Download addon bundle under test", 1)[1]
        self.step = textwrap.dedent(source.split("run: |\n", 1)[1].split("\n      - name:", 1)[0])

    def fetch(self, event="schedule"):
        fake_gh = """
        gh() {
          case "$*" in
            "api repos/fixture/core/releases/latest") cat release.json ;;
            "release download v4.1.91 --repo fixture/core --pattern SFLAddons_1.21.11-26.4.1.zip --output "*)
              cp "$7" "$9" ;;
            *) echo "Unexpected download" >&2; return 2 ;;
          esac
        }
        """
        (self.root / "release.json").write_text(json.dumps(self.release))
        return subprocess.run(["bash", "-c", fake_gh + self.step], cwd=self.root,
                              env=dict(os.environ, GITHUB_EVENT_NAME=event, GITHUB_REPOSITORY="fixture/core",
                                       GITHUB_SHA="a" * 40), text=True, capture_output=True, timeout=10)

    def test_schedule_and_dispatch_preserve_exact_public_bytes_and_provenance(self):
        for event in ("schedule", "workflow_dispatch"):
            with self.subTest(event=event):
                result = self.fetch(event)
                self.assertEqual(result.returncode, 0, result.stderr)
                self.assertEqual((self.root / self.TARGET).read_bytes(), self.data)
                source = (self.root / "bundle/bundle-source.txt").read_text().splitlines()
                self.assertEqual(source, ["source=release", "release_tag=v4.1.91", f"release_asset={self.ASSET}",
                                          "digest=" + self.asset["digest"], "head_sha=" + "a" * 40])
                (self.root / self.TARGET).unlink()
                (self.root / "bundle/bundle-source.txt").unlink()

    def test_missing_ambiguous_or_changed_release_cannot_pass_as_verified(self):
        original = self.release
        for change in ({"draft": True}, {"prerelease": True}, {"assets": []},
                       {"assets": [self.asset, self.asset]},
                       {"assets": [dict(self.asset, name=self.TARGET.name)]},
                       {"assets": [dict(self.asset, digest="sha256:" + "0" * 64)]}):
            with self.subTest(change=change):
                self.release = {**original, **change}
                self.assertNotEqual(self.fetch().returncode, 0)
                self.assertFalse((self.root / "bundle/bundle-source.txt").exists())


class PurpurFullStackContractTests(unittest.TestCase):
    @classmethod
    def setUpClass(cls) -> None:
        cls.source = HARNESS.read_text(encoding="utf-8")
        cls.workflow = WORKFLOW.read_text(encoding="utf-8")

    def test_experimental_profiles_create_missing_parent_but_refuse_existing_runs(self) -> None:
        for software in ("paper", "purpur"):
            for version in ("26.4", "26.4.1"):
                with self.subTest(software=software, version=version):
                    self.check_disposable_directory(software, version)

    def check_disposable_directory(self, software, version):
        with tempfile.TemporaryDirectory() as folder:
            root = Path(folder)
            # A deliberately invalid ZIP stops the real harness before any download.
            source = root / "fixture"
            source.write_bytes(b"offline")
            work = root / "build" / f"full-stack-{software}-{version}"
            env = dict(os.environ, SERVER_MINECRAFT_VERSION=version, SERVER_SOFTWARE=software,
                       SFL_EXPERIMENTAL_26_4="true", PURPUR_SMOKE_BUILD="", WORLDEDIT_RUNTIME_VERSION_ID="")
            command = ["bash", str(HARNESS), str(source), str(source), str(work)]
            for override in ({"PURPUR_SMOKE_BUILD": "2665"}, {"WORLDEDIT_RUNTIME_VERSION_ID": "latest"},
                             {"SFL_EXPERIMENTAL_26_4": "false"}):
                result = subprocess.run(command, env={**env, **override}, capture_output=True, text=True, timeout=10)
                self.assertNotEqual(0, result.returncode)
                self.assertIn("Unsupported full-stack override", result.stderr)
                self.assertFalse(work.exists())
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

    def test_timeouts_capture_the_test_server_before_cleanup_and_cannot_pass(self):
        # Run the real lifecycle functions with a tiny process in place of a download.
        body = self.source[self.source.index("normalize_log() {"):self.source.index("run_cycle first false")]
        for phase in ("startup", "shutdown"):
            with self.subTest(phase=phase), tempfile.TemporaryDirectory() as folder:
                root = Path(folder)
                fake_java = root / "java"
                fake_java.write_text("""#!/usr/bin/env bash
trap 'exit 0' TERM
echo "$$" > server.pid
if [[ "$PHASE" == shutdown ]]; then echo 'Done (1s)!'; fi
while read -r command; do
    if [[ "$PHASE" == startup && "$command" == stop ]]; then exit 0; fi
done
""")
                diagnostic = root / "jcmd"
                diagnostic.write_text("""#!/usr/bin/env bash
echo "$1 $2"
""")
                for path in (fake_java, diagnostic):
                    path.chmod(0o700)
                env = dict(os.environ, PATH=f"{root}:{os.environ['PATH']}", WORK_DIR=folder, PHASE=phase,
                           MC_VERSION="26.4.1", SOFTWARE_NAME="Purpur",
                           STARTUP_TIMEOUT_SECONDS="1" if phase == "startup" else "5",
                           SHUTDOWN_TIMEOUT_SECONDS="0" if phase == "shutdown" else "5")
                shell = "set -euo pipefail\nsleep() { command sleep 0.1; }\n" + body + "\nrun_cycle first false\n"
                result = subprocess.run(["bash", "-c", shell], env=env, capture_output=True, text=True, timeout=12)
                self.assertEqual(1, result.returncode, result.stderr)
                self.assertIn(f"Purpur 26.4.1/first {phase} timed out", result.stderr)
                pid = (root / "server.pid").read_text().strip()
                captured = (root / f"first.{phase}.threads.log").read_text().strip()
                self.assertEqual(f"{pid} Thread.print", captured)
                self.assertFalse((root / "smoke-result.txt").exists())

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

    def test_experimental_profiles_require_explicit_opt_in_and_forbid_build_overrides(self) -> None:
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
        self.assertIn("PURPUR_SMOKE_BUILD: ${{ matrix.minecraft == '26.3' && matrix.build || '' }}", self.workflow)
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
        self.assertIn("Full stack experimental Purpur ${{ matrix.minecraft }} build ${{ matrix.build }}", self.workflow)
        self.assertIn("SFL_EXPERIMENTAL_26_4: ${{ matrix.minecraft != '26.3' && 'true' || 'false' }}", self.workflow)
        self.assertIn("build/full-stack-purpur-${{ matrix.minecraft }}/stack-inputs.json", self.workflow)
        self.assertIn("name: full-stack-runtime-purpur-${{ matrix.minecraft }}", self.workflow)
        self.assertIn('verify_runtime_configuration.py', self.source)
        self.assertIn('--verify-log "$normalized"', self.source)
        self.assertIn("Clean shutdown persistence: observed on second boot", self.source)
        self.assertIn('bundle/bundle-source.txt', self.workflow)


if __name__ == "__main__":
    unittest.main()
