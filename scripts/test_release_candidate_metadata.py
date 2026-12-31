"""Release candidate and baseline checks for Slimefun Legacy 4.1.91."""
import json
import io
import zipfile

from scripts.verify_release_artifact import REQUIRED_FEATURE_ENTRIES, verify_feature_entries
from pathlib import Path
import re
import unittest

ROOT = Path(__file__).resolve().parents[1]
PUBLISHED_V4182_SOURCE = "497c7659d244bba203a90e030e9054990924590f"
PUBLISHED_V4190_SOURCE = "36aa939361c8e7cf409b05b15f9f04ad7d203947"
PUBLISHED_V4183_SOURCE = "07999236e2a66a55fb4fb510c869afc3f19194b4"


class ReleaseCandidateMetadataTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.properties = (ROOT / "gradle.properties").read_text(encoding="utf-8")
        cls.support = json.loads((ROOT / "compatibility/support-contract.json").read_text(encoding="utf-8"))
        cls.baselines = json.loads((ROOT / "compatibility/release-baselines.json").read_text(encoding="utf-8"))
        cls.readme = (ROOT / "README.md").read_text(encoding="utf-8")
        cls.notes = (ROOT / "docs/releases/4.1.79.md").read_text(encoding="utf-8")

    def test_candidate_version_matches_both_release_registries(self):
        match = re.search(r"^projectVersion=(\d+\.\d+\.\d+)$", self.properties, re.M)
        self.assertIsNotNone(match)
        self.assertEqual("4.1.91", match.group(1))
        self.assertEqual(match.group(1), self.support["release"])
        self.assertEqual(match.group(1), self.baselines["candidate"]["version"])
        for name in ("addon-compatibility-matrix.json", "cross-fork-api-matrix.json", "core-api-registry.json"):
            with self.subTest(registry=name):
                data = json.loads((ROOT / "compatibility" / name).read_text(encoding="utf-8"))
                self.assertEqual(match.group(1), data["release"])

    def test_v84_runtime_numeric_plan_pins_exact_bundled_map(self):
        import hashlib
        mapping = (ROOT / "src/main/resources/item-models.yml").read_bytes()
        expected = hashlib.sha256(mapping).hexdigest()
        manifest = json.loads((ROOT / "compatibility/v84-pack-set.json").read_text(encoding="utf-8"))
        self.assertEqual(expected, manifest["model_map_sha256"])
        source = (ROOT / "src/main/java/io/github/thebusybiscuit/slimefun4"
                  "/core/services/stability/NumericPackRefreshPlan.java").read_text(encoding="utf-8")
        self.assertIn(f'static final String V84_MAP_SHA256 = "{expected}";', source)

    def test_v84_public_notes_and_five_asset_contract(self):
        notes = (ROOT / "docs/releases/4.1.84.md").read_text(encoding="utf-8")
        manifest = json.loads((ROOT / "compatibility/v84-pack-set.json").read_text(encoding="utf-8"))
        self.assertIn("Textures updated in v4.1.84", notes.splitlines()[3])
        self.assertIn("/sf doctor rp sync scan", notes)
        self.assertIn("/sf doctor rp sync confirm", notes)
        for phrase in ("Slimefun-Legacy4.1.84.jar", "SF_Addons_1.21.11-26.3.zip",
                       "SlimefunLegacyRPv2.zip", "SlimefunRP-item-models-yml.zip",
                       "SlimefunLegacyRP_Geyser.zip", "Dexter_4", "Only on servers without Networks",
                       "Doctor defers managed QuickShop stock", "Minecraft 26.4 is experimental",
                       "Rendering on a connected Bedrock client remains unverified"):
            self.assertIn(phrase, notes)
        for stale in ("Development draft", "Release acceptance (pending)"):
            self.assertNotIn(stale, notes)
        self.assertEqual("VERIFIED", manifest["status"])
        self.assertEqual({
            "repository": "wickidcow/SFL_RP_Official",
            "release_tag": "v4.0.4",
            "release_id": 483447474,
            "source_commit": "fbd36540992e7ea725c8c9c2b6f5b67793e0a419",
            "asset_ids": {"java": 885765811, "models": 885765812,
                          "geyser": 885765815, "hosted_alias": 885765808},
        }, manifest["official_source"])
        self.assertEqual({"java", "models", "geyser"}, set(manifest["assets"]))
        self.assertEqual("SlimefunLegacyRPv2.zip", manifest["assets"]["java"]["name"])
        self.assertEqual("SlimefunRP-item-models-yml.zip", manifest["assets"]["models"]["name"])


    def test_v84_addon_table_matches_shipped_development_and_current_release_locks(self):
        notes = (ROOT / "docs/releases/4.1.84.md").read_text(encoding="utf-8")
        versions = []
        for revision in (158, 160, 161):
            path = ROOT / f"compatibility/r{revision}-official-addon-releases.json"
            versions.append({row["repository"]: row["plugin_version"]
                             for row in json.loads(path.read_bytes())["releases"]})
        shipped, development, current = versions
        changes = {repo for repo in current if current[repo] != shipped[repo]}
        self.assertEqual(7, len(changes))
        self.assertEqual(5, sum(current[repo] != development[repo] for repo in current))
        for repo in changes:
            name = repo.removeprefix("wickidcow/SF_")
            if name == "NetworksExp":
                name = "Networks"
            self.assertIn(f"| {name} | {shipped[repo]} | {development[repo]} | {current[repo]} |", notes)

    def test_v91_upgrade_notes_match_pinned_addons_and_separate_assets(self):
        notes = (ROOT / "docs/releases/4.1.91.md").read_text(encoding="utf-8")
        lock = json.loads((ROOT / "compatibility/r183-official-addon-releases.json").read_text(encoding="utf-8"))
        jars = {entry["jar"] for entry in lock["releases"]}
        self.assertEqual(45, len(jars))
        listed = set(re.findall(r"`(SF_[^`]+[.]jar)`", notes))
        self.assertEqual({"SF_SlimeGlue1.0.8.jar", "SF_Networks1.0.78.jar", "SF_JustEnoughGuide2.1.82.jar",
                          "SF_RykenSlimeCustomizer3.1.14.jar", "SF_FinalTECH3.0.24.jar"}, listed)
        self.assertTrue(listed <= jars)
        for asset in ("Slimefun-Legacy4.1.91.jar", "SFLAddons_1.21.11-26.4.1.zip",
                      "SlimefunLegacyTranslation-1.0.0.jar", "SlimefunLegacyRPv2.zip",
                      "SlimefunLegacyRP_Geyser.zip", "SlimefunRP-item-models-yml.zip"):
            self.assertIn(asset, notes)
        self.assertIn("between towns", notes)
        self.assertIn("ValhallaMMO", notes)

    def test_published_v90_points_to_the_qualified_release(self):
        published = next(line for line in self.readme.splitlines() if line.startswith("**Latest published release:**"))
        self.assertIn("Slimefun Legacy 4.1.90", published)
        self.assertIn("/releases/tag/v4.1.90", published)
        self.assertIn(PUBLISHED_V4190_SOURCE, published)
        self.assertNotIn("4.1.89", published)
        self.assertNotIn("Slimefun Legacy 4.1.90 is undergoing", self.readme)
        notes = (ROOT / "docs/releases/4.1.90.md").read_text(encoding="utf-8")
        self.assertIn("SlimefunLegacyTranslation-1.0.0.jar", notes)
        self.assertIn("exact 4.1.90 core", notes)
        record = "docs/releases/4.1.90-verification.md"
        self.assertIn(record, self.readme)
        self.assertIn(PUBLISHED_V4190_SOURCE, (ROOT / record).read_text(encoding="utf-8"))

    def test_paused_ultimategenerators_does_not_enter_v84_bundle_or_untracked_coverage(self):
        exclusions = json.loads((ROOT / "compatibility/addon-compatibility-exclusions.json").read_text(encoding="utf-8"))
        reasons = [entry["reason"] for entry in exclusions["exclusions"]
                   if entry["repository"] == "wickidcow/SF_UltimateGen"]
        self.assertEqual(1, len(reasons))
        self.assertIn("owner hold", reasons[0])
        self.assertIn("4.1.84", reasons[0])
        matrix = json.loads((ROOT / "compatibility/sfl-addon-release-matrix.json").read_text(encoding="utf-8"))
        self.assertEqual(45, len(matrix["addons"]))
        self.assertNotIn("wickidcow/SF_UltimateGen",
                         [entry["repository"] for entry in matrix["addons"]])

    def test_release_jar_requires_crafting_restrictions_and_identity_diagnostics(self):
        def check(omitted=None, empty=None):
            data = io.BytesIO()
            with zipfile.ZipFile(data, "w") as archive:
                for entry in REQUIRED_FEATURE_ENTRIES:
                    if entry != omitted:
                        archive.writestr(entry, b"" if entry == empty else b"fixture")
            with zipfile.ZipFile(data) as archive:
                return verify_feature_entries(archive)
        self.assertEqual([], check())
        for entry in REQUIRED_FEATURE_ENTRIES:
            with self.subTest(entry=entry):
                self.assertEqual(1, len(check(omitted=entry)))
                self.assertIn(entry, check(omitted=entry)[0])
                self.assertEqual(1, len(check(empty=entry)))

    def test_new_candidate_notes_preserve_scope_and_release_gate(self):
        notes = (ROOT / "docs/releases/4.1.83.md").read_text(encoding="utf-8")
        for required in (
            "Slimefun-Legacy4.1.83.jar", "SF_Addons_1.21.11-26.3.zip",
            "SlimefunLegacyRP.zip", "SlimefunLegacyRP_Geyser.zip",
            "UNTESTED", "Historical inventories are not rewritten", "CraftingRestrictions.yml",
            # Publication wording changes after PR merge and later after tag publication;
            # Assert the durable exact-source gate instead of a transient status label.
            "exact-source", "The release workflow requires two clean reproducible core builds",
            "Folia work continued", "default-off", "read-only", "36 ordinary storage slots",
            "`--require-complete`", "AlchimiaVitae", "BetterChests", "RelicsOfCthonia",
            "A `folia-supported` descriptor is a declaration, not native admission.",
        ):
            with self.subTest(required=required):
                self.assertIn(required, notes)

    def test_historical_verifiers_accept_current_published_and_candidate_status(self):
        # Static verifiers enforce compatibility, not GitHub publication itself.
        # Preserve the historical candidate phrases while allowing an already
        # published version to be described truthfully in README.md.
        scripts = (
            "verify_release_4_1_18.py",
            "verify_core_platform_phase1d.py",
            "verify_core_platform_phase1g.py",
            "verify_core_platform_phase1h.py",
            "verify_core_platform_phase1i.py",
            "verify_core_platform_phase1j.py",
            "verify_core_platform_phase1k.py",
        )
        for name in scripts:
            with self.subTest(name=name):
                source = (ROOT / "scripts" / name).read_text(encoding="utf-8")
                self.assertIn("is tested primarily", source)
                self.assertIn("is undergoing exact-source validation primarily", source)
                self.assertIn("was published on", source)

    def test_previous_stable_is_exact_published_v4190_source(self):
        previous = self.baselines["previous_stable"]
        self.assertEqual("4.1.90", previous["version"])
        self.assertEqual("git-ref", previous["source"]["mode"])
        self.assertEqual(PUBLISHED_V4190_SOURCE, previous["source"]["ref"])
        self.assertIs(True, previous["release_blocking"])
        self.assertEqual("4.1.15", self.baselines["legacy_floor"]["version"])
        self.assertIs(False, self.baselines["legacy_floor"]["release_blocking"])

    def test_published_readme_and_protected_publisher_notes_are_distinct(self):
        # The current release and its regression baseline must stay distinct.
        # Archived 4.1.79 notes below remain immutable and are not v91 proof.
        self.assertIn("Latest published release:** [Slimefun Legacy 4.1.90]", self.readme)
        self.assertIn(PUBLISHED_V4182_SOURCE, self.readme)
        self.assertIn("/releases/tag/v4.1.82", self.readme)
        self.assertIn("/releases/tag/v4.1.83", self.readme)
        self.assertNotIn("v4.1.83 is a separate, unpublished candidate", self.readme)
        self.assertIn("Slimefun Legacy 4.1.83 was published", self.readme)
        baseline = next(line for line in self.readme.splitlines() if line.startswith("**Release status:**"))
        self.assertIn("Slimefun Legacy 4.1.90 is tested primarily against Paper 26.3", self.readme)
        self.assertIn("Slimefun Legacy 4.1.91", baseline)
        self.assertIn("docs/releases/4.1.91.md", baseline)
        self.assertIn(PUBLISHED_V4190_SOURCE, baseline)
        self.assertIn("/releases/tag/v4.1.90", baseline)
        self.assertIn(PUBLISHED_V4183_SOURCE, self.readme)
        self.assertNotIn("4.1.79 was published", self.notes)
        self.assertNotIn("unreleased candidate", self.notes)
        self.assertNotIn("Status: candidate only", self.notes)
        self.assertIn("**Release integrity:**", self.notes)
        self.assertIn("protected GitHub workflow publishes these notes only after", self.notes)
        self.assertIn("exact-source builds, runtime checks, and asset checksums pass", self.notes)
        self.assertIn("Only publish `v4.1.79` via the authorized manual release workflow", self.notes)
        self.assertIn("Historical v4.1.78 tags and release assets remain immutable", self.notes)
        for asset in (
                "Slimefun-Legacy4.1.79.jar",
                "SF_Addons_1.21.11-26.3.zip",
                "SlimefunLegacyRP.zip",
                "SlimefunLegacyRP_Geyser.zip"):
            with self.subTest(asset=asset):
                self.assertIn(asset, self.notes)


    def test_merged_prerequisites_are_not_described_as_unmerged(self):
        self.assertIn("have merged into master", self.notes)
        self.assertIn("has merged into master", self.notes)
        self.assertIn("/pull/555", self.notes)
        self.assertIn("/pull/556", self.notes)
        self.assertIn("/pull/557", self.notes)
        self.assertNotIn("proposed changes pending final review and merge", self.notes)
        self.assertNotIn("publisher/checksum guard is proposed", self.notes)
        self.assertIn("exact-head regression and full-stack validation", self.notes)

    def test_historical_purpur_bundle_is_not_current_release_proof(self):
        matrix = json.loads(
            (ROOT / "compatibility/sfl-addon-release-matrix.json").read_text(encoding="utf-8")
        )
        self.assertEqual(45, len(matrix["addons"]))
        purpur = next(
            platform for platform in self.support["secondary_platforms"]
            if platform["software"] == "Purpur" and platform["basis"] == "Paper 26.3"
        )
        evidence = purpur["validation"]
        self.assertIn("then-current 45-addon canonical bundle", evidence)
        self.assertIn("new 45-addon release must pass its own exact-source runtime checks", evidence)
        self.assertEqual("experimental", purpur["status"])


if __name__ == "__main__":
    unittest.main()
