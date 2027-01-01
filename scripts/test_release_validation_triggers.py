"""Protect exact-source validation triggers for release-affecting inputs.

The release workflow runs pre-publication validation on selected master pushes,
but publication remains a separate explicit workflow_dispatch publish=true.
Every release-triggering push must also generate exact-source canonical bundle
and native recovery evidence, or the release check cannot succeed.
"""
from pathlib import Path
import json
import os
import subprocess
import textwrap
import unittest


ROOT = Path(__file__).resolve().parents[1]
WORKFLOW = ROOT / ".github/workflows/reproducible-release.yml"
BUNDLE = ROOT / ".github/workflows/build-sfl-addons-compat-bundle.yml"
NATIVE = ROOT / ".github/workflows/native-entity-retirement.yml"
LIVE_MONITOR = ROOT / ".github/workflows/native-live-identity-monitor.yml"
API = ROOT / ".github/workflows/api-compatibility.yml"
FOLIA_ADMISSION = ROOT / ".github/workflows/folia-26.3-addon-admission.yml"
GENERATED_CORE_INPUTS = (
    "compatibility/sfl-addon-release-matrix.json",
    "compatibility/r158-official-addon-releases.json",
    "compatibility/r159-official-addon-releases.json",
    "compatibility/r160-official-addon-releases.json",
    "compatibility/r161-official-addon-releases.json",
    "compatibility/r162-official-addon-releases.json",
    "compatibility/r163-official-addon-releases.json",
    "compatibility/r164-official-addon-releases.json",
    "compatibility/r165-official-addon-releases.json",
    "compatibility/r166-official-addon-releases.json",
    "compatibility/r167-official-addon-releases.json",
    "compatibility/r168-official-addon-releases.json",
    "compatibility/r169-official-addon-releases.json",
    "compatibility/r170-official-addon-releases.json",
    "compatibility/r171-official-addon-releases.json",
    "compatibility/r172-official-addon-releases.json",
    "compatibility/r173-official-addon-releases.json",
    "compatibility/r174-official-addon-releases.json",
    "compatibility/r175-official-addon-releases.json",
    "compatibility/r176-official-addon-releases.json",
    "compatibility/r177-official-addon-releases.json",
    "compatibility/r178-official-addon-releases.json",
    "compatibility/r179-official-addon-releases.json",
    "compatibility/r180-official-addon-releases.json",
    "compatibility/r181-official-addon-releases.json",
    "compatibility/r182-official-addon-releases.json",
    "compatibility/r183-official-addon-releases.json",
    "compatibility/r184-official-addon-releases.json",
    "compatibility/r185-official-addon-releases.json",
)
CORE_BUILD_INPUTS = (
    "src/**",
    "build.gradle.kts",
    "gradle/**",
    "gradle.properties",
) + GENERATED_CORE_INPUTS
API_INPUTS = CORE_BUILD_INPUTS + (
    "settings.gradle.kts",
    "gradlew",
    "gradlew.bat",
    "compatibility/release-baselines.json",
    "scripts/read_release_baselines.py",
    "scripts/write_api_surface.py",
    "scripts/check_api_compatibility.py",
    "scripts/test_release_validation_triggers.py",
    ".github/workflows/api-compatibility.yml",
)
FOLIA_ADMISSION_INPUTS = CORE_BUILD_INPUTS + (
    "scripts/test_release_validation_triggers.py",
)
RELEASE_INPUTS = (
    ".github/workflows/build-sfl-addons-compat-bundle.yml",
    "scripts/compile_addon_paper_26_3.py",
    "scripts/test_compile_addon_paper_26_3.py",
    "scripts/test_release_candidate_metadata.py",
    "scripts/test_release_validation_triggers.py",
    "scripts/verify_published_addon_bundle.py",
    "scripts/test_verify_published_addon_bundle.py",
    "scripts/test_actions_release_trigger_policy.py",

    "gradle.properties",
    "docs/releases/**",
    ".github/workflows/reproducible-release.yml",
    "scripts/runtime_download.sh",
    "compatibility/sfl-addon-release-matrix.json",
    "compatibility/r158-official-addon-releases.json",
    "compatibility/r159-official-addon-releases.json",
    "compatibility/r160-official-addon-releases.json",
    "compatibility/r161-official-addon-releases.json",
    "compatibility/r162-official-addon-releases.json",
    "compatibility/r163-official-addon-releases.json",
    "compatibility/r164-official-addon-releases.json",
    "compatibility/r165-official-addon-releases.json",
    "compatibility/r166-official-addon-releases.json",
    "compatibility/r167-official-addon-releases.json",
    "compatibility/r168-official-addon-releases.json",
    "compatibility/r169-official-addon-releases.json",
    "compatibility/r170-official-addon-releases.json",
    "compatibility/r171-official-addon-releases.json",
    "compatibility/r172-official-addon-releases.json",
    "compatibility/r173-official-addon-releases.json",
    "compatibility/r174-official-addon-releases.json",
    "compatibility/r175-official-addon-releases.json",
    "compatibility/r176-official-addon-releases.json",
    "compatibility/r177-official-addon-releases.json",
    "compatibility/r178-official-addon-releases.json",
    "compatibility/r179-official-addon-releases.json",
    "compatibility/r180-official-addon-releases.json",
    "compatibility/r181-official-addon-releases.json",
    "compatibility/r182-official-addon-releases.json",
    "compatibility/r183-official-addon-releases.json",
    "compatibility/r184-official-addon-releases.json",
    "compatibility/r185-official-addon-releases.json",
    "scripts/r158_official_addons.py",
    "scripts/stage_r158_official_addons.py",
    "scripts/test_r158_official_addons.py",
    "scripts/fixtures/r157-addon-release-matrix.json",
    "scripts/fixtures/r158-addon-release-matrix.json",
    "scripts/fixtures/r159-addon-release-matrix.json",
    "scripts/fixtures/r160-addon-release-matrix.json",
    "scripts/fixtures/r161-addon-release-matrix.json",
    "scripts/fixtures/r162-addon-release-matrix.json",
    "scripts/fixtures/r163-addon-release-matrix.json",
    "scripts/fixtures/r164-addon-release-matrix.json",
    "scripts/fixtures/r165-addon-release-matrix.json",
    "scripts/fixtures/r166-addon-release-matrix.json",
    "scripts/fixtures/r167-addon-release-matrix.json",
    "scripts/fixtures/r168-addon-release-matrix.json",
    "scripts/fixtures/r169-addon-release-matrix.json",
    "scripts/fixtures/r170-addon-release-matrix.json",
    "scripts/fixtures/r171-addon-release-matrix.json",
    "scripts/fixtures/r172-addon-release-matrix.json",
    "scripts/fixtures/r173-addon-release-matrix.json",
    "scripts/fixtures/r174-addon-release-matrix.json",
    "scripts/fixtures/r175-addon-release-matrix.json",
    "scripts/fixtures/r176-addon-release-matrix.json",
    "scripts/fixtures/r177-addon-release-matrix.json",
    "scripts/fixtures/r178-addon-release-matrix.json",
    "scripts/fixtures/r179-addon-release-matrix.json",
    "scripts/fixtures/r180-addon-release-matrix.json",
    "scripts/fixtures/r181-addon-release-matrix.json",
    "scripts/fixtures/r182-addon-release-matrix.json",
    "scripts/fixtures/r183-addon-release-matrix.json",
    "scripts/fixtures/r184-addon-release-matrix.json",
    "compatibility/release-baselines.json",
    "compatibility/support-contract.json",
    "compatibility/resource-pack-release.json",
    "scripts/published_storage_pair_lock.json",
    "scripts/stage_published_pair.py",
    "scripts/stage_unpublished_pair_candidate.py",
    "scripts/collect_release_runtime_evidence.py",
    "scripts/verify_release_runtime_evidence.py",
    "scripts/verify_release_full_stack_evidence.py",
    "scripts/test_release_full_stack_evidence.py",
    "scripts/test_release_runtime_evidence.py",
    "scripts/runtime/paired_addon_storage/**",
    "scripts/stage_current_release_pair.py",
    "scripts/test_current_native_pair_lock.py",
    "scripts/verify_release_resource_pack.py",
    "scripts/verify_sfl_release_assets.py",
    ".github/workflows/native-live-identity-monitor.yml",
    "scripts/runtime/live_identity_monitor/**",
    "scripts/runtime/entity_retirement/run_probe.py",
    "scripts/test_live_identity_monitor_probe.py",
    "scripts/verify_release_live_monitor_evidence.py",
    "scripts/test_release_live_monitor_evidence.py",
    "scripts/test_collect_release_runtime_evidence.py",
)


def event_paths(source: str, event: str) -> set[str]:
    lines = source.splitlines()
    marker = "  " + event + ":"
    if marker not in lines:
        raise AssertionError("Missing workflow trigger: " + event)
    start = lines.index(marker) + 1
    inside_paths = False
    paths = set()
    for line in lines[start:]:
        # The first next event or top-level YAML key ends this event's block.
        if line and not line.startswith("    "):
            break
        if line == "    paths:":
            inside_paths = True
        elif inside_paths and line.startswith("      - "):
            paths.add(line[8:].strip().strip("'\""))
        elif inside_paths and line.strip():
            inside_paths = False
    return paths


def covered_by(paths: set[str], required: str) -> bool:
    return any(
        path == required or
        (path.endswith("/**") and required.startswith(path[:-2]))
        for path in paths
    )


class ReleaseValidationTriggerTest(unittest.TestCase):
    def test_release_wait_distinguishes_slow_absent_and_failed_bundles(self):
        source = WORKFLOW.read_text(encoding="utf-8")
        start = source.index("          RUN_ID=''")
        end = source.index('          gh run download "$RUN_ID"', start)
        # Run the real selection loop with a virtual clock and no GitHub calls.
        fixture = r"""
set -euo pipefail
SECONDS=0
gh() {
    local status="$STATE" conclusion=""
    if [[ "$STATE" == missing ]]; then
        echo '[{"databaseId":99,"headSha":"other","status":"completed","conclusion":"success"}]'
        return
    elif [[ "$STATE" == queued && $SECONDS -ge 2400 ]]; then
        status=completed
        conclusion=success
    elif [[ "$STATE" == failure || "$STATE" == cancelled || "$STATE" == timed_out ]]; then
        status=completed
        conclusion="$STATE"
    fi
    echo '[{"databaseId":99,"headSha":"other","status":"completed","conclusion":"success"},
           {"databaseId":12,"headSha":"target","status":"completed","conclusion":"success"},
           {"databaseId":13,"headSha":"target","status":"'"$status"'","conclusion":"'"$conclusion"'"}]'
}
sleep() {
    # Advance in ten-minute increments, keeping Bash's elapsed-time clock.
    SECONDS=$((SECONDS + 600))
}
"""
        for state in ("queued", "missing", "in_progress", "failure", "cancelled", "timed_out"):
            with self.subTest(state=state):
                result = subprocess.run(
                    ["bash", "-c", fixture + textwrap.dedent(source[start:end]) + 'echo "selected=$RUN_ID"'],
                    env={**os.environ, "STATE": state, "GITHUB_REPOSITORY": "owner/repo", "GITHUB_SHA": "target"},
                    timeout=30, text=True, capture_output=True,
                )
                if state == "queued":
                    self.assertEqual(0, result.returncode, result.stderr)
                    self.assertIn("selected=13", result.stdout)
                    self.assertIn("run=13, status=queued", result.stdout)
                else:
                    self.assertNotEqual(0, result.returncode)
                    self.assertNotIn("selected=", result.stdout)
                    if state in ("failure", "cancelled", "timed_out"):
                        self.assertIn(f"completed with {state}", result.stderr)
                        self.assertNotIn("Waiting for", result.stdout)
                    else:
                        self.assertIn("target", result.stderr)
                        self.assertIn("run=not-started" if state == "missing" else "run=13, status=in_progress", result.stderr)
                        self.assertEqual(3 if state == "missing" else 6, result.stdout.count("Waiting for"))

    def test_addon_floor_retries_keep_full_verification_tasks(self):
        workflow = BUNDLE.read_text(encoding="utf-8").replace(chr(92) + "\n", " ")
        commands = [" ".join(line.split()) for line in workflow.splitlines()]
        for runner, log, task in (
            ("maven", "tests", "mvn --batch-mode --no-transfer-progress clean verify"),
            ("gradle", "tests", "./gradlew clean test shadowJar"),
            ("gradle", "compile", "./gradlew clean build cargoRegressionJar"),
            ("gradle", "tests", "./gradlew build"),
        ):
            with self.subTest(task=task):
                expected = (f"../tools/scripts/run_{runner}_with_repository_retry.py "
                            f"--log ../report-native-floor/{log}.log -- {task}")
                self.assertEqual(1, sum(expected in line for line in commands))

    def test_exact_build_retry_paths_and_commands(self):
        full_stack = ROOT / ".github/workflows/paper-26.3-full-stack.yml"
        wrapper = "scripts/run_gradle_with_repository_retry.py"
        # Both full-stack and Folia admission wait for their matching addon bundle.
        for path in (wrapper, "scripts/run_maven_with_repository_retry.py", "scripts/compile_addon_paper_26_3.py"):
            for workflow in (LIVE_MONITOR, full_stack, FOLIA_ADMISSION, BUNDLE):
                for event in (("pull_request",) if workflow == full_stack else ("pull_request", "push")):
                    with self.subTest(path=path, workflow=workflow.name, event=event):
                        self.assertTrue(covered_by(event_paths(workflow.read_text(), event), path))
        for workflow, label, api in ((LIVE_MONITOR, "monitor", ""),
                                     (full_stack, "full-stack", ' -PpaperApiVersion="$PAPER_API_VERSION"'),
                                     (FOLIA_ADMISSION, "folia-admission", ' -PpaperApiVersion="$PAPER_API_VERSION"')):
            command = (f'python3 {wrapper} --log "$RUNNER_TEMP/{label}-core.log" -- '
                       f'./gradlew clean shadowJar{api} --no-daemon --no-build-cache --no-configuration-cache')
            source = workflow.read_text()
            self.assertEqual(1, source.count(command))
            self.assertLess(source.index('export SOURCE_COMMIT='), source.index(command))
            self.assertLess(source.index(command), source.index('python3 scripts/verify_release_artifact.py'))

    def test_expensive_native_and_addon_waits_reject_stale_release_metadata_first(self):
        full_stack = ROOT / ".github/workflows/paper-26.3-full-stack.yml"
        for path in (BUNDLE, full_stack):
            with self.subTest(workflow=path.name):
                source = path.read_text(encoding="utf-8")
                self.assertEqual(1, source.count("Fail fast on stale release metadata before expensive builds"))
                self.assertEqual(1, source.count("python3 scripts/verify_core_platform_phase1d.py"))
                self.assertEqual(1, source.count("python3 -m unittest scripts.test_release_candidate_metadata -v"))
                self.assertIn("python3 scripts/verify_core_platform_phase1d.py\n"
                              "          python3 -m unittest scripts.test_release_candidate_metadata -v", source)
                start = source.index("Fail fast on stale release metadata before expensive builds")
                core_job = "  core:" if path == BUNDLE else "  build-core:"
                self.assertLess(start, source.index(core_job))
                self.assertIn("scripts/run_gradle_with_repository_retry.py", source[start:])
        source = full_stack.read_text(encoding="utf-8")
        fetch = source.split("  fetch-bundle:", 1)[1].split("  runtime:", 1)[0]
        core = source.split("  build-core:", 1)[1].split("  fetch-bundle:", 1)[0]
        self.assertIn("needs: [resolve-paper-26-3, fetch-bundle]", core)
        self.assertIn("needs: resolve-paper-26-3", fetch)
        self.assertIn("needs.resolve-paper-26-3.outputs.available == 'true'", fetch)
        self.assertIn("--source \"$GITHUB_SHA\" --output bundle --timeout 3600", fetch)
        self.assertLess(source.index("Fail fast on stale release metadata before expensive builds"),
                        source.index("  fetch-bundle:"))

    def test_bundle_gradle_budget_keeps_all_45_addons_and_avoids_maven_cache_noise(self):
        source = BUNDLE.read_text(encoding='utf-8')
        section = source.split('  compile-addons:', 1)[1].split('  package:', 1)[0]
        self.assertIn('fail-fast: false', section)
        self.assertEqual(1, section.count('max-parallel: 2'))
        self.assertIn("if: matrix.slug == 'dracfunreborn'", section)
        self.assertEqual(2, section.count('uses: gradle/actions/setup-gradle@v4'))
        self.assertIn("if: steps.addon-build.outputs.uses_gradle == 'true' && matrix.slug != 'dracfunreborn'", section)
        self.assertIn("cache-read-only: ${{ github.event_name == 'pull_request' }}", section)
        self.assertLess(section.index('Clone maintained addon'), section.index('Detect Gradle addon'))
        self.assertLess(section.index('Detect Gradle addon'), section.index('Compile against Paper 26.3 candidate'))
        self.assertIn('if [[ -f addon/build.gradle || -f addon/build.gradle.kts ]]; then', section)

    def test_source_locks_trigger_release_validation(self):
        release = event_paths(WORKFLOW.read_text(encoding="utf-8"), "push")
        for item in RELEASE_INPUTS:
            with self.subTest(item=item):
                self.assertTrue(covered_by(release, item), item)

    def test_each_release_push_generates_bundle_and_native_evidence(self):
        for workflow in (BUNDLE, NATIVE, LIVE_MONITOR):
            source = workflow.read_text(encoding="utf-8")
            for event in ("push", "pull_request"):
                paths = event_paths(source, event)
                for item in RELEASE_INPUTS:
                    with self.subTest(workflow=workflow.name, event=event, item=item):
                        self.assertTrue(covered_by(paths, item),
                                        f"{workflow.name} {event} does not cover {item}")

    def test_v84_pack_controls_and_manifests_start_exact_source_checks(self):
        mirror = ROOT / ".github/workflows/mirror-resource-pack-release.yml"
        for workflow in (WORKFLOW, mirror, BUNDLE, NATIVE, LIVE_MONITOR):
            source = workflow.read_text(encoding="utf-8")
            for event in (("push",) if workflow == WORKFLOW else ("push", "pull_request")):
                paths = event_paths(source, event)
                for item in ("compatibility/v84-pack-set.json", "compatibility/v84-texture-bundle.json",
                             "src/main/resources/item-models.yml", "scripts/*_v84_*.py"):
                    with self.subTest(workflow=workflow.name, event=event, item=item):
                        self.assertTrue(covered_by(paths, item))
            if workflow in (mirror, WORKFLOW):
                for python in ("python3", "python3 -O"):
                    self.assertIn(f"{python} -m unittest discover -s scripts -p 'test_*_v84_*.py' -v", source)

    def test_floor_boot_build_retries_only_dependency_resolution(self):
        workflow = (ROOT / ".github/workflows/legacy-1.21.11-compatibility.yml").read_text(encoding="utf-8")
        wrapper = "scripts/run_gradle_with_repository_retry.py"
        for dependency in (wrapper, "scripts/compile_addon_paper_26_3.py"):
            self.assertTrue(covered_by(event_paths(workflow, "push"), dependency))
        for label, tasks in (("format", "spotlessApply"), ("build", "clean shadowJar")):
            command = f'python3 {wrapper} --log "$RUNNER_TEMP/legacy-{label}.log" -- ./gradlew {tasks} --no-daemon'
            self.assertEqual(1, workflow.count(command))
        self.assertEqual(2, workflow.count(f"python3 {wrapper} "))
        self.assertEqual(1, workflow.count("bash scripts/legacy_1_21_11_runtime_smoke.sh "))

    def test_release_workflow_change_starts_all_acceptance_lanes(self):
        lanes = (
            "api-compatibility.yml",
            "resource-pack-doctor.yml",
            "runtime-smoke.yml",
            "paper-family-26.2-runtime-smoke.yml",
            "legacy-1.21.11-compatibility.yml",
            "folia-26.3-runtime-smoke.yml",
            "folia-26.3-addon-admission.yml",
        )
        for name in lanes:
            with self.subTest(workflow=name):
                paths = event_paths((ROOT / ".github/workflows" / name).read_text(), "push")
                self.assertTrue(covered_by(paths, ".github/workflows/reproducible-release.yml"))

    def test_core_and_official_addon_changes_start_folia_admission(self):
        source = FOLIA_ADMISSION.read_text(encoding="utf-8")
        for event in ("pull_request", "push"):
            paths = event_paths(source, event)
            for item in FOLIA_ADMISSION_INPUTS:
                with self.subTest(event=event, item=item):
                    self.assertTrue(covered_by(paths, item),
                                    f"Folia admission {event} does not cover {item}")

    def test_each_folia_admission_trigger_starts_its_matching_bundle(self):
        for event in ("pull_request", "push"):
            bundle_paths = event_paths(BUNDLE.read_text(encoding="utf-8"), event)
            for item in event_paths(FOLIA_ADMISSION.read_text(encoding="utf-8"), event):
                with self.subTest(event=event, item=item):
                    self.assertTrue(covered_by(bundle_paths, item),
                                    f"Folia admission would wait for a missing {event} bundle for {item}")

    def test_api_source_build_and_baseline_changes_run_on_final_master(self):
        paths = event_paths(API.read_text(encoding="utf-8"), "push")
        for item in API_INPUTS:
            with self.subTest(item=item):
                self.assertTrue(covered_by(paths, item),
                                f"Public API master push does not cover {item}")

    def test_generated_support_changes_start_doctor_and_folia_validation(self):
        # The two addon pins also generate a resource inside the core JAR.
        # A lock-only successor therefore needs fresh core runtime evidence.
        for name in ("resource-pack-doctor.yml", "folia-26.3-runtime-smoke.yml"):
            source = (ROOT / ".github/workflows" / name).read_text(encoding="utf-8")
            for event in ("pull_request", "push"):
                paths = event_paths(source, event)
                for item in GENERATED_CORE_INPUTS:
                    with self.subTest(workflow=name, event=event, item=item):
                        self.assertTrue(covered_by(paths, item),
                                        f"{name} {event} does not cover generated core input {item}")

    def test_missing_core_push_path_cannot_reuse_pr_admission_evidence(self):
        source = FOLIA_ADMISSION.read_text(encoding="utf-8")
        before_push, push = source.split("  push:", 1)
        mutated = before_push + "  push:" + push.replace("      - 'src/**'\n", "", 1)
        self.assertTrue(covered_by(event_paths(source, "push"), "src/main/java/Example.java"))
        self.assertFalse(covered_by(event_paths(mutated, "push"), "src/main/java/Example.java"))
        self.assertTrue(covered_by(event_paths(mutated, "pull_request"), "src/main/java/Example.java"))

    def test_doctor_covers_current_folia_without_replacing_previous_line(self):
        matrix = json.loads((ROOT / "compatibility/resource-pack-doctor-runtimes.json").read_text())
        rows = matrix["runtimes"]
        self.assertEqual(len(rows), len({row["label"] for row in rows}))
        for version in ("26.2", "26.3"):
            lanes = [row for row in rows if row["label"].startswith(f"folia-{version}-")]
            with self.subTest(version=version):
                self.assertEqual(1, len(lanes), f"Missing or ambiguous Folia {version} Doctor lane")
                lane = lanes[0]
                self.assertIs(lane.get("folia"), True)
                self.assertEqual("25", lane["java"])
                self.assertRegex(lane["sha256"], r"^[0-9a-f]{64}$")
                self.assertEqual(
                    f"https://fill-data.papermc.io/v1/objects/{lane['sha256']}/{lane['label']}.jar",
                    lane["url"],
                )
                if version == "26.3":
                    # The connected-player dependency currently speaks only 26.2.
                    self.assertFalse(lane.get("connected_players", False))
                else:
                    self.assertIs(lane.get("connected_players"), True)

    def test_missing_push_path_is_not_hidden_by_a_pull_request_trigger(self):
        source = BUNDLE.read_text(encoding="utf-8")
        required = ".github/workflows/reproducible-release.yml"
        self.assertTrue(covered_by(event_paths(source, "push"), required))
        source = source.replace("      - '" + required + "'", "", 1)
        self.assertFalse(covered_by(event_paths(source, "push"), required))
        self.assertTrue(covered_by(event_paths(source, "pull_request"), required))

    def test_push_cannot_publish_and_manual_publish_remains_explicit(self):
        source = WORKFLOW.read_text(encoding="utf-8")
        self.assertIn("workflow_dispatch:", source)
        self.assertIn("default: false", source)
        self.assertIn("github.event_name == 'workflow_dispatch'", source)
        self.assertIn("inputs.publish == true", source)
        self.assertNotIn("gh release upload v4.1.78", source)
        self.assertIn("scripts.test_release_validation_triggers -v", source)

    def test_release_evidence_paths_exist(self):
        for name in RELEASE_INPUTS:
            if "**" not in name:
                with self.subTest(path=name):
                    self.assertTrue((ROOT / name).is_file(), name)

    def test_exact_v83_title_and_default_names_without_running_publication(self):
        source = WORKFLOW.read_text(encoding="utf-8")
        # Execute only title selection, never the guarded publication commands.
        start = source.index('          TITLE="')
        end = source.index('          test "$GITHUB_REF"', start)
        selection = textwrap.dedent(source[start:end])
        for version, expected in (
            ("4.1.83", "Folia work continued"),
            ("4.1.82", "Slimefun Legacy 4.1.82"),
            ("4.1.84", "Slimefun Legacy 4.1.84"),
            ("4.1.83-SNAPSHOT", "Slimefun Legacy 4.1.83-SNAPSHOT"),
        ):
            with self.subTest(version=version):
                result = subprocess.run(
                    ["bash", "-euc", selection + '\nprintf "%s" "$TITLE"'],
                    env={**os.environ, "LEGACY_ARTIFACT_VERSION": version},
                    text=True, capture_output=True, check=True,
                )
                self.assertEqual(expected, result.stdout)
                self.assertEqual("", result.stderr)
        self.assertIn('--notes-file "$NOTES_FILE" --title "$TITLE"', source)

    def test_advisory_2612_uses_bounded_dependency_retry_without_changing_api_or_failure_gate(self):
        source = (ROOT / ".github/workflows/compatibility-ci.yml").read_text()
        section = source.split("  paper-26-1-2-api:" + chr(10), 1)[1]
        section = section.split(chr(10) + "  paper-candidate-api:", 1)[0]
        self.assertEqual(1, section.count("python3 -B scripts/run_gradle_with_repository_retry.py"))
        self.assertEqual(1, section.count("--log ci-logs/paper-26.1.2/compile.log --"))
        self.assertEqual(1, section.count("./gradlew clean compileJava -PpaperApiVersion=26.1.2.build.74-stable"))
        self.assertEqual(1, section.count("--no-daemon --no-configuration-cache"))
        self.assertNotIn("2>&1 | tee", section)
        self.assertIn("continue-on-error: true", section)
        self.assertIn("if: always()", section)
        self.assertIn("ci-logs/paper-26.1.2/compile.log", section)

    def test_bundle_and_native_builds_use_the_bounded_repository_retry(self):
        energy = ROOT / ".github/workflows/native-energy-location-capacity.yml"
        wrapper = "scripts/run_gradle_with_repository_retry.py"
        pin = " -PpaperApiVersion='${{ needs.prepare.outputs.paper_api }}'"
        for workflow, label, api in ((NATIVE, "retirement", ""), (energy, "energy", ""), (BUNDLE, "bundle", pin)):
            with self.subTest(workflow=workflow.name):
                source = workflow.read_text()
                for trigger in ("pull_request", "push"):
                    paths = event_paths(source, trigger)
                    for path in (wrapper, "scripts/compile_addon_paper_26_3.py"):
                        self.assertTrue(covered_by(paths, path), (trigger, path))
                # -B avoids writing Python bytecode in the pristine energy checkout.
                command = (f'python3 -B {wrapper} --log "$RUNNER_TEMP/{label}-core-retry.log" -- '
                           f'./gradlew clean shadowJar{api} --no-daemon --no-build-cache --no-configuration-cache')
                self.assertEqual(1, source.count(command))
                self.assertLess(source.index("SOURCE_COMMIT="), source.index(command))
                self.assertLess(source.index(command), source.index("python3 scripts/verify_release_artifact.py"))
                if workflow == energy:
                    clean = 'test -z "$(git status --porcelain --untracked-files=all)"'
                    self.assertIn(clean, source[:source.index(command)])
                    self.assertIn(clean, source[source.index(command):])
                    self.assertIn('tee "$ENERGY_BUILD_ROOT/artifact/logs/core-build.log"', source)


if __name__ == "__main__":
    unittest.main()
