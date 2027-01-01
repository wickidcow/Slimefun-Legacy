"""Exercise orchestration with disposable Git/ZIP fixtures, never a native JVM.

Only the IE2 native subprocess is replaced with controlled receipts. Git checks,
official-binary validation, the coverage CLI subprocess, and both importers run.
"""
from __future__ import annotations

import argparse
import contextlib
from copy import deepcopy
import hashlib
import io
import json
import os
from pathlib import Path
import shutil
import subprocess
import sys
import tempfile
from types import SimpleNamespace
import unittest
from unittest.mock import patch
import zipfile

from scripts import doctor_ie2_geo_probe as probe
from scripts import identity_coverage as coverage
from scripts import r158_official_addons as official


def sha(data: bytes) -> str:
    return hashlib.sha256(data).hexdigest()


def archive(entries: dict[str, bytes | str]) -> bytes:
    output = io.BytesIO()
    with zipfile.ZipFile(output, "w") as jar:
        for name, value in entries.items():
            jar.writestr(name, value)
    return output.getvalue()


def write_json(path: Path, value: dict) -> None:
    path.write_text(json.dumps(value, indent=2) + "\n")


def commit_fixture(path: Path) -> tuple[str, str]:
    """Commit only temporary unit-test files, never the project working tree."""
    if not (path / ".git").exists():
        subprocess.run(["git", "init", "--quiet", str(path)], check=True, capture_output=True)
    subprocess.run(["git", "-C", str(path), "add", "."], check=True, capture_output=True)
    subprocess.run(["git", "-C", str(path), "-c", "user.name=Doctor unit fixture",
                    "-c", "user.email=doctor-fixture@example.invalid", "-c", "commit.gpgsign=false",
                    "commit", "--quiet", "--allow-empty", "-m", "Synthetic unit fixture"],
                   check=True, capture_output=True)
    return probe.git(path, "rev-parse", "HEAD"), probe.git(path, "rev-parse", "HEAD^{tree}")


class CardRunnerFixtureTest(unittest.TestCase):
    """Exercise the actual official runner bytes and the separately pinned donor."""

    def setUp(self):
        self.original = (probe.ROOT / "scripts/ie2-probe-tests/mob-card-runner-official.py.txt").read_bytes()

    def module(self):
        namespace = {"__name__": "reviewed_card_runner_fixture"}
        exec(compile(probe.card_runner_fixture(self.original), "<reviewed-card-runner>", "exec"), namespace)
        return namespace

    def test_output_is_the_exact_published_addon_donor(self):
        fixed = probe.card_runner_fixture(self.original)
        self.assertEqual(probe.CARD_RUNNER_DISPOSABLE_GEO_BLOB, hashlib.sha1(
            b"blob " + str(len(fixed)).encode("ascii") + b"\x00" + fixed).hexdigest())
        self.assertEqual(8169, len(fixed))
        compile(fixed, "<v84-disposable-geo-runner>", "exec")
        self.assertIn(b'geo-miner-discoveries:\\n    enabled: true\\n', fixed)
        self.assertIn(b'rare-geo-drops:\\n    IE_ENDER_ESSENCE: 0.0005\\n', fixed)
        self.assertEqual("14d45f3c77f6f9583d60eed1a83490ca42d1ca7e5490f68b9dc6ff6557aa3140",
                         sha(self.original))
        self.assertEqual("bb72091164591079308d133faf42febc2bd42995", probe.CARD_RUNNER_FIXED_COMMIT)

    def test_unknown_original_and_unknown_output_are_rejected(self):
        with self.assertRaisesRegex(ValueError, "runner blob differs"):
            probe.card_runner_fixture(self.original + b"\n")
        with patch.object(probe, "CARD_RUNNER_FIXED_BLOB", "0" * 40):
            with self.assertRaisesRegex(ValueError, "pinned addon-owned donor"):
                probe.card_runner_fixture(self.original)

    def test_ambiguous_or_missing_replacement_layout_is_rejected(self):
        for raw in (b"unexpected source", self.original + b"\ndef main() -> int:\n"):
            blob = hashlib.sha1(b"blob " + str(len(raw)).encode("ascii") + b"\x00" + raw).hexdigest()
            with self.subTest(source=raw[:20]), patch.object(probe, "CARD_RUNNER_ORIGINAL_BLOB", blob):
                with self.assertRaisesRegex(ValueError, "runner layout differs"):
                    probe.card_runner_fixture(raw)

    def test_exact_runner_declares_valid_flat_layers(self):
        module = self.module()
        settings = json.loads(module["FLAT_WORLD_SETTINGS"])
        self.assertEqual("minecraft:plains", settings["biome"])
        self.assertEqual([{"block": "minecraft:bedrock", "height": 1},
                          {"block": "minecraft:dirt", "height": 2},
                          {"block": "minecraft:grass_block", "height": 1}], settings["layers"])
        self.assertIs(settings["features"], False)
        self.assertIs(settings["lakes"], False)
        self.assertEqual([], settings["structure_overrides"])
        self.assertNotIn("\n", module["FLAT_WORLD_SETTINGS"])

    def test_disposable_geo_fixture_disables_only_optional_random_paths(self):
        install = self.module()["install_deterministic_geo_config"]
        default = ("quarry:\n"
                   "  output-interval: 10\n"
                   "  geo-miner-discoveries:\n"
                   "    enabled: true\n"
                   "    standard-chance: 0.0005\n"
                   "  rare-geo-drops:\n"
                   "    IE_ENDER_ESSENCE: 0.0005\n"
                   "  pools: unchanged\n")
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary)
            data = root / "plugins" / "InfinityExpansion2"
            data.mkdir(parents=True)
            addon = root / "official.jar"
            addon.write_bytes(archive({"config.yml": default}))
            install(data, addon)
            updated = (data / "config.yml").read_text(encoding="utf-8")
            self.assertEqual(default.replace("enabled: true", "enabled: false")
                             .replace("IE_ENDER_ESSENCE: 0.0005", "IE_ENDER_ESSENCE: 0.0"), updated)
            self.assertIn("  pools: unchanged", updated)
            with self.assertRaisesRegex(RuntimeError, "Refusing preexisting"):
                install(data, addon)
            (data / "config.yml").unlink()
            for changed in (
                default.replace("enabled: true", "enabled: false"),
                default.replace("IE_ENDER_ESSENCE: 0.0005", "IE_ENDER_ESSENCE: 0.0"),
                default.replace("  rare-geo-drops:", "  other-drops:"),
                default + default,
            ):
                addon.write_bytes(archive({"config.yml": changed}))
                with self.subTest(config=changed[:110]), self.assertRaisesRegex(RuntimeError, "defaults changed"):
                    install(data, addon)
                self.assertFalse((data / "config.yml").exists())

    def test_unknown_disposable_geo_runner_blob_is_rejected(self):
        with patch.object(probe, "CARD_RUNNER_DISPOSABLE_GEO_BLOB", "0" * 40):
            with self.assertRaisesRegex(ValueError, "Deterministic GEO runner"):
                probe.card_runner_fixture(self.original)

    def test_actual_donor_log_guard_rejects_codec_error_before_or_after_success(self):
        check = self.module()["verify_flat_world_log"]
        with tempfile.TemporaryDirectory() as temporary:
            log = Path(temporary) / "console.log"
            for output in ("No key layers in MapLike[{}]\nPASS\n",
                           "PASS\nStopping server\nNo key layers in MapLike[{}]\n"):
                log.write_text(output, encoding="utf-8")
                with self.subTest(output=output), self.assertRaisesRegex(RuntimeError, "Flat-world settings"):
                    check(log)
            log.write_text("Done\nPASS\nStopping server\n", encoding="utf-8")
            check(log)

    def test_actual_donor_log_guard_requires_nonempty_completed_evidence(self):
        check = self.module()["verify_flat_world_log"]
        with tempfile.TemporaryDirectory() as temporary:
            log = Path(temporary) / "console.log"
            with self.assertRaisesRegex(RuntimeError, "Missing or empty"):
                check(log)
            log.touch()
            with self.assertRaisesRegex(RuntimeError, "Missing or empty"):
                check(log)

    def run_staged(self, temporary, *, alter_after_run=False):
        root = Path(temporary)
        source = root / "official-source"
        work = root / "runtime"
        originals = {}
        for relative in probe.SOURCE_FILES:
            path = source / relative
            path.parent.mkdir(parents=True, exist_ok=True)
            raw = self.original if relative == probe.CARD_RUNNER_PATH else b"unchanged synthetic source\n"
            path.write_bytes(raw)
            originals[path] = raw
        addon = root / "official.jar"
        addon.write_bytes(b"Synthetic official binary for staging controls")
        inputs = SimpleNamespace(source=source, work=work, addon=addon,
                                 row={"source_commit": probe.HISTORICAL_CARD_COMMIT},
                                 core_commit="1" * 40,
                                 hashes={path: sha(raw) for path, raw in originals.items()})
        command = [sys.executable, str(source / probe.SOURCE_FILES[0])]

        def invoke(actual, *, check):
            self.assertTrue(check)
            staged = Path(actual[1]).parents[3]
            for relative in probe.SOURCE_FILES:
                payload = (staged / relative).read_bytes()
                if relative == probe.CARD_RUNNER_PATH:
                    self.assertEqual(probe.card_runner_fixture(self.original), payload)
                elif relative == probe.HISTORICAL_CARD_PATH:
                    self.assertEqual(b"reviewed synthetic historical Java correction\n", payload)
                else:
                    self.assertEqual(originals[source / relative], payload)
            work.mkdir()
            if alter_after_run:
                (staged / probe.CARD_RUNNER_PATH).write_text("unexpected post-launch mutation")
            return subprocess.CompletedProcess(actual, 0)

        with patch.object(probe, "HISTORICAL_CARD_JAR_SHA", sha(addon.read_bytes())), patch.object(
                probe, "historical_card_fixture", return_value=b"reviewed synthetic historical Java correction\n"), \
                patch.object(probe.subprocess, "run", side_effect=invoke) as launched, \
                patch.object(probe, "recheck") as recheck:
            try:
                probe.run_native_harness(inputs, command)
            finally:
                launched.assert_called_once()
                recheck.assert_called_once_with(inputs)
                self.assertTrue(all(path.read_bytes() == raw for path, raw in originals.items()))
        return json.loads((work / "historical-card-fixture-overlay.json").read_text())

    def test_staging_changes_exactly_two_files_and_records_separate_donor_provenance(self):
        with tempfile.TemporaryDirectory() as temporary:
            receipt = self.run_staged(temporary)
        self.assertEqual({probe.HISTORICAL_CARD_PATH, probe.CARD_RUNNER_PATH},
                         {name for name, row in receipt["sources"].items()
                          if row["original_sha256"] != row["executed_sha256"]})
        self.assertEqual(probe.HISTORICAL_CARD_COMMIT, receipt["official_source_commit"])
        self.assertEqual({"path": probe.CARD_RUNNER_PATH,
                          "official_blob": probe.CARD_RUNNER_ORIGINAL_BLOB,
                          "reviewed_donor_commit": probe.CARD_RUNNER_FIXED_COMMIT,
                          "reviewed_donor_blob": probe.CARD_RUNNER_FIXED_BLOB,
                          "executed_blob": probe.CARD_RUNNER_DISPOSABLE_GEO_BLOB,
                          "geo_test_only_random_outputs_disabled": True}, receipt["card_runner"])

    def test_staged_mutation_cannot_publish_a_provenance_receipt(self):
        with tempfile.TemporaryDirectory() as temporary:
            with self.assertRaisesRegex(ValueError, "changed during execution"):
                self.run_staged(temporary, alter_after_run=True)
            self.assertFalse((Path(temporary) / "runtime/historical-card-fixture-overlay.json").exists())


class DoctorIe2GeoProbeTest(unittest.TestCase):
    def setUp(self):
        temporary = tempfile.TemporaryDirectory(prefix="doctor-ie2-unit-")
        self.addCleanup(temporary.cleanup)
        self.root = Path(temporary.name)
        self.repository = self.root / "core-source"
        self.source = self.root / "ie2-source"
        self.doctor = self.root / "doctor"
        self.work = self.root / "ie2-runtime"
        self.source.mkdir()
        for relative in probe.SOURCE_FILES:
            path = self.source / relative
            path.parent.mkdir(parents=True, exist_ok=True)
            path.write_text("# Synthetic native source; JVM execution is mocked in this unit test.\n"
                            if path.suffix == ".py" else "// Synthetic native Java source.\n")
        source_commit, source_tree = commit_fixture(self.source)
        self.matrix = json.loads(official.MATRIX.read_text())
        self.lock = json.loads(official.LOCK.read_text())
        row = next(row for row in self.lock["releases"] if row["repository"] == probe.REPOSITORY)
        addon = archive({
            row["descriptor"]: (f"name: {row['plugin_name']}\nversion: '{row['plugin_version']}'\n"
                                f"main: {row['main_class']}\napi-version: '{row['api_version']}'\n"),
            row["main_class"].replace(".", "/") + ".class": bytes.fromhex("cafebabe00000041"),
            "META-INF/test-fixture": "synthetic unit-test bytes " * 100,
        })
        self.addon = self.root / row["asset"]
        self.addon.write_bytes(addon)
        row.update(source_commit=source_commit, source_tree=source_tree, release_target=source_commit,
                   bytes=len(addon), sha256=sha(addon))
        next(row for row in self.matrix["addons"] if row["repository"] == probe.REPOSITORY)[
            "source_commit"] = source_commit
        self.configuration = self.repository / "compatibility"
        self.configuration.mkdir(parents=True)
        write_json(self.configuration / "sfl-addon-release-matrix.json", self.matrix)
        write_json(official.lock_path(self.matrix["bundle_revision"], self.configuration), self.lock)
        self.server = b"Synthetic Paper server bytes; never launched"
        self.runtime = {"label": probe.RUNTIME_LABEL, "java": "25", "ie2_geo_native": True,
                        "url": "https://fill-data.papermc.io/v1/objects/fixture/server.jar",
                        "sha256": sha(self.server)}
        write_json(self.configuration / "resource-pack-doctor-runtimes.json", {"runtimes": [self.runtime]})
        libraries = []
        self.library_paths = {}
        for name, class_name in (("kotlin-stdlib", "kotlin/Unit.class"),
                                 ("kotlin-reflect", "kotlin/reflect/jvm/internal/ReflectionFactoryImpl.class")):
            filename = name + "-2.3.21.jar"
            data = archive({"META-INF/MANIFEST.MF": "Implementation-Version: 2.3.21-release-fixture\n",
                            class_name: bytes.fromhex("cafebabe00000034")})
            path = self.root / filename
            path.write_bytes(data)
            self.library_paths[name] = path
            libraries.append({"name": name, "file": filename, "bytes": len(data), "sha256": sha(data),
                              "url": "https://repo.maven.apache.org/maven2/org/jetbrains/kotlin/"
                                     + name + "/2.3.21/" + filename})
        self.library_lock = {"schema": 1, "version": "2.3.21", "libraries": libraries}
        write_json(self.configuration / "doctor-ie2-geo-libraries.json", self.library_lock)
        scripts = self.repository / "scripts"
        scripts.mkdir()
        shutil.copy2(probe.ROOT / "scripts/identity_coverage.py", scripts / "identity_coverage.py")
        self.commit, _ = commit_fixture(self.repository)
        self.proof = self.doctor / "plugins/ResourcePackDoctorProbe"
        self.proof.mkdir(parents=True)
        (self.doctor / "server.jar").write_bytes(self.server)
        self.registry = {"schema": 1, "software": "Paper", "minecraft": "26.3",
                         "server_version": "26.3-145-unit-fixture", "items": [
                             {"item_id": name, "plugin": "Slimefun", "plugin_version": "4.1.83"}
                             for name in ("SMALL_URANIUM", "CARBONADO")]}
        self.evidence = {"result": "PASS", "boots": 3, "folia_ownership_checks": False,
                         "connected_player_checks": False, "server_sha256": sha(self.server), "phases": {}}
        self.write_doctor()
        java_home = self.root / "java"
        (java_home / "bin").mkdir(parents=True)
        for tool in ("java", "javac"):
            path = java_home / "bin" / tool
            path.write_text("#!/bin/sh\nexit 99\n")
            path.chmod(0o755)
        self.args = argparse.Namespace(doctor_runtime=self.doctor, ie2_source=self.source,
                                       ie2_jar=self.addon, work_dir=self.work, java_home=java_home,
                                       kotlin_stdlib=self.library_paths["kotlin-stdlib"],
                                       kotlin_reflect=self.library_paths["kotlin-reflect"],
                                       runtime_label=probe.RUNTIME_LABEL)
        self.output = self.doctor / "identity-coverage-ie2-geo.json"
        self.original_report = (self.doctor / "identity-coverage.json").read_bytes()
        self.actual_run = subprocess.run
        self.native_calls = []
        self.coverage_calls = []

    def write_doctor(self):
        core = archive({"git.properties": f"git.source.commit={self.commit}\ngit.commit.id={self.commit}\n"})
        (self.doctor / "plugins/Slimefun.jar").write_bytes(core)
        self.evidence["core_sha256"] = sha(core)
        write_json(self.proof / "identity-registry.json", self.registry)
        write_json(self.doctor / "evidence.json", self.evidence)
        captures = ({name: (self.proof / name).read_bytes() for name in coverage.CAPTURE_NAMES}
                    if self.evidence["connected_player_checks"] else {})
        report = coverage.attach_native_evidence(
            coverage.build_report(self.registry, self.commit, sha(core), sha(self.server)), self.evidence, captures)
        write_json(self.doctor / "identity-coverage.json", report)

    def native_result(self, command):
        """Controlled unit receipts model subprocess outputs; these are never native evidence."""
        self.native_calls.append(command)
        self.work.mkdir()
        (self.work / "plugins/NativeModernizationProbe").mkdir(parents=True)
        shutil.copy2(self.doctor / "server.jar", self.work / "server.jar")
        shutil.copy2(self.doctor / "plugins/Slimefun.jar", self.work / "plugins/Slimefun.jar")
        shutil.copy2(self.addon, self.work / "plugins/InfinityExpansion2.jar")
        for name, original in self.library_paths.items():
            target = self.work / "libraries/org/jetbrains/kotlin" / name / "2.3.21" / original.name
            target.parent.mkdir(parents=True, exist_ok=True)
            shutil.copy2(original, target)
        capture = b"Synthetic GEO capture for Python import regression only"
        (self.work / "plugins/NativeModernizationProbe/native-geo-uranium.bin").write_bytes(capture)
        source = self.source / "scripts/runtime/release/NativeModernizationProbe.java"
        receipt = {"core_sha256": self.evidence["core_sha256"], "server_sha256": sha(self.server),
                   "ie2_sha256": probe.digest(self.addon), "probe_sha256": probe.digest(source),
                   "phases": {phase: "PASS " + phase + ": real SMALL_URANIUM cheat, GEO guide display, "
                              "GeoQuarry.process, unit-test controlled receipt\nfailures: 0\n"
                              for phase in ("seed", "verify")},
                   "geo_quarry": {"schema": 1, "item_id": "SMALL_URANIUM", "producer": "IE2_GEO_QUARRY",
                                  "scope": "actual registered machine output; disposable fixture only",
                                  "status": "PASS", "phases": ["seed", "verify"],
                                  "capture": {"filename": "native-geo-uranium.bin",
                                              "sha256": sha(capture), "size_bytes": len(capture)}}}
        write_json(self.work / "release-runtime-evidence.json", receipt)
        return subprocess.CompletedProcess(command, 0)

    def execute(self, native=None, coverage_side_effect=None, *, cli=False):
        def invoke(command, **kwargs):
            if str(self.source / probe.SOURCE_FILES[0]) in command:
                return (native or self.native_result)(command)
            if str(self.repository / "scripts/identity_coverage.py") in command:
                self.coverage_calls.append(command)
                result = self.actual_run(command, **kwargs, capture_output=True, text=True)
                if coverage_side_effect:
                    coverage_side_effect(command)
                return result
            return self.actual_run(command, **kwargs)
        with patch.object(probe.subprocess, "run", side_effect=invoke):
            if cli:
                arguments = []
                for name, value in vars(self.args).items():
                    arguments.extend(["--" + name.replace("_", "-"), str(value)])
                return probe.main(arguments, repository=self.repository)
            return probe.run_probe(self.args, self.repository)

    def assert_no_accepted_report(self):
        self.assertFalse(self.output.exists())
        self.assertEqual(self.original_report, (self.doctor / "identity-coverage.json").read_bytes())

    def reject_before_native(self, message):
        with self.assertRaisesRegex((ValueError, OSError), message):
            self.execute()
        self.assertEqual([], self.native_calls)
        self.assert_no_accepted_report()

    def test_historical_fixture_overlay_is_exact_and_preserves_original(self):
        original = (
            '    private ItemStack stale(String id, Material material, boolean generic) {\n'
            '        ItemStack item = template(id).withType(material);\n'
            '        ItemMeta meta = item.getItemMeta();\n'
            '        if (generic) preserveIdentity(meta);\n'
            '        item.setItemMeta(meta);\n'
            '        return item;\n'
            '    }\n'
            '    private static void set(\n'
        ).encode()
        blob = hashlib.sha1(b"blob " + str(len(original)).encode("ascii") + b"\x00" + original).hexdigest()
        with patch.object(probe, "HISTORICAL_CARD_BLOB", blob):
            corrected = probe.historical_card_fixture(original)
            self.assertIn(b"meta.setCustomModelDataComponent(null);", corrected)
            self.assertIn(b"Historical fixture must not inherit", corrected)
            self.assertIn(b"if (generic) preserveIdentity(meta);", corrected)
            self.assertNotIn(b"setCustomModelDataComponent", original)
            with self.assertRaisesRegex(ValueError, "blob differs"):
                probe.historical_card_fixture(original + b"\n")
        wrong = b"wrong shape"
        wrong_blob = hashlib.sha1(b"blob " + str(len(wrong)).encode("ascii") + b"\x00" + wrong).hexdigest()
        with patch.object(probe, "HISTORICAL_CARD_BLOB", wrong_blob):
            with self.assertRaisesRegex(ValueError, "layout differs"):
                probe.historical_card_fixture(wrong)

    def test_historical_overlay_rejects_wrong_binary_before_launch(self):
        inputs = probe.prepare(self.args, self.repository)
        command = [sys.executable, str(self.source / probe.SOURCE_FILES[0])]
        with patch.object(probe, "HISTORICAL_CARD_COMMIT", inputs.row["source_commit"]), patch.object(
                probe.subprocess, "run") as launch:
            with self.assertRaisesRegex(ValueError, "exact published IE2 binary"):
                probe.run_native_harness(inputs, command)
        launch.assert_not_called()
        self.assert_no_accepted_report()

    def test_native_harness_imports_storage_helper_without_dirtying_checkout(self):
        runner = self.source / probe.SOURCE_FILES[0]
        runner.write_text("import storage_transport\n")
        runner.with_name("storage_transport.py").write_text("VALUE = 27\n")
        commit, tree = commit_fixture(self.source)
        inputs = SimpleNamespace(row={"source_commit": commit, "source_tree": tree})
        with patch.dict(os.environ):
            os.environ.pop("PYTHONDONTWRITEBYTECODE", None)
            os.environ.pop("PYTHONPYCACHEPREFIX", None)
            probe.run_native_harness(inputs, [sys.executable, str(runner)])
        probe.verify_checkout(self.source, inputs.row)

    def test_success_executes_original_harness_and_actual_coverage_cli(self):
        report = self.execute()
        self.assertEqual(report, json.loads(self.output.read_text()))
        self.assertEqual(self.original_report, (self.doctor / "identity-coverage.json").read_bytes())
        self.assertEqual(1, len(self.native_calls))
        command = self.native_calls[0]
        self.assertEqual(str(self.doctor), command[command.index("--paper-source") + 1])
        self.assertEqual(str(self.work), command[command.index("--runtime") + 1])
        self.assertEqual(str(self.doctor / "plugins/Slimefun.jar"), command[command.index("--core") + 1])
        self.assertEqual(1, len(self.coverage_calls))
        self.assertEqual(1, report["actual_case_counts"]["PASS"])
        self.assertEqual(probe.CASE, report["actual_cases"][0]["case"])
        self.assertEqual(0, report["counts"]["PASS"])
        self.assertTrue(all(row["status"] == "UNTESTED" for row in report["rows"]))

    def test_cli_entry_executes_complete_orchestration_and_reports_only_narrow_scope(self):
        output = io.StringIO()
        with contextlib.redirect_stdout(output):
            result = self.execute(cli=True)
        self.assertEqual(0, result)
        self.assertIn("one actual producer/restart case", output.getvalue())
        self.assertIn("broad producer combinations remain UNTESTED", output.getvalue())
        self.assertEqual(1, len(self.native_calls))
        self.assertEqual(1, len(self.coverage_calls))
        self.assertEqual(1, json.loads(self.output.read_text())["actual_case_counts"]["PASS"])

    def test_cli_failure_returns_nonzero_without_printing_pass(self):
        output, error = io.StringIO(), io.StringIO()
        self.args.runtime_label = "folia-26.3-30"
        with contextlib.redirect_stdout(output), contextlib.redirect_stderr(error):
            result = self.execute(cli=True)
        self.assertEqual(1, result)
        self.assertNotIn("PASS", output.getvalue())
        self.assertIn("integration failed", error.getvalue())
        self.assertEqual([], self.native_calls)
        self.assert_no_accepted_report()

    def test_existing_core_native_cases_are_preserved_when_geo_is_appended(self):
        self.runtime["connected_players"] = True
        write_json(self.configuration / "resource-pack-doctor-runtimes.json", {"runtimes": [self.runtime]})
        self.commit, _ = commit_fixture(self.repository)
        names = ("SMALL_URANIUM", "COPPER_DUST", "CARBONADO", "COPPER_WIRE", "CARBON", "COMPRESSED_CARBON")
        self.registry["items"] = [{"item_id": name, "plugin": "Slimefun", "plugin_version": "4.1.83"}
                                  for name in names]
        self.evidence["connected_player_checks"] = True
        phases = ("player-identity-give", "player-identity-craft", "player-identity-compressor",
                  "player-identity-compressor-rejected", "player-identity-compressor-chain",
                  "identity-output-restart") + coverage.ENDER_PHASES + coverage.BACKPACK_PHASES
        self.evidence["phases"] = {phase: "RESOURCE_PACK_DOCTOR_PROBE_PASS " + phase + " | "
                                  + self.registry["server_version"] for phase in phases}
        self.evidence["captures_sha256"] = {}
        for name in coverage.CAPTURE_NAMES:
            data = ("Unit capture " + name).encode()
            (self.proof / name).write_bytes(data)
            self.evidence["captures_sha256"][name] = sha(data)
        self.write_doctor()
        before = json.loads((self.doctor / "identity-coverage.json").read_text())
        report = self.execute()
        self.assertEqual(11, report["actual_case_counts"]["PASS"])
        self.assertEqual(before["actual_cases"], report["actual_cases"][:-1])
        self.assertEqual(before["rows"], report["rows"])
        self.assertEqual(before["counts"], report["counts"])

    def test_wrong_core_or_server_evidence_is_refused(self):
        for key in ("core_sha256", "server_sha256"):
            with self.subTest(key=key):
                altered = deepcopy(self.evidence)
                altered[key] = "f" * 64
                write_json(self.doctor / "evidence.json", altered)
                self.reject_before_native("provenance mismatch")
        write_json(self.doctor / "evidence.json", self.evidence)

    def test_wrong_server_binary_is_refused(self):
        (self.doctor / "server.jar").write_bytes(b"wrong Paper binary")
        self.reject_before_native("pinned Paper artifact")

    def test_wrong_official_addon_bytes_are_refused(self):
        data = self.addon.read_bytes()
        self.addon.write_bytes(data[:-1] + bytes([data[-1] ^ 1]))
        self.reject_before_native("Official addon bytes")

    def test_different_checkout_commit_is_refused(self):
        commit_fixture(self.source)
        self.reject_before_native("exact locked source")

    def test_wrong_locked_tree_is_refused(self):
        next(row for row in self.lock["releases"] if row["repository"] == probe.REPOSITORY)["source_tree"] = "a" * 40
        write_json(official.lock_path(self.matrix["bundle_revision"], self.configuration), self.lock)
        self.reject_before_native("exact locked source")

    def test_dirty_checkout_is_refused(self):
        (self.source / probe.SOURCE_FILES[0]).write_text("changed harness")
        self.reject_before_native("checkout must remain clean")

    def test_untracked_checkout_input_is_refused(self):
        (self.source / "unexpected.py").write_text("untracked code")
        self.reject_before_native("checkout must remain clean")

    def test_source_pin_disagreement_is_refused(self):
        next(row for row in self.matrix["addons"] if row["repository"] == probe.REPOSITORY)["source_commit"] = "f" * 40
        write_json(self.configuration / "sfl-addon-release-matrix.json", self.matrix)
        self.reject_before_native("Official source/slug mismatch")

    def test_wrong_core_checkout_source_is_refused(self):
        commit_fixture(self.repository)
        self.reject_before_native("checked-out core candidate")

    def test_wrong_or_unadmitted_runtime_is_refused(self):
        self.args.runtime_label = "folia-26.3-30"
        self.reject_before_native("single pinned Paper")
        self.args.runtime_label = probe.RUNTIME_LABEL
        del self.runtime["ie2_geo_native"]
        write_json(self.configuration / "resource-pack-doctor-runtimes.json", {"runtimes": [self.runtime]})
        self.reject_before_native("single pinned Paper")

    def test_folia_flag_is_refused_even_on_admitted_label(self):
        self.runtime["folia"] = True
        write_json(self.configuration / "resource-pack-doctor-runtimes.json", {"runtimes": [self.runtime]})
        self.reject_before_native("single pinned Paper")

    def test_existing_or_nested_runtime_is_refused(self):
        self.work.mkdir()
        self.reject_before_native("new absent directory")
        self.work.rmdir()
        self.args.work_dir = self.doctor / "nested-server"
        self.reject_before_native("fresh sibling")

    def test_linked_artifact_and_ancestor_are_refused(self):
        linked = self.root / "linked-addon.jar"
        linked.symlink_to(self.addon)
        self.args.ie2_jar = linked
        self.reject_before_native("Linked fixture input")
        self.args.ie2_jar = self.addon
        ancestor = self.root / "linked-parent"
        ancestor.symlink_to(self.doctor.parent, target_is_directory=True)
        self.args.doctor_runtime = ancestor / self.doctor.name
        self.reject_before_native("Linked fixture input")

    def test_setup_java_directory_alias_resolves_before_native_execution(self):
        installation = self.args.java_home
        alias = self.root / "setup-java-home"
        alias.symlink_to(installation, target_is_directory=True)
        self.args.java_home = alias
        report = self.execute()
        self.assertEqual(1, report["actual_case_counts"]["PASS"])
        command = self.native_calls[0]
        self.assertEqual(str(installation.resolve()), command[command.index("--java-home") + 1])
        self.assertEqual(self.original_report, (self.doctor / "identity-coverage.json").read_bytes())

    def test_dangling_java_directory_alias_is_refused_before_native_execution(self):
        alias = self.root / "setup-java-home"
        alias.symlink_to(self.root / "missing-jdk", target_is_directory=True)
        self.args.java_home = alias
        self.reject_before_native("No such file")

    def test_wrong_library_bytes_and_duplicate_library_records_are_refused(self):
        path = self.library_paths["kotlin-stdlib"]
        original = path.read_bytes()
        path.write_bytes(original + b"changed")
        self.reject_before_native("Kotlin library differs")
        path.write_bytes(original)
        self.library_lock["libraries"][1] = deepcopy(self.library_lock["libraries"][0])
        write_json(self.configuration / "doctor-ie2-geo-libraries.json", self.library_lock)
        self.reject_before_native("exactly both Kotlin")

    def test_existing_integrated_report_is_not_replaced(self):
        self.output.write_text("old result")
        with self.assertRaisesRegex(ValueError, "existing integrated"):
            self.execute()
        self.assertEqual("old result", self.output.read_text())
        self.assertEqual([], self.native_calls)

    def test_failed_native_process_cannot_accept_written_receipts(self):
        def failure(command):
            self.native_result(command)
            raise subprocess.CalledProcessError(1, command)
        with self.assertRaises(subprocess.CalledProcessError):
            self.execute(native=failure)
        self.assertEqual([], self.coverage_calls)
        self.assert_no_accepted_report()

    def test_missing_restart_is_refused(self):
        def incomplete(command):
            result = self.native_result(command)
            path = self.work / "release-runtime-evidence.json"
            data = json.loads(path.read_text())
            del data["phases"]["verify"]
            write_json(path, data)
            return result
        with self.assertRaisesRegex(ValueError, "restart phases"):
            self.execute(native=incomplete)
        self.assert_no_accepted_report()

    def test_changed_output_capture_is_refused(self):
        def altered(command):
            result = self.native_result(command)
            (self.work / "plugins/NativeModernizationProbe/native-geo-uranium.bin").write_bytes(b"substituted output")
            return result
        with self.assertRaisesRegex(ValueError, "captured output bytes"):
            self.execute(native=altered)
        self.assert_no_accepted_report()

    def test_wrong_installed_native_core_is_refused(self):
        def altered(command):
            result = self.native_result(command)
            (self.work / "plugins/Slimefun.jar").write_bytes(b"wrong installed core")
            return result
        with self.assertRaisesRegex(ValueError, "different installed runtime artifact"):
            self.execute(native=altered)
        self.assert_no_accepted_report()

    def test_wrong_installed_kotlin_cache_is_refused(self):
        def altered(command):
            result = self.native_result(command)
            path = self.work / "libraries/org/jetbrains/kotlin/kotlin-stdlib/2.3.21/kotlin-stdlib-2.3.21.jar"
            path.write_bytes(b"wrong installed Kotlin cache")
            return result
        with self.assertRaisesRegex(ValueError, "different installed runtime artifact"):
            self.execute(native=altered)
        self.assert_no_accepted_report()

    def test_input_changed_during_native_execution_is_refused(self):
        def altered(command):
            result = self.native_result(command)
            path = self.library_paths["kotlin-reflect"]
            path.write_bytes(path.read_bytes() + b"changed input")
            return result
        with self.assertRaisesRegex(ValueError, "input changed during"):
            self.execute(native=altered)
        self.assert_no_accepted_report()

    def test_changed_probe_source_is_refused_before_import(self):
        def altered(command):
            result = self.native_result(command)
            (self.source / probe.SOURCE_FILES[1]).write_text("different source")
            return result
        with self.assertRaisesRegex(ValueError, "input changed during"):
            self.execute(native=altered)
        self.assert_no_accepted_report()

    def test_modified_broad_coverage_output_is_refused(self):
        def changed(command):
            path = Path(command[command.index("--output") + 1])
            report = json.loads(path.read_text())
            report["rows"][0]["status"] = "PASS"
            write_json(path, report)
        with self.assertRaisesRegex(ValueError, "strict additive importer"):
            self.execute(coverage_side_effect=changed)
        self.assert_no_accepted_report()

    def test_producer_evidence_changed_during_import_is_refused(self):
        def changed(command):
            path = self.work / "release-runtime-evidence.json"
            path.write_text(path.read_text() + " ")
        with self.assertRaisesRegex(ValueError, "producer evidence changed"):
            self.execute(coverage_side_effect=changed)
        self.assert_no_accepted_report()


if __name__ == "__main__":
    unittest.main()
