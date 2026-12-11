"""Synthetic admission controls, not native server evidence."""
import copy
import hashlib
import json
from pathlib import Path
import tempfile
import unittest
import zipfile

from scripts.verify_paper_26_4_final_pin import verify_pin, verify_metadata, verify_launcher, unique_json

PINS = Path(__file__).resolve().parents[1] / "compatibility"


def metadata(pin):
    return [{"id": pin["build"], "channel": pin["metadata_channel"], "downloads": {"server:default": {
        "name": f"paper-26.4-{pin['build']}.jar", "url": pin["url"],
        "checksums": {"sha256": pin["sha256"]}, "size": pin["launcher_bytes"]}}}]


def maven(*coordinates):
    return ("<metadata><versioning><versions>" + "".join(f"<version>{v}</version>" for v in coordinates)
            + "</versions></versioning></metadata>")


class FinalPinTest(unittest.TestCase):
    build = 64
    size = 55684716
    sha256 = "0836f9303b8a4e5b251c6029965f81447105d6123247a9e53ed9c212a47a6bea"

    def setUp(self):
        self.pin = unique_json((PINS / f"paper-26.4-final-build{self.build}.json").read_bytes())

    def test_reviewed_pin(self):
        self.assertEqual(f"paper-26.4-{self.build}.jar", verify_pin(self.pin))
        self.assertEqual(self.size, self.pin["launcher_bytes"])
        self.assertEqual(self.sha256, self.pin["sha256"])
        self.assertEqual(f"26.4.build.{self.build}-alpha", self.pin["api_coordinate"])
        verify_metadata(self.pin, metadata(self.pin), maven(self.pin["api_coordinate"], "26.4-rc-2.build.48-alpha"))

    def test_builds_cannot_substitute_for_each_other(self):
        other_build = 63 if self.build == 64 else 64
        other = unique_json((PINS / f"paper-26.4-final-build{other_build}.json").read_bytes())
        both = metadata(other) + metadata(self.pin)
        verify_metadata(self.pin, both, maven(other["api_coordinate"], self.pin["api_coordinate"]))
        with self.assertRaises(ValueError):
            verify_metadata(self.pin, both, maven(other["api_coordinate"]))
        with self.assertRaises(ValueError):
            verify_metadata(self.pin, metadata(other), maven(self.pin["api_coordinate"]))
        for field in ("url", "build", "sha256", "api_coordinate"):
            with self.subTest(field=field), self.assertRaises(ValueError):
                verify_pin(dict(self.pin, **{field: other[field]}))

    def test_no_other_version_or_channel(self):
        for field, value in (("minecraft", "26.4-rc-2"), ("channel", "stable"), ("metadata_channel", "STABLE"),
                             ("java", 21), ("scope", "production"), ("build", True)):
            with self.subTest(field=field, value=value), self.assertRaises(ValueError):
                verify_pin(dict(self.pin, **{field: value}))

    def test_no_fallback_to_rc_other_build_or_ambiguous_api(self):
        for coordinates in (("26.4-rc-2.build.48-alpha",), ("26.4.build.54-alpha",),
                            (f"26.3.build.{self.build}-alpha",), (f"26.4.build.{self.build}-stable",),
                            (self.pin["api_coordinate"], self.pin["api_coordinate"])):
            with self.subTest(coordinates=coordinates), self.assertRaises(ValueError):
                verify_metadata(self.pin, metadata(self.pin), maven(*coordinates))

    def test_no_fallback_to_another_launcher(self):
        for builds in ([], {"error": True}, metadata(self.pin) * 2, [{"id": 54}]):
            with self.subTest(builds=builds), self.assertRaises(ValueError):
                verify_metadata(self.pin, builds, maven(self.pin["api_coordinate"]))

    def test_remote_digest_url_name_size_and_channel(self):
        for field, value in (("checksums", {"sha256": "a" * 64}), ("url", "https://example.invalid/x"),
                             ("name", f"paper-26.4-rc-2-{self.build}.jar"), ("size", 1), ("size", True)):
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
                               url=f"https://fill-data.papermc.io/v1/objects/{digest}/paper-26.4-{self.build}.jar")
                    if allowed:
                        verify_launcher(pin, path)
                        with self.assertRaises(ValueError):
                            verify_launcher(dict(pin, launcher_bytes=1), path)
                    else:
                        with self.assertRaises(ValueError):
                            verify_launcher(pin, path)


class HistoricalBuild63Test(FinalPinTest):
    build = 63
    size = 55681305
    sha256 = "8c4a46914d0954318ea31a0bc6c09d376197c97ea368d88bd3d776ca76ef9de4"


class HistoricalBuild61Test(FinalPinTest):
    build = 61
    size = 55665232
    sha256 = "ae9a84805ba27d1febfffcefd620c997ec725e7da206c19e3544b8b62647a200"


class HistoricalBuild59Test(FinalPinTest):
    build = 59
    size = 55657302
    sha256 = "5bfc8a94971ab7d3497cf60921dfec146f990286e77dda7361dcdd9a5c122401"


class HistoricalBuild58Test(FinalPinTest):
    build = 58
    size = 55541254
    sha256 = "395dd5752a5f327f63ad8581fe16ba7145395342a226dccaa4c1a6c8206aab26"


class HistoricalBuild53Test(FinalPinTest):
    build = 53
    size = 55526109
    sha256 = "1972d2686263cb3419436c0bf3f3a688c7ea870cd415afdee46acc6d52d0af58"


if __name__ == "__main__":
    unittest.main()
