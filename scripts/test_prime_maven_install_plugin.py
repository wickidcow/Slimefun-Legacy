"""Offline checks for the pinned Maven same-run dependency seed."""
from __future__ import annotations

import json
from pathlib import Path
import subprocess
import sys
import tempfile
import unittest
from unittest.mock import patch
import xml.etree.ElementTree as ET
import zipfile

from scripts import prime_maven_install_plugin as seed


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
                           seed.ADDON_COMPILER_PLUGIN, seed.ALCHIMIA_COMPILER_PLUGIN, seed.JAR_PLUGIN,
                           seed.ENFORCER_PLUGIN, seed.SHADE_PLUGIN, seed.JACOCO_PLUGIN,
                           seed.HOTBAR_SUREFIRE_PLUGIN, seed.FOXY_SUREFIRE_PLUGIN,
                           seed.CRYSTAMAE_ENFORCER_PLUGIN,
                           seed.HOTBAR_JAR_PLUGIN, seed.RELICS_COMPILER_PLUGIN, seed.CRYSTAMAE_COMPILER_PLUGIN,
                           seed.RELICS_SHADE_PLUGIN, seed.EXOTIC_EXEC_PLUGIN):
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
            "schema": 13, "goal": seed.MAVEN_INSTALL_GOAL, "resources_goal": seed.RESOURCES_GOAL,
            "compiler_goal": seed.COMPILER_GOAL, "addon_compiler_goal": seed.ADDON_COMPILER_GOAL,
            "alchimia_compiler_goal": seed.ALCHIMIA_COMPILER_GOAL,
            "crystamae_compiler_goal": seed.CRYSTAMAE_COMPILER_GOAL,
            "hotbar_jar_goal": seed.HOTBAR_JAR_GOAL,
            "relics_compiler_goal": seed.RELICS_COMPILER_GOAL,
            "relics_shade_goal": seed.RELICS_SHADE_GOAL,
            "exotic_exec_goal": seed.EXOTIC_EXEC_GOAL,
            "jar_goal": seed.JAR_GOAL, "antrun_goal": seed.ANTRUN_GOAL,
            "surefire_goal": seed.SUREFIRE_GOAL, "enforcer_goal": seed.ENFORCER_GOAL,
            "hotbar_surefire_goal": seed.HOTBAR_SUREFIRE_GOAL,
            "foxy_surefire_goal": seed.FOXY_SUREFIRE_GOAL,
            "crystamae_enforcer_goal": seed.CRYSTAMAE_ENFORCER_GOAL,
            "shade_goal": seed.SHADE_GOAL, "jacoco_agent_goal": seed.JACOCO_AGENT_GOAL,
            "jacoco_report_goal": seed.JACOCO_REPORT_GOAL, "test_dependency": seed.TEST_DEPENDENCY,
            "files": seed.inventory(self.repo)}), encoding="utf-8")

    def test_restore_missing_and_identical_bytes(self):
        seed.restore(self.seed, self.destination)
        seed.restore(self.seed, self.destination)
        self.assertEqual(self.jar.read_bytes(),
                         (self.destination / self.jar.relative_to(self.repo)).read_bytes())
        for coordinate in (seed.SUREFIRE_PLUGIN, seed.TEST_ARTIFACT,
                           seed.ADDON_COMPILER_PLUGIN, seed.ALCHIMIA_COMPILER_PLUGIN, seed.JAR_PLUGIN,
                           seed.ENFORCER_PLUGIN, seed.SHADE_PLUGIN, seed.JACOCO_PLUGIN,
                           seed.HOTBAR_SUREFIRE_PLUGIN, seed.FOXY_SUREFIRE_PLUGIN,
                           seed.CRYSTAMAE_ENFORCER_PLUGIN,
                           seed.HOTBAR_JAR_PLUGIN, seed.RELICS_COMPILER_PLUGIN, seed.CRYSTAMAE_COMPILER_PLUGIN,
                           seed.RELICS_SHADE_PLUGIN, seed.EXOTIC_EXEC_PLUGIN):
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

    def test_addon_plugins_require_both_pinned_jar_and_pom(self):
        self.assert_missing_pinned_artifact_rejected(seed.HOTBAR_SUREFIRE_PLUGIN, "HotbarPets Surefire plugin")
        self.assert_missing_pinned_artifact_rejected(seed.FOXY_SUREFIRE_PLUGIN, "FoxyMachines Surefire plugin")
        self.assert_missing_pinned_artifact_rejected(seed.CRYSTAMAE_ENFORCER_PLUGIN, "CrystamaeHistoria Enforcer plugin")
        self.assert_missing_pinned_artifact_rejected(seed.HOTBAR_JAR_PLUGIN, "HotbarPets JAR plugin")
        self.assert_missing_pinned_artifact_rejected(seed.RELICS_COMPILER_PLUGIN, "RelicsOfCthonia compiler plugin")
        self.assert_missing_pinned_artifact_rejected(seed.RELICS_SHADE_PLUGIN, "RelicsOfCthonia Shade plugin")
        self.assert_missing_pinned_artifact_rejected(seed.EXOTIC_EXEC_PLUGIN, "ExoticGarden Exec plugin")

    def test_missing_junit_dependency_rejected(self):
        self.assert_missing_pinned_artifact_rejected(seed.TEST_ARTIFACT, "JUnit test dependency not in seed")

    def test_missing_addon_compiler_plugin_rejected(self):
        self.assert_missing_pinned_artifact_rejected(seed.ADDON_COMPILER_PLUGIN, "addon compiler plugin not in seed")

    def test_missing_alchimia_compiler_plugin_rejected(self):
        self.assert_missing_pinned_artifact_rejected(seed.ALCHIMIA_COMPILER_PLUGIN,
                                                     "AlchimiaVitae compiler plugin not in seed")

    def test_missing_crystamae_compiler_plugin_rejected(self):
        self.assert_missing_pinned_artifact_rejected(seed.CRYSTAMAE_COMPILER_PLUGIN,
                                                     "CrystamaeHistoria compiler plugin not in seed")

    def test_missing_jar_plugin_rejected(self):
        self.assert_missing_pinned_artifact_rejected(seed.JAR_PLUGIN, "JAR plugin not in seed")

    def test_missing_enforcer_plugin_rejected(self):
        self.assert_missing_pinned_artifact_rejected(seed.ENFORCER_PLUGIN, "Enforcer plugin not in seed")

    def test_missing_shade_plugin_rejected(self):
        self.assert_missing_pinned_artifact_rejected(seed.SHADE_PLUGIN, "Shade plugin not in seed")

    def test_missing_jacoco_plugin_rejected(self):
        self.assert_missing_pinned_artifact_rejected(seed.JACOCO_PLUGIN, "JaCoCo plugin not in seed")

    def test_wrong_or_missing_jacoco_goal_rejected(self):
        manifest = self.seed / "manifest.json"
        for key in ("jacoco_agent_goal", "jacoco_report_goal"):
            for value in (None, "wrong-goal"):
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

    def test_old_seed_schema_rejected(self):
        manifest = self.seed / "manifest.json"
        for schema in (4, 5, 6, 7, 8, 9, 10, 11, 12):
            with self.subTest(schema=schema):
                self.write_manifest()
                data = json.loads(manifest.read_text())
                data["schema"] = schema
                if schema < 8:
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
                           ("alchimia_compiler_goal", seed.ADDON_COMPILER_GOAL), ("alchimia_compiler_goal", None),
                           ("crystamae_compiler_goal", seed.ADDON_COMPILER_GOAL), ("crystamae_compiler_goal", None),
                           ("jar_goal", "org.apache.maven.plugins:maven-jar-plugin:3.5.0:jar"),
                           ("hotbar_jar_goal", seed.JAR_GOAL), ("hotbar_jar_goal", None),
                           ("relics_compiler_goal", seed.ALCHIMIA_COMPILER_GOAL), ("relics_compiler_goal", None),
                           ("relics_shade_goal", seed.SHADE_GOAL), ("relics_shade_goal", None),
                           ("exotic_exec_goal", "org.codehaus.mojo:exec-maven-plugin:3.6.2:java"),
                           ("exotic_exec_goal", None), ("foxy_surefire_goal", None),
                           ("foxy_surefire_goal", seed.HOTBAR_SUREFIRE_GOAL), ("jar_goal", None)):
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
                           ("hotbar_surefire_goal", seed.SUREFIRE_GOAL), ("hotbar_surefire_goal", None),
                           ("crystamae_enforcer_goal", seed.ENFORCER_GOAL), ("crystamae_enforcer_goal", None),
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

    def test_exact_resolver_url_key_and_matching_sidecar_avoid_duplicate_transfer(self):
        import hashlib
        key = "central-8fac3ebd6edbaca3c794783fa38088af0aa128e7"
        self.assertEqual(key, seed.CENTRAL_RESOLVER_KEY)
        self.origin.write_text(f"# Resolver\n{self.jar.name}>{key}=\n{self.pom.name}>{key}=\n")
        for path in (self.jar, self.pom):
            path.with_name(path.name + ".sha1").write_text(
                hashlib.sha1(path.read_bytes(), usedforsecurity=False).hexdigest(), encoding="ascii")
        with patch.object(seed, "verify_central_bytes") as verify:
            entries = seed.build_seed(self.repo, self.root / "rebuilt")
        verify.assert_not_called()
        self.assertFalse(any(name.endswith(".sha1") for name in entries))
        origin = self.root / "rebuilt" / self.origin.relative_to(self.repo)
        self.assertEqual([self.jar.name + ">central=", self.pom.name + ">central="],
                         origin.read_text().splitlines())
        self.assertEqual(seed.digest(self.jar), entries[self.jar.relative_to(self.repo).as_posix()]["sha256"])
        # Only the isolated raw repository can carry a URL-keyed marker.
        with self.assertRaises(RuntimeError):
            seed.inventory(self.repo)

    def test_unrecognized_url_key_or_unverified_sidecar_requires_central_comparison(self):
        import hashlib
        key = seed.CENTRAL_RESOLVER_KEY
        marker = self.jar.name + ">" + key + "="
        checksum = self.jar.with_name(self.jar.name + ".sha1")
        valid = hashlib.sha1(self.jar.read_bytes(), usedforsecurity=False).hexdigest()
        for index, (line, data) in enumerate((
                (marker, None), (marker, "0" * 40), (marker, valid + " extra"),
                (marker.replace(key, "central-" + "0" * 40), valid),
                (marker.replace(key, key + "0"), valid), (marker.replace("central-", "mirror-"), valid),
                (marker + "\n" + self.jar.name + ">other=", valid),
                (marker + "\n" + self.jar.name + ">central=", valid),
                (self.jar.name + ">central=\n" + self.jar.name + ">other=", valid),
                ("other-" + marker, valid), (marker + "unexpected", valid))):
            with self.subTest(line=line, data=data):
                self.origin.write_text(f"{line}\n{self.pom.name}>central=\n")
                if data is not None:
                    checksum.write_text(data, encoding="ascii")
                rebuilt = self.root / f"rejected-{index}"
                with patch.object(seed, "verify_central_bytes", side_effect=RuntimeError("Central differs")) as verify:
                    with self.assertRaisesRegex(RuntimeError, "Central differs"):
                        seed.build_seed(self.repo, rebuilt)
                verify.assert_called_once_with(self.jar, self.jar.relative_to(self.repo))
                self.assertFalse((rebuilt / self.jar.relative_to(self.repo)).exists())

    def test_url_key_does_not_allow_symlink_checksum(self):
        self.origin.write_text(f"{self.jar.name}>{seed.CENTRAL_RESOLVER_KEY}=\n{self.pom.name}>central=\n")
        self.jar.with_name(self.jar.name + ".sha1").symlink_to(self.pom)
        with self.assertRaisesRegex(RuntimeError, "Symlink"):
            seed.build_seed(self.repo, self.root / "rejected")

    def test_url_key_preserves_coordinate_and_size_checks(self):
        import hashlib
        marker = [self.jar.name + ">" + seed.CENTRAL_RESOLVER_KEY + "="]
        self.jar.with_name(self.jar.name + ".sha1").write_text(
            hashlib.sha1(self.jar.read_bytes(), usedforsecurity=False).hexdigest(), encoding="ascii")
        with self.assertRaisesRegex(RuntimeError, "Unsafe Central dependency coordinate"):
            seed.has_url_keyed_central_origin(self.jar, Path("bad?name") / self.jar.name, marker)
        with patch.object(seed, "MAX_MEMBER_BYTES", 1), self.assertRaisesRegex(RuntimeError, "exceeds bound"):
            seed.has_url_keyed_central_origin(self.jar, self.jar.relative_to(self.repo), marker)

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


class AddonPluginProofTests(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.root = Path(temp.name)
        self.pom = self.root / "pom.xml"
        self.pom.write_text("<project/>", encoding="utf-8")
        source = self.root / "src/test/java/SurefireBootstrapTest.java"
        source.parent.mkdir(parents=True)
        source.write_text("class SurefireBootstrapTest {}", encoding="utf-8")
        self.command = ["mvn", "-B", "-C", "-f", str(self.pom),
                        "-Dmaven.repo.local=raw", seed.MAVEN_INSTALL_GOAL, "-Dfile=probe.jar"]

    def test_both_phases_rebuild_and_check_all_addon_plugin_outputs(self):
        calls = []
        def execute(command, *, cwd, env, log, max_attempts=5):
            self.assertEqual(str(cwd / "pom.xml"), command[command.index("-f") + 1])
            self.assertIn("-C", command)
            self.assertNotIn("-Dfile=probe.jar", command)
            offline = "-o" in command
            self.assertIn("-Dmaven.repo.local=" + ("validation" if offline else "raw"), command)
            rejected = "-Dslimefun.seed.proof=rejected" in command
            self.assertEqual(1 if offline or rejected else 5, max_attempts)
            calls.append((cwd, command[-1], offline))
            if command[-1] in (seed.HOTBAR_SUREFIRE_GOAL, seed.FOXY_SUREFIRE_GOAL):
                self.assertTrue((cwd / "src/test/java/SurefireBootstrapTest.java").is_file())
                self.assertIn("-DfailIfNoTests=true", command)
                self.assertEqual(seed.TEST_COMPILER_GOAL, command[-2])
                self.assertFalse((cwd / "target").exists())
                target = cwd / "target"
                (target / "test-classes").mkdir(parents=True)
                (target / "test-classes/SurefireBootstrapTest.class").write_bytes(b"\xca\xfe\xba\xbe")
                (target / "surefire-proof.txt").write_text("SFL Surefire seed proof\n", encoding="utf-8")
                (target / "surefire-reports").mkdir()
                (target / "surefire-reports/TEST-SurefireBootstrapTest.xml").write_text(
                    '<testsuite name="SurefireBootstrapTest" tests="1" failures="0" errors="0" skipped="0">'
                    '<testcase classname="SurefireBootstrapTest" name="runsPinnedProvider"/>'
                    '</testsuite>', encoding="utf-8")
                return 0
            self.assertEqual("org.apache.maven.plugins:maven-enforcer-plugin:3.5.0:enforce", command[-1])
            pom = (cwd / "pom.xml").read_text()
            self.assertIn("<version>3.5.0</version>", pom)
            self.assertIn("<requireProperty>", pom)
            log.write("Rule 0: org.apache.maven.enforcer.rules.property.RequireProperty ")
            if rejected:
                log.write(f"failed with message:\n{seed.ENFORCER_REJECTION}\nBUILD FAILURE\n")
                return 1
            self.assertIn("-Dslimefun.seed.proof=verified", command)
            log.write("passed\nBUILD SUCCESS\n")
            return 0

        offline = ["mvn", "-o", *self.command[1:]]
        offline[offline.index("-Dmaven.repo.local=raw")] = "-Dmaven.repo.local=validation"
        with patch.object(seed, "stream_maven_command", side_effect=execute):
            for command in (self.command, offline):
                seed.prove_addon_test_plugins(command, self.root, "<project></project>")
        self.assertEqual(6, len({row[0] for row in calls}))
        self.assertEqual([(goal, mode) for mode in (False, True) for goal in
                          (seed.HOTBAR_SUREFIRE_GOAL, seed.FOXY_SUREFIRE_GOAL,
                           seed.CRYSTAMAE_ENFORCER_GOAL, seed.CRYSTAMAE_ENFORCER_GOAL)],
                         [row[1:] for row in calls])

    def test_foxy_plugin_failure_cannot_be_mistaken_for_a_valid_seed(self):
        def failed_foxy(command, *, cwd, env, log, max_attempts=5):
            if command[-1] == seed.HOTBAR_SUREFIRE_GOAL:
                self.assertIn("-DfailIfNoTests=true", command)
                output = cwd / "target"
                (output / "test-classes").mkdir(parents=True)
                (output / "test-classes/SurefireBootstrapTest.class").write_bytes(b"\xca\xfe\xba\xbe")
                (output / "surefire-proof.txt").write_text("SFL Surefire seed proof\n", encoding="utf-8")
                (output / "surefire-reports").mkdir()
                (output / "surefire-reports/TEST-SurefireBootstrapTest.xml").write_text(
                    '<testsuite name="SurefireBootstrapTest" tests="1" failures="0" errors="0" skipped="0">'
                    '<testcase classname="SurefireBootstrapTest" name="runsPinnedProvider"/>'
                    '</testsuite>', encoding="utf-8")
                return 0
            self.assertEqual(seed.FOXY_SUREFIRE_GOAL, command[-1])
            return 1
        with patch.object(seed, "stream_maven_command", side_effect=failed_foxy):
            with self.assertRaisesRegex(RuntimeError, "FoxyMachines Surefire plugin failed"):
                seed.prove_addon_test_plugins(self.command, self.root, "<project></project>")

    def test_missing_outputs_and_failed_download_are_terminal(self):
        for code, reason in ((0, "not compiled"), (1, "HotbarPets Surefire")):
            with self.subTest(code=code), patch.object(seed, "stream_maven_command", return_value=code):
                command = self.command if code else ["mvn", "-o", *self.command[1:]]
                with self.assertRaisesRegex(RuntimeError, reason):
                    seed.prove_addon_test_plugins(command, self.root, "<project></project>")


class AddonCompilerProofTests(unittest.TestCase):
    JAVA_21 = b"\xca\xfe\xba\xbe\x00\x00\x00\x41"

    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.root = Path(temp.name)
        self.pom = self.root / "pom.xml"
        self.pom.write_text("<project/>", encoding="utf-8")
        self.command = ["mvn", "-B", "-C", "-f", str(self.pom),
                        "-Dmaven.repo.local=raw", seed.MAVEN_INSTALL_GOAL, "-Dfile=probe.jar"]

    def test_each_pin_uses_fresh_online_and_offline_outputs(self):
        calls = []

        def compile_java(command, *, cwd, env, log, max_attempts=5):
            self.assertFalse((cwd / "target").exists())
            self.assertEqual(str(cwd / "pom.xml"), command[command.index("-f") + 1])
            self.assertEqual(self.pom.read_bytes(), (cwd / "pom.xml").read_bytes())
            self.assertTrue((cwd / "src/main/java/AddonBootstrap.java").is_file())
            self.assertIn("-C", command)
            self.assertEqual("-Dmaven.compiler.release=21", command[-2])
            self.assertNotIn("-Dfile=probe.jar", command)
            calls.append((cwd, command[-1], "-o" in command, command[-3], max_attempts))
            classes = cwd / "target/classes"
            classes.mkdir(parents=True)
            (classes / "AddonBootstrap.class").write_bytes(self.JAVA_21)
            return 0

        offline = ["mvn", "-o", *self.command[1:]]
        offline[offline.index("-Dmaven.repo.local=raw")] = "-Dmaven.repo.local=validation"
        with patch.object(seed, "stream_maven_command", side_effect=compile_java):
            seed.prove_addon_compilers(self.command, self.root)
            seed.prove_addon_compilers(offline, self.root)
        self.assertEqual(6, len({call[0] for call in calls}))
        self.assertEqual([
            (f"org.apache.maven.plugins:maven-compiler-plugin:{version}:compile", mode,
             "-Dmaven.repo.local=" + repo, attempts)
            for mode, repo, attempts in ((False, "raw", 5), (True, "validation", 1))
            for version in ("3.15.0", "3.14.1", "3.13.0")
        ], [call[1:] for call in calls])

    def test_other_compiler_output_cannot_mask_missing_or_wrong_addon_bytecode(self):
        for goal in (seed.ALCHIMIA_COMPILER_GOAL, seed.CRYSTAMAE_COMPILER_GOAL):
            self.check_compiler_failure(goal)

    def check_compiler_failure(self, goal):
        for code, data in ((0, None), (0, self.JAVA_21[:-1] + b"\x40"), (1, self.JAVA_21)):
            with self.subTest(goal=goal, code=code, data=data), tempfile.TemporaryDirectory() as temp:
                project = Path(temp)
                pom = project / "pom.xml"
                pom.write_bytes(self.pom.read_bytes())

                def compile_java(command, *, cwd, env, log, **options):
                    selected = command[-1] == goal
                    classes = cwd / "target/classes"
                    classes.mkdir(parents=True)
                    if not selected or data is not None:
                        (classes / "AddonBootstrap.class").write_bytes(data if selected else self.JAVA_21)
                    return code if selected else 0

                with patch.object(seed, "stream_maven_command", side_effect=compile_java):
                    with self.assertRaisesRegex(RuntimeError, goal):
                        seed.prove_addon_compilers(["mvn", "-o", "-f", str(pom), seed.MAVEN_INSTALL_GOAL],
                                                   project)


class AddonPackageProofTests(unittest.TestCase):
    def check_build(self, fault=None):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        root = Path(temp.name)
        original_pom = ("<project><artifactId>bootstrap</artifactId><version>1</version></project>")
        calls = []

        def build(command, *, cwd, env, log, max_attempts=5):
            offline = "-o" in command
            self.assertNotIn(cwd, calls)
            calls.append(cwd)
            self.assertEqual(1 if offline else 5, max_attempts)
            self.assertIn("-C", command)
            self.assertNotIn(seed.MAVEN_INSTALL_GOAL, command)
            self.assertEqual(command[-5:], ["org.codehaus.mojo:exec-maven-plugin:3.6.2:exec",
                                            seed.RESOURCES_GOAL,
                                            "org.apache.maven.plugins:maven-compiler-plugin:3.14.0:compile",
                                            "org.apache.maven.plugins:maven-jar-plugin:3.5.0:jar",
                                            "org.apache.maven.plugins:maven-shade-plugin:3.6.0:shade"])
            self.assertIn("-Dmaven.compiler.release=21", command)
            self.assertIn("-Dmaven.repo.local=" + str(root / ("verified" if offline else "raw")), command)
            self.assertEqual(str(cwd / "pom.xml"), command[command.index("-f") + 1])
            pom = ET.parse(cwd / "pom.xml").getroot()
            plugins = {p.findtext("artifactId"): p for p in pom.findall("./build/plugins/plugin")}
            self.assertEqual("3.6.0", plugins["maven-shade-plugin"].findtext("version"))
            plugin = plugins["exec-maven-plugin"]
            self.assertEqual("3.6.2", plugin.findtext("version"))
            self.assertEqual("python3", plugin.findtext("configuration/executable"))
            arguments = [arg.text.replace("${project.basedir}", str(cwd))
                         for arg in plugin.findall("configuration/arguments/argument")]
            self.assertFalse((cwd / "target").exists())
            self.assertFalse((cwd / "src/main/java/Bootstrap.java").exists())
            if fault != "no-exec":
                subprocess.run([sys.executable, *arguments], cwd=cwd, check=True)
            if fault == "wrong-source":
                (cwd / "src/main/java/Bootstrap.java").write_text("class Other {}")
            classes = cwd / "target/classes"
            classes.mkdir(parents=True)
            major = 64 if fault == "wrong-version" else 65
            if fault != "no-class":
                (classes / "Bootstrap.class").write_bytes(bytes.fromhex("cafebabe0000") + major.to_bytes(2, "big"))
            return 1 if fault == "failed" else 0

        with patch.object(seed, "stream_maven_command", side_effect=build), \
                patch.object(seed, "verify_shade_run") as verify:
            for offline in (False, True):
                repo = root / ("verified" if offline else "raw")
                command = ["mvn", "-C", "-f", str(root / "pom.xml"),
                           "-Dmaven.repo.local=" + str(repo), seed.MAVEN_INSTALL_GOAL]
                if offline:
                    command.insert(1, "-o")
                seed.prove_addon_package(command, root, original_pom, repo)
                verify.assert_called_with(calls[-1], repo)
            self.assertEqual(2, verify.call_count)

    def test_exec_generates_fresh_source_on_each_invocation(self):
        self.check_build()

    def test_download_or_missing_or_invalid_outputs_rejected(self):
        for fault in ("failed", "no-exec", "wrong-source", "wrong-version", "no-class"):
            with self.subTest(fault=fault), self.assertRaises(RuntimeError):
                self.check_build(fault)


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
