"""Synthetic release metadata and tiny ZIPs only. Does not publish or contact GitHub."""
import io
from pathlib import Path
import tempfile
import unittest
from zipfile import ZipFile

if __package__:
    from .stage_v86_translation import digest, verify_separation
    from .verify_v86_translation_release import CORE, RELEASE, TAG, TRANSLATION, verify_release
else:
    from stage_v86_translation import digest, verify_separation
    from verify_v86_translation_release import CORE, RELEASE, TAG, TRANSLATION, verify_release

BUNDLE = "SFLAddons_1.21.11-26.4.1.zip"


def archive(name, data):
    out = io.BytesIO()
    with ZipFile(out, "w") as zipped:
        zipped.writestr(name, data)
    return out.getvalue()


class TranslationReleaseTest(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.root = Path(temp.name)
        self.lock = {"version": "1.0.0"}
        self.release = {"tag_name": TAG, "html_url": RELEASE, "draft": False, "prerelease": False,
                        "published_at": "fixture", "assets": []}
        for name, field, data in [
                (CORE, "approved_core_sha256", archive("plugin.yml", "name: Slimefun")),
                (BUNDLE, "approved_bundle_sha256", archive("addon.jar", archive("plugin.yml", "name: Other"))),
                (TRANSLATION, "approved_jar_sha256", archive("plugin.yml", "name: SlimefunLegacyTranslation"))]:
            self.lock[field] = digest(data)
            (self.root / name).write_bytes(data)
            self.release["assets"].append({"name": name, "state": "uploaded", "size": len(data),
                                           "digest": "sha256:" + digest(data)})

    def test_exact_match(self):
        verify_release(self.lock, self.release, self.root)

    def test_preview_and_historical_states(self):
        with self.assertRaisesRegex(SystemExit, "not qualified"):
            verify_release({**self.lock, "version": "1.0.0-dev"}, self.release, self.root)
        for change in ({"draft": True}, {"prerelease": True}, {"published_at": None},
                       {"tag_name": "v4.1.85"}, {"html_url": "https://example.org/"}):
            with self.subTest(change=change), self.assertRaisesRegex(SystemExit, "stable Legacy"):
                verify_release(self.lock, {**self.release, **change}, self.root)

    def test_missing_extra_or_unapproved_assets(self):
        assets = self.release["assets"]
        for group in (assets[:-1], assets + [assets[0]], assets + [{"name": "StackProbe.jar"}],
                      [assets[0], assets[2]], [*assets[:2], {**assets[2], "state": "new"}]):
            with self.assertRaises(SystemExit):
                verify_release(self.lock, {**self.release, "assets": group}, self.root)
        for key in ("approved_jar_sha256", "approved_core_sha256", "approved_bundle_sha256"):
            with self.assertRaises(SystemExit):
                verify_release({**self.lock, key: None}, self.release, self.root)

    def test_same_size_different_bytes(self):
        for name in (CORE, TRANSLATION, BUNDLE):
            path = self.root / name
            data = path.read_bytes()
            path.write_bytes(bytes([data[0] ^ 1]) + data[1:])
            with self.subTest(name=name), self.assertRaisesRegex(SystemExit, "differs"):
                verify_release(self.lock, self.release, self.root)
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
