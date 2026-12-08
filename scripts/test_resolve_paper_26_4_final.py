"""Synthetic metadata controls; not a claim that a real launcher was tested."""
import copy
import unittest
from xml.sax.saxutils import escape

from scripts.resolve_paper_26_4_final import resolve, unique_json

DIGEST = "a" * 64


def build(number, channel="ALPHA", version="26.4"):
    name = f"paper-{version}-{number}.jar"
    return {"id": number, "channel": channel, "downloads": {"server:default": {
        "name": name, "url": f"https://fill-data.papermc.io/v1/objects/{DIGEST}/{name}",
        "checksums": {"sha256": DIGEST}, "size": 1234,
    }}}


def maven(*versions):
    return ("<metadata><versioning><versions>" + "".join(
        "<version>" + escape(version) + "</version>" for version in versions
    ) + "</versions></versioning></metadata>")


class FinalPaperTests(unittest.TestCase):
    def test_exact_final_alpha_not_rc(self):
        pin = resolve([build(52), build(51)], maven(
            "26.4-rc-2.build.48-alpha", "26.4.build.52-alpha", "26.4.build.51-alpha"))
        self.assertEqual(52, pin["build"])
        self.assertEqual("26.4.build.52-alpha", pin["api_coordinate"])
        self.assertEqual("experimental", pin["channel"])
        self.assertEqual("ALPHA", pin["metadata_channel"])
        self.assertEqual("26.4", pin["minecraft"])
        self.assertEqual(DIGEST, pin["sha256"])
        self.assertEqual(1234, pin["launcher_bytes"])

    def test_stable_preferred_over_newer_alpha(self):
        pin = resolve([build(55), build(54, "STABLE"), build(53, "STABLE")], maven(
            "26.4.build.55-alpha", "26.4.build.54-stable", "26.4.build.53-stable"))
        self.assertEqual(54, pin["build"])
        self.assertEqual("stable", pin["channel"])

    def test_no_fallback_to_wrong_api(self):
        for coordinate in ("26.4-rc-2.build.52-alpha", "26.3.build.52-alpha",
                           "26.4.build.51-alpha", "26.4.build.52-stable", "26.40.build.52-alpha"):
            with self.subTest(coordinate=coordinate), self.assertRaises(ValueError):
                resolve([build(52)], maven(coordinate))

    def test_wrong_launcher_version(self):
        with self.assertRaises(ValueError):
            resolve([build(52, version="26.4-rc-2")], maven("26.4.build.52-alpha"))

    def test_no_fallback_to_older_build_if_selected_invalid(self):
        rows = [build(51), build(52)]
        rows[1]["downloads"]["server:default"]["checksums"] = {}
        with self.assertRaises(ValueError):
            resolve(rows, maven("26.4.build.51-alpha", "26.4.build.52-alpha"))

    def test_missing_or_wrong_metadata(self):
        for rows in ([], {"ok": False}, [build(52), build(52)], [build(52, "UNKNOWN")],
                     [build(True)], [build(-1)]):
            with self.subTest(rows=rows), self.assertRaises(ValueError):
                resolve(rows, maven("26.4.build.52-alpha"))

    def test_wrong_url_digest_or_size(self):
        for field, value in (("url", "https://example.invalid/server.jar"), ("size", True),
                             ("size", 0), ("checksums", {"sha256": "b" * 64})):
            row = copy.deepcopy(build(52))
            row["downloads"]["server:default"][field] = value
            with self.subTest(field=field, value=value), self.assertRaises(ValueError):
                resolve([row], maven("26.4.build.52-alpha"))

    def test_ambiguous_stable_coordinate(self):
        with self.assertRaises(ValueError):
            resolve([build(54, "STABLE")], maven("26.4.build.54", "26.4.build.54-stable"))

    def test_duplicate_json_key(self):
        with self.assertRaises(ValueError):
            unique_json('{"id": 52, "id": 53}')


if __name__ == "__main__":
    unittest.main()
