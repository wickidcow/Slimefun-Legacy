"""Offline stable Paper selection and identity controls. All positive fixtures are synthetic."""
import hashlib
import json
from pathlib import Path
import subprocess
import sys
import tempfile
import unittest
import warnings
import zipfile

from scripts import discover_paper_26_4_stable as discovery
from scripts.verify_paper_26_4_final_pin import verify_pin


def row(build, channel="STABLE", data=b"fixture"):
    sha = hashlib.sha256(data).hexdigest()
    name = f"paper-26.4-{build}.jar"
    asset = {"name": name, "size": len(data), "checksums": {"sha256": sha},
             "url": f"https://fill-data.papermc.io/v1/objects/{sha}/{name}"}
    return {"id": build, "channel": channel, "downloads": {"server:default": asset}}


def fill(*rows):
    return json.dumps(rows).encode()


def maven(*versions):
    return (b"<metadata><groupId>io.papermc.paper</groupId><artifactId>paper-api</artifactId>"
            b"<versioning><versions>" + b"".join(f"<version>{v}</version>".encode() for v in versions)
            + b"</versions></versioning></metadata>")


API = "26.4.build.80-stable"
OTHER = "26.4.build.79-stable"


class StableDiscoveryTest(unittest.TestCase):
    def test_no_release_from_alpha_beta_candidates_or_adjacent_versions(self):
        versions = maven("26.3.build.273-stable", "26.4-rc-2.build.48-stable", "26.4.build.80-alpha",
                         "26.4.build.80-unstable", "26.4.build.80", "26.40.build.80-stable")
        result = discovery.discover(fill(row(80, "ALPHA"), row(81, "BETA")), versions)
        self.assertEqual("NO_STABLE_BUILD", result["status"])
        self.assertNotIn("candidate", result)

    def test_unsorted_builds_select_newest_stable_and_ignore_newer_alpha(self):
        builds = fill(row(80), row(81, "ALPHA"), row(79))
        versions = maven(API, "26.4.build.81-alpha", OTHER)
        result = discovery.discover(builds, versions)
        self.assertEqual("METADATA_MATCH", result["status"])
        self.assertEqual(80, result["candidate"]["build"])
        self.assertEqual(API, result["candidate"]["api_coordinate"])
        self.assertEqual(hashlib.sha256(builds).hexdigest(), result["build_metadata_sha256"])
        self.assertEqual(hashlib.sha256(versions).hexdigest(), result["api_metadata_sha256"])
        self.assertEqual("PAPER_26_4_DISCOVERY_ONLY", result["scope"])
        with self.assertRaises(ValueError):
            verify_pin(result["candidate"])

    def test_no_fallback_when_either_feed_lags(self):
        for rows, versions in [
            (fill(row(79), row(80)), maven(OTHER)),
            (fill(row(79)), maven(OTHER, API)),
            (fill(row(80, "BETA")), maven(API)),
            (fill(row(80)), maven("26.4.build.80-alpha")),
        ]:
            with self.subTest(versions=versions):
                result = discovery.discover(rows, versions)
                self.assertEqual("AWAITING_MATCH", result["status"])
                self.assertNotIn("candidate", result)

    def test_invalid_fill_never_yields_a_candidate(self):
        for rows in [b"[]", b'{"error":true}', fill(None), fill(row(True)), fill(row(0)), fill(row(80), row(80)),
                     fill(row(80), row(80, "ALPHA")), fill(row(80, "stable")), fill(dict(row(80), downloads=[])),
                     fill(row(80)).replace(b'"id": 80', b'"id": 79, "id": 80')]:
            with self.subTest(rows=rows), self.assertRaises(ValueError):
                discovery.discover(rows, maven(API))

    def test_wrong_feed_and_malformed_newest_asset_refuse_older_match(self):
        for key, value in [("name", "folia-26.4-80.jar"), ("name", "paper-26.4-rc-2-80.jar"),
                           ("size", True), ("size", 0), ("size", 512 * 1024 * 1024 + 1),
                           ("url", "https://example.org/paper-26.4-80.jar"),
                           ("checksums", {"sha256": "a" * 64}), ("checksums", None)]:
            newest = row(80)
            newest["downloads"]["server:default"][key] = value
            with self.subTest(key=key, value=value), self.assertRaises(ValueError):
                discovery.discover(fill(row(79), newest), maven(OTHER, API))

    def test_ambiguous_or_wrong_api_metadata(self):
        for xml in [maven(), maven(API, API), maven(API).replace(b"paper-api", b"folia-api"),
                    maven(API).replace(b"io.papermc.paper", b"other"),
                    maven(API).replace(b"<groupId>", b"<groupId>other</groupId><groupId>"),
                    b"<!DOCTYPE metadata>" + maven(API)]:
            with self.subTest(xml=xml), self.assertRaises(ValueError):
                discovery.discover(fill(row(80)), xml)

    def test_check_local_launcher_requires_exact_identity_and_archive(self):
        with tempfile.TemporaryDirectory() as folder:
            path = Path(folder) / "paper.jar"
            version = dict(id="26.4", name="26.4", stable=True, java_version=25)
            for changes in [{}, {"id": "26.4-rc-2"}, {"name": "26.3"}, {"stable": False}, {"java_version": 21}]:
                with zipfile.ZipFile(path, "w") as jar:
                    jar.writestr("version.json", json.dumps(dict(version, **changes)))
                builds = fill(row(80, data=path.read_bytes()))
                if changes:
                    with self.subTest(changes=changes), self.assertRaises(ValueError):
                        discovery.discover(builds, maven(API), path)
                else:
                    self.assertEqual("LAUNCHER_MATCH", discovery.discover(builds, maven(API), path)["status"])
                    with self.assertRaises(ValueError):
                        discovery.discover(builds, maven(OTHER), path)
                    path.write_bytes(b"x" * path.stat().st_size)
                    with self.assertRaisesRegex(ValueError, "checksum"):
                        discovery.discover(builds, maven(API), path)
            with warnings.catch_warnings(), zipfile.ZipFile(path, "w") as jar:
                warnings.simplefilter("ignore", UserWarning)
                for _ in range(2):
                    jar.writestr("version.json", json.dumps(version))
            with self.assertRaisesRegex(ValueError, "ambiguous"):
                discovery.discover(fill(row(80, data=path.read_bytes())), maven(API), path)

    def test_command_exit_codes_and_no_file_changes(self):
        with tempfile.TemporaryDirectory() as folder:
            root = Path(folder)
            builds, xml = root / "builds.json", root / "maven.xml"
            xml.write_bytes(maven(API))
            for data, expected in [(fill(row(80)), 0), (fill(row(80, "ALPHA")), 2), (b"bad", 1)]:
                builds.write_bytes(data)
                cmd = [sys.executable, "-B", discovery.__file__, "--builds", str(builds), "--maven", str(xml)]
                if sys.flags.optimize:
                    cmd.insert(1, "-O")
                run = subprocess.run(cmd, cwd=root, capture_output=True, text=True, timeout=10)
                self.assertEqual(expected, run.returncode, run.stderr)
                if expected == 1:
                    self.assertFalse(run.stdout)
                else:
                    self.assertEqual(expected == 0, "candidate" in json.loads(run.stdout))
                self.assertEqual({builds: data, xml: maven(API)}, {p: p.read_bytes() for p in root.iterdir()})
