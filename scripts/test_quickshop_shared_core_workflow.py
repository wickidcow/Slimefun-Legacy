"""Check one exact CI core build feeds every isolated QuickShop native row.

These structural checks run before Gradle and include negative mutation controls.
They do not replace buy/sell, Doctor, shutdown or actual shop runtime checks.
"""
from pathlib import Path
import unittest

WORKFLOW = Path(__file__).resolve().parents[1] / ".github/workflows/quickshop-hikari-abi.yml"
ARTIFACT = "quickshop-core-${{ github.sha }}"


def require(ok, detail):
    if not ok:
        raise ValueError("QuickShop shared-core source contract: " + detail)


def inspect(source):
    """Refuse duplicate builds, stale artifacts and bypassed native tests."""
    parts = source.split("  build-quickshop-core:\n")
    require(len(parts) == 2, "one shared core job required")
    shared, divider, native = parts[1].partition("  native-paper-quickshop-api:\n")
    require(bool(divider) and bool(native), "native matrix must follow producer")
    require(source.count("./gradlew shadowJar --no-daemon") == 1, "only one Gradle core build")
    require(source.count("python3 scripts/run_gradle_with_repository_retry.py") == 1,
            "exact bounded repository retry builder required")
    require("needs: [verify-pinned-hikari-public-api, verify-older-albionmc-hikari]" in shared,
            "producer must wait for both upstream ABI checks")
    require("needs: [verify-pinned-hikari-public-api, verify-older-albionmc-hikari, build-quickshop-core]"
            in native, "all native rows must wait for verified producer")
    require('test "$SOURCE_COMMIT" = "$GITHUB_SHA"' in shared
            and 'export SOURCE_DATE_EPOCH="$(git show -s --format=%ct HEAD)"' in shared,
            "source and reproducible metadata must match the checked-out commit")
    require("actions/upload-artifact@v7" in shared and "actions/download-artifact@v8" in native,
            "single producer and consumer artifacts required")
    require(shared.count(ARTIFACT) == 1 and native.count(ARTIFACT) == 1,
            "producer/consumer artifact names must share the same exact GitHub source SHA")
    require("candidate/Slimefun-Legacy-doctor.jar" in shared
            and "candidate/core.sha256" in shared
            and "candidate/Slimefun-Legacy-doctor.jar" in native
            and "candidate/core.sha256" in native,
            "core JAR and its checksum receipt must be transferred together")
    require("(cd candidate && sha256sum Slimefun-Legacy-doctor.jar > core.sha256)" in shared
            and "(cd candidate && sha256sum --check --strict core.sha256)" in native,
            "each native row must verify exact raw bytes, not just an artifact name")
    verify = "python3 scripts/verify_release_artifact.py candidate/Slimefun-Legacy-doctor.jar --root ."
    require(shared.count(verify) == 1 and native.count(verify) == 1,
            "core publication/source verifier required before and after download")
    require("Build exact child-PR Slimefun JAR" not in native
            and "./gradlew" not in native and "actions/upload-artifact@" not in shared.split(
                "name: Build and verify one exact-source candidate", 1)[0],
            "native matrix must not silently rebuild an independent candidate")
    require(native.count("check: stock") == 2 and native.count("check: matcher") == 2,
            "seller, buyer and two matcher platforms are mandatory")
    for required in ("side: SELLING", "side: BUYING", "paper-26.3-273",
                     "paper-26.3-273-buying", "paper-26.2-129", "paper-26.3-145",
                     "--quickshop-numeric-only", "--quickshop-transaction-only",
                     "--quickshop-commerce-only", "--quickshop-api-only",
                     "--quickshop-side \"$SIDE\"", "Preserve evidence from native service boot"):
        require(required in native, "missing native shop/runtime proof " + required)


class SharedQuickShopCoreWorkflowTests(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.source = WORKFLOW.read_text(encoding="utf-8")

    def test_real_workflow(self):
        inspect(self.source)

    def test_no_source_sha_or_artifact_mismatch(self):
        for altered in (
            self.source.replace("quickshop-core-${{ github.sha }}", "quickshop-core-other-sha", 1),
            self.source.replace('test "$SOURCE_COMMIT" = "$GITHUB_SHA"', 'test -n "$SOURCE_COMMIT"'),
        ):
            with self.subTest(kind="identity"), self.assertRaises(ValueError):
                inspect(altered)

    def test_missing_check_or_second_core_build_refused(self):
        for altered in (
            self.source.replace("(cd candidate && sha256sum --check --strict core.sha256)", "true"),
            self.source.replace("python3 scripts/verify_release_artifact.py candidate/Slimefun-Legacy-doctor.jar --root .",
                                "true", 1),
            self.source + "\n# invalid second compile: ./gradlew shadowJar --no-daemon\n",
        ):
            with self.subTest(kind="verification"), self.assertRaises(ValueError):
                inspect(altered)

    def test_detached_consumer_or_missing_native_coverage_refused(self):
        for altered in (
            self.source.replace(", build-quickshop-core]", "]"),
            self.source.replace("check: stock\n            side: BUYING", "check: stock\n            side: NOT_BUYING"),
            self.source.replace("--quickshop-commerce-only", "--quickshop-unsigned-mode"),
        ):
            with self.subTest(kind="coverage"), self.assertRaises(ValueError):
                inspect(altered)


if __name__ == "__main__":
    unittest.main()
