"""Synthetic admission controls, not native server evidence."""
import copy
import hashlib
import json
from pathlib import Path
import tempfile
import unittest
import zipfile

from scripts.verify_paper_26_4_final_pin import verify_pin, verify_metadata, verify_launcher, unique_json

PIN = Path(__file__).resolve().parents[1] / "compatibility/paper-26.4-final-build53.json"


def metadata(pin):
    return [{"id": pin["build"], "channel": pin["metadata_channel"], "downloads": {"server:default": {
        "name": f"paper-26.4-{pin['build']}.jar", "url": pin["url"],
        "checksums": {"sha256": pin["sha256"]}, "size": pin["launcher_bytes"]}}}]


def maven(*coordinates):
    return ("<metadata><versioning><versions>" + "".join(f"<version>{v}</version>" for v in coordinates)
            + "</versions></versioning></metadata>")


class FinalPinTest(unittest.TestCase):
    def setUp(self):
        self.pin = unique_json(PIN.read_bytes())

    def test_reviewed_pin(self):
        self.assertEqual("paper-26.4-53.jar", verify_pin(self.pin))
        self.assertEqual(55526109, self.pin["launcher_bytes"])
        self.assertEqual("1972d2686263cb3419436c0bf3f3a688c7ea870cd415afdee46acc6d52d0af58", self.pin["sha256"])
        self.assertEqual("26.4.build.53-alpha", self.pin["api_coordinate"])
        verify_metadata(self.pin, metadata(self.pin), maven(self.pin["api_coordinate"], "26.4-rc-2.build.48-alpha"))

    def test_no_other_version_or_channel(self):
        for field, value in (("minecraft", "26.4-rc-2"), ("channel", "stable"), ("metadata_channel", "STABLE"),
                             ("java", 21), ("scope", "production"), ("build", True)):
            with self.subTest(field=field, value=value), self.assertRaises(ValueError):
                verify_pin(dict(self.pin, **{field: value}))

    def test_no_fallback_to_rc_other_build_or_ambiguous_api(self):
        for coordinates in (("26.4-rc-2.build.48-alpha",), ("26.4.build.54-alpha",),
                            ("26.3.build.53-alpha",), ("26.4.build.53-stable",),
                            (self.pin["api_coordinate"], self.pin["api_coordinate"])):
            with self.subTest(coordinates=coordinates), self.assertRaises(ValueError):
                verify_metadata(self.pin, metadata(self.pin), maven(*coordinates))

    def test_no_fallback_to_another_launcher(self):
        for builds in ([], {"error": True}, metadata(self.pin) * 2, [{"id": 54}]):
            with self.subTest(builds=builds), self.assertRaises(ValueError):
                verify_metadata(self.pin, builds, maven(self.pin["api_coordinate"]))

    def test_remote_digest_url_name_size_and_channel(self):
        for field, value in (("checksums", {"sha256": "a" * 64}), ("url", "https://example.invalid/x"),
                             ("name", "paper-26.4-rc-2-53.jar"), ("size", 1), ("size", True)):
            builds = copy.deepcopy(metadata(self.pin))
            builds[0]["downloads"]["server:default"][field] = value
            with self.subTest(field=field, value=value), self.assertRaises(ValueError):
                verify_metadata(self.pin, builds, maven(self.pin["api_coordinate"]))
        builds = metadata(self.pin)
        builds[0]["channel"] = "STABLE"
        with self.assertRaises(ValueError):
            verify_metadata(self.pin, builds, maven(self.pin["api_coordinate"]))

    def test_duplicate_metadata_key(self):
        with self.assertRaises(ValueError):
            unique_json('{"id": 53, "id": 54}')

    def test_native_launcher_metadata_is_required_even_with_new_checksum(self):
        with tempfile.TemporaryDirectory() as folder:
            path = Path(folder) / "fixture.jar"
            for version, stable, allowed in (("26.4", True, True), ("26.4-rc-2", False, False),
                                             ("26.4", False, False)):
                with self.subTest(version=version, stable=stable):
                    with zipfile.ZipFile(path, "w") as jar:
                        jar.writestr("version.json", json.dumps({"id": version, "name": version,
                                                                "java_version": 25, "stable": stable}))
                    digest = hashlib.sha256(path.read_bytes()).hexdigest()
                    pin = dict(self.pin, sha256=digest, launcher_bytes=path.stat().st_size,
                               url=f"https://fill-data.papermc.io/v1/objects/{digest}/paper-26.4-53.jar")
                    if allowed:
                        verify_launcher(pin, path)
                        with self.assertRaises(ValueError):
                            verify_launcher(dict(pin, launcher_bytes=1), path)
                    else:
                        with self.assertRaises(ValueError):
                            verify_launcher(pin, path)


if __name__ == "__main__":
    unittest.main()
