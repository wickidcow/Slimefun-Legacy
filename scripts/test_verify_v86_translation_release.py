"""Synthetic release metadata and tiny ZIPs only. Does not publish or contact GitHub."""
import io
import json
from pathlib import Path
import shutil
import subprocess
import sys
import tempfile
import unittest
from zipfile import ZipFile

if __package__:
    from .stage_v86_translation import digest, verify_separation
    from .verify_v86_translation_release import CORE, RELEASE, TAG, TRANSLATION, preflight, verify_release
else:
    from stage_v86_translation import digest, verify_separation
    from verify_v86_translation_release import CORE, RELEASE, TAG, TRANSLATION, preflight, verify_release

BUNDLE = "SFLAddons_1.21.11-26.4.1.zip"


def archive(name, data, *extra):
    out = io.BytesIO()
    with ZipFile(out, "w") as zipped:
        zipped.writestr(name, data)
        for path, contents in extra:
            zipped.writestr(path, contents)
    return out.getvalue()


def core_jar(version="4.1.86"):
    return archive("plugin.yml", f"name: Slimefun\nversion: {version}\n"
                   "website: https://github.com/wickidcow/Slimefun-Legacy\n",
                   ("io/github/thebusybiscuit/slimefun4/core/services/stability/ItemPresentationDoctor.class", b"test"))


def translation_jar(version="1.0.0", *extra):
    return archive("plugin.yml", f"name: SlimefunLegacyTranslation\nversion: {version}\n"
                   "main: dev.albionmc.translation.LegacyTranslation\ndepend: [Slimefun]\n",
                   ("dev/albionmc/translation/LegacyTranslation.class", b"test"), *extra)


class TranslationReleaseTest(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.root = Path(temp.name)
        self.source = "1" * 40
        self.lock = {"repository": "wickidcow/SFL_SlimefunTranslation",
                     "revision": "2" * 40, "version": "1.0.0"}
        self.approval = {"schema": 1, "version": "1.0.0",
                         "translation_repository": self.lock["repository"],
                         "translation_revision": self.lock["revision"],
                         "core_source_commit": self.source}
        self.release = {"tag_name": TAG, "html_url": RELEASE, "draft": False, "prerelease": False,
                        "published_at": "fixture", "target_commitish": self.source, "assets": []}
        for name, field, data in [
                (CORE, "approved_core_sha256", core_jar()),
                (BUNDLE, "approved_bundle_sha256", archive("addon.jar", archive("plugin.yml", "name: Other"))),
                (TRANSLATION, "approved_jar_sha256", translation_jar())]:
            self.approval[field] = digest(data)
            (self.root / name).write_bytes(data)
            self.release["assets"].append({"name": name, "state": "uploaded", "size": len(data),
                                           "digest": "sha256:" + digest(data)})

    def test_exact_match(self):
        verify_release(self.lock, self.approval, self.release, self.root)

    def test_v87_requires_its_own_tag_descriptor_and_downloads(self):
        version = "4.1.87"
        name = "Slimefun-Legacy4.1.87.jar"
        with self.assertRaisesRegex(SystemExit, "exact core"):
            preflight(self.lock, self.approval, self.root, version)
        with self.assertRaisesRegex(SystemExit, "stable Legacy"):
            verify_release(self.lock, self.approval, self.release, self.root, version)
        (self.root / CORE).rename(self.root / name)
        with self.assertRaisesRegex(SystemExit, "Unexpected Legacy version"):
            preflight(self.lock, self.approval, self.root, version)
        data = core_jar(version)
        (self.root / name).write_bytes(data)
        self.approval["approved_core_sha256"] = digest(data)
        self.release.update(tag_name="v4.1.87", html_url=RELEASE.replace(TAG, "v4.1.87"))
        self.release["assets"][0].update(name=name, size=len(data), digest="sha256:" + digest(data))
        preflight(self.lock, self.approval, self.root, version)
        verify_release(self.lock, self.approval, self.release, self.root, version)
        self.check_commands("--core-version", version)
        with self.assertRaisesRegex(SystemExit, "Unreviewed"):
            preflight(self.lock, self.approval, self.root, "4.1.92")

    def test_v88_requires_its_own_tag_descriptor_and_downloads(self):
        version = "4.1.88"
        name = "Slimefun-Legacy4.1.88.jar"
        with self.assertRaisesRegex(SystemExit, "exact core"):
            preflight(self.lock, self.approval, self.root, version)
        with self.assertRaisesRegex(SystemExit, "stable Legacy"):
            verify_release(self.lock, self.approval, self.release, self.root, version)
        (self.root / CORE).rename(self.root / name)
        with self.assertRaisesRegex(SystemExit, "Unexpected Legacy version"):
            preflight(self.lock, self.approval, self.root, version)
        data = core_jar(version)
        (self.root / name).write_bytes(data)
        self.approval["approved_core_sha256"] = digest(data)
        self.release.update(tag_name="v4.1.88", html_url=RELEASE.replace(TAG, "v4.1.88"))
        self.release["assets"][0].update(name=name, size=len(data), digest="sha256:" + digest(data))
        preflight(self.lock, self.approval, self.root, version)
        verify_release(self.lock, self.approval, self.release, self.root, version)
        self.check_commands("--core-version", version)
        with self.assertRaisesRegex(SystemExit, "Unreviewed"):
            preflight(self.lock, self.approval, self.root, "4.1.92")

    def test_v89_requires_its_own_tag_descriptor_and_downloads(self):
        version = "4.1.89"
        name = "Slimefun-Legacy4.1.89.jar"
        with self.assertRaisesRegex(SystemExit, "exact core"):
            preflight(self.lock, self.approval, self.root, version)
        with self.assertRaisesRegex(SystemExit, "stable Legacy"):
            verify_release(self.lock, self.approval, self.release, self.root, version)
        (self.root / CORE).rename(self.root / name)
        with self.assertRaisesRegex(SystemExit, "Unexpected Legacy version"):
            preflight(self.lock, self.approval, self.root, version)
        data = core_jar(version)
        (self.root / name).write_bytes(data)
        self.approval["approved_core_sha256"] = digest(data)
        self.release.update(tag_name="v4.1.89", html_url=RELEASE.replace(TAG, "v4.1.89"))
        self.release["assets"][0].update(name=name, size=len(data), digest="sha256:" + digest(data))
        preflight(self.lock, self.approval, self.root, version)
        verify_release(self.lock, self.approval, self.release, self.root, version)
        self.check_commands("--core-version", version)
        with self.assertRaisesRegex(SystemExit, "Unreviewed"):
            preflight(self.lock, self.approval, self.root, "4.1.92")

    def test_v90_requires_its_own_tag_descriptor_and_downloads(self):
        version = "4.1.90"
        name = "Slimefun-Legacy4.1.90.jar"
        with self.assertRaisesRegex(SystemExit, "exact core"):
            preflight(self.lock, self.approval, self.root, version)
        with self.assertRaisesRegex(SystemExit, "stable Legacy"):
            verify_release(self.lock, self.approval, self.release, self.root, version)
        (self.root / CORE).rename(self.root / name)
        with self.assertRaisesRegex(SystemExit, "Unexpected Legacy version"):
            preflight(self.lock, self.approval, self.root, version)
        data = core_jar(version)
        (self.root / name).write_bytes(data)
        self.approval["approved_core_sha256"] = digest(data)
        self.release.update(tag_name="v4.1.90", html_url=RELEASE.replace(TAG, "v4.1.90"))
        self.release["assets"][0].update(name=name, size=len(data), digest="sha256:" + digest(data))
        preflight(self.lock, self.approval, self.root, version)
        verify_release(self.lock, self.approval, self.release, self.root, version)
        self.check_commands("--core-version", version)
        with self.assertRaisesRegex(SystemExit, "Unreviewed"):
            preflight(self.lock, self.approval, self.root, "4.1.92")

    def test_v91_requires_its_own_tag_descriptor_and_downloads(self):
        version = "4.1.91"
        name = "Slimefun-Legacy4.1.91.jar"
        with self.assertRaisesRegex(SystemExit, "exact core"):
            preflight(self.lock, self.approval, self.root, version)
        with self.assertRaisesRegex(SystemExit, "stable Legacy"):
            verify_release(self.lock, self.approval, self.release, self.root, version)
        (self.root / CORE).rename(self.root / name)
        with self.assertRaisesRegex(SystemExit, "Unexpected Legacy version"):
            preflight(self.lock, self.approval, self.root, version)
        data = core_jar(version)
        (self.root / name).write_bytes(data)
        self.approval["approved_core_sha256"] = digest(data)
        self.release.update(tag_name="v4.1.91", html_url=RELEASE.replace(TAG, "v4.1.91"))
        self.release["assets"][0].update(name=name, size=len(data), digest="sha256:" + digest(data))
        preflight(self.lock, self.approval, self.root, version)
        verify_release(self.lock, self.approval, self.release, self.root, version)
        self.check_commands("--core-version", version)
        with self.assertRaisesRegex(SystemExit, "Unreviewed"):
            preflight(self.lock, self.approval, self.root, "4.1.92")

    def test_offline_commands(self):
        self.check_commands()

    def check_commands(self, *options):
        # Run both CLI paths with an isolated synthetic lock, never changing the repository lock.
        with tempfile.TemporaryDirectory() as temp:
            fixture = Path(temp)
            for filename in ("stage_v86_translation.py", "verify_v86_translation_release.py"):
                shutil.copy(Path(__file__).with_name(filename), fixture)
            (fixture / "v86-translation.json").write_text(json.dumps(self.lock))
            approval = fixture / "approval.json"
            approval.write_text(json.dumps(self.approval))
            response = fixture / "release.json"
            response.write_text(json.dumps(self.release))
            for mode in ("--preflight", str(response)):
                command = [sys.executable, fixture / "verify_v86_translation_release.py",
                           *options, "--approval-file", approval, "--source-commit", self.source, mode, self.root]
                result = subprocess.run(command, capture_output=True, text=True)
                self.assertEqual(result.returncode, 0, result.stderr)
                self.assertIn(TRANSLATION, result.stdout)

    def test_preflight(self):
        # Resource packs have their own validators and must remain separate.
        (self.root / "SlimefunLegacyRPv2.zip").write_bytes(b"checked separately")
        for field in ("approved_core_sha256", "approved_jar_sha256", "approved_bundle_sha256"):
            with self.subTest(field=field), self.assertRaises(SystemExit):
                preflight(self.lock, {**self.approval, field: None}, self.root)
        before = {path.name: path.read_bytes() for path in self.root.iterdir()}
        preflight(self.lock, self.approval, self.root)
        self.assertEqual(before, {path.name: path.read_bytes() for path in self.root.iterdir()})
        for extra in ("TranslationWireTest.jar", "SlimefunLegacyTranslation-1.0.0-dev.jar",
                      "StackProbe.JAR", "SF_Addons_1.21.11-26.3.zip"):
            path = self.root / extra
            path.write_bytes(b"fixture")
            with self.subTest(extra=extra), self.assertRaises(SystemExit):
                preflight(self.lock, self.approval, self.root)
            path.unlink()
        (self.root / TRANSLATION).unlink()
        with self.assertRaisesRegex(SystemExit, "separate Translation"):
            preflight(self.lock, self.approval, self.root)
        (self.root / TRANSLATION).symlink_to(self.root / CORE)
        with self.assertRaisesRegex(SystemExit, "regular asset"):
            preflight(self.lock, self.approval, self.root)

    def test_preflight_rejects_renamed_binaries_even_with_matching_digests(self):
        for name, key, data, error in [
                (CORE, "approved_core_sha256", core_jar("4.1.85"), "Unexpected Legacy version"),
                (TRANSLATION, "approved_jar_sha256", translation_jar("1.0.0-dev"), "field version"),
                (TRANSLATION, "approved_jar_sha256", translation_jar("1.0.0", ("test/Wire.class", b"test")),
                 "Unexpected payload")]:
            path = self.root / name
            original = path.read_bytes()
            path.write_bytes(data)
            with self.subTest(error=error), self.assertRaisesRegex(SystemExit, error):
                preflight(self.lock, {**self.approval, key: digest(data)}, self.root)
            path.write_bytes(original)

    def test_preview_and_historical_states(self):
        with self.assertRaisesRegex(SystemExit, "field version"):
            verify_release({**self.lock, "version": "1.0.0-dev"}, self.approval, self.release, self.root)
        for change in ({"draft": True}, {"prerelease": True}, {"published_at": None},
                       {"tag_name": "v4.1.85"}, {"html_url": "https://example.org/"},
                       {"target_commitish": "3" * 40}):
            with self.subTest(change=change), self.assertRaisesRegex(SystemExit, "stable Legacy"):
                verify_release(self.lock, self.approval, {**self.release, **change}, self.root)

    def test_missing_extra_or_unapproved_assets(self):
        assets = self.release["assets"]
        for group in (assets[:-1], assets + [assets[0]], assets + [{"name": "StackProbe.jar"}],
                      [assets[0], assets[2]], [*assets[:2], {**assets[2], "state": "new"}]):
            with self.assertRaises(SystemExit):
                verify_release(self.lock, self.approval, {**self.release, "assets": group}, self.root)
        for key in ("approved_jar_sha256", "approved_core_sha256", "approved_bundle_sha256"):
            with self.assertRaises(SystemExit):
                verify_release(self.lock, {**self.approval, key: None}, self.release, self.root)

    def test_same_size_different_bytes(self):
        for name in (CORE, TRANSLATION, BUNDLE):
            path = self.root / name
            data = path.read_bytes()
            path.write_bytes(bytes([data[0] ^ 1]) + data[1:])
            with self.subTest(name=name), self.assertRaisesRegex(SystemExit, "differs"):
                verify_release(self.lock, self.approval, self.release, self.root)
            path.write_bytes(data)

    def test_embedded_copies(self):
        bundle = self.root / BUNDLE
        for nested in (archive("plugin.yml", "name: SlimefunLegacyTranslation"),
                       archive("paper-plugin.yml", "name: 'SlimefunTranslation'"),
                       archive("dev/albionmc/translation/LegacyTranslation.class", b"fixture"),
                       archive("lib/SlimefunLegacyTranslation-1.0.0.jar", b"fixture")):
            with self.assertRaisesRegex(SystemExit, "embedded"):
                verify_separation(nested, bundle)
            with self.assertRaisesRegex(SystemExit, "embedded"):
                verify_separation((self.root / CORE).read_bytes(), io.BytesIO(archive("renamed.jar", nested)))

    def test_bad_addon(self):
        with self.assertRaisesRegex(SystemExit, "Unreadable"):
            verify_separation((self.root / CORE).read_bytes(), io.BytesIO(archive("broken.jar", b"bad")))

    def test_disposable_plugins_never_ship(self):
        for plugin, entry in (("StackProbe", "StackProbe"), ("TranslationWireTest", "WirePlugin"),
                              ("SftTestLedger", "Ledger")):
            for fixture in (archive("plugin.yml", f"name: '{plugin}'"),
                            archive("paper-plugin.yml", f"name: Other\nmain: test.{entry}"),
                            archive(f"test/{entry}.class", b"fixture"),
                            archive(f"lib/{plugin}-1.jar", archive("plugin.yml", "name: Other"))):
                with self.subTest(plugin=plugin), self.assertRaisesRegex(SystemExit, "test fixture"):
                    verify_separation(fixture, self.root / BUNDLE)
                nested = archive("renamed.jar", archive("internal.jar", fixture))
                with self.subTest(plugin=plugin), self.assertRaisesRegex(SystemExit, "test fixture"):
                    verify_separation((self.root / CORE).read_bytes(), io.BytesIO(nested))


if __name__ == "__main__":
    unittest.main()
