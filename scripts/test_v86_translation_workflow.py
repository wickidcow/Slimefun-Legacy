"""Static fail-closed checks for the optional v4.1.86 through v4.1.91 Translation release route."""
from pathlib import Path
import unittest


ROOT = Path(__file__).resolve().parents[1]
WORKFLOW = (ROOT / ".github/workflows/reproducible-release.yml").read_text(encoding="utf-8")


class TranslationWorkflowTest(unittest.TestCase):
    def test_exact_source_is_pinned_before_build(self):
        self.assertIn("repository: ${{ env.TRANSLATION_REPOSITORY }}", WORKFLOW)
        self.assertIn("ref: ${{ env.TRANSLATION_REVISION }}", WORKFLOW)
        self.assertIn("persist-credentials: false", WORKFLOW)
        verify = "test \"$(git -C translation-source rev-parse HEAD)\" = \"$TRANSLATION_REVISION\""
        self.assertIn(verify, WORKFLOW)
        self.assertLess(WORKFLOW.index(verify), WORKFLOW.index("stage_v86_translation.py translation-source"))

    def test_candidate_uses_pinned_paper_and_stays_out_of_dist(self):
        self.assertIn("PAPER_LABEL=paper-26.3-273", WORKFLOW)
        self.assertIn("2279e4e07120679c8847eee24565b37494b8189b7fd9f33767a3757f2f041364", WORKFLOW)
        candidate = WORKFLOW.index("Build isolated Translation candidate from pinned source")
        approval = WORKFLOW.index("Require external Translation qualification before final staging")
        candidate_text = WORKFLOW[candidate:approval]
        self.assertIn("--preview --addon-bundle", candidate_text)
        self.assertIn("build/translation-candidate", candidate_text)
        self.assertNotIn("dist/${TRANSLATION_OUTPUT_NAME}", candidate_text)
        self.assertIn("unqualified-candidate", WORKFLOW)
        self.assertIn("retention-days: 7", WORKFLOW)

    def test_publication_requires_external_exact_pair_receipt(self):
        for field in ("translation_jar_sha256", "translation_core_sha256", "translation_bundle_sha256"):
            self.assertIn(field + ":", WORKFLOW)
        gate = WORKFLOW.index("Require external Translation qualification before final staging")
        publish = WORKFLOW.index("Publish exact validated Java-only core release")
        gated = WORKFLOW[gate:publish]
        self.assertIn("inputs.publish == true", gated)
        self.assertIn("core_source_commit", gated)
        self.assertIn("--approval-file \"$APPROVAL_FILE\"", gated)
        self.assertIn("--source-commit \"$GITHUB_SHA\" --preflight dist", gated)
        self.assertIn('cp "build/translation-final/${TRANSLATION_OUTPUT_NAME}" "dist/${TRANSLATION_OUTPUT_NAME}"', gated)

    def test_reviewed_versions_require_exact_version_checks_and_manual_publication(self):
        calls = [line for line in WORKFLOW.splitlines() if "python3 scripts/" in line
                 and ("stage_v86_translation.py" in line or "verify_v86_translation_release.py" in line)]
        self.assertEqual(5, len(calls))
        for line in calls:
            self.assertIn('--core-version "$LEGACY_ARTIFACT_VERSION"', line)
        condition = ("(env.LEGACY_ARTIFACT_VERSION == '4.1.86' || env.LEGACY_ARTIFACT_VERSION == '4.1.87' || env.LEGACY_ARTIFACT_VERSION == '4.1.88' || env.LEGACY_ARTIFACT_VERSION == '4.1.89' || env.LEGACY_ARTIFACT_VERSION == '4.1.90' || env.LEGACY_ARTIFACT_VERSION == '4.1.91')"
                     " && github.event_name == 'workflow_dispatch' && inputs.publish == true")
        self.assertIn("if: " + condition, WORKFLOW)

    def test_translated_release_has_exactly_six_separate_assets_and_post_download_check(self):
        self.assertIn("PACK_RELEASE_DIR=build/v86-pack-recheck", WORKFLOW)
        self.assertIn('--release-dir "$PACK_RELEASE_DIR"', WORKFLOW)
        self.assertIn('--dist "$PACK_RELEASE_DIR"', WORKFLOW)
        self.assertIn('if [[ "$ASSET_COUNT" -ne 6 ]]; then', WORKFLOW)
        self.assertIn('FILES+=("$TRANSLATION_OUTPUT_NAME")', WORKFLOW)
        self.assertIn('"$GEYSER_RESOURCE_PACK" "$TRANSLATION_JAR"', WORKFLOW)
        self.assertIn('grep -Fxq "$TRANSLATION_OUTPUT_NAME" assets-after.txt', WORKFLOW)
        download = WORKFLOW.index('gh release download "$TAG"')
        verify = WORKFLOW.rindex('scripts/verify_v86_translation_release.py')
        self.assertLess(download, verify)
        self.assertIn('"$RUNNER_TEMP/published-java-assets.json" verify-release-bytes', WORKFLOW[verify:])

    def test_historical_release_routes_remain_immutable(self):
        self.assertIn("Refusing to overwrite an existing release at another source", WORKFLOW)
        self.assertIn("Existing releases are immutable", WORKFLOW)
        self.assertNotIn("gh release upload", WORKFLOW)
        self.assertNotIn("gh release delete", WORKFLOW)


if __name__ == "__main__":
    unittest.main()
