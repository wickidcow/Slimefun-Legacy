"""Adversarial filesystem and lifecycle tests. Never launches Paper or Java."""
from __future__ import annotations

from copy import deepcopy
from contextlib import redirect_stderr, redirect_stdout
import hashlib
import importlib.util
import io
import json
import os
from pathlib import Path
import subprocess
import sys
import tarfile
import tempfile
import unittest
from unittest.mock import patch


SOURCE = Path(__file__).resolve().parent / "runtime/r135_fluffy_networks/failure_evidence.py"
SPEC = importlib.util.spec_from_file_location("failed_runtime_retention", SOURCE)
if SPEC is None or SPEC.loader is None:
    raise RuntimeError("Cannot load retention implementation")
retention = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(retention)


def digest(raw):
    return hashlib.sha256(raw).hexdigest()


class FailedRuntimeRetentionTest(unittest.TestCase):
    def setUp(self):
        self.temporary = tempfile.TemporaryDirectory()
        self.addCleanup(self.temporary.cleanup)
        self.base = Path(self.temporary.name)
        self.repo = self.base / "repo"
        self.work = self.repo / "build/full-stack-26.3"
        self.output = self.repo / "build/full-stack-26.3-failure-evidence"
        self.work.mkdir(parents=True)
        self.original = b"# exact CRLF before image\r\nenabled: false\r\nother: 9\r\n"
        self.active = self.original.replace(b"enabled: false", b"enabled: true")
        self.runtime_files = {
            retention.CONFIG_PATH: self.active,
            "server.properties": b"level-name=full-stack-smoke-world\nonline-mode=false\n",
            "native-r135.console.log": b"PASS\nStopping server\nAccessing poi chunk off-main\nClosing Server\n",
            "plugins/R135FluffyNetworksProbe/result.txt": b"PASS\nconservation passed before shutdown\n",
            "plugins/R135FluffyNetworksProbe.jar": b"installed synthetic helper bytes",
            "plugins/.paper-remapped/R135FluffyNetworksProbe.jar": b"remapped synthetic helper bytes",
            "plugins/.paper-remapped/index.json": b'{"synthetic":"mapping"}\n',
            "plugins/Slimefun/data/storage.db": b"SQLite format 3\x00synthetic",
            "plugins/Slimefun/data/storage.db-wal": b"synthetic WAL",
            "plugins/Slimefun/data/storage.db-shm": b"synthetic SHM",
            "full-stack-smoke-world/level.dat": b"opaque possibly malformed level NBT\x00",
            "full-stack-smoke-world/dimensions/minecraft/overworld/data/minecraft/world_gen_settings.dat": b"\x1f\x8bmalformed NBT must survive",
            "full-stack-smoke-world/dimensions/minecraft/overworld/region/r.8.8.mca": b"block region\x00",
            "full-stack-smoke-world/dimensions/minecraft/overworld/poi/r.8.8.mca": b"POI region\x01",
            "full-stack-smoke-world/dimensions/minecraft/overworld/entities/r.8.8.mca": b"entities\x02",
            "full-stack-smoke-world/dimensions/minecraft/the_nether/region/r.0.0.mca": b"nether region",
            "versions/26.3/paper.jar": b"patched runtime",
            "libraries/example/dependency.jar": b"runtime dependency",
            "server.jar": b"launcher",
            "native-r135-probe-classes/audit/Probe.class": b"compiled class",
        }
        for name, raw in self.runtime_files.items():
            self.write(self.work / name, raw)
        (self.work / "empty-directory").mkdir()
        for name in retention.KNOWN_FIFOS:
            os.mkfifo(self.work / name)
        for name in retention.SOURCE_PATHS:
            self.write(self.repo / name, ("synthetic exact source: " + name).encode())
        self.bundle = self.repo / "bundle/SF_Addons_1.21.11-26.3.zip"
        self.write(self.bundle, b"opaque exact bundle bytes")
        self.write(self.bundle.with_name("bundle-source.txt"), b"source=workflow-artifact\nrun_id=42\n")
        self.java = self.base / "jdk/bin/java"
        self.write(self.java, b"must never execute this synthetic Java binary")
        self.write(self.java.parent.parent / "release", b'JAVA_VERSION="25.0.5.1"\nIMPLEMENTOR="Eclipse Adoptium"\n')
        self.write(self.java.parent.parent / "lib/modules", b"JDK module image")
        self.evidence = {
            "result": "FAIL", "detail": "native assertions passed before stop",
            "error": "Native runtime failure after completed-log validation",
            "error_type": "RuntimeError", "failure_stage": "completed_log",
            "process": {"started": True, "pid": 1234, "terminated": True, "exit_code": 0, "log_closed": True},
        }
        git = patch.object(retention, "_git_identity", return_value={"checkout_commit": "1" * 40, "checkout_tree": "2" * 40})
        git.start()
        self.addCleanup(git.stop)

    @staticmethod
    def write(path, raw):
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_bytes(raw)

    def capture(self, **overrides):
        args = dict(repo_root=self.repo, java=self.java, bundle=self.bundle,
                    evidence=self.evidence, original_config=self.original)
        args.update(overrides)
        return retention.capture_failure(self.work, **args)

    def archived(self, capture):
        with tarfile.open(capture["archive"], "r:gz") as archive:
            return {item.name: archive.extractfile(item).read() for item in archive if item.isfile()}

    def incomplete(self):
        self.assertFalse((self.output / "runtime-state.tar.gz").exists())
        status = json.loads((self.output / "capture-status.json").read_text())
        self.assertEqual("INCOMPLETE", status["status"])
        self.assertEqual("FAIL", status["runtime_result"])

    def test_full_failed_tree_is_retained_with_independent_member_hashes(self):
        before = deepcopy(self.evidence)
        capture = self.capture()
        self.assertEqual(before, self.evidence)
        self.assertEqual("CAPTURED_FAILURE", capture["status"])
        self.assertEqual("FAIL", capture["runtime_result"])
        self.assertEqual("NOT_DECODED", capture["seed_interpretation"])
        archived = self.archived(capture)
        for name, raw in self.runtime_files.items():
            self.assertEqual(raw, archived["runtime/" + name], name)
            self.assertEqual(raw, (self.work / name).read_bytes(), name)
        for name in retention.SOURCE_PATHS:
            self.assertEqual((self.repo / name).read_bytes(), archived["provenance/source/" + name])
        self.assertEqual(self.bundle.read_bytes(), archived["provenance/bundle/" + self.bundle.name])
        self.assertEqual(self.original, archived["configuration/original-configSFLAddons.yml"])
        context = json.loads(archived["failure-context.json"])
        self.assertEqual(self.evidence, context["evidence"])
        self.assertEqual("POST_PROCESS_EXIT", context["process_state"])
        self.assertEqual(0, context["evidence"]["process"]["exit_code"])
        self.assertIn("not a loaded-class", context["binary_provenance"])
        inventory_raw = Path(capture["inventory"]).read_bytes()
        self.assertEqual(inventory_raw, archived["archive-inventory.json"])
        self.assertEqual(digest(inventory_raw), capture["inventory_sha256"])
        inventory = json.loads(inventory_raw)
        with tarfile.open(capture["archive"], "r:gz") as archive:
            actual = {item.name: item for item in archive}
        self.assertTrue(actual["runtime/empty-directory"].isdir())
        for name, row in inventory["entries"].items():
            if row["type"] == "file":
                self.assertEqual(len(archived[name]), row["bytes"], name)
                self.assertEqual(digest(archived[name]), row["sha256"], name)
            elif row["type"] == "control_fifo":
                self.assertFalse(row["archived"])
                self.assertNotIn(name, actual)
            else:
                self.assertTrue(actual[name].isdir(), name)
        self.assertEqual(digest(Path(capture["archive"]).read_bytes()), capture["archive_sha256"])
        self.assertEqual(digest(Path(capture["manifest"]).read_bytes()), capture["manifest_sha256"])

    def test_original_pass_marker_cannot_become_capture_pass(self):
        capture = self.capture()
        archived = self.archived(capture)
        self.assertTrue(archived["runtime/plugins/R135FluffyNetworksProbe/result.txt"].startswith(b"PASS"))
        context = json.loads(archived["failure-context.json"])
        self.assertEqual("FAIL", context["runtime_result"])
        self.assertEqual("FAIL", context["evidence"]["result"])
        self.evidence["result"] = "PASS"
        self.assertEqual("FAIL", json.loads(self.archived(capture)["failure-context.json"])["evidence"]["result"])

    def test_known_fifos_are_never_opened(self):
        real_open = os.open

        def guarded(path, *args, **kwargs):
            if str(path) in retention.KNOWN_FIFOS:
                raise AssertionError("Control FIFO was opened")
            return real_open(path, *args, **kwargs)

        with patch.object(retention.os, "open", side_effect=guarded):
            self.assertEqual("CAPTURED_FAILURE", self.capture()["status"])

    def test_only_numeric_allowlisted_github_environment_is_recorded(self):
        with patch.dict(os.environ, {"SECRET_TOKEN": "do-not-capture-secret", "GITHUB_RUN_ID": "987",
                                     "GITHUB_RUN_ATTEMPT": "do-not-capture-invalid-value"}):
            capture = self.capture()
        archived = self.archived(capture)
        context = json.loads(archived["failure-context.json"])
        self.assertEqual({"GITHUB_RUN_ID": "987"}, context["github"])
        for raw in archived.values():
            self.assertNotIn(b"do-not-capture-secret", raw)
            self.assertNotIn(b"do-not-capture-invalid-value", raw)

    def test_prelaunch_failure_is_explicit_and_has_no_claimed_process(self):
        self.evidence["process"] = {"started": False, "pid": None, "terminated": False,
                                    "exit_code": None, "log_closed": True}
        self.evidence["failure_stage"] = "launch"
        capture = self.capture()
        self.assertEqual("PRELAUNCH_FAILURE_NO_PROCESS", capture["process_state"])

    def test_live_open_or_invalid_lifecycle_is_rejected_before_output(self):
        for key, value in (("terminated", False), ("log_closed", False), ("started", "yes"),
                           ("pid", None), ("pid", True), ("exit_code", None), ("exit_code", False)):
            with self.subTest(field=key, value=value):
                bad = deepcopy(self.evidence)
                bad["process"][key] = value
                with self.assertRaises(retention.RetentionError):
                    self.capture(evidence=bad)
                self.assertFalse(self.output.exists())

    def test_pass_missing_failure_and_non_json_metadata_are_not_accepted(self):
        for change in ({"result": "PASS"}, {"error": ""}, {"error_type": None},
                       {"failure_stage": ""}, {"unexpected": float("nan")}):
            with self.subTest(change=change):
                bad = {**self.evidence, **change}
                with self.assertRaises((retention.RetentionError, ValueError)):
                    self.capture(evidence=bad)
                self.assertFalse(self.output.exists())

    def test_unstarted_process_cannot_claim_pid_or_exit(self):
        for key, value in (("pid", 1), ("exit_code", 1), ("terminated", True)):
            bad = deepcopy(self.evidence)
            bad["process"] = {"started": False, "pid": None, "terminated": False, "exit_code": None, "log_closed": True}
            bad["process"][key] = value
            with self.assertRaises(retention.RetentionError):
                self.capture(evidence=bad)

    def test_other_runtime_path_and_external_bundle_are_refused(self):
        for target in (self.repo / "build/full-stack-1.21.11", self.base / "production/full-stack-26.3"):
            with self.assertRaises(retention.RetentionError):
                retention.capture_failure(target, repo_root=self.repo, java=self.java, bundle=self.bundle,
                                          evidence=self.evidence, original_config=self.original)
        external = self.base / "outside-bundle.zip"
        external.write_bytes(b"outside secret")
        with self.assertRaises(retention.RetentionError):
            self.capture(bundle=external)
        self.assertFalse(self.output.exists())

    def test_symlinked_build_ancestor_is_refused(self):
        build = self.repo / "build"
        actual = self.repo / "actual-build"
        build.rename(actual)
        build.symlink_to(actual, target_is_directory=True)
        with self.assertRaises(OSError):
            self.capture()
        self.assertFalse(self.output.exists())

    def test_runtime_symlink_file_is_rejected_without_reading_target(self):
        external = self.base / "secret.txt"
        external.write_bytes(b"outside secret bytes")
        (self.work / "escape").symlink_to(external)
        with self.assertRaisesRegex(retention.RetentionError, "Symlink"):
            self.capture()
        self.incomplete()
        self.assertEqual(b"outside secret bytes", external.read_bytes())

    def test_runtime_symlink_directory_is_rejected(self):
        outside = self.base / "external-directory"
        outside.mkdir()
        self.write(outside / "secret", b"private content")
        (self.work / "escape").symlink_to(outside, target_is_directory=True)
        with self.assertRaisesRegex(retention.RetentionError, "Symlink"):
            self.capture()
        self.incomplete()

    def test_hardlinked_runtime_file_is_rejected(self):
        external = self.base / "secret.txt"
        external.write_bytes(b"outside hardlink content")
        os.link(external, self.work / "linked")
        with self.assertRaisesRegex(retention.RetentionError, "Hard-linked"):
            self.capture()
        self.incomplete()

    def test_unexpected_fifo_and_nested_named_fifo_are_rejected(self):
        for relative in ("unexpected.pipe", "plugins/first.stdin"):
            os.mkfifo(self.work / relative)
            with self.assertRaisesRegex(retention.RetentionError, "special entry"):
                self.capture()
            self.incomplete()
            # Separate observation required; recreate only the synthetic test fixture output.
            import shutil
            shutil.rmtree(self.output)
            (self.work / relative).unlink()

    def test_entry_and_byte_caps_report_incomplete(self):
        for field, limit in (("MAX_ENTRIES", 3), ("MAX_TOTAL_BYTES", 8)):
            with self.subTest(field=field), patch.object(retention, field, limit):
                with self.assertRaisesRegex(retention.RetentionError, "limit"):
                    self.capture()
                self.incomplete()
            import shutil
            shutil.rmtree(self.output)

    def test_source_symlink_is_not_read(self):
        source = self.repo / retention.SOURCE_PATHS[0]
        source.unlink()
        external = self.base / "source-secret"
        external.write_bytes(b"secret cannot be archived")
        source.symlink_to(external)
        with self.assertRaisesRegex(retention.RetentionError, "regular"):
            self.capture()
        self.incomplete()
        with tarfile.open(self.output / "runtime-state.tar.gz.partial", "r:gz") as archive:
            self.assertNotIn("provenance/source/" + retention.SOURCE_PATHS[0], archive.getnames())

    def test_hardlinked_jdk_modules_rejects_capture(self):
        modules = self.java.parent.parent / "lib/modules"
        os.link(modules, self.base / "second-modules-name")
        with self.assertRaisesRegex(retention.RetentionError, "Hard-linked"):
            self.capture()
        self.incomplete()

    def test_jdk_home_alias_retains_requested_and_resolved_identity(self):
        actual = self.java.parent.parent
        alias = self.base / "hostedtoolcache/Java_Temurin-Hotspot_jdk/25.0.5-2/x64"
        alias.parent.mkdir(parents=True)
        alias.symlink_to(actual, target_is_directory=True)
        capture = self.capture(java=alias / "bin/java")
        archived = self.archived(capture)
        identity = json.loads(archived["provenance/jdk/identity.json"])
        self.assertEqual(str(alias / "bin/java"), identity["java_path"])
        self.assertEqual(str(alias), identity["requested_home"])
        self.assertEqual(str(actual), identity["resolved_home"])
        self.assertEqual(str(self.java), identity["resolved_java_path"])
        self.assertEqual(digest(self.java.read_bytes()), identity["java"]["sha256"])
        self.assertEqual((actual / "release").read_bytes(), archived["provenance/jdk/release"])
        for name, raw in self.runtime_files.items():
            self.assertEqual(raw, archived["runtime/" + name])
        self.assertEqual("CAPTURED_FAILURE", capture["status"])

    def test_jdk_alias_retarget_during_identity_read_rejects_capture(self):
        alias = self.base / "x64"
        alias.symlink_to(self.java.parent.parent, target_is_directory=True)
        replacement = self.base / "replacement-jdk"
        replacement.mkdir()
        original = retention._hash_file

        def retarget(fd, relative, *args, **kwargs):
            result = original(fd, relative, *args, **kwargs)
            if relative == "bin/java":
                alias.unlink()
                alias.symlink_to(replacement, target_is_directory=True)
            return result

        with patch.object(retention, "_hash_file", side_effect=retarget):
            with self.assertRaisesRegex(retention.RetentionError, "JDK home alias target changed"):
                self.capture(java=alias / "bin/java")
        self.incomplete()

    def test_resolved_jdk_root_replacement_rejects_capture(self):
        actual = self.java.parent.parent
        moved = self.base / "original-jdk-moved"
        original = retention._hash_file

        def replace(fd, relative, *args, **kwargs):
            result = original(fd, relative, *args, **kwargs)
            if relative == "bin/java":
                actual.rename(moved)
                actual.mkdir()
            return result

        with patch.object(retention, "_hash_file", side_effect=replace):
            with self.assertRaisesRegex(retention.RetentionError, "directory path was replaced"):
                self.capture()
        self.incomplete()

    def test_jdk_home_alias_does_not_allow_symlinked_jdk_files(self):
        import shutil
        alias = self.base / "x64"
        alias.symlink_to(self.java.parent.parent, target_is_directory=True)
        external = self.base / "outside-jdk-secret"
        external.write_bytes(b"outside bytes must not be archived")
        for relative in ("bin/java", "lib/modules", "release"):
            with self.subTest(relative=relative):
                target = self.java.parent.parent / relative
                original = target.read_bytes()
                target.unlink()
                target.symlink_to(external)
                with self.assertRaisesRegex(retention.RetentionError, "regular"):
                    self.capture(java=alias / "bin/java")
                self.incomplete()
                self.assertFalse((self.output / "runtime-state.tar.gz.partial").exists())
                target.unlink()
                target.write_bytes(original)
                shutil.rmtree(self.output)

    def test_jdk_home_alias_does_not_allow_symlinked_jdk_subdirectories(self):
        actual = self.java.parent.parent
        alias = self.base / "x64"
        alias.symlink_to(actual, target_is_directory=True)
        (actual / "lib").rename(self.base / "outside-jdk-lib")
        (actual / "lib").symlink_to(self.base / "outside-jdk-lib", target_is_directory=True)
        with self.assertRaises(OSError):
            self.capture(java=alias / "bin/java")
        self.incomplete()

    def test_existing_capture_is_never_overwritten(self):
        capture = self.capture()
        snapshots = {name: (self.output / name).read_bytes() for name in
                     ("runtime-state.tar.gz", "archive-inventory.json", "manifest.json", "capture-status.json")}
        with self.assertRaises(FileExistsError):
            self.capture()
        for name, raw in snapshots.items():
            self.assertEqual(raw, (self.output / name).read_bytes())
        self.assertEqual(capture["archive_sha256"], digest(snapshots["runtime-state.tar.gz"]))

    def test_runtime_inventory_change_prevents_final_publication(self):
        original = retention._Archive.file
        changed = False

        def mutate(writer, name, *args, **kwargs):
            nonlocal changed
            original(writer, name, *args, **kwargs)
            if name.startswith("runtime/") and not changed:
                self.write(self.work / "late-file", b"after inventory")
                changed = True

        with patch.object(retention._Archive, "file", new=mutate):
            with self.assertRaisesRegex(retention.RetentionError, "inventory"):
                self.capture()
        self.incomplete()
        self.assertEqual(b"after inventory", (self.work / "late-file").read_bytes())

    def test_file_mutation_during_safe_read_is_detected(self):
        target = self.work / "mutable"
        target.write_bytes(b"before")
        with retention._absolute_directory(self.work) as fd:
            with self.assertRaisesRegex(retention.RetentionError, "changed while reading"):
                with retention._regular_file(fd, "mutable") as (stream, _):
                    self.assertEqual(b"before", stream.read())
                    target.write_bytes(b"AFTER!")

    def test_renamed_build_parent_cannot_publish_under_a_replacement_path(self):
        original = retention._Archive.file
        moved = self.repo / "moved-build"
        changed = False

        def move_parent(writer, name, *args, **kwargs):
            nonlocal changed
            original(writer, name, *args, **kwargs)
            if name.startswith("runtime/") and not changed:
                (self.repo / "build").rename(moved)
                (self.repo / "build/full-stack-26.3").mkdir(parents=True)
                changed = True

        with patch.object(retention._Archive, "file", new=move_parent):
            with self.assertRaisesRegex(retention.RetentionError, "directory path was replaced"):
                self.capture()
        actual_output = moved / self.output.name
        self.assertFalse((actual_output / "runtime-state.tar.gz").exists())
        self.assertEqual("INCOMPLETE", json.loads((actual_output / "capture-status.json").read_text())["status"])

    def test_regular_file_replaced_by_symlink_at_open_is_not_followed(self):
        target = self.work / "switch-at-open"
        target.write_bytes(b"original regular bytes")
        external = self.base / "outside-secret"
        external.write_bytes(b"outside content must not be read")
        real_open = os.open
        changed = False

        def switch(name, flags, *args, **kwargs):
            nonlocal changed
            if name == "switch-at-open" and not changed:
                target.unlink()
                target.symlink_to(external)
                changed = True
            return real_open(name, flags, *args, **kwargs)

        with patch.object(retention.os, "open", side_effect=switch):
            with self.assertRaises(OSError):
                self.capture()
        self.incomplete()
        self.assertEqual(b"outside content must not be read", external.read_bytes())

    def test_archive_verification_error_prevents_final_publication(self):
        with patch.object(retention, "_verify_archive", side_effect=retention.RetentionError("corrupt archive")):
            with self.assertRaisesRegex(retention.RetentionError, "corrupt archive"):
                self.capture()
        self.incomplete()
        self.assertTrue((self.output / "runtime-state.tar.gz.partial").is_file())

    def test_missing_optional_bundle_source_is_explicit(self):
        self.bundle.with_name("bundle-source.txt").unlink()
        capture = self.capture()
        context = json.loads(self.archived(capture)["failure-context.json"])
        self.assertEqual("ABSENT", context["bundle_source_text"])

    def test_restoration_records_original_equality_without_changing_archive(self):
        capture = self.capture()
        archive_before = Path(capture["archive"]).read_bytes()
        inventory_before = Path(capture["inventory"]).read_bytes()
        manifest_before = capture["manifest_sha256"]
        (self.work / retention.CONFIG_PATH).write_bytes(self.original)
        restored = retention.finalize_restoration(capture, self.work, self.original)
        self.assertEqual("RESTORED_MATCH", restored["status"])
        self.assertTrue(restored["original_equal"])
        self.assertEqual(digest(self.original), restored["restored_sha256"])
        self.assertEqual(self.original, Path(restored["restored_config"]).read_bytes())
        self.assertEqual(archive_before, Path(capture["archive"]).read_bytes())
        self.assertEqual(inventory_before, Path(capture["inventory"]).read_bytes())
        self.assertNotEqual(manifest_before, capture["manifest_sha256"])
        self.assertEqual(digest(Path(capture["manifest"]).read_bytes()), capture["manifest_sha256"])
        self.assertEqual(capture["manifest_sha256"], restored["manifest_sha256"])
        envelope = json.loads(Path(capture["manifest"]).read_text())
        self.assertEqual("RESTORED_MATCH", envelope["restoration"]["status"])
        self.assertEqual(self.active, self.archived(capture)["runtime/" + retention.CONFIG_PATH])
        self.assertEqual("RESTORED_MATCH", json.loads((self.output / "capture-status.json").read_text())["restoration"]["status"])

    def test_unrestored_configuration_is_recorded_as_mismatch(self):
        capture = self.capture()
        restored = retention.finalize_restoration(capture, self.work, self.original)
        self.assertEqual("RESTORED_MISMATCH", restored["status"])
        self.assertFalse(restored["original_equal"])
        self.assertEqual(self.active, (self.work / retention.CONFIG_PATH).read_bytes())

    def test_no_original_config_is_not_claimed_restored(self):
        capture = self.capture(original_config=None)
        restored = retention.finalize_restoration(capture, self.work, None)
        self.assertEqual("NO_ORIGINAL_PROVIDED", restored["status"])
        self.assertIsNone(restored["original_equal"])

    def test_wrong_original_configuration_is_refused(self):
        capture = self.capture()
        with self.assertRaisesRegex(retention.RetentionError, "differs from frozen"):
            retention.finalize_restoration(capture, self.work, b"different")
        self.assertFalse((self.output / "restoration.json").exists())

    def test_changed_archive_is_not_claimed_unchanged(self):
        capture = self.capture()
        with Path(capture["archive"]).open("ab") as stream:
            stream.write(b"changed")
        with self.assertRaisesRegex(retention.RetentionError, "archive changed"):
            retention.finalize_restoration(capture, self.work, self.original)
        self.assertFalse((self.output / "restoration.json").exists())

    def test_restoration_cannot_follow_external_config_symlink(self):
        capture = self.capture()
        config = self.work / retention.CONFIG_PATH
        config.unlink()
        external = self.base / "restoration-secret"
        external.write_bytes(b"not the synthetic config")
        config.symlink_to(external)
        with self.assertRaisesRegex(retention.RetentionError, "regular"):
            retention.finalize_restoration(capture, self.work, self.original)
        self.assertFalse((self.output / "restored-configSFLAddons.yml").exists())

    def test_replaced_runtime_directory_is_not_accepted_as_restored(self):
        capture = self.capture()
        self.work.rename(self.work.with_name("original-runtime"))
        self.write(self.work / retention.CONFIG_PATH, self.original)
        with self.assertRaisesRegex(retention.RetentionError, "runtime directory was replaced"):
            retention.finalize_restoration(capture, self.work, self.original)
        self.assertFalse((self.output / "restored-configSFLAddons.yml").exists())

    def test_second_restoration_cannot_replace_first_snapshot(self):
        capture = self.capture()
        (self.work / retention.CONFIG_PATH).write_bytes(self.original)
        retention.finalize_restoration(capture, self.work, self.original)
        first = (self.output / "restoration.json").read_bytes()
        (self.work / retention.CONFIG_PATH).write_bytes(b"late change")
        with self.assertRaises(FileExistsError):
            retention.finalize_restoration(capture, self.work, self.original)
        self.assertEqual(first, (self.output / "restoration.json").read_bytes())
        self.assertEqual(self.original, (self.output / "restored-configSFLAddons.yml").read_bytes())

    def test_real_runner_and_collector_preserve_failed_lifecycle_and_restoration(self):
        """Join real implementations; replace only Java, using real temporary Git identity."""
        alias = self.base / "hostedtoolcache/Java_Temurin-Hotspot_jdk/25.0.5-2/x64"
        alias.parent.mkdir(parents=True)
        alias.symlink_to(self.java.parent.parent, target_is_directory=True)
        self.java = alias / "bin/java"
        runner_source = SOURCE.with_name("run_probe.py")
        fixture_here = self.repo / "scripts/runtime/r135_fluffy_networks"
        (fixture_here / "run_probe.py").write_bytes(runner_source.read_bytes())
        (fixture_here / "failure_evidence.py").write_bytes(SOURCE.read_bytes())
        subprocess.run(["git", "init", "--quiet", str(self.repo)], check=True, capture_output=True)
        subprocess.run(["git", "-C", str(self.repo), "add", "--", *retention.SOURCE_PATHS],
                       check=True, capture_output=True)
        subprocess.run(["git", "-C", str(self.repo), "-c", "core.hooksPath=/dev/null",
                        "-c", "commit.gpgSign=false", "-c", "user.name=Retention test",
                        "-c", "user.email=retention-test@example.invalid",
                        "commit", "--quiet", "-m", "Synthetic retention source fixture"],
                       check=True, capture_output=True)
        identity = subprocess.run(["git", "-C", str(self.repo), "rev-parse", "HEAD", "HEAD^{tree}"],
                                  check=True, capture_output=True, text=True).stdout.splitlines()
        spec = importlib.util.spec_from_file_location("joined_retention_runner", fixture_here / "run_probe.py")
        if spec is None or spec.loader is None:
            self.fail("Cannot load actual runner")
        probe = importlib.util.module_from_spec(spec)
        spec.loader.exec_module(probe)
        config = self.work / retention.CONFIG_PATH
        config.write_bytes(self.original)
        result_file = self.work / "plugins/R135FluffyNetworksProbe/result.txt"
        result_file.unlink()
        evidence = {
            "schema": 1, "status": "STARTED", "bundle_revision": 160,
            "expected_core_version": "4.1.83",
            "tested_addons": {"wickidcow/SF_FluffyMachines": {"jar": "SF_FluffyMachines26.2.26.jar"}},
        }
        commands, sequence, child, before_restore = [], [], {}, {}
        case = self

        class InputPipe:
            closed = False

            def write(self, command):
                commands.append(command)
                output = child["output"]
                if command == "r135probe run\n":
                    result_file.write_text("PASS\nall native assertions passed\n")
                    output.write("R135_INTEGRATION_RESULT PASS\n")
                elif command == "stop\n":
                    sequence.append("stop")
                    output.write("[03:45:53 INFO]: Stopping server\n")
                else:
                    case.fail("Unexpected native command")
                output.flush()

            def flush(self):
                pass

            def close(self):
                self.closed = True

        class FakeProcess:
            pid = 54321
            returncode = None
            stdin = InputPipe()

            def poll(self):
                return self.returncode

            def wait(self, *, timeout):
                case.assertEqual(90, timeout)
                case.assertEqual("stop\n", commands[-1])
                output = child["output"]
                case.assertFalse(output.closed)
                output.write("[03:45:54 ERROR]: Thread failed main thread check: Accessing poi chunk off-main\n")
                output.write("java.lang.IllegalStateException: synthetic retained shutdown signature\n")
                output.write("[03:46:03 INFO]: Closing Server\n")
                output.flush()
                self.returncode = 0
                sequence.append("exit")
                return 0

            def kill(self):
                case.fail("Normal fake exit must not be killed")

        real_popen, real_mkdir, real_open = subprocess.Popen, os.mkdir, os.open
        git_reads = []

        def launch(command, *args, **kwargs):
            if command[0] == "git":
                git_reads.append(command)
                return real_popen(command, *args, **kwargs)
            self.assertEqual(str(self.java), command[0])
            self.assertEqual(self.work, kwargs["cwd"])
            self.assertEqual(self.active, config.read_bytes())
            output = kwargs["stdout"]
            child.update(process=FakeProcess(), output=output)
            output.write("[03:45:30 INFO]: Done (1.0s)!\nR135 native integration probe ready\n")
            output.flush()
            return child["process"]

        def observe_directory(path, *args, **kwargs):
            if path == self.output.name:
                self.assertEqual(0, child["process"].poll())
                self.assertTrue(child["output"].closed)
                self.assertTrue(child["process"].stdin.closed)
                self.assertEqual(self.active, config.read_bytes())
                sequence.append("capture")
            return real_mkdir(path, *args, **kwargs)

        def observe_open(path, flags, *args, **kwargs):
            if path == "restored-configSFLAddons.yml" and flags & os.O_WRONLY:
                self.assertEqual(self.original, config.read_bytes())
                before_restore["archive"] = (self.output / "runtime-state.tar.gz").read_bytes()
                before_restore["inventory"] = (self.output / "archive-inventory.json").read_bytes()
                before_restore["manifest_sha256"] = digest((self.output / "manifest.json").read_bytes())
                sequence.append("restoration")
            return real_open(path, flags, *args, **kwargs)

        previous_cwd = Path.cwd()
        try:
            os.chdir(self.repo)
            with patch.object(subprocess, "Popen", side_effect=launch), \
                    patch.object(os, "mkdir", side_effect=observe_directory), \
                    patch.object(os, "open", side_effect=observe_open), patch.dict(sys.modules), \
                    redirect_stdout(io.StringIO()), redirect_stderr(io.StringIO()):
                with self.assertRaisesRegex(RuntimeError, "recorded a runtime failure"):
                    probe.execute_probe(self.work, self.java, self.bundle, evidence, 1, True, True)
        finally:
            os.chdir(previous_cwd)
        self.assertEqual(["r135probe run\n", "stop\n"], commands)
        self.assertEqual(["stop", "exit", "capture", "restoration"], sequence)
        self.assertEqual(1, len(git_reads))
        self.assertIn("rev-parse", git_reads[0])
        final = json.loads((self.work / "native-r135-result.json").read_text())
        self.assertEqual("FAIL", final["result"])
        self.assertEqual("PASS", final["probe_reported_result"])
        self.assertEqual("COMPLETED_LOG_VALIDATION", final["failure_stage"])
        self.assertTrue(final["process"]["terminated"])
        self.assertTrue(final["process"]["log_closed"])
        self.assertEqual(0, final["process"]["exit_code"])
        capture = final["failure_retention"]
        self.assertEqual("CAPTURED_FAILURE", capture["status"])
        self.assertEqual("RESTORED_MATCH", capture["restoration"]["status"])
        self.assertTrue(capture["restoration"]["original_equal"])
        self.assertEqual(self.original, config.read_bytes())
        self.assertEqual(self.original, Path(capture["restoration"]["restored_config"]).read_bytes())
        self.assertEqual(before_restore["archive"], Path(capture["archive"]).read_bytes())
        self.assertEqual(before_restore["inventory"], Path(capture["inventory"]).read_bytes())
        self.assertNotEqual(before_restore["manifest_sha256"], capture["manifest_sha256"])
        self.assertEqual(digest(Path(capture["manifest"]).read_bytes()), capture["manifest_sha256"])
        self.assertEqual(capture["manifest_sha256"], capture["restoration"]["manifest_sha256"])
        archived = self.archived(capture)
        self.assertEqual(self.active, archived["runtime/" + retention.CONFIG_PATH])
        self.assertEqual(self.original, archived["configuration/original-configSFLAddons.yml"])
        self.assertIn(b"Accessing poi chunk off-main", archived["runtime/native-r135.console.log"])
        self.assertIn(b"Closing Server", archived["runtime/native-r135.console.log"])
        context = json.loads(archived["failure-context.json"])
        self.assertEqual("FAIL", context["evidence"]["result"])
        self.assertEqual("PASS", context["evidence"]["probe_reported_result"])
        self.assertEqual(identity, [context["source"]["checkout_commit"], context["source"]["checkout_tree"]])
        self.assertEqual(final["server_log_sha256"], digest(archived["runtime/native-r135.console.log"]))


if __name__ == "__main__":
    unittest.main()
