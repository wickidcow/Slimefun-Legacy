"""Offline checks for the pinned Maven installer and same-run dependency seed."""
from __future__ import annotations

import hashlib
import io
import json
import os
from pathlib import Path
import re
import subprocess
import tarfile
import tempfile
import unittest
from unittest.mock import patch
import xml.etree.ElementTree as ET
import zipfile

from scripts import prime_maven_install_plugin as seed


class MavenDistributionTests(unittest.TestCase):
    """Exercise the Actions installer without requiring a network or a Java runtime."""

    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.root = Path(temp.name)
        self.runner = self.root / "runner temp"
        self.runner.mkdir()
        self.path = self.root / "github_path"
        self.path.write_text("existing\n", encoding="utf-8")
        self.calls = self.root / "calls"
        self.install = self.runner / "apache-maven-3.10.2"
        self.archive = self.runner / "apache-maven-3.10.2-bin.tar.gz"
        # Use a tiny distribution with a known digest only in this disposable installer.
        fixture = self.root / "fixture.tgz"
        with tarfile.open(fixture, "w:gz") as tar:
            payload = b'#!/bin/sh\necho "Apache Maven 3.10.2"\n'
            entry = tarfile.TarInfo("apache-maven-3.10.2/bin/mvn")
            entry.size, entry.mode = len(payload), 0o755
            tar.addfile(entry, io.BytesIO(payload))
        pin = hashlib.sha512(fixture.read_bytes()).hexdigest()
        source = Path(__file__).with_name("install_maven_3_10.sh").read_text(encoding="utf-8")
        source, count = re.subn(r"(?m)^MAVEN_SHA512=[0-9a-f]{128}$", "MAVEN_SHA512=" + pin, source)
        self.assertEqual(1, count)
        self.script = self.root / "install.sh"
        self.script.write_text(source, encoding="utf-8")
        curl = self.root / "curl"
        curl.write_text("""#!/usr/bin/env bash
set -eu
echo "$*" >> "$PWD/arguments"
while (( $# )); do
    case "$1" in
        --output) file=$2; shift ;;
        https://*) url=$1 ;;
    esac
    shift
done
echo "$url" >> "$PWD/calls"
if [[ "$url" == "$ACCEPT" ]]; then
    cp fixture.tgz "$file"
    exit 0
fi
echo 'partial' > "$file"
if [[ "$url" == https://downloads.apache.org/* ]]; then exit 22; fi
exit 28
""", encoding="utf-8")
        curl.chmod(0o755)

    def run_installer(self, accept):
        env = dict(os.environ, PATH=str(self.root) + os.pathsep + os.environ["PATH"],
                   RUNNER_TEMP=str(self.runner), GITHUB_PATH=str(self.path), ACCEPT=accept)
        result = subprocess.run(["bash", str(self.script)], cwd=self.root, env=env,
                                capture_output=True, text=True, timeout=10)
        return result, self.calls.read_text(encoding="utf-8").splitlines()

    def test_central_recovers_rotated_release_and_archive_timeout(self):
        central = "https://repo.maven.apache.org/maven2/org/apache/maven/apache-maven/3.10.2/" + self.archive.name
        result, calls = self.run_installer(central)
        self.assertEqual(0, result.returncode, result.stderr)
        self.assertEqual([
            "https://downloads.apache.org/maven/maven-3/3.10.2/binaries/" + self.archive.name,
            "https://archive.apache.org/dist/maven/maven-3/3.10.2/binaries/" + self.archive.name,
            central,
        ], calls)
        for options in (self.root / "arguments").read_text().splitlines():
            self.assertIn("--connect-timeout 10", options)
            self.assertIn("--max-time 60", options)
            self.assertIn("--retry-max-time 30", options)
            self.assertIn("--proto =https", options)
        self.assertEqual("existing\n" + str(self.install / "bin") + "\n", self.path.read_text())
        self.assertEqual(self.archive.read_bytes(), (self.root / "fixture.tgz").read_bytes())

    def test_archive_success_skips_central(self):
        archive = "https://archive.apache.org/dist/maven/maven-3/3.10.2/binaries/" + self.archive.name
        result, calls = self.run_installer(archive)
        self.assertEqual(0, result.returncode, result.stderr)
        self.assertEqual(2, len(calls))
        self.assertEqual(archive, calls[-1])

    def test_corrupt_download_stops_before_extraction_or_path_change(self):
        (self.root / "fixture.tgz").write_bytes(b"corrupt")
        result, calls = self.run_installer("https://downloads.apache.org/maven/maven-3/3.10.2/binaries/"
                                           + self.archive.name)
        self.assertNotEqual(0, result.returncode)
        self.assertEqual(1, len(calls))
        self.assertIn("SHA-512", result.stderr)
        self.assertEqual([], list(self.runner.iterdir()))
        self.assertEqual("existing\n", self.path.read_text())

    def test_exhaustion_cannot_install_a_preexisting_archive(self):
        self.archive.write_bytes((self.root / "fixture.tgz").read_bytes())
        result, calls = self.run_installer("none")
        self.assertNotEqual(0, result.returncode)
        self.assertEqual(3, len(calls))
        self.assertEqual([self.archive], list(self.runner.iterdir()))
        self.assertEqual(self.archive.read_bytes(), (self.root / "fixture.tgz").read_bytes())
        self.assertEqual("existing\n", self.path.read_text())


class MavenSeedTests(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.addCleanup(self.temp.cleanup)
        self.root = Path(self.temp.name)
        self.seed = self.root / "seed"
        self.repo = self.seed / "repository"
        self.jar = self.repo / (seed.PLUGIN + ".jar")
        self.pom = self.repo / (seed.PLUGIN + ".pom")
        self.jar.parent.mkdir(parents=True)
        self.jar.write_bytes(b"plugin jar")
        self.pom.write_bytes(b"plugin pom")
        self.origin = self.jar.parent / "_remote.repositories"
        self.origin.write_text(self.jar.name + ">central=\n" + self.pom.name + ">central=\n",
                               encoding="utf-8")
        self.resources_jar = self.repo / (seed.RESOURCES_PLUGIN + ".jar")
        self.resources_pom = self.repo / (seed.RESOURCES_PLUGIN + ".pom")
        self.resources_jar.parent.mkdir(parents=True)
        self.resources_jar.write_bytes(b"resources jar")
        self.resources_pom.write_bytes(b"resources pom")
        (self.resources_jar.parent / "_remote.repositories").write_text(
            self.resources_jar.name + ">central=\n" + self.resources_pom.name + ">central=\n",
            encoding="utf-8")
        self.compiler_jar = self.repo / (seed.COMPILER_PLUGIN + ".jar")
        self.compiler_pom = self.repo / (seed.COMPILER_PLUGIN + ".pom")
        self.compiler_jar.parent.mkdir(parents=True)
        self.compiler_jar.write_bytes(b"compiler jar")
        self.compiler_pom.write_bytes(b"compiler pom")
        (self.compiler_jar.parent / "_remote.repositories").write_text(
            self.compiler_jar.name + ">central=\n" + self.compiler_pom.name + ">central=\n",
            encoding="utf-8")
        self.ant_jar = self.repo / (seed.ANTRUN_PLUGIN + ".jar")
        self.ant_pom = self.repo / (seed.ANTRUN_PLUGIN + ".pom")
        self.ant_jar.parent.mkdir(parents=True)
        self.ant_jar.write_bytes(b"antrun jar")
        self.ant_pom.write_bytes(b"antrun pom")
        (self.ant_jar.parent / "_remote.repositories").write_text(
            self.ant_jar.name + ">central=\n" + self.ant_pom.name + ">central=\n",
            encoding="utf-8")
        for coordinate in (seed.SUREFIRE_PLUGIN, seed.TEST_ARTIFACT,
                           seed.ADDON_COMPILER_PLUGIN, seed.JAR_PLUGIN,
                           seed.ENFORCER_PLUGIN, seed.SHADE_PLUGIN):
            jar = self.repo / (coordinate + ".jar")
            pom = self.repo / (coordinate + ".pom")
            jar.parent.mkdir(parents=True)
            jar.write_bytes(b"test runtime jar")
            pom.write_bytes(b"test runtime pom")
            (jar.parent / "_remote.repositories").write_text(
                jar.name + ">central=\n" + pom.name + ">central=\n", encoding="utf-8")
        self.destination = self.root / "m2"
        self.write_manifest()

    def write_manifest(self):
        (self.seed / "manifest.json").write_text(json.dumps({
            "schema": 7, "goal": seed.MAVEN_INSTALL_GOAL, "resources_goal": seed.RESOURCES_GOAL,
            "compiler_goal": seed.COMPILER_GOAL, "addon_compiler_goal": seed.ADDON_COMPILER_GOAL,
            "jar_goal": seed.JAR_GOAL, "antrun_goal": seed.ANTRUN_GOAL,
            "surefire_goal": seed.SUREFIRE_GOAL, "enforcer_goal": seed.ENFORCER_GOAL,
            "shade_goal": seed.SHADE_GOAL, "test_dependency": seed.TEST_DEPENDENCY,
            "files": seed.inventory(self.repo)}), encoding="utf-8")

    def test_restore_missing_and_identical_bytes(self):
        seed.restore(self.seed, self.destination)
        seed.restore(self.seed, self.destination)
        self.assertEqual(self.jar.read_bytes(),
                         (self.destination / self.jar.relative_to(self.repo)).read_bytes())
        for coordinate in (seed.SUREFIRE_PLUGIN, seed.TEST_ARTIFACT,
                           seed.ADDON_COMPILER_PLUGIN, seed.JAR_PLUGIN,
                           seed.ENFORCER_PLUGIN, seed.SHADE_PLUGIN):
            for suffix in (".jar", ".pom"):
                self.assertEqual((self.repo / (coordinate + suffix)).read_bytes(),
                                 (self.destination / (coordinate + suffix)).read_bytes())

    def test_missing_resources_plugin_rejected(self):
        self.resources_jar.unlink()
        (self.resources_pom.parent / "_remote.repositories").write_text(
            self.resources_pom.name + ">central=\n", encoding="utf-8")
        with self.assertRaisesRegex(RuntimeError, "resources plugin not in seed"):
            seed.restore(self.seed, self.destination)
        self.assertFalse(self.destination.exists())

    def test_missing_compiler_plugin_rejected(self):
        self.compiler_jar.unlink()
        (self.compiler_pom.parent / "_remote.repositories").write_text(
            self.compiler_pom.name + ">central=\n", encoding="utf-8")
        with self.assertRaisesRegex(RuntimeError, "compiler plugin not in seed"):
            seed.restore(self.seed, self.destination)
        self.assertFalse(self.destination.exists())

    def test_missing_antrun_plugin_rejected(self):
        self.ant_jar.unlink()
        (self.ant_pom.parent / "_remote.repositories").write_text(
            self.ant_pom.name + ">central=\n", encoding="utf-8")
        with self.assertRaisesRegex(RuntimeError, "antrun plugin not in seed"):
            seed.restore(self.seed, self.destination)
        self.assertFalse(self.destination.exists())

    def assert_missing_pinned_artifact_rejected(self, coordinate, message):
        for suffix, retained_suffix in ((".jar", ".pom"), (".pom", ".jar")):
            with self.subTest(coordinate=coordinate, suffix=suffix):
                missing = self.repo / (coordinate + suffix)
                retained = self.repo / (coordinate + retained_suffix)
                marker = missing.parent / "_remote.repositories"
                original_bytes = missing.read_bytes()
                original_marker = marker.read_text(encoding="utf-8")
                missing.unlink()
                marker.write_text(retained.name + ">central=\n", encoding="utf-8")
                with self.assertRaisesRegex(RuntimeError, message):
                    seed.restore(self.seed, self.destination)
                self.assertFalse(self.destination.exists())
                missing.write_bytes(original_bytes)
                marker.write_text(original_marker, encoding="utf-8")

    def test_missing_surefire_plugin_rejected(self):
        self.assert_missing_pinned_artifact_rejected(seed.SUREFIRE_PLUGIN, "Surefire plugin not in seed")

    def test_missing_junit_dependency_rejected(self):
        self.assert_missing_pinned_artifact_rejected(seed.TEST_ARTIFACT, "JUnit test dependency not in seed")

    def test_missing_addon_compiler_plugin_rejected(self):
        self.assert_missing_pinned_artifact_rejected(seed.ADDON_COMPILER_PLUGIN, "addon compiler plugin not in seed")

    def test_missing_jar_plugin_rejected(self):
        self.assert_missing_pinned_artifact_rejected(seed.JAR_PLUGIN, "JAR plugin not in seed")

    def test_missing_enforcer_plugin_rejected(self):
        self.assert_missing_pinned_artifact_rejected(seed.ENFORCER_PLUGIN, "Enforcer plugin not in seed")

    def test_missing_shade_plugin_rejected(self):
        self.assert_missing_pinned_artifact_rejected(seed.SHADE_PLUGIN, "Shade plugin not in seed")

    def test_old_seed_schema_rejected(self):
        manifest = self.seed / "manifest.json"
        for schema in (4, 5, 6):
            with self.subTest(schema=schema):
                self.write_manifest()
                data = json.loads(manifest.read_text())
                data["schema"] = schema
                data.pop("enforcer_goal")
                data.pop("shade_goal")
                if schema <= 5:
                    data.pop("addon_compiler_goal")
                    data.pop("jar_goal")
                if schema == 4:
                    data.pop("surefire_goal")
                    data.pop("test_dependency")
                manifest.write_text(json.dumps(data))
                with self.assertRaisesRegex(RuntimeError, "schema or plugin version"):
                    seed.restore(self.seed, self.destination)
                self.assertFalse(self.destination.exists())

    def test_wrong_or_missing_addon_build_pin_rejected(self):
        manifest = self.seed / "manifest.json"
        for key, value in (("addon_compiler_goal", seed.COMPILER_GOAL), ("addon_compiler_goal", None),
                           ("jar_goal", "org.apache.maven.plugins:maven-jar-plugin:3.5.0:jar"),
                           ("jar_goal", None)):
            with self.subTest(key=key, value=value):
                self.write_manifest()
                data = json.loads(manifest.read_text())
                if value is None:
                    data.pop(key)
                else:
                    data[key] = value
                manifest.write_text(json.dumps(data))
                with self.assertRaisesRegex(RuntimeError, "schema or plugin version"):
                    seed.restore(self.seed, self.destination)
                self.assertFalse(self.destination.exists())

    def test_wrong_or_missing_test_runtime_pin_rejected(self):
        manifest = self.seed / "manifest.json"
        for key, value in (("surefire_goal", "org.apache.maven.plugins:maven-surefire-plugin:3.6.0:test"),
                           ("surefire_goal", None), ("test_dependency", "junit:junit:4.13.1"),
                           ("test_dependency", None)):
            with self.subTest(key=key, value=value):
                self.write_manifest()
                data = json.loads(manifest.read_text())
                if value is None:
                    data.pop(key)
                else:
                    data[key] = value
                manifest.write_text(json.dumps(data))
                with self.assertRaisesRegex(RuntimeError, "schema or plugin version"):
                    seed.restore(self.seed, self.destination)
                self.assertFalse(self.destination.exists())

    def test_wrong_or_missing_enforcer_or_shade_pin_rejected(self):
        manifest = self.seed / "manifest.json"
        for key, value in (("enforcer_goal", "org.apache.maven.plugins:maven-enforcer-plugin:3.6.1:enforce"),
                           ("enforcer_goal", None),
                           ("shade_goal", "org.apache.maven.plugins:maven-shade-plugin:3.6.1:shade"),
                           ("shade_goal", None)):
            with self.subTest(key=key, value=value):
                self.write_manifest()
                data = json.loads(manifest.read_text())
                if value is None:
                    data.pop(key)
                else:
                    data[key] = value
                manifest.write_text(json.dumps(data))
                with self.assertRaisesRegex(RuntimeError, "schema or plugin version"):
                    seed.restore(self.seed, self.destination)
                self.assertFalse(self.destination.exists())

    def test_tampered_seed_refused_before_copy(self):
        self.jar.write_bytes(b"changed")
        with self.assertRaisesRegex(RuntimeError, "inventory or digest"):
            seed.restore(self.seed, self.destination)
        self.assertFalse(self.destination.exists())

    def test_conflicting_jar_refused_without_overwrite(self):
        target = self.destination / self.jar.relative_to(self.repo)
        target.parent.mkdir(parents=True)
        target.write_bytes(b"existing")
        with self.assertRaisesRegex(RuntimeError, "Conflicting"):
            seed.restore(self.seed, self.destination)
        self.assertEqual(b"existing", target.read_bytes())
        self.assertFalse((self.destination / self.pom.relative_to(self.repo)).exists())

    def test_candidate_artifact_refused(self):
        bad = self.repo / "com/github/slimefun/Slimefun.jar"
        bad.parent.mkdir(parents=True)
        bad.write_bytes(b"candidate")
        with self.assertRaisesRegex(RuntimeError, "candidate"):
            seed.inventory(self.repo)

    def test_noncentral_origin_refused(self):
        self.origin.write_text(self.jar.name + ">other=\n" + self.pom.name + ">central=\n",
                               encoding="utf-8")
        with self.assertRaisesRegex(RuntimeError, "Non-Central"):
            seed.inventory(self.repo)

    def test_symlink_refused(self):
        (self.jar.parent / "linked.jar").symlink_to(self.jar)
        with self.assertRaisesRegex(RuntimeError, "Symlink"):
            seed.inventory(self.repo)

    def test_missing_parent_marker_requires_independent_verification(self):
        raw = self.root / "raw"
        import shutil
        shutil.copytree(self.repo, raw)
        parent = raw / "org/apache/apache/32/apache-32.pom"
        parent.parent.mkdir(parents=True)
        parent.write_bytes(b"parent pom")
        rebuilt = self.root / "rebuilt"
        rebuilt.mkdir()
        with patch.object(seed, "verify_central_bytes") as verify:
            entries = seed.build_seed(raw, rebuilt)
        verify.assert_called_once_with(parent, parent.relative_to(raw))
        self.assertIn(parent.relative_to(raw).as_posix(), entries)

    def test_unverified_parent_does_not_enter_seed(self):
        raw = self.root / "raw"
        import shutil
        shutil.copytree(self.repo, raw)
        parent = raw / "org/apache/apache/32/apache-32.pom"
        parent.parent.mkdir(parents=True)
        parent.write_bytes(b"unknown")
        rebuilt = self.root / "rebuilt"
        rebuilt.mkdir()
        with patch.object(seed, "verify_central_bytes", side_effect=RuntimeError("Independent Central bytes differ")):
            with self.assertRaisesRegex(RuntimeError, "Independent Central bytes differ"):
                seed.build_seed(raw, rebuilt)
        self.assertFalse((rebuilt / parent.relative_to(raw)).exists())

    def test_central_fallback_checks_exact_bytes_and_url(self):
        rel = self.pom.relative_to(self.repo)
        url = seed.CENTRAL + rel.as_posix()
        from unittest.mock import MagicMock
        response = MagicMock()
        response.__enter__.return_value = response
        response.geturl.return_value = url
        response.read.return_value = self.pom.read_bytes()
        with patch.object(seed.urllib.request, "urlopen", return_value=response) as request:
            seed.verify_central_bytes(self.pom, rel)
        self.assertEqual(url, request.call_args.args[0].full_url)
        response.read.return_value = b"wrong bytes"
        with patch.object(seed.urllib.request, "urlopen", return_value=response):
            with self.assertRaisesRegex(RuntimeError, "Independent Central bytes differ"):
                seed.verify_central_bytes(self.pom, rel)
        response.geturl.return_value = "https://example.invalid/other.pom"
        with patch.object(seed.urllib.request, "urlopen", return_value=response):
            with self.assertRaisesRegex(RuntimeError, "Unexpected Central redirect"):
                seed.verify_central_bytes(self.pom, rel)

    def test_prepare_excludes_fixture_and_negative_cache(self):
        raw = self.root / "raw"
        import shutil
        shutil.copytree(self.repo, raw)
        local = raw / "sfl/ci/install/bootstrap/probe.jar"
        local.parent.mkdir(parents=True)
        local.write_bytes(b"synthetic")
        (raw / "failed.lastUpdated").write_text("429", encoding="utf-8")
        rebuilt = self.root / "rebuilt"
        rebuilt.mkdir()
        entries = seed.build_seed(raw, rebuilt)
        self.assertEqual(seed.inventory(self.repo), entries)
        self.assertFalse((rebuilt / "sfl").exists())
        self.assertFalse((rebuilt / "failed.lastUpdated").exists())


class JarProofTests(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.addCleanup(self.temp.cleanup)
        self.work = Path(self.temp.name)
        self.compiled = self.work / "target/classes/Bootstrap.class"
        self.compiled.parent.mkdir(parents=True)
        self.compiled.write_bytes(b"\xca\xfe\xba\xbecompiled fixture")
        self.resource = self.work / "src/main/resources/bootstrap.txt"
        self.resource.parent.mkdir(parents=True)
        self.resource.write_bytes(b"Slimefun CI dependency closure\n")
        self.packaged = self.work / "target/bootstrap-1.jar"
        self.entries = {"Bootstrap.class": self.compiled.read_bytes(), "bootstrap.txt": self.resource.read_bytes()}
        self.write_archive(self.entries)

    def write_archive(self, entries):
        with zipfile.ZipFile(self.packaged, "w") as archive:
            for name, content in entries.items():
                archive.writestr(name, content)

    def test_exact_packaged_bytes_accepted(self):
        seed.verify_jar_run(self.work)

    def test_missing_or_invalid_archive_rejected(self):
        self.packaged.unlink()
        with self.assertRaisesRegex(RuntimeError, "was not packaged"):
            seed.verify_jar_run(self.work)
        self.packaged.write_bytes(b"not an archive")
        with self.assertRaisesRegex(RuntimeError, "was not packaged"):
            seed.verify_jar_run(self.work)

    def test_nonclass_input_rejected(self):
        self.compiled.write_bytes(b"not a compiled class")
        with self.assertRaisesRegex(RuntimeError, "was not compiled"):
            seed.verify_jar_run(self.work)

    def test_missing_or_changed_archive_member_rejected(self):
        for name in self.entries:
            for missing in (True, False):
                with self.subTest(name=name, missing=missing):
                    entries = dict(self.entries)
                    if missing:
                        del entries[name]
                    else:
                        entries[name] = b"different bytes"
                    self.write_archive(entries)
                    with self.assertRaisesRegex(RuntimeError, "contents differ"):
                        seed.verify_jar_run(self.work)

    def test_duplicate_archive_member_rejected(self):
        with self.assertWarns(UserWarning):
            with zipfile.ZipFile(self.packaged, "a") as archive:
                archive.writestr("Bootstrap.class", self.compiled.read_bytes())
        with self.assertRaisesRegex(RuntimeError, "contents differ"):
            seed.verify_jar_run(self.work)

    def test_corrupt_archive_rejected(self):
        self.packaged.write_bytes(self.packaged.read_bytes().replace(b"compiled fixture", b"tampered fixture"))
        with self.assertRaisesRegex(RuntimeError, "corrupt entries"):
            seed.verify_jar_run(self.work)


class EnforcerProofTests(unittest.TestCase):
    def setUp(self):
        self.accepted = '[INFO] Rule 0: org.apache.maven.enforcer.rules.property.RequireProperty passed\n' \
            '[INFO] BUILD SUCCESS\n'
        self.rejected = '[ERROR] Rule 0: org.apache.maven.enforcer.rules.property.RequireProperty failed with message:\n' \
            f'[ERROR] {seed.ENFORCER_REJECTION}\n[INFO] BUILD FAILURE\n'

    def test_executed_acceptance_and_intended_refusal_accepted(self):
        seed.verify_enforcer_run(0, self.accepted, 1, self.rejected)

    def test_success_without_executed_rule_rejected(self):
        with self.assertRaisesRegex(RuntimeError, "did not accept"):
            seed.verify_enforcer_run(0, '[INFO] BUILD SUCCESS\n', 1, self.rejected)

    def test_dependency_failure_cannot_qualify_refusal(self):
        failed_download = '[ERROR] Plugin resolution failed: HTTP Status: 429\n[INFO] BUILD FAILURE\n'
        with self.assertRaisesRegex(RuntimeError, "did not reject"):
            seed.verify_enforcer_run(0, self.accepted, 1, failed_download)

    def test_exit_status_must_agree_with_rule_result(self):
        for accepted_code, rejected_code in ((1, 1), (0, 0), (0, 2)):
            with self.subTest(accepted=accepted_code, rejected=rejected_code):
                with self.assertRaises(RuntimeError):
                    seed.verify_enforcer_run(accepted_code, self.accepted, rejected_code, self.rejected)

    def test_unrelated_failure_or_missing_proof_rejected(self):
        for before, after in (("RequireProperty", "RequireJavaVersion"),
                              (seed.ENFORCER_REJECTION, "different rejection"),
                              ("BUILD FAILURE", "BUILD SUCCESS")):
            with self.subTest(before=before):
                with self.assertRaisesRegex(RuntimeError, "did not reject"):
                    seed.verify_enforcer_run(0, self.accepted, 1, self.rejected.replace(before, after))


class ShadeProofTests(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.addCleanup(self.temp.cleanup)
        self.work = Path(self.temp.name)
        self.repo = self.work / "m2"
        self.compiled = self.work / "target/classes/Bootstrap.class"
        self.compiled.parent.mkdir(parents=True)
        self.compiled.write_bytes(b"\xca\xfe\xba\xbecompiled fixture")
        self.resource = self.work / "src/main/resources/bootstrap.txt"
        self.resource.parent.mkdir(parents=True)
        self.resource.write_bytes(b"Slimefun CI dependency closure\n")
        self.application = {"Bootstrap.class": self.compiled.read_bytes(),
                            "bootstrap.txt": self.resource.read_bytes()}
        self.dependency_entries = {"org/junit/Assert.class": b"\xca\xfe\xba\xbecompiled dependency",
                                   "LICENSE-junit.txt": b"JUnit dependency license fixture\n"}
        self.dependency = self.repo / (seed.TEST_ARTIFACT + ".jar")
        self.dependency.parent.mkdir(parents=True)
        self.write_archive(self.dependency, self.dependency_entries)
        self.write_archive(self.work / "target/bootstrap-1.jar", self.application)
        self.shaded = self.work / "target/bootstrap-shaded.jar"
        self.entries = dict(self.application, **self.dependency_entries)
        self.write_archive(self.shaded, self.entries)

    def write_archive(self, path, entries):
        with zipfile.ZipFile(path, "w") as archive:
            for name, content in entries.items():
                archive.writestr(name, content)

    def test_exact_application_and_dependency_bytes_accepted(self):
        seed.verify_shade_run(self.work, self.repo)

    def test_missing_or_invalid_shaded_archive_rejected(self):
        self.shaded.unlink()
        with self.assertRaisesRegex(RuntimeError, "was not packaged"):
            seed.verify_shade_run(self.work, self.repo)
        self.shaded.write_bytes(b"not an archive")
        with self.assertRaisesRegex(RuntimeError, "was not packaged"):
            seed.verify_shade_run(self.work, self.repo)

    def test_missing_or_invalid_source_dependency_rejected(self):
        self.dependency.unlink()
        with self.assertRaisesRegex(RuntimeError, "dependency is missing"):
            seed.verify_shade_run(self.work, self.repo)
        self.dependency.write_bytes(b"not an archive")
        with self.assertRaisesRegex(RuntimeError, "dependency is missing"):
            seed.verify_shade_run(self.work, self.repo)

    def test_missing_or_altered_application_and_dependency_contents_rejected(self):
        for name in self.entries:
            for missing in (True, False):
                with self.subTest(name=name, missing=missing):
                    entries = dict(self.entries)
                    if missing:
                        del entries[name]
                    else:
                        entries[name] = b"different bytes"
                    self.write_archive(self.shaded, entries)
                    with self.assertRaisesRegex(RuntimeError, "contents differ"):
                        seed.verify_shade_run(self.work, self.repo)

    def test_duplicate_shaded_member_rejected(self):
        with self.assertWarns(UserWarning):
            with zipfile.ZipFile(self.shaded, "a") as archive:
                archive.writestr("org/junit/Assert.class", self.dependency_entries["org/junit/Assert.class"])
        with self.assertRaisesRegex(RuntimeError, "duplicate entries"):
            seed.verify_shade_run(self.work, self.repo)

    def test_corrupt_shaded_or_dependency_archive_rejected(self):
        for path in (self.shaded, self.dependency):
            with self.subTest(path=path.name):
                original = path.read_bytes()
                path.write_bytes(original.replace(b"compiled dependency", b"tampered dependency"))
                with self.assertRaisesRegex(RuntimeError, "corrupt entries"):
                    seed.verify_shade_run(self.work, self.repo)
                path.write_bytes(original)

    def test_matching_nonclass_dependency_bytes_rejected(self):
        self.dependency_entries["org/junit/Assert.class"] = b"not a compiled dependency"
        self.write_archive(self.dependency, self.dependency_entries)
        self.write_archive(self.shaded, dict(self.application, **self.dependency_entries))
        with self.assertRaisesRegex(RuntimeError, "dependency class is invalid"):
            seed.verify_shade_run(self.work, self.repo)


class SurefireProofTests(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.addCleanup(self.temp.cleanup)
        self.work = Path(self.temp.name)
        self.compiled = self.work / "target/test-classes/SurefireBootstrapTest.class"
        self.compiled.parent.mkdir(parents=True)
        self.compiled.write_bytes(b"\xca\xfe\xba\xbecompiled test")
        self.proof = self.work / "target/surefire-proof.txt"
        self.proof.write_text("SFL Surefire seed proof\n", encoding="utf-8")
        self.report = self.work / "target/surefire-reports/TEST-SurefireBootstrapTest.xml"
        self.report.parent.mkdir()
        self.report.write_text(
            '<testsuite name="SurefireBootstrapTest" tests="1" failures="0" errors="0" skipped="0">'
            '<testcase classname="SurefireBootstrapTest" name="runsPinnedProvider"/>'
            '</testsuite>', encoding="utf-8")

    def test_exact_executed_test_accepted(self):
        seed.verify_surefire_run(self.work)

    def test_missing_fresh_output_rejected(self):
        for path in (self.compiled, self.proof, self.report):
            with self.subTest(path=path.name):
                content = path.read_bytes()
                path.unlink()
                with self.assertRaises(RuntimeError):
                    seed.verify_surefire_run(self.work)
                path.write_bytes(content)

    def test_nonclass_test_output_rejected(self):
        self.compiled.write_bytes(b"not a compiled class")
        with self.assertRaisesRegex(RuntimeError, "fixture was not compiled"):
            seed.verify_surefire_run(self.work)

    def test_wrong_test_written_proof_rejected(self):
        self.proof.write_text("not written by the test", encoding="utf-8")
        with self.assertRaisesRegex(RuntimeError, "did not write its proof"):
            seed.verify_surefire_run(self.work)

    def test_no_tests_failed_errored_or_skipped_report_rejected(self):
        original = self.report.read_text(encoding="utf-8")
        for key, value in (("tests", "0"), ("tests", "2"), ("failures", "1"),
                           ("errors", "1"), ("skipped", "1")):
            with self.subTest(key=key, value=value):
                suite = ET.fromstring(original)
                suite.set(key, value)
                ET.ElementTree(suite).write(self.report, encoding="utf-8")
                with self.assertRaisesRegex(RuntimeError, "exactly one passing test"):
                    seed.verify_surefire_run(self.work)

    def test_report_cannot_hide_unsuccessful_test_case(self):
        original = self.report.read_text(encoding="utf-8")
        for tag in ("failure", "error", "skipped"):
            with self.subTest(tag=tag):
                suite = ET.fromstring(original)
                ET.SubElement(suite.find("testcase"), tag)
                ET.ElementTree(suite).write(self.report, encoding="utf-8")
                with self.assertRaisesRegex(RuntimeError, "test case did not pass"):
                    seed.verify_surefire_run(self.work)

    def test_missing_duplicate_or_unexpected_test_case_rejected(self):
        original = self.report.read_text(encoding="utf-8")
        for mutation in ("missing", "duplicate", "classname", "name"):
            with self.subTest(mutation=mutation):
                suite = ET.fromstring(original)
                case = suite.find("testcase")
                if mutation == "missing":
                    suite.remove(case)
                elif mutation == "duplicate":
                    ET.SubElement(suite, "testcase", case.attrib)
                else:
                    case.set(mutation, "unexpected")
                ET.ElementTree(suite).write(self.report, encoding="utf-8")
                with self.assertRaisesRegex(RuntimeError, "test case did not pass"):
                    seed.verify_surefire_run(self.work)


if __name__ == "__main__":
    unittest.main()
