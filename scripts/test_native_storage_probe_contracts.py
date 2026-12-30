"""Offline setup-contract tests. Fake JAR bytes and mocked javac are not runtime evidence."""
from __future__ import annotations

import importlib.util
from contextlib import redirect_stderr, redirect_stdout
import io
import json
from pathlib import Path
import subprocess
import tempfile
import unittest
from unittest.mock import Mock, patch
import zipfile

SOURCE = Path(__file__).resolve().parent / "runtime/r135_fluffy_networks/run_probe.py"
SPEC = importlib.util.spec_from_file_location("native_storage_probe", SOURCE)
assert SPEC is not None and SPEC.loader is not None
probe = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(probe)

ADD = "[03:45:52 INFO]: [R135FluffyNetworksProbe] R135_CHUNK_TICKET ADD true chunk=256,256\n"
REMOVE = "[03:45:52 INFO]: [R135FluffyNetworksProbe] R135_CHUNK_TICKET REMOVE true chunk=256,256\n"
PASS = "[03:45:52 INFO]: [R135FluffyNetworksProbe] R135_INTEGRATION_RESULT PASS\n"
DISABLED = "[03:45:54 INFO]: [R135FluffyNetworksProbe] R135_CHUNK_TICKET DISABLED_AFTER_RELEASE\n"
CLEANUP = "[03:45:54 INFO]: [R135FluffyNetworksProbe] R135_CHUNK_TICKET CLEANUP true chunk=256,256\n"
COMPLETE = ADD + REMOVE + PASS
RESULT = "PASS\nall native conservation cases passed\n"

# Exact shutdown excerpt from PR #692 Paper 273 native-r135.console.log:
# SHA-256 debaeb3d831dd6e8d97d7a303cf6fc650d21604f379c2627c697211f94d6231e.
# The original probe reported PASS before these lines and exited normally.
POI_SHUTDOWN_FAILURE = (
    "[03:45:54 ERROR]: [ca.spottedleaf.moonrise.common.util.TickThread] "
    "Thread failed main thread check: Accessing poi chunk off-main, context=thread=Paper Common Worker #0, "
    "world=minecraft:overworld, chunk_pos=[256, 253]\n"
    "java.lang.Throwable\n"
    "\tat ca.spottedleaf.moonrise.common.util.TickThread.ensureTickThread(TickThread.java:64) "
    "~[paper-26.3.jar:26.3-273-f9a9898]\n"
    "[03:45:54 ERROR]: Error executing task on Server\n"
    "java.lang.IllegalStateException: Thread failed main thread check: Accessing poi chunk off-main, "
    "context=thread=Paper Common Worker #0, world=minecraft:overworld, chunk_pos=[256, 253]\n"
    "\tat ca.spottedleaf.moonrise.common.util.TickThread.ensureTickThread(TickThread.java:65) "
    "~[paper-26.3.jar:26.3-273-f9a9898]\n"
)


class NativeStorageProbeContracts(unittest.TestCase):
    def setUp(self):
        self.temporary = tempfile.TemporaryDirectory()
        self.addCleanup(self.temporary.cleanup)
        self.root = Path(self.temporary.name).resolve()
        (self.root / "gradle.properties").write_text("projectVersion=4.1.75\n", encoding="utf-8")
        self.work = self.root / "build/full-stack-26.3"
        self.plugins = self.work / "plugins"
        self.plugins.mkdir(parents=True)
        for name, data in {
            "smoke-result.txt": "runtime smoke: PASS\n",
            "server.jar": "synthetic server bytes",
            "eula.txt": "eula=true\n",
            "server.properties": "online-mode=false\nserver-ip=127.0.0.1\n",
        }.items():
            (self.work / name).write_text(data, encoding="utf-8")
        (self.plugins / "Slimefun-Legacy-full-stack.jar").write_bytes(b"synthetic core")
        self.java = self.root / "jdk/bin/java"
        self.java.parent.mkdir(parents=True)
        self.java.write_text("not executable", encoding="utf-8")
        self.java.with_name("javac").write_text("not executable", encoding="utf-8")
        self.sources = self.root / "synthetic-probe-source"
        self.sources.mkdir()
        (self.sources / "plugin.yml").write_text("name: SyntheticContractOnly\n", encoding="utf-8")
        self.bundle = self.root / "bundle.zip"
        self.manifest = {"bundle_revision": 139, "addons": []}
        self.populate(139)
        self.addCleanup(patch.stopall)
        patch.object(probe.Path, "cwd", return_value=self.root).start()
        patch.object(probe, "HERE", self.sources).start()
        self.compile = patch.object(
            probe.subprocess, "run",
            return_value=subprocess.CompletedProcess([], 0, "", ""),
        ).start()
        self.launch = patch.object(
            probe.subprocess, "Popen", side_effect=AssertionError("No server may run in offline contract tests")
        ).start()

    def test_curios_fixture_enables_root_only_and_restores_exact_bytes(self):
        config = self.plugins / "Slimefun/configSFLAddons.yml"
        config.parent.mkdir()
        before = b"# preserved\r\nenabled: false\r\nresource-pack:\r\n  enabled: false\r\n"
        config.write_bytes(before)
        with probe.enabled_curios_fixture(self.work):
            self.assertEqual(before.replace(b"enabled: false", b"enabled: true", 1), config.read_bytes())
        self.assertEqual(before, config.read_bytes())
        with self.assertRaisesRegex(RuntimeError, "simulated boot failure"):
            with probe.enabled_curios_fixture(self.work):
                raise RuntimeError("simulated boot failure")
        self.assertEqual(before, config.read_bytes())

    def test_curios_fixture_rejects_missing_ambiguous_and_external_config(self):
        config = self.plugins / "Slimefun/configSFLAddons.yml"
        config.parent.mkdir()
        with self.assertRaisesRegex(RuntimeError, "regular local"):
            with probe.enabled_curios_fixture(self.work):
                self.fail("Missing config accepted")
        for before in (b"resource-pack:\n  enabled: false\n", b"enabled: false\nenabled: true\n"):
            config.write_bytes(before)
            with self.assertRaisesRegex(RuntimeError, "exactly one"):
                with probe.enabled_curios_fixture(self.work):
                    self.fail("Ambiguous config accepted")
            self.assertEqual(before, config.read_bytes())
        config.unlink()
        external = self.root / "external.yml"
        external.write_bytes(b"enabled: false\n")
        config.symlink_to(external)
        with self.assertRaisesRegex(RuntimeError, "regular local"):
            with probe.enabled_curios_fixture(self.work):
                self.fail("External config accepted")
        self.assertEqual(b"enabled: false\n", external.read_bytes())

    def populate(self, revision):
        self.manifest["bundle_revision"] = revision
        expected = dict(probe.EXPECTED_VERSIONS)
        if revision in (153, 154, 155, 156, 157, 158, 159, 160, 161, 162, 163, 164, 165, 166, 167, 168, 169, 170, 171, 172, 173, 174, 175, 176, 177, 178, 179):
            expected["wickidcow/SF_FluffyMachines"] = (
                probe.FLUFFY_R174 if revision in (174, 175, 176, 177, 178, 179)
                else probe.FLUFFY_R159 if revision in (159, 160, 161, 162, 163, 164, 165, 166, 167, 168, 169, 170, 171, 172, 173)
                else probe.FLUFFY_R158 if revision == 158
                else probe.FLUFFY_R157 if revision == 157
                else probe.FLUFFY_R156 if revision == 156
                else probe.FLUFFY_R154 if revision in (154, 155)
                else probe.FLUFFY_R153)
        expected["wickidcow/SF_NetworksExp"] = (
            ("SF_Networks1.0.54.jar", "c24064cbeafe4f112c7d46bf3de5617fa151d88d")
            if revision == 135 else
            ("SF_Networks1.0.57.jar", "f5486918ab7e115298b453dc23e26a2225aedaba")
            if revision == 139 else
            ("SF_Networks1.0.58.jar", "4ebecea309e89cc60fc4f6d932505312b5468ed1")
            if revision == 140 else
            ("SF_Networks1.0.59.jar", "560d590095206a8159d82c70e7cabe6d16aaa0d8")
            if revision in (141, 142) else
            ("SF_Networks1.0.63.jar", "ea5777ce58c45c3c3cd4789bd155164ccbb5336b")
            if revision == 153 else
            ("SF_Networks1.0.68.jar", "9757e25a9e7f63588c7d94813dd02323bf3054d9")
            if revision in (158, 159) else
            ("SF_Networks1.0.70.jar", "5f1823ef3bfdf48dd7138fc8dff76f68d3062c51")
            if revision == 160 else
            probe.network_release(revision) if revision in (162, 163, 164, 165, 166, 167, 168, 169, 170, 171, 172, 173, 174, 175, 176, 177, 178, 179) else
            ("SF_Networks1.0.71.jar", probe.network_release(161)[1])
            if revision == 161 else
            ("SF_Networks1.0.66.jar", "97453ab06f9ff86baf180498406500e172c9facb")
            if revision == 157 else
            ("SF_Networks1.0.65.jar", "8853a85c99acdb22c8d05d93f010272889922c9d")
            if revision == 156 else
            ("SF_Networks1.0.64.jar", "1d46a1afd04ceae7f04c7e0849397350ce273ec5")
            if revision in (154, 155) else
            ("SF_Networks1.0.62.jar", "79e4c0116cc4b4683c668a4920e67692f925b83f")
            if revision == 152 else
            ("SF_Networks1.0.62.jar", "288640e6dbf907a6ba238d98af206aab2d56f92b")
            if revision == 151 else
            ("SF_Networks1.0.61.jar", "9bf9f48b49dbedbf9e617ca840d9ccd57cf0c717")
            if revision in (149, 150) else
            ("SF_Networks1.0.60.jar", "d41d362c8b71073dca41abc24f6ef6a5a8688fff")
            if revision in (143, 144, 145, 146, 147, 148) else
            ("SF_Networks1.0.55.jar", "bcdef34d362dc74aa1aab23c8961a629daa79950")
        )
        rows = []
        for repository, (filename, commit) in expected.items():
            binary = self.plugins / filename
            binary.write_bytes(("synthetic JAR: " + repository).encode("utf-8"))
            rows.append({"repository": repository, "jar": filename,
                         "commit": commit, "sha256": probe.sha256(binary)})
        self.manifest["addons"] = rows

    def prepare(self, work=None):
        with zipfile.ZipFile(self.bundle, "w") as archive:
            archive.writestr("SF_ADDON_MANIFEST.json", json.dumps(self.manifest))
        return probe.prepare(work or self.work, self.bundle, self.java)

    def reject(self, message):
        with self.assertRaisesRegex(RuntimeError, message):
            self.prepare()
        self.compile.assert_not_called()
        self.launch.assert_not_called()

    def test_r139_reaches_native_setup_with_exact_networks_pin(self):
        evidence = self.prepare()
        self.assertEqual(evidence["bundle_revision"], 139)
        self.assertEqual(evidence["status"], "STARTED")
        self.assertNotIn("result", evidence)  # Setup success must not claim a native PASS.
        networks = evidence["tested_addons"]["wickidcow/SF_NetworksExp"]
        self.assertEqual(networks["commit"], "f5486918ab7e115298b453dc23e26a2225aedaba")
        self.assertEqual(networks["jar"], "SF_Networks1.0.57.jar")
        self.compile.assert_called_once()
        self.launch.assert_not_called()

    def test_r135_is_still_supported(self):
        self.populate(135)
        evidence = self.prepare()
        self.assertEqual(evidence["tested_addons"]["wickidcow/SF_NetworksExp"]["jar"], "SF_Networks1.0.54.jar")

    def test_r136_is_still_supported(self):
        self.populate(136)
        self.assertEqual(self.prepare()["bundle_revision"], 136)

    def test_r137_is_still_supported(self):
        self.populate(137)
        self.assertEqual(self.prepare()["bundle_revision"], 137)

    def test_r138_is_still_supported(self):
        self.populate(138)
        self.assertEqual(self.prepare()["bundle_revision"], 138)

    def test_r140_is_supported_with_networks_1_0_58(self):
        self.populate(140)
        evidence = self.prepare()
        self.assertEqual(evidence["bundle_revision"], 140)
        networks = evidence["tested_addons"]["wickidcow/SF_NetworksExp"]
        self.assertEqual(networks["jar"], "SF_Networks1.0.58.jar")
        self.assertEqual(networks["commit"], "4ebecea309e89cc60fc4f6d932505312b5468ed1")

    def test_r154_requires_new_source_pins_without_rewriting_history(self):
        (self.root / "gradle.properties").write_text("projectVersion=4.1.80\n", encoding="utf-8")
        self.populate(154)
        evidence = self.prepare()
        self.assertEqual(evidence["bundle_revision"], 154)
        self.assertEqual(evidence["expected_core_version"], "4.1.80")
        self.assertEqual(evidence["tested_addons"]["wickidcow/SF_FluffyMachines"]["commit"],
                         probe.FLUFFY_R154[1])
        self.assertEqual(evidence["tested_addons"]["wickidcow/SF_NetworksExp"]["commit"],
                         probe.NETWORK_VERSIONS[154][1])
        self.compile.reset_mock()
        self.manifest["addons"][0]["commit"] = probe.FLUFFY_R153[1]
        self.reject("addon source mismatch")

    def test_r155_retains_native_storage_pair(self):
        (self.root / "gradle.properties").write_text("projectVersion=4.1.80\n", encoding="utf-8")
        self.populate(155)
        evidence = self.prepare()
        self.assertEqual(evidence["bundle_revision"], 155)
        self.assertEqual(evidence["tested_addons"]["wickidcow/SF_FluffyMachines"]["commit"], probe.FLUFFY_R154[1])
        self.assertEqual(evidence["tested_addons"]["wickidcow/SF_NetworksExp"]["commit"], probe.NETWORK_VERSIONS[155][1])

    def test_r156_requires_latest_official_storage_sources_without_claiming_native_pass(self):
        (self.root / "gradle.properties").write_text("projectVersion=4.1.81\n", encoding="utf-8")
        self.populate(156)
        evidence = self.prepare()
        self.assertEqual(evidence["bundle_revision"], 156)
        self.assertEqual(evidence["status"], "STARTED")
        self.assertNotIn("result", evidence)
        self.assertEqual(evidence["expected_core_version"], "4.1.81")
        self.assertEqual(evidence["tested_addons"]["wickidcow/SF_FluffyMachines"]["jar"],
                         "SF_FluffyMachines26.2.23.jar")
        self.assertEqual(evidence["tested_addons"]["wickidcow/SF_FluffyMachines"]["commit"],
                         "6ab739439c083bcaf8e7514d51c9b9b431fca31a")
        self.assertEqual(evidence["tested_addons"]["wickidcow/SF_NetworksExp"]["jar"],
                         "SF_Networks1.0.65.jar")
        self.assertEqual(evidence["tested_addons"]["wickidcow/SF_NetworksExp"]["commit"],
                         "8853a85c99acdb22c8d05d93f010272889922c9d")
        self.assertEqual(evidence["tested_addons"]["wickidcow/SF_FluffyMachines"]["commit"], probe.FLUFFY_R156[1])
        self.assertEqual(evidence["tested_addons"]["wickidcow/SF_NetworksExp"]["commit"], probe.NETWORK_VERSIONS[156][1])
        self.compile.reset_mock()
        self.manifest["addons"][1]["commit"] = probe.NETWORK_VERSIONS[153][1]
        self.reject("addon source mismatch")
        self.populate(156)
        self.compile.reset_mock()
        self.manifest["addons"][0]["commit"] = probe.FLUFFY_R154[1]
        self.reject("addon source mismatch")
        self.populate(156)
        self.compile.reset_mock()
        self.manifest["addons"][0]["jar"] = probe.FLUFFY_R154[0]
        self.reject("addon source mismatch")

    def test_r156_rejects_superseded_fluffy_26_2_20_and_exact_jar_name(self):
        self.populate(156)
        old = ("SF_FluffyMachines26.2.20.jar",
               "c2646d6ba232e71ce8c4639e414b78a4529790c1")
        self.manifest["addons"][0]["commit"] = old[1]
        self.reject("addon source mismatch")
        self.manifest["addons"][0]["commit"] = probe.FLUFFY_R156[1]
        self.manifest["addons"][0]["jar"] = old[0]
        self.reject("addon source mismatch")

    def test_r156_refuses_published_v81_storage_source_reuse(self):
        self.populate(156)
        # A published v4.1.81 addon is not a replacement for the newer
        # source-pinned v4.1.82 draft pair, even when the plugin can enable.
        self.manifest["addons"][0]["commit"] = "365c30bdd9fedd0bb9989c13829341c501150a5a"
        self.reject("addon source mismatch")
        self.populate(156)
        self.compile.reset_mock()
        self.manifest["addons"][1]["commit"] = "1d46a1afd04ceae7f04c7e0849397350ce273ec5"
        self.reject("addon source mismatch")
        self.populate(156)
        self.compile.reset_mock()
        self.manifest["addons"][0]["jar"] = "SF_FluffyMachines26.2.21.jar"
        self.reject("addon source mismatch")
        self.populate(156)
        self.compile.reset_mock()
        self.manifest["addons"][1]["jar"] = "SF_Networks1.0.64.jar"
        self.reject("addon source mismatch")

    def test_r157_requires_verified_current_fluffy_networks_source(self):
        self.populate(157)
        evidence = self.prepare()
        self.assertEqual(evidence["bundle_revision"], 157)
        self.assertEqual(evidence["status"], "STARTED")
        self.assertNotIn("result", evidence)
        self.assertEqual(evidence["tested_addons"]["wickidcow/SF_FluffyMachines"]["jar"],
                         "SF_FluffyMachines26.2.24.jar")
        self.assertEqual(evidence["tested_addons"]["wickidcow/SF_FluffyMachines"]["commit"],
                         probe.FLUFFY_R157[1])
        self.assertEqual(evidence["tested_addons"]["wickidcow/SF_NetworksExp"]["jar"],
                         "SF_Networks1.0.66.jar")
        self.assertEqual(evidence["tested_addons"]["wickidcow/SF_NetworksExp"]["commit"],
                         probe.NETWORK_VERSIONS[157][1])
        self.compile.reset_mock()
        self.manifest["addons"][0]["commit"] = probe.FLUFFY_R156[1]
        self.reject("addon source mismatch")
        self.populate(157)
        self.compile.reset_mock()
        self.manifest["addons"][1]["commit"] = probe.NETWORK_VERSIONS[156][1]
        self.reject("addon source mismatch")
        self.populate(157)
        self.compile.reset_mock()
        self.manifest["addons"][1]["jar"] = probe.NETWORK_VERSIONS[156][0]
        self.reject("addon source mismatch")

    def test_r158_requires_current_fluffy_networks_and_rejects_v82_sources(self):
        self.populate(158)
        evidence = self.prepare()
        self.assertEqual("STARTED", evidence["status"])
        self.assertEqual("SF_FluffyMachines26.2.25.jar", evidence["tested_addons"]["wickidcow/SF_FluffyMachines"]["jar"])
        self.assertEqual("SF_Networks1.0.68.jar", evidence["tested_addons"]["wickidcow/SF_NetworksExp"]["jar"])
        self.compile.reset_mock()
        self.manifest["addons"][0]["commit"] = probe.FLUFFY_R157[1]
        self.reject("addon source mismatch")
        self.populate(158)
        self.compile.reset_mock()
        self.manifest["addons"][1]["commit"] = probe.NETWORK_VERSIONS[157][1]
        self.reject("addon source mismatch")

    def test_unknown_revision_is_rejected_instead_of_skipped(self):
        self.manifest["bundle_revision"] = 180
        self.reject("requires r135, r136, r137, r138, r139, r140, r141, r142, r143, r144, r145, r146, r147, r148, r149, r150, r151, r152 or r153 or r154 or r155 or r156 or r157 or r158 or r159 or r160 or r161 or r162 or r163 or r164 or r165 or r166 or r167 or r168 or r169 or r170 or r171 or r172 or r173 or r174 or r175 or r176 or r177 or r178 or r179")

    def test_non_integer_revisions_are_rejected(self):
        for value in (179.0, "179", 178.0, "178", 177.0, "177", 176.0, "176", 175.0, "175", 174.0, "174", 173.0, "173", 172.0, "172", 171.0, "171", 170.0, "170", 169.0, "169", 168.0, "168", 167.0, "167", 166.0, "166", 165.0, "165", 141.0, "141", 142.0, "142", 143.0, "143", 144.0, "144", 145.0, "145", 146.0, "146", 147.0, "147", 148.0, "148", 149.0, "149", 150.0, "150", 151.0, "151", 152.0, "152", 153.0, "153", 154.0, "154", 155.0, "155", 156.0, "156", 158.0, "158", 159.0, "159", 160.0, "160", 161.0, "161", 162.0, "162", 163.0, "163", 164.0, "164", True, None):
            with self.subTest(value=value):
                self.manifest["bundle_revision"] = value
                self.reject("requires r135, r136, r137, r138, r139, r140, r141, r142, r143, r144, r145, r146, r147, r148, r149, r150, r151, r152 or r153 or r154 or r155 or r156 or r157 or r158 or r159 or r160 or r161 or r162 or r163 or r164 or r165 or r166 or r167 or r168 or r169 or r170 or r171 or r172 or r173 or r174 or r175 or r176 or r177 or r178 or r179")

    def test_r141_requires_networks_1_0_59_and_its_exact_source(self):
        self.populate(141)
        evidence = self.prepare()
        self.assertEqual(evidence["bundle_revision"], 141)
        networks = evidence["tested_addons"]["wickidcow/SF_NetworksExp"]
        self.assertEqual(networks["jar"], "SF_Networks1.0.59.jar")
        self.assertEqual(networks["commit"], probe.NETWORK_VERSIONS[141][1])
        self.compile.reset_mock()
        self.manifest["addons"][1]["commit"] = probe.NETWORK_VERSIONS[140][1]
        self.reject("addon source mismatch")

    def test_wrong_networks_pin_is_rejected(self):
        self.manifest["addons"][1]["commit"] = "0" * 40
        self.reject("addon source mismatch")

    def test_r142_requires_retained_networks_1_0_59_and_exact_source(self):
        (self.root / "gradle.properties").write_text("projectVersion=4.1.76\n", encoding="utf-8")
        self.populate(142)
        evidence = self.prepare()
        self.assertEqual(evidence["bundle_revision"], 142)
        self.assertEqual(evidence["expected_core_version"], "4.1.76")
        networks = evidence["tested_addons"]["wickidcow/SF_NetworksExp"]
        self.assertEqual(networks["jar"], "SF_Networks1.0.59.jar")
        self.assertEqual(networks["commit"], "560d590095206a8159d82c70e7cabe6d16aaa0d8")
        self.compile.reset_mock()
        self.manifest["addons"][1]["commit"] = probe.NETWORK_VERSIONS[140][1]
        self.reject("addon source mismatch")

    def assert_final_networks_source_for_revision(self, revision):
        (self.root / "gradle.properties").write_text("projectVersion=4.1.76\n", encoding="utf-8")
        self.populate(revision)
        evidence = self.prepare()
        self.assertEqual(evidence["bundle_revision"], revision)
        self.assertEqual(evidence["expected_core_version"], "4.1.76")
        networks = evidence["tested_addons"]["wickidcow/SF_NetworksExp"]
        self.assertEqual(networks["jar"], "SF_Networks1.0.60.jar")
        self.assertEqual(networks["commit"], "d41d362c8b71073dca41abc24f6ef6a5a8688fff")
        self.assertNotIn("result", evidence)
        self.compile.reset_mock()
        self.manifest["addons"][1]["commit"] = probe.NETWORK_VERSIONS[142][1]
        self.reject("addon source mismatch")

    def test_r143_requires_final_networks_1_0_60_and_exact_release_source(self):
        self.assert_final_networks_source_for_revision(143)

    def test_r144_requires_unchanged_networks_1_0_60_and_exact_release_source(self):
        self.assert_final_networks_source_for_revision(144)

    def test_r145_requires_unchanged_networks_1_0_60_and_exact_release_source(self):
        self.assert_final_networks_source_for_revision(145)

    def test_r146_requires_unchanged_networks_1_0_60_and_exact_release_source(self):
        self.assert_final_networks_source_for_revision(146)

    def test_r147_requires_unchanged_networks_1_0_60_and_exact_release_source(self):
        self.assert_final_networks_source_for_revision(147)

    def test_r148_requires_unchanged_networks_1_0_60_and_exact_release_source(self):
        self.assert_final_networks_source_for_revision(148)

    def test_r149_requires_new_networks_1_0_61_and_exact_release_source(self):
        (self.root / "gradle.properties").write_text("projectVersion=4.1.76\n", encoding="utf-8")
        self.populate(149)
        evidence = self.prepare()
        self.assertEqual(evidence["bundle_revision"], 149)
        self.assertEqual(evidence["expected_core_version"], "4.1.76")
        networks = evidence["tested_addons"]["wickidcow/SF_NetworksExp"]
        self.assertEqual(networks["jar"], "SF_Networks1.0.61.jar")
        self.assertEqual(networks["commit"], "9bf9f48b49dbedbf9e617ca840d9ccd57cf0c717")
        self.assertNotIn("result", evidence)
        self.compile.reset_mock()
        self.manifest["addons"][1]["commit"] = probe.NETWORK_VERSIONS[148][1]
        self.reject("addon source mismatch")

    def test_r150_retains_published_networks_1_0_61_exact_source(self):
        (self.root / "gradle.properties").write_text("projectVersion=4.1.77\n", encoding="utf-8")
        self.populate(150)
        evidence = self.prepare()
        self.assertEqual(evidence["bundle_revision"], 150)
        self.assertEqual(evidence["expected_core_version"], "4.1.77")
        networks = evidence["tested_addons"]["wickidcow/SF_NetworksExp"]
        self.assertEqual(networks["jar"], "SF_Networks1.0.61.jar")
        self.assertEqual(networks["commit"], "9bf9f48b49dbedbf9e617ca840d9ccd57cf0c717")
        self.assertNotIn("result", evidence)
        self.compile.reset_mock()
        self.manifest["addons"][1]["commit"] = probe.NETWORK_VERSIONS[148][1]
        self.reject("addon source mismatch")

    def test_r151_networks_1_0_62_and_exact_source_before_native_setup(self):
        (self.root / "gradle.properties").write_text("projectVersion=4.1.78\n", encoding="utf-8")
        self.populate(151)
        evidence = self.prepare()
        self.assertEqual(evidence["bundle_revision"], 151)
        self.assertEqual(evidence["expected_core_version"], "4.1.78")
        networks = evidence["tested_addons"]["wickidcow/SF_NetworksExp"]
        self.assertEqual(networks["jar"], "SF_Networks1.0.62.jar")
        self.assertEqual(networks["commit"], probe.NETWORK_VERSIONS[151][1])
        self.assertNotIn("result", evidence)
        self.compile.reset_mock()
        self.manifest["addons"][1]["commit"] = probe.NETWORK_VERSIONS[150][1]
        self.reject("addon source mismatch")

    def test_r152_networks_1_0_62_requires_final_merged_source(self):
        (self.root / "gradle.properties").write_text("projectVersion=4.1.78\n", encoding="utf-8")
        self.populate(152)
        evidence = self.prepare()
        self.assertEqual(evidence["bundle_revision"], 152)
        self.assertEqual(evidence["expected_core_version"], "4.1.78")
        networks = evidence["tested_addons"]["wickidcow/SF_NetworksExp"]
        self.assertEqual(networks["jar"], "SF_Networks1.0.62.jar")
        self.assertEqual(networks["commit"], probe.NETWORK_VERSIONS[152][1])
        self.assertNotIn("result", evidence)
        self.compile.reset_mock()
        self.manifest["addons"][1]["commit"] = probe.NETWORK_VERSIONS[151][1]
        self.reject("addon source mismatch")

    def test_r153_requires_published_networks_1_0_63_source(self):
        (self.root / "gradle.properties").write_text("projectVersion=4.1.78\n", encoding="utf-8")
        self.populate(153)
        evidence = self.prepare()
        self.assertEqual(evidence["bundle_revision"], 153)
        self.assertEqual(evidence["expected_core_version"], "4.1.78")
        networks = evidence["tested_addons"]["wickidcow/SF_NetworksExp"]
        self.assertEqual(networks["jar"], "SF_Networks1.0.63.jar")
        self.assertEqual(networks["commit"], "ea5777ce58c45c3c3cd4789bd155164ccbb5336b")
        self.assertNotIn("result", evidence)
        self.compile.reset_mock()
        self.manifest["addons"][1]["commit"] = probe.NETWORK_VERSIONS[152][1]
        self.reject("addon source mismatch")
        self.manifest["addons"][1]["commit"] = probe.NETWORK_VERSIONS[153][1]
        self.manifest["addons"][1]["jar"] = probe.NETWORK_VERSIONS[152][0]
        self.reject("addon source mismatch")

    def test_r153_requires_new_merged_fluffy_source_and_keeps_old_history(self):
        self.populate(153)
        evidence = self.prepare()
        fluffy = evidence["tested_addons"]["wickidcow/SF_FluffyMachines"]
        self.assertEqual("SF_FluffyMachines26.2.16.jar", fluffy["jar"])
        self.assertEqual(probe.FLUFFY_R153[1], fluffy["commit"])
        self.compile.reset_mock()
        # Even with the same numeric JAR version, the older source bytes
        # must not be silently substituted for the coordinated new r153.
        self.manifest["addons"][0]["commit"] = probe.EXPECTED_VERSIONS[
            "wickidcow/SF_FluffyMachines"][1]
        self.reject("addon source mismatch")

    def test_r152_preserves_historical_fluffy_source_identity(self):
        # A separate disposable setup avoids reusing the native test plugin
        # generated by the r153 probe and proves old fixture compatibility.
        self.populate(152)
        evidence = self.prepare()
        self.assertEqual(
            probe.EXPECTED_VERSIONS["wickidcow/SF_FluffyMachines"][1],
            evidence["tested_addons"]["wickidcow/SF_FluffyMachines"]["commit"])

    def test_wrong_fluffy_pin_is_rejected(self):
        self.manifest["addons"][0]["commit"] = "0" * 40
        self.reject("addon source mismatch")

    def test_wrong_jar_name_is_rejected(self):
        self.manifest["addons"][1]["jar"] = "SF_Networks1.0.54.jar"
        self.reject("addon source mismatch")

    def test_missing_required_addon_is_rejected(self):
        self.manifest["addons"].pop()
        self.reject("addon source mismatch")

    def test_altered_jar_bytes_are_rejected(self):
        (self.plugins / self.manifest["addons"][1]["jar"]).write_bytes(b"changed")
        self.reject("digest mismatch")

    def test_missing_jar_is_rejected(self):
        (self.plugins / self.manifest["addons"][1]["jar"]).unlink()
        self.reject("digest mismatch")

    def test_missing_digest_is_rejected(self):
        del self.manifest["addons"][1]["sha256"]
        self.reject("digest mismatch")

    def test_failed_double_boot_is_rejected(self):
        (self.work / "smoke-result.txt").write_text("runtime smoke: FAIL\n", encoding="utf-8")
        self.reject("baseline did not pass")

    def test_production_style_path_is_rejected(self):
        with self.assertRaisesRegex(RuntimeError, "outside a disposable"):
            self.prepare(self.root / "production-server")
        self.compile.assert_not_called()

    def test_stale_probe_jar_is_rejected(self):
        (self.plugins / "R135FluffyNetworksProbe.jar").write_bytes(b"stale")
        self.reject("overwrite a prior")

    def test_compile_failure_is_not_a_success_or_skip(self):
        self.compile.return_value = subprocess.CompletedProcess([], 1, "", "synthetic compile failure")
        with self.assertRaisesRegex(RuntimeError, "did not compile"):
            self.prepare()
        self.assertFalse((self.plugins / "R135FluffyNetworksProbe.jar").exists())
        self.launch.assert_not_called()


    def test_core_version_is_taken_from_the_checkout(self):
        evidence = self.prepare()
        self.assertEqual("4.1.75", evidence["source_core_version"])
        self.assertEqual("4.1.75", evidence["expected_core_version"])
        self.assertNotIn("result", evidence)

    def test_previous_core_version_can_be_explicitly_tested(self):
        (self.root / "gradle.properties").write_text("projectVersion=4.1.74\n", encoding="utf-8")
        evidence = self.prepare()
        self.assertEqual("4.1.74", evidence["source_core_version"])
        self.assertEqual("4.1.74", evidence["expected_core_version"])

    def test_explicit_runtime_core_version_can_differ_from_source(self):
        with zipfile.ZipFile(self.bundle, "w") as archive:
            archive.writestr("SF_ADDON_MANIFEST.json", json.dumps(self.manifest))
        evidence = probe.prepare(self.work, self.bundle, self.java, "4.1.74")
        self.assertEqual("4.1.75", evidence["source_core_version"])
        self.assertEqual("4.1.74", evidence["expected_core_version"])
        self.assertNotIn("result", evidence)

    def test_invalid_explicit_runtime_core_version_is_refused_before_compilation(self):
        with zipfile.ZipFile(self.bundle, "w") as archive:
            archive.writestr("SF_ADDON_MANIFEST.json", json.dumps(self.manifest))
        for value in ("", "4.1", "4.1.74-SNAPSHOT", "4.1.74 -Devil=true"):
            with self.subTest(value=value):
                self.compile.reset_mock()
                with self.assertRaisesRegex(RuntimeError, "valid expected runtime core version"):
                    probe.prepare(self.work, self.bundle, self.java, value)
                self.compile.assert_not_called()

    def test_missing_core_version_is_refused_before_compilation(self):
        (self.root / "gradle.properties").write_text("unrelated=value\n", encoding="utf-8")
        self.reject("one valid projectVersion")

    def test_duplicate_core_versions_are_refused(self):
        (self.root / "gradle.properties").write_text(
            "projectVersion=4.1.75\nprojectVersion=4.1.75\n", encoding="utf-8")
        self.reject("one valid projectVersion")

    def test_invalid_core_version_is_refused_before_compilation(self):
        for value in ("", "4.1", "4.1.75-SNAPSHOT", "4.1.75 -Devil=true", "4.1.75\\"):
            with self.subTest(value=value):
                (self.root / "gradle.properties").write_text("projectVersion=" + value + "\n", encoding="utf-8")
                self.reject("one valid projectVersion")

    def test_missing_properties_file_is_not_silently_defaulted(self):
        (self.root / "gradle.properties").unlink()
        with self.assertRaises(FileNotFoundError):
            self.prepare()
        self.compile.assert_not_called()
        self.launch.assert_not_called()

    def test_comments_and_crlf_preserve_one_explicit_version(self):
        (self.root / "gradle.properties").write_bytes(
            b"# projectVersion=0.0.0\r\n  projectVersion = 4.1.75  \r\nother=value\r\n")
        self.assertEqual("4.1.75", self.prepare()["expected_core_version"])

    def test_java_command_receives_exact_expected_core_version(self):
        evidence = self.prepare()
        with self.assertRaisesRegex(AssertionError, "No server may run"):
            probe.run(self.work, self.java, evidence, 1)
        command = self.launch.call_args.args[0]
        self.assertEqual(str(self.java), command[0])
        self.assertIn("-Dalbion.probe.slimefun.version=4.1.75", command)
        expected_networks_jar = probe.NETWORK_VERSIONS[evidence["bundle_revision"]][0]
        expected_networks_version = expected_networks_jar.removeprefix("SF_Networks").removesuffix(".jar")
        self.assertIn(f"-Dalbion.probe.networks.version={expected_networks_version}", command)
        expected_fluffy_jar = evidence["tested_addons"]["wickidcow/SF_FluffyMachines"]["jar"]
        expected_fluffy_version = expected_fluffy_jar.removeprefix("SF_FluffyMachines").removesuffix(".jar")
        self.assertIn(f"-Dalbion.probe.fluffy.version={expected_fluffy_version}", command)
        self.assertNotIn("-Dalbion.probe.slimefun.version=4.1.74", command)
        self.assertEqual(self.work, self.launch.call_args.kwargs["cwd"])

    def test_paxel_probe_is_explicit_and_historical_runs_report_untested(self):
        evidence = self.prepare()
        for required in (False, True):
            with self.assertRaisesRegex(AssertionError, "No server may run"):
                probe.run(self.work, self.java, evidence, 1, required)
            self.assertIn(f"-Dalbion.probe.paxel={str(required).lower()}", self.launch.call_args.args[0])
            self.assertEqual("REQUIRED" if required else "NOT_TESTED", evidence["paxel_recipe_selection"])

    def test_paxel_receipts_require_selection_and_both_consumption_cases(self):
        receipts = ["PAXEL_NATIVE_RECIPE_SELECTION PASS:",
                    "PAXEL_NATIVE_INPUT_CONSUMPTION PASS: ADVENTURERS_PAXEL;",
                    "PAXEL_NATIVE_INPUT_CONSUMPTION PASS: PAXEL;"]
        for omitted in receipts:
            evidence = {"paxel_recipe_selection": "REQUIRED"}
            with self.assertRaisesRegex(RuntimeError, "receipt missing"):
                probe.record_paxel_receipts("\n".join(r for r in receipts if r != omitted), evidence, True)
            self.assertNotEqual("PASS", evidence["paxel_recipe_selection"])
            self.assertNotEqual("PASS", evidence["paxel_input_consumption"])
        evidence = {}
        probe.record_paxel_receipts("\n".join(receipts), evidence, True)
        self.assertEqual("PASS", evidence["paxel_recipe_selection"])
        self.assertEqual("PASS", evidence["paxel_input_consumption"])

    def test_historical_core_does_not_claim_paxel_consumption(self):
        evidence = {"paxel_recipe_selection": "NOT_TESTED"}
        probe.record_paxel_receipts("", evidence, False)
        self.assertEqual("NOT_TESTED", evidence["paxel_input_consumption"])
        self.assertEqual("NOT_TESTED", evidence["paxel_recipe_selection"])

    def completed_process(self, shutdown_log, *, command_log=COMPLETE, disable_log=DISABLED, result_text=RESULT):
        """Model late child output without launching Java or waiting on a timer."""
        process = Mock()
        process.pid = 12345
        process.returncode = None
        process.poll.side_effect = lambda: process.returncode
        result_file = self.plugins / "R135FluffyNetworksProbe/result.txt"
        output = None

        def launch(*args, **kwargs):
            nonlocal output
            output = kwargs["stdout"]
            output.write("Done (1.0s)!\nR135 native integration probe ready\n")
            output.flush()
            return process

        def command(value):
            if value == "r135probe run\n":
                result_file.parent.mkdir(exist_ok=True)
                result_file.write_text(result_text, encoding="utf-8")
                output.write(command_log)
            elif value == "stop\n":
                output.write("[03:45:53 INFO]: Stopping server\n")
            else:
                self.fail("Unexpected command: " + value)
            output.flush()

        def wait(*, timeout):
            process.stdin.write.assert_called_with("stop\n")
            output.write(disable_log)
            output.write(shutdown_log)
            output.write("[03:46:03 INFO]: Closing Server\n")
            output.flush()
            process.returncode = 0
            return 0

        self.launch.side_effect = launch
        process.stdin.write.side_effect = command
        process.wait.side_effect = wait
        return process

    def test_post_stop_poi_error_rejects_pass_with_normal_exit(self):
        evidence = self.prepare()
        process = self.completed_process(POI_SHUTDOWN_FAILURE)
        with patch.object(probe.time, "sleep", side_effect=AssertionError("No timer waits in this test")):
            with self.assertRaisesRegex(RuntimeError, "runtime failure"):
                probe.run(self.work, self.java, evidence, 1)
        process.wait.assert_called_once_with(timeout=90)
        process.kill.assert_not_called()
        self.assertEqual(0, evidence["process_exit_code"])
        log_file = self.work / "native-r135.console.log"
        self.assertEqual(probe.sha256(log_file), evidence["server_log_sha256"])
        log = log_file.read_text(encoding="utf-8")
        self.assertEqual(probe.EXPECTED_TICKET_EVENTS, evidence["ticket_events"])
        self.assertLess(log.index(ADD), log.index(REMOVE))
        self.assertLess(log.index(REMOVE), log.index(PASS))
        self.assertLess(log.index(PASS), log.index("Stopping server"))
        self.assertLess(log.index("Stopping server"), log.index(DISABLED))
        self.assertLess(log.index(DISABLED), log.index("Accessing poi chunk off-main"))
        self.assertLess(log.index("Accessing poi chunk off-main"), log.index("Closing Server"))

    def test_clean_post_stop_pass_preserves_complete_log_provenance(self):
        evidence = self.prepare()
        process = self.completed_process("[03:45:54 INFO]: Saved all chunks\n")
        with patch.object(probe.time, "sleep", side_effect=AssertionError("No timer waits in this test")):
            probe.run(self.work, self.java, evidence, 1)
        process.wait.assert_called_once_with(timeout=90)
        process.kill.assert_not_called()
        self.assertEqual("PASS", evidence["result"])
        self.assertEqual(probe.EXPECTED_TICKET_EVENTS, evidence["ticket_events"])
        self.assertEqual(0, evidence["process_exit_code"])
        log_file = self.work / "native-r135.console.log"
        self.assertIn("Closing Server", log_file.read_text(encoding="utf-8"))
        self.assertEqual(probe.sha256(log_file), evidence["server_log_sha256"])

    def test_ticket_release_must_precede_pass_and_disable_must_follow_stop_even_on_exit_zero(self):
        baseline = self.prepare()
        cases = {
            "missing add": (REMOVE + PASS, DISABLED),
            "missing removal": (ADD + PASS, DISABLED),
            "missing pass": (ADD + REMOVE, DISABLED),
            "missing disable": (COMPLETE, ""),
            "refused": (ADD.replace("true", "false") + REMOVE + PASS, DISABLED),
            "failed removal": (ADD + REMOVE.replace("true", "false") + PASS, DISABLED),
            "duplicate removal": (ADD + REMOVE + REMOVE + PASS, DISABLED),
            "duplicate stop": (COMPLETE + "[03:45:53 INFO]: Stopping server\n", DISABLED),
            "duplicate disable": (COMPLETE, DISABLED + DISABLED),
            "contradiction": (ADD + REMOVE.replace("true", "false") + REMOVE + PASS, DISABLED),
            "wrong owner": (ADD.replace("R135FluffyNetworksProbe", "Other") + REMOVE + PASS, DISABLED),
            "wrong chunk": (ADD + REMOVE.replace("256,256", "256,257") + PASS, DISABLED),
            "late add": (REMOVE + ADD + PASS, DISABLED),
            "late removal": (ADD + PASS + REMOVE, DISABLED),
            "control lifetime": (ADD + PASS, REMOVE),
            "late pass": (ADD + REMOVE, PASS + DISABLED),
            "early disable": (COMPLETE + DISABLED, ""),
            "unexpected cleanup": (COMPLETE, CLEANUP + DISABLED),
            "cleanup instead of release": (ADD + PASS, CLEANUP),
        }
        for reason, (command, disable) in cases.items():
            with self.subTest(reason=reason):
                evidence = baseline.copy()
                process = self.completed_process("", command_log=command, disable_log=disable)
                with self.assertRaisesRegex(RuntimeError, "ticket receipts"):
                    probe.run(self.work, self.java, evidence, 1)
                self.assertEqual("NATIVE_RECEIPT_VALIDATION", evidence["stage"])
                self.assertTrue(evidence["process"]["log_closed"])
                self.assertEqual(0, evidence["process_exit_code"])
                self.assertNotEqual(probe.EXPECTED_TICKET_EVENTS, evidence["ticket_events"])
                process.wait.assert_called_once_with(timeout=90)
                (self.plugins / "R135FluffyNetworksProbe/result.txt").unlink()

    def test_failed_removal_overrides_command_pass_in_final_receipt(self):
        evidence = self.prepare()
        self.completed_process("", command_log=ADD + REMOVE.replace("true", "false") + PASS,
                               disable_log=CLEANUP)
        with redirect_stdout(io.StringIO()), self.assertRaisesRegex(RuntimeError, "ticket receipts"):
            probe.execute_probe(self.work, self.java, self.bundle, evidence, 1, False)
        final = json.loads((self.work / "native-r135-result.json").read_text())
        self.assertEqual("FAIL", final["result"])
        self.assertEqual("PASS", final["probe_reported_result"])
        self.assertEqual(0, final["process_exit_code"])
        self.assertEqual("NATIVE_RECEIPT_VALIDATION", final["failure_stage"])
        self.assertIn("REMOVE false", final["ticket_events"][1])
        self.assertIn("CLEANUP true", final["ticket_events"][-1])

    def test_failed_release_and_disable_cleanup_are_retained_separately(self):
        baseline = self.prepare()
        for outcome in ("false chunk=256,256", "THREW"):
            for cleanup in (CLEANUP, CLEANUP.replace("true", "false")):
                with self.subTest(outcome=outcome, cleanup=cleanup):
                    evidence = baseline.copy()
                    failure = ADD + REMOVE.replace("true chunk=256,256", outcome)
                    failure += "[03:45:52 ERROR]: [R135FluffyNetworksProbe] R135_INTEGRATION_RESULT FAIL\n"
                    self.completed_process("", command_log=failure, disable_log=cleanup, result_text="FAIL\nrelease\n")
                    with redirect_stdout(io.StringIO()), self.assertRaisesRegex(RuntimeError, "runtime failure"):
                        probe.execute_probe(self.work, self.java, self.bundle, evidence, 1, False)
                    self.assertEqual("FAIL", evidence["result"])
                    self.assertEqual("FAIL", evidence["probe_reported_result"])
                    self.assertIn("REMOVE " + outcome, evidence["ticket_events"][1])
                    self.assertIn(evidence["ticket_events"][-1], cleanup)
                    self.assertNotIn("DISABLED_AFTER_RELEASE", str(evidence["ticket_events"]))
                    (self.plugins / "R135FluffyNetworksProbe/result.txt").unlink()

    def test_partial_pass_file_cannot_satisfy_a_clean_run(self):
        baseline = self.prepare()
        for result in ("PASS", "PASS\n", "PASS\n\n", "PASS\npartial", RESULT + "FAIL\n"):
            with self.subTest(result=result):
                evidence = baseline.copy()
                self.completed_process("", result_text=result)
                with self.assertRaisesRegex(RuntimeError, "malformed R135"):
                    probe.run(self.work, self.java, evidence, 1)
                self.assertTrue(evidence["process"]["log_closed"])
                (self.plugins / "R135FluffyNetworksProbe/result.txt").unlink()

    def test_java_publishes_only_by_atomic_move_and_holds_only_a_successful_ticket(self):
        java = (SOURCE.parent / "R135FluffyNetworksProbe.java").read_text(encoding="utf-8")
        self.assertIn('Files.createTempFile(path, "result-", ".tmp")', java)
        self.assertLess(java.index("Files.writeString(temporary,"),
                        java.index('Files.move(temporary, path.resolve("result.txt"), StandardCopyOption.ATOMIC_MOVE)'))
        self.assertNotIn('Files.writeString(path.resolve("result.txt")', java)
        self.assertIn("boolean added = chunk.addPluginChunkTicket(this);", java)
        self.assertRegex(java, r"if \(added\) \{\s+heldChunk = chunk;")
        self.assertLess(java.index("check(added,"), java.index("blocks.getChunkData(heldChunk)"))

    def test_java_releases_the_acquired_chunk_before_publishing_and_only_cleans_up_if_held(self):
        java = (SOURCE.parent / "R135FluffyNetworksProbe.java").read_text(encoding="utf-8")
        start = java.index("runNativeCase();")
        release = java.index('releasedInCommand = releaseTicket("REMOVE");')
        self.assertLess(start, release)
        self.assertLess(release, java.index("check(releasedInCommand,"))
        self.assertLess(java.index("check(releasedInCommand,"), java.index('publish("PASS",'))
        self.assertEqual(1, java.count(".removePluginChunkTicket("))
        self.assertIn("Chunk chunk = heldChunk;", java)
        self.assertIn("removed = chunk.removePluginChunkTicket(this);", java)
        self.assertRegex(java, r"if \(removed\) \{\s*(?://[^\n]*\n\s*)?heldChunk = null;")
        self.assertLess(java.index("heldChunk = null;"), java.index("recordTicket(action, chunk, removed);"))
        disable = java.split("public void onDisable()", 1)[1].split("private boolean releaseTicket", 1)[0]
        self.assertLess(disable.index("if (heldChunk != null)"), disable.index('releaseTicket("CLEANUP")'))
        self.assertLess(disable.index("else if (releasedInCommand)"), disable.index("DISABLED_AFTER_RELEASE"))

    def retention_fixture(self, shutdown_log=POI_SHUTDOWN_FAILURE):
        evidence = self.prepare()
        config = self.plugins / "Slimefun/configSFLAddons.yml"
        config.parent.mkdir()
        before = b"# exact original\r\nenabled: false\r\nresource-pack:\r\n  enabled: false\r\n"
        config.write_bytes(before)
        process = self.completed_process(shutdown_log)
        retention = Mock()
        retention.capture_failure.return_value = {"status": "CAPTURED_FAILURE"}
        retention.finalize_restoration.return_value = {"status": "RESTORED", "original_equal": True}
        return evidence, config, before, process, retention

    def test_failed_runtime_is_captured_after_exit_before_config_restoration(self):
        evidence, config, before, process, retention = self.retention_fixture()
        sequence = []

        def capture(work, **kwargs):
            sequence.append("capture")
            self.assertEqual(before.replace(b"enabled: false", b"enabled: true", 1), config.read_bytes())
            self.assertEqual(before, kwargs["original_config"])
            failed = kwargs["evidence"]
            self.assertEqual("FAIL", failed["result"])
            self.assertEqual("PASS", failed["probe_reported_result"])
            self.assertEqual("COMPLETED_LOG_VALIDATION", failed["failure_stage"])
            self.assertTrue(failed["process"]["terminated"])
            self.assertTrue(failed["process"]["log_closed"])
            self.assertEqual(0, failed["process"]["exit_code"])
            self.assertIn("Closing Server", (work / "native-r135.console.log").read_text())
            return {"status": "CAPTURED_FAILURE"}

        def restored(capture, work, original):
            sequence.append("restoration")
            self.assertEqual(before, original)
            self.assertEqual(before, config.read_bytes())
            return {"status": "RESTORED", "original_equal": True}

        retention.capture_failure.side_effect = capture
        retention.finalize_restoration.side_effect = restored
        with patch.object(probe, "load_failure_retention", return_value=retention), redirect_stdout(io.StringIO()):
            with self.assertRaisesRegex(RuntimeError, "recorded a runtime failure"):
                probe.execute_probe(self.work, self.java, self.bundle, evidence, 1, True, True)
        self.assertEqual(["capture", "restoration"], sequence)
        self.assertEqual(before, config.read_bytes())
        final = json.loads((self.work / "native-r135-result.json").read_text())
        self.assertEqual("FAIL", final["result"])
        self.assertEqual("PASS", final["probe_reported_result"])
        self.assertEqual("RESTORED", final["failure_retention"]["restoration"]["status"])
        process.kill.assert_not_called()

    def test_collection_error_keeps_original_native_failure_and_restores_config(self):
        evidence, config, before, process, retention = self.retention_fixture()
        retention.capture_failure.side_effect = OSError("simulated archive disk full")
        with patch.object(probe, "load_failure_retention", return_value=retention), \
                redirect_stdout(io.StringIO()), redirect_stderr(io.StringIO()):
            with self.assertRaisesRegex(RuntimeError, "recorded a runtime failure"):
                probe.execute_probe(self.work, self.java, self.bundle, evidence, 1, True, True)
        self.assertEqual(before, config.read_bytes())
        self.assertEqual("FAIL", evidence["result"])
        self.assertEqual("RETENTION_FAILED", evidence["failure_retention"]["status"])
        self.assertIn("disk full", evidence["failure_retention"]["error"])
        retention.finalize_restoration.assert_not_called()
        process.kill.assert_not_called()

    def test_restoration_evidence_error_does_not_replace_native_failure(self):
        evidence, config, before, process, retention = self.retention_fixture()
        retention.finalize_restoration.side_effect = OSError("simulated receipt disk full")
        with patch.object(probe, "load_failure_retention", return_value=retention), \
                redirect_stdout(io.StringIO()), redirect_stderr(io.StringIO()):
            with self.assertRaisesRegex(RuntimeError, "recorded a runtime failure"):
                probe.execute_probe(self.work, self.java, self.bundle, evidence, 1, True, True)
        self.assertEqual(before, config.read_bytes())
        self.assertEqual("FAIL", evidence["result"])
        self.assertEqual("RESTORATION_EVIDENCE_FAILED", evidence["failure_retention"]["restoration"]["status"])
        process.kill.assert_not_called()

    def test_clean_control_does_not_capture_failure_or_change_stop_behavior(self):
        receipts = "\n".join(("PAXEL_NATIVE_RECIPE_SELECTION PASS:",
                               "PAXEL_NATIVE_INPUT_CONSUMPTION PASS: ADVENTURERS_PAXEL;",
                               "PAXEL_NATIVE_INPUT_CONSUMPTION PASS: PAXEL;"))
        evidence, config, before, process, retention = self.retention_fixture(receipts + "\n")
        with patch.object(probe, "load_failure_retention", return_value=retention), redirect_stdout(io.StringIO()):
            probe.execute_probe(self.work, self.java, self.bundle, evidence, 1, True, True)
        self.assertEqual("PASS", evidence["result"])
        self.assertEqual(before, config.read_bytes())
        retention.capture_failure.assert_not_called()
        retention.finalize_restoration.assert_not_called()
        process.wait.assert_called_once_with(timeout=90)
        process.kill.assert_not_called()

    def test_early_startup_failure_still_records_closed_log_and_process_exit(self):
        evidence = self.prepare()
        process = self.completed_process("[03:45:54 INFO]: Saved all chunks\n")
        original_launch = self.launch.side_effect

        def fail_start(*args, **kwargs):
            child = original_launch(*args, **kwargs)
            output = kwargs["stdout"]
            output.seek(0)
            output.truncate()
            output.write("Error occurred while enabling R135FluffyNetworksProbe\n")
            output.flush()
            return child

        self.launch.side_effect = fail_start
        with self.assertRaisesRegex(RuntimeError, "did not enable and start"):
            probe.run(self.work, self.java, evidence, 1)
        self.assertEqual("STARTUP", evidence["failure_stage"])
        self.assertTrue(evidence["process"]["terminated"])
        self.assertTrue(evidence["process"]["log_closed"])
        self.assertEqual(0, evidence["process_exit_code"])
        self.assertEqual(probe.sha256(self.work / "native-r135.console.log"), evidence["server_log_sha256"])

    def test_cleanup_timeout_preserves_startup_failure_without_stopped_state_claim(self):
        evidence = self.prepare()
        process = self.completed_process("")
        process.wait.side_effect = subprocess.TimeoutExpired("synthetic child", 20)
        with self.assertRaisesRegex(RuntimeError, "did not enable and start"):
            probe.run(self.work, self.java, evidence, 0)
        self.assertEqual("STARTUP", evidence["failure_stage"])
        self.assertFalse(evidence["process"]["terminated"])
        self.assertTrue(evidence["process"]["log_closed"])
        self.assertTrue(evidence["process"]["forced_kill"])
        self.assertIsNone(evidence["process_exit_code"])
        self.assertIn("timed out", evidence["process"]["shutdown_error"])
        self.assertEqual([90, 20], [call.kwargs["timeout"] for call in process.wait.call_args_list])
        process.kill.assert_called_once_with()

    def test_completed_log_rejects_lifecycle_thread_errors_and_exception_stacks(self):
        messages = [
            "[03:45:54 ERROR]: Error executing task on Server",
            "[Server thread/ERROR]: Native task failed",
            "[03:45:54 SEVERE]: Native task failed",
            "[Server thread/FATAL]: Native task failed",
            "Error occurred while enabling Networks",
            "Error occurred while disabling FluffyMachines",
            "Could not load plugin R135FluffyNetworksProbe",
            "Could not pass event BlockBreakEvent to Slimefun",
            "Task #17 for Networks generated an exception",
            "Thread failed main thread check",
            "Cannot read world asynchronously",
            "Cannot access entity state asynchronously",
            "Exception in thread \"Paper Common Worker #0\"",
            "java.lang.IllegalStateException: Native task failed",
            "Caused by: java.lang.NullPointerException",
            "java.lang.Throwable",
            "NoSuchMethodError",
            "NoClassDefFoundError",
            "LinkageError",
            "AssertionError",
        ]
        for message in messages:
            with self.subTest(message=message):
                with self.assertRaisesRegex(RuntimeError, "runtime failure"):
                    probe.validate_completed_log("R135 native conservation PASS\n" + message + "\nClosing Server\n")

    def test_completed_log_accepts_clean_lifecycle_and_warning_lines(self):
        probe.validate_completed_log(
            "[03:45:30 INFO]: Done (1.0s)!\n"
            "[03:45:31 WARN]: Legacy configuration requires migration\n"
            "[03:45:52 INFO]: R135 native conservation PASS\n"
            "[03:45:53 INFO]: Stopping server\n"
            "[03:45:54 INFO]: Saved all chunks\n"
            "[03:46:03 INFO]: Closing Server\n"
        )

    def test_current_workflow_requires_paxel_and_archived_candidates_stay_retired(self):
        root = SOURCE.parents[3]
        self.assertIn("--verify-paxel-recipes", (root / ".github/workflows/paper-26.3-full-stack.yml").read_text())
        # The obsolete r137/r140 workflow definitions were retired after v4.1.82.
        # Preserve the current native consumption check without reopening archived CI.
        for name in ("addons-r140-candidate.yml", "r137-release-candidate.yml"):
            self.assertFalse((root / ".github/workflows" / name).exists(), name)

    def test_r153_java_command_preserves_historical_fluffy_version(self):
        self.populate(153)
        evidence = self.prepare()
        with self.assertRaisesRegex(AssertionError, "No server may run"):
            probe.run(self.work, self.java, evidence, 1)
        command = self.launch.call_args.args[0]
        self.assertIn("-Dalbion.probe.fluffy.version=26.2.16", command)
        self.assertNotIn("-Dalbion.probe.fluffy.version=26.2.18", command)

    def test_r154_java_command_pins_verified_updated_fluffy_version(self):
        self.populate(154)
        evidence = self.prepare()
        with self.assertRaisesRegex(AssertionError, "No server may run"):
            probe.run(self.work, self.java, evidence, 1)
        command = self.launch.call_args.args[0]
        self.assertIn("-Dalbion.probe.fluffy.version=26.2.18", command)
        self.assertNotIn("-Dalbion.probe.fluffy.version=26.2.16", command)

    def test_r156_launch_uses_official_fluffy_26_2_23_networks_1_0_65(self):
        self.populate(156)
        evidence = self.prepare()
        with self.assertRaisesRegex(AssertionError, "No server may run"):
            probe.run(self.work, self.java, evidence, 1)
        command = self.launch.call_args.args[0]
        self.assertIn("-Dalbion.probe.fluffy.version=26.2.23", command)
        self.assertNotIn("-Dalbion.probe.fluffy.version=26.2.21", command)
        self.assertIn("-Dalbion.probe.networks.version=1.0.65", command)
        self.assertNotIn("-Dalbion.probe.networks.version=1.0.64", command)

    def test_r158_launch_uses_current_official_fluffy_and_networks_versions(self):
        self.populate(158)
        evidence = self.prepare()
        with self.assertRaisesRegex(AssertionError, "No server may run"):
            probe.run(self.work, self.java, evidence, 1)
        command = self.launch.call_args.args[0]
        self.assertIn("-Dalbion.probe.fluffy.version=26.2.25", command)
        self.assertIn("-Dalbion.probe.networks.version=1.0.68", command)

    def test_r159_requires_new_fluffy_with_unchanged_networks_and_rejects_r158_reuse(self):
        self.populate(159)
        evidence = self.prepare()
        self.assertEqual(159, evidence["bundle_revision"])
        self.assertEqual("SF_FluffyMachines26.2.26.jar", evidence["tested_addons"]["wickidcow/SF_FluffyMachines"]["jar"])
        self.assertEqual("a9f4ccbafc450018d2193f90f3ae1a9dc975d9c1",
                         evidence["tested_addons"]["wickidcow/SF_FluffyMachines"]["commit"])
        self.assertEqual(probe.NETWORK_VERSIONS[158], probe.NETWORK_VERSIONS[159])
        with self.assertRaisesRegex(AssertionError, "No server may run"):
            probe.run(self.work, self.java, evidence, 1)
        command = self.launch.call_args.args[0]
        self.assertIn("-Dalbion.probe.fluffy.version=26.2.26", command)
        self.assertIn("-Dalbion.probe.networks.version=1.0.68", command)
        self.launch.reset_mock()
        for field, old in (("jar", probe.FLUFFY_R158[0]), ("commit", probe.FLUFFY_R158[1])):
            self.populate(159)
            self.compile.reset_mock()
            self.manifest["addons"][0][field] = old
            self.reject("addon source mismatch")
        self.populate(158)
        self.compile.reset_mock()
        self.manifest["addons"][0]["commit"] = probe.FLUFFY_R159[1]
        self.reject("addon source mismatch")

    def test_r160_requires_networks_successor_and_retains_official_fluffy(self):
        self.populate(160)
        evidence = self.prepare()
        self.assertEqual(160, evidence["bundle_revision"])
        self.assertEqual("SF_Networks1.0.70.jar", evidence["tested_addons"]["wickidcow/SF_NetworksExp"]["jar"])
        self.assertEqual("5f1823ef3bfdf48dd7138fc8dff76f68d3062c51",
                         evidence["tested_addons"]["wickidcow/SF_NetworksExp"]["commit"])
        self.assertEqual("a9f4ccbafc450018d2193f90f3ae1a9dc975d9c1",
                         evidence["tested_addons"]["wickidcow/SF_FluffyMachines"]["commit"])
        with self.assertRaisesRegex(AssertionError, "No server may run"):
            probe.run(self.work, self.java, evidence, 1)
        command = self.launch.call_args.args[0]
        self.assertIn("-Dalbion.probe.fluffy.version=26.2.26", command)
        self.assertIn("-Dalbion.probe.networks.version=1.0.70", command)
        self.launch.reset_mock()
        for field, old in (("jar", probe.NETWORK_VERSIONS[159][0]),
                           ("commit", probe.NETWORK_VERSIONS[159][1]),
                           ("jar", "SF_Networks1.0.69.jar"),
                           ("commit", "5fa275898e5365b3c25f1b42e2d8de170f87f289")):
            with self.subTest(field=field, rejected_value=old):
                self.populate(160)
                self.compile.reset_mock()
                self.manifest["addons"][1][field] = old
                self.reject("addon source mismatch")
        self.populate(159)
        self.compile.reset_mock()
        self.manifest["addons"][1]["commit"] = probe.NETWORK_VERSIONS[160][1]
        self.reject("addon source mismatch")

    def test_r161_requires_the_published_networks_successor_and_retains_fluffy(self):
        self.populate(161)
        evidence = self.prepare()
        networks = evidence["tested_addons"]["wickidcow/SF_NetworksExp"]
        self.assertEqual("SF_Networks1.0.71.jar", networks["jar"])
        self.assertEqual(probe.network_release(161)[1], networks["commit"])
        self.assertEqual(probe.FLUFFY_R159[1], evidence["tested_addons"]["wickidcow/SF_FluffyMachines"]["commit"])
        with self.assertRaisesRegex(AssertionError, "No server may run"):
            probe.run(self.work, self.java, evidence, 1)
        command = self.launch.call_args.args[0]
        self.assertIn("-Dalbion.probe.fluffy.version=26.2.26", command)
        self.assertIn("-Dalbion.probe.networks.version=1.0.71", command)
        self.launch.reset_mock()
        self.compile.reset_mock()
        for key, wrong in (("jar", probe.NETWORK_VERSIONS[160][0]),
                           ("commit", probe.NETWORK_VERSIONS[160][1])):
            self.populate(161)
            self.manifest["addons"][1][key] = wrong
            self.reject("addon source mismatch")
        self.populate(160)
        self.manifest["addons"][1]["commit"] = networks["commit"]
        self.reject("addon source mismatch")

    def test_r179_preserves_the_storage_pair_and_rejects_older_sources(self):
        self.check_preserved_storage_pair(179)

    def test_r178_preserves_the_storage_pair_and_rejects_older_sources(self):
        self.check_preserved_storage_pair(178)

    def test_r177_preserves_the_storage_pair_and_rejects_older_sources(self):
        self.check_preserved_storage_pair(177)

    def check_preserved_storage_pair(self, revision):
        self.populate(revision)
        evidence = self.prepare()
        tested = evidence["tested_addons"]
        distribution = json.loads((SOURCE.parents[3] / "scripts/published_storage_pair_lock.json").read_bytes())
        self.assertEqual(distribution["addons"]["networks"]["source"], tested["wickidcow/SF_NetworksExp"]["commit"])
        with self.assertRaisesRegex(AssertionError, "No server may run"):
            probe.run(self.work, self.java, evidence, 1)
        command = self.launch.call_args.args[0]
        self.assertIn("-Dalbion.probe.fluffy.version=26.2.27", command)
        self.assertIn("-Dalbion.probe.networks.version=1.0.76", command)
        for repo, release in (("wickidcow/SF_NetworksExp", probe.network_release(revision)),
                              ("wickidcow/SF_FluffyMachines", probe.FLUFFY_R174)):
            self.assertEqual(release, (tested[repo]["jar"], tested[repo]["commit"]))
        self.compile.reset_mock()
        self.launch.reset_mock()
        for repo, release in (("wickidcow/SF_NetworksExp", probe.network_release(174)),
                              ("wickidcow/SF_FluffyMachines", probe.FLUFFY_R159)):
            for key, old in zip(("jar", "commit"), release):
                self.populate(revision)
                row = next(row for row in self.manifest["addons"] if row["repository"] == repo)
                row[key] = old
                self.reject("addon source mismatch")

    def test_r176_preserves_the_storage_pair_and_rejects_older_sources(self):
        self.populate(176)
        evidence = self.prepare()
        tested = evidence["tested_addons"]
        distribution = json.loads((SOURCE.parents[3] / "scripts/published_storage_pair_lock.json").read_bytes())
        self.assertEqual(distribution["addons"]["networks"]["source"], tested["wickidcow/SF_NetworksExp"]["commit"])
        with self.assertRaisesRegex(AssertionError, "No server may run"):
            probe.run(self.work, self.java, evidence, 1)
        command = self.launch.call_args.args[0]
        self.assertIn("-Dalbion.probe.fluffy.version=26.2.27", command)
        self.assertIn("-Dalbion.probe.networks.version=1.0.76", command)
        for repo, release in (("wickidcow/SF_NetworksExp", probe.network_release(176)),
                              ("wickidcow/SF_FluffyMachines", probe.FLUFFY_R174)):
            self.assertEqual(release, (tested[repo]["jar"], tested[repo]["commit"]))
        self.compile.reset_mock()
        self.launch.reset_mock()
        for repo, release in (("wickidcow/SF_NetworksExp", probe.network_release(174)),
                              ("wickidcow/SF_FluffyMachines", probe.FLUFFY_R159)):
            for key, old in zip(("jar", "commit"), release):
                self.populate(176)
                row = next(row for row in self.manifest["addons"] if row["repository"] == repo)
                row[key] = old
                self.reject("addon source mismatch")

    def test_r175_accepts_quantum_doctor_and_rejects_the_previous_sources(self):
        self.populate(175)
        evidence = self.prepare()
        tested = evidence["tested_addons"]
        with self.assertRaisesRegex(AssertionError, "No server may run"):
            probe.run(self.work, self.java, evidence, 1)
        command = self.launch.call_args.args[0]
        self.assertIn("-Dalbion.probe.fluffy.version=26.2.27", command)
        self.assertIn("-Dalbion.probe.networks.version=1.0.76", command)
        for repo, release in (("wickidcow/SF_NetworksExp", probe.network_release(175)),
                              ("wickidcow/SF_FluffyMachines", probe.FLUFFY_R174)):
            self.assertEqual(release, (tested[repo]["jar"], tested[repo]["commit"]))
        self.compile.reset_mock()
        self.launch.reset_mock()
        for repo, release in (("wickidcow/SF_NetworksExp", probe.network_release(174)),
                              ("wickidcow/SF_FluffyMachines", probe.FLUFFY_R159)):
            for key, old in zip(("jar", "commit"), release):
                self.populate(175)
                row = next(row for row in self.manifest["addons"] if row["repository"] == repo)
                row[key] = old
                self.reject("addon source mismatch")

    def test_r174_accepts_the_new_crafting_pair_and_rejects_the_previous_sources(self):
        self.populate(174)
        evidence = self.prepare()
        tested = evidence["tested_addons"]
        with self.assertRaisesRegex(AssertionError, "No server may run"):
            probe.run(self.work, self.java, evidence, 1)
        command = self.launch.call_args.args[0]
        self.assertIn("-Dalbion.probe.fluffy.version=26.2.27", command)
        self.assertIn("-Dalbion.probe.networks.version=1.0.74", command)
        for repo, release in (("wickidcow/SF_NetworksExp", probe.network_release(174)),
                              ("wickidcow/SF_FluffyMachines", probe.FLUFFY_R174)):
            self.assertEqual(release, (tested[repo]["jar"], tested[repo]["commit"]))
        self.compile.reset_mock()
        self.launch.reset_mock()
        for repo, release in (("wickidcow/SF_NetworksExp", probe.network_release(173)),
                              ("wickidcow/SF_FluffyMachines", probe.FLUFFY_R159)):
            for key, old in zip(("jar", "commit"), release):
                self.populate(174)
                row = next(row for row in self.manifest["addons"] if row["repository"] == repo)
                row[key] = old
                self.reject("addon source mismatch")

    def test_r173_keeps_networks_and_fluffy_pinned_across_smg_update(self):
        self.populate(173)
        tested = self.prepare()["tested_addons"]
        network = tested["wickidcow/SF_NetworksExp"]
        self.assertEqual(probe.network_release(164), (network["jar"], network["commit"]))
        self.assertEqual(probe.FLUFFY_R159[1], tested["wickidcow/SF_FluffyMachines"]["commit"])
        self.compile.reset_mock()
        self.launch.reset_mock()
        for index, key in enumerate(("jar", "commit")):
            self.populate(173)
            self.manifest["addons"][1][key] = probe.network_release(163)[index]
            self.reject("addon source mismatch")

    def test_r172_keeps_networks_and_fluffy_pinned_across_fastmachines_update(self):
        self.populate(172)
        tested = self.prepare()["tested_addons"]
        network = tested["wickidcow/SF_NetworksExp"]
        self.assertEqual(probe.network_release(164), (network["jar"], network["commit"]))
        self.assertEqual(probe.FLUFFY_R159[1], tested["wickidcow/SF_FluffyMachines"]["commit"])
        self.compile.reset_mock()
        self.launch.reset_mock()
        for index, key in enumerate(("jar", "commit")):
            self.populate(172)
            self.manifest["addons"][1][key] = probe.network_release(163)[index]
            self.reject("addon source mismatch")

    def test_r171_keeps_networks_and_fluffy_pinned_across_slimeglue_update(self):
        self.populate(171)
        tested = self.prepare()["tested_addons"]
        network = tested["wickidcow/SF_NetworksExp"]
        self.assertEqual(probe.network_release(164), (network["jar"], network["commit"]))
        self.assertEqual(probe.FLUFFY_R159[1], tested["wickidcow/SF_FluffyMachines"]["commit"])
        self.compile.reset_mock()
        self.launch.reset_mock()
        for index, key in enumerate(("jar", "commit")):
            self.populate(171)
            self.manifest["addons"][1][key] = probe.network_release(163)[index]
            self.reject("addon source mismatch")

    def test_r170_keeps_networks_and_fluffy_pinned_across_slimeglue_update(self):
        self.populate(170)
        tested = self.prepare()["tested_addons"]
        network = tested["wickidcow/SF_NetworksExp"]
        self.assertEqual(probe.network_release(164), (network["jar"], network["commit"]))
        self.assertEqual(probe.FLUFFY_R159[1], tested["wickidcow/SF_FluffyMachines"]["commit"])
        self.compile.reset_mock()
        self.launch.reset_mock()
        for index, key in enumerate(("jar", "commit")):
            self.populate(170)
            self.manifest["addons"][1][key] = probe.network_release(163)[index]
            self.reject("addon source mismatch")

    def test_r169_keeps_networks_and_fluffy_pinned_across_recipe_updates(self):
        self.populate(169)
        tested = self.prepare()["tested_addons"]
        network = tested["wickidcow/SF_NetworksExp"]
        self.assertEqual(probe.network_release(164), (network["jar"], network["commit"]))
        self.assertEqual(probe.FLUFFY_R159[1], tested["wickidcow/SF_FluffyMachines"]["commit"])
        self.compile.reset_mock()
        self.launch.reset_mock()
        for index, key in enumerate(("jar", "commit")):
            self.populate(169)
            self.manifest["addons"][1][key] = probe.network_release(163)[index]
            self.reject("addon source mismatch")

    def test_r168_keeps_networks_and_fluffy_pinned_across_slimeglue_update(self):
        self.populate(168)
        tested = self.prepare()["tested_addons"]
        network = tested["wickidcow/SF_NetworksExp"]
        self.assertEqual(probe.network_release(164), (network["jar"], network["commit"]))
        self.assertEqual(probe.FLUFFY_R159[1], tested["wickidcow/SF_FluffyMachines"]["commit"])
        self.compile.reset_mock()
        self.launch.reset_mock()
        for index, key in enumerate(("jar", "commit")):
            self.populate(168)
            self.manifest["addons"][1][key] = probe.network_release(163)[index]
            self.reject("addon source mismatch")

    def test_r167_keeps_networks_and_fluffy_pinned_across_slimeglue_update(self):
        self.populate(167)
        tested = self.prepare()["tested_addons"]
        network = tested["wickidcow/SF_NetworksExp"]
        self.assertEqual(probe.network_release(164), (network["jar"], network["commit"]))
        self.assertEqual(probe.FLUFFY_R159[1], tested["wickidcow/SF_FluffyMachines"]["commit"])
        self.compile.reset_mock()
        self.launch.reset_mock()
        for index, key in enumerate(("jar", "commit")):
            self.populate(167)
            self.manifest["addons"][1][key] = probe.network_release(163)[index]
            self.reject("addon source mismatch")

    def test_r166_keeps_networks_and_fluffy_pinned_across_finaltech_update(self):
        self.populate(166)
        tested = self.prepare()["tested_addons"]
        network = tested["wickidcow/SF_NetworksExp"]
        self.assertEqual(probe.network_release(164), (network["jar"], network["commit"]))
        self.assertEqual(probe.FLUFFY_R159[1], tested["wickidcow/SF_FluffyMachines"]["commit"])
        self.compile.reset_mock()
        self.launch.reset_mock()
        for index, key in enumerate(("jar", "commit")):
            self.populate(166)
            self.manifest["addons"][1][key] = probe.network_release(163)[index]
            self.reject("addon source mismatch")

    def test_r165_keeps_networks_and_fluffy_pinned_across_finaltech_update(self):
        self.populate(165)
        tested = self.prepare()["tested_addons"]
        network = tested["wickidcow/SF_NetworksExp"]
        self.assertEqual(probe.network_release(164), (network["jar"], network["commit"]))
        self.assertEqual(probe.FLUFFY_R159[1], tested["wickidcow/SF_FluffyMachines"]["commit"])
        self.compile.reset_mock()
        self.launch.reset_mock()
        for index, key in enumerate(("jar", "commit")):
            self.populate(165)
            self.manifest["addons"][1][key] = probe.network_release(163)[index]
            self.reject("addon source mismatch")

    def test_r164_requires_the_networks_lore_fix_and_retains_fluffy(self):
        self.populate(164)
        evidence = self.prepare()
        tested = evidence["tested_addons"]
        networks = tested["wickidcow/SF_NetworksExp"]
        self.assertEqual("SF_Networks1.0.73.jar", networks["jar"])
        historical = json.loads((SOURCE.parents[3] / "compatibility/r164-official-addon-releases.json").read_bytes())
        source = next(row["source_commit"] for row in historical["releases"] if row["slug"] == "networksexp")
        self.assertEqual(source, networks["commit"])
        self.assertEqual(probe.FLUFFY_R159[1], tested["wickidcow/SF_FluffyMachines"]["commit"])
        with self.assertRaisesRegex(AssertionError, "No server may run"):
            probe.run(self.work, self.java, evidence, 1)
        command = self.launch.call_args.args[0]
        self.assertIn("-Dalbion.probe.fluffy.version=26.2.26", command)
        self.assertIn("-Dalbion.probe.networks.version=1.0.73", command)
        self.compile.reset_mock()
        self.launch.reset_mock()
        for index, key in enumerate(("jar", "commit")):
            self.populate(164)
            self.manifest["addons"][1][key] = probe.network_release(163)[index]
            self.reject("addon source mismatch")

    def test_r163_retains_verified_networks_and_fluffy_sources(self):
        self.populate(163)
        tested = self.prepare()["tested_addons"]
        self.assertEqual(probe.network_release(162), (tested["wickidcow/SF_NetworksExp"]["jar"],
                                                      tested["wickidcow/SF_NetworksExp"]["commit"]))
        self.assertEqual(probe.FLUFFY_R159[1], tested["wickidcow/SF_FluffyMachines"]["commit"])

    def test_r162_requires_the_published_networks_successor_and_retains_fluffy(self):
        self.populate(162)
        evidence = self.prepare()
        networks = evidence["tested_addons"]["wickidcow/SF_NetworksExp"]
        self.assertEqual("SF_Networks1.0.72.jar", networks["jar"])
        self.assertEqual("9b1a0b4251af6d4cda981b454999ee6714ea78eb", networks["commit"])
        self.assertEqual(probe.FLUFFY_R159[1], evidence["tested_addons"]["wickidcow/SF_FluffyMachines"]["commit"])
        with self.assertRaisesRegex(AssertionError, "No server may run"):
            probe.run(self.work, self.java, evidence, 1)
        command = self.launch.call_args.args[0]
        self.assertIn("-Dalbion.probe.fluffy.version=26.2.26", command)
        self.assertIn("-Dalbion.probe.networks.version=1.0.72", command)
        self.launch.reset_mock()
        self.compile.reset_mock()
        for key, wrong in (("jar", probe.network_release(161)[0]),
                           ("commit", probe.network_release(161)[1])):
            self.populate(162)
            self.manifest["addons"][1][key] = wrong
            self.reject("addon source mismatch")
        self.populate(161)
        self.manifest["addons"][1]["commit"] = networks["commit"]
        self.reject("addon source mismatch")

    def test_invalid_fluffy_jar_version_is_refused_before_server_launch(self):
        evidence = self.prepare()
        evidence["tested_addons"]["wickidcow/SF_FluffyMachines"]["jar"] = "SF_FluffyMachines26.2.18.jar -Dunsafe=true"
        with self.assertRaisesRegex(RuntimeError, "valid FluffyMachines bundle version"):
            probe.run(self.work, self.java, evidence, 1)
        self.launch.assert_not_called()

    def test_invalid_launch_version_is_refused_without_starting_a_server(self):
        evidence = self.prepare()
        for value in (None, "", "4.1.75 -Devil=true", 475):
            with self.subTest(value=value):
                evidence["expected_core_version"] = value
                with self.assertRaisesRegex(RuntimeError, "valid expected core version"):
                    probe.run(self.work, self.java, evidence, 1)
                self.launch.assert_not_called()

    def test_java_still_requires_the_declared_version_and_exact_equality(self):
        java = (SOURCE.parent / "R135FluffyNetworksProbe.java").read_text(encoding="utf-8")
        self.assertIn('requireVersion("Slimefun", System.getProperty("albion.probe.slimefun.version"));', java)
        self.assertNotIn('requireVersion("Slimefun", "4.1.74");', java)
        self.assertIn('requireVersion("FluffyMachines", System.getProperty("albion.probe.fluffy.version"));', java)
        self.assertNotIn('requireVersion("FluffyMachines", "26.2.16");', java)
        self.assertIn('check(expected != null && expected.equals(plugin.getPluginMeta().getVersion()),', java)
        self.assertIn('check(plugin != null && plugin.isEnabled(),', java)



if __name__ == "__main__":
    unittest.main()
