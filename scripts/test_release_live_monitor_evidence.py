"""Reject stale, incomplete or changed native monitor release evidence offline."""
from __future__ import annotations

from copy import deepcopy
import hashlib
import io
import json
import re
from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch
import zipfile

from scripts import collect_release_runtime_evidence as collector
from scripts import verify_release_live_monitor_evidence as evidence

SOURCE = "a" * 40
VERSION = "4.1.83"
TOKEN = "d9830c9a-c399-4626-a8f8-ded8bbc210b1"


def sha(data):
    return hashlib.sha256(data).hexdigest()


def write_json(path, value):
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_text(json.dumps(value, indent=2) + "\n")


def result_fixture(software, build, phase):
    result = {"schema": 1, "status": "PASS", "token": TOKEN, "phase": phase,
              "core_source": SOURCE, "core_version": VERSION, "software": software,
              "server_version": f"26.3-{build}-fixture", "folia": software == "Folia",
              "two_connected_players": True, "distinct_regions": software == "Folia",
              "native_open_events": 7, "native_spawn_events": 6, "stopped_sessions": 11, "cases": {},
              "automatic_open_repair": {fact: True for fact in evidence.probe.AUTOMATIC_REPAIR_FACTS},
              "knowledge_tome_transfer": {fact: True for fact in evidence.probe.KNOWLEDGE_TOME_FACTS}}
    cases = result["cases"]
    for index in range(2):
        cases[f"persisted_baseline_region_{index}"] = {
            "verified": True, "phase": phase, "player_chest_machine": True}
    cases["disabled"] = {"native_open_and_spawn": True, "zero_observations": True}
    cases["cancelled_spawn"] = {"native_event": True, "zero_admission": True}
    for name, (source, region) in evidence.probe.SOURCE_CASES.items():
        required = ({"MATCH", "PRESENTATION_ONLY_CANDIDATE", "OTHER_DIFFERENCE", "UNKNOWN_ID"}
                    if name == "players" or name.startswith("container_")
                    else {"UNKNOWN_ID"} if name == "replacement" else {"OTHER_DIFFERENCE"})
        cases[name] = {"source": source, "region": region, "native_bytes_preserved": True,
                       "stats": {"completedPasses": 2, "schedulingFailures": 0, "capacityRejections": 0,
                                 "unavailableTargets": 1, "observations": {key: 1 for key in required}}}
        if name == "players":
            cases[name]["stats"]["observations"] = {key: 2 for key in required}
        if source == "MACHINE_MENU":
            cases[name].update(dirty_sequence_unchanged=True, database_row_unchanged=True)
    cases["live_unload"] = {"unload_event": True, "load_event": True, "absent_ticks": 60,
                            "other_player_work_progressed": True, "native_bytes_preserved": True,
                            "source": "DROPPED_ITEM",
                            "stats": {"completedPasses": 1, "schedulingFailures": 0, "capacityRejections": 0,
                                      "observations": {"OTHER_DIFFERENCE": 1}}}
    return result


class LiveMonitorReleaseEvidenceTest(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.addCleanup(self.temp.cleanup)
        self.root = Path(self.temp.name)
        self.collected = self.root / "live-monitor"
        self.collected.mkdir()
        content = io.BytesIO()
        with zipfile.ZipFile(content, "w") as jar:
            jar.writestr("git.properties", f"git.source.commit={SOURCE}\ngit.commit.id={SOURCE}\ngit.build.version={VERSION}\n")
            jar.writestr("plugin.yml", f"name: Slimefun\nversion: {VERSION}\n")
        self.core = self.root / "release.jar"
        self.core.write_bytes(content.getvalue())
        candidate = self.collected / "live-identity-monitor-core"
        candidate.mkdir()
        (candidate / evidence.CORE_NAME).write_bytes(content.getvalue())
        write_json(candidate / "metadata.json", {"schema": 1, "source_commit": SOURCE,
                                                "core_version": VERSION, "core_sha256": sha(content.getvalue())})
        self.run = {"id": 17, "run_attempt": 1, "path": evidence.WORKFLOW,
                    "head_sha": SOURCE, "head_branch": "master", "event": "push",
                    "status": "completed", "conclusion": "success",
                    "repository": {"id": 99, "full_name": collector.REPOSITORY},
                    "head_repository": {"id": 99, "full_name": collector.REPOSITORY}}
        jobs, artifacts = [], []
        for index, (name, job) in enumerate(evidence.ARTIFACT_JOBS.items()):
            jobs.append({"id": 100 + index, "name": job, "run_id": 17, "head_sha": SOURCE,
                         "run_attempt": 1, "status": "completed", "conclusion": "success",
                         "started_at": "2026-12-02T12:00:00Z", "completed_at": "2026-12-02T12:04:00Z"})
            artifacts.append({"id": 200 + index, "name": name, "expired": False,
                              "digest": "sha256:" + "b" * 64, "size_in_bytes": 1000,
                              "created_at": "2026-12-02T12:03:00Z",
                              "workflow_run": {"id": 17, "head_sha": SOURCE, "head_branch": "master",
                                               "repository_id": 99, "head_repository_id": 99}})
        self.jobs = {"total_count": len(jobs), "jobs": jobs}
        self.artifacts = {"total_count": len(artifacts), "artifacts": artifacts}
        write_json(self.collected / "run.json", self.run)
        write_json(self.collected / "jobs.json", self.jobs)
        write_json(self.collected / "artifacts.json", self.artifacts)
        for software, (build, server_sha) in evidence.LANES.items():
            lane = self.lane(software)
            proof = lane / "plugins" / evidence.probe.PLUGIN
            proof.mkdir(parents=True)
            probe = io.BytesIO()
            with zipfile.ZipFile(probe, "w") as jar:
                jar.writestr("plugin.yml", "name: NativeLiveIdentityMonitorProbe\nversion: 1.0.0\n"
                    "main: io.github.wickidcow.validation.NativeLiveIdentityMonitorProbe\n"
                    "api-version: 1.21.11\nfolia-supported: true\ndepend: [Slimefun]\n"
                    "commands:\n  livemonitorprobe:\n    description: Native fixture\n")
                for name in evidence.PROBE_CLASSES:
                    jar.writestr(name, bytes.fromhex("cafebabe00000041") + b"fixture")
            (lane / "plugins" / f"{evidence.probe.PLUGIN}.jar").write_bytes(probe.getvalue())
            baselines = {}
            for name in evidence.BASELINES:
                raw = ("unchanged native bytes " + name).encode()
                (proof / name).write_bytes(raw)
                baselines[name] = sha(raw)
            identities = {}
            for index, name in enumerate(sorted(evidence.IDENTITIES)):
                raw = f"00000000-0000-4000-8000-00000000000{index}".encode()
                (proof / name).write_bytes(raw)
                identities[name] = sha(raw)
            boots = []
            for phase in ("seed", "restart"):
                result = result_fixture(software, build, phase)
                shutdown = {"token": TOKEN, "phase": phase, "server_stopping": True}
                write_json(proof / f"{phase}-result.json", result)
                write_json(proof / f"{phase}-shutdown.json", shutdown)
                console = "\n".join(f"LIVE_MONITOR_PLAYER_READY {name} phase={phase}"
                                    for name in evidence.probe.PLAYERS)
                console += f"\nLIVE_IDENTITY_MONITOR_PASS phase={phase} token={TOKEN}\n"
                clients = "\n".join("LIVE_MONITOR_CLIENT_LOGIN " + name for name in evidence.probe.PLAYERS)
                (lane / f"{phase}-console.log").write_text(console)
                (lane / f"{phase}-clients.log").write_text(clients)
                (lane / f"{phase}-native.log").write_text(console)
                boots.append({"phase": phase, "result": result, "shutdown": shutdown,
                              "normal_shutdown_exit_code": 0,
                              "result_sha256": sha((proof / f"{phase}-result.json").read_bytes()),
                              "shutdown_sha256": sha((proof / f"{phase}-shutdown.json").read_bytes()),
                              "console_sha256": sha((lane / f"{phase}-console.log").read_bytes()),
                              "clients_sha256": sha((lane / f"{phase}-clients.log").read_bytes()),
                              "native_log_sha256": sha((lane / f"{phase}-native.log").read_bytes())})
            write_json(lane / "evidence.json", {
                "schema": 1, "status": "PASS", "source_commit": SOURCE, "core_version": VERSION,
                "core_sha256": sha(content.getvalue()), "software": software, "minecraft": "26.3",
                "build": build, "server_sha256": server_sha, "probe_sha256": sha(probe.getvalue()),
                "client_protocol": "26.1", "client_dependency": "minecraft-protocol@1.68.0",
                "client_lock_sha256": sha((evidence.probe.HERE / "client/package-lock.json").read_bytes()),
                "test_only_protocol_bridge": [{"name": name, "version": "5.12.3", "sha256": checksum,
                    "url": f"https://github.com/ViaVersion/{name}/releases/download/5.12.3/{name}-5.12.3.jar"}
                    for name, checksum in evidence.probe.BRIDGES.items()],
                "fixture_baseline_sha256": baselines, "fixture_identity_sha256": identities, "boots": boots})

    def lane(self, software="Folia"):
        return self.collected / f"native-live-monitor-{software}-26.3"

    def receipt(self, software="Folia"):
        return json.loads((self.lane(software) / "evidence.json").read_text())

    def save(self, value, software="Folia"):
        write_json(self.lane(software) / "evidence.json", value)

    def verify(self):
        return evidence.verify_live_monitor_evidence(self.root, self.core, SOURCE)

    def rejected(self):
        with self.assertRaises((ValueError, RuntimeError, OSError)):
            self.verify()

    def test_exact_core_and_both_native_lanes_are_accepted_without_network_or_process(self):
        with patch.object(collector, "github_bytes", side_effect=AssertionError("network")), \
                patch.object(evidence.probe, "fetch", side_effect=AssertionError("network")), \
                patch.object(evidence.probe.subprocess, "run", side_effect=AssertionError("process")), \
                patch.object(evidence.probe.subprocess, "Popen", side_effect=AssertionError("server")):
            result = self.verify()
        self.assertEqual("PASS_EXACT_RELEASE_LIVE_MONITOR", result["status"])
        self.assertFalse(result["publication_authorization"])
        self.assertEqual({"Paper", "Folia"}, {row["software"] for row in result["lanes"]})
        self.assertEqual(evidence.ARTIFACT_JOBS, collector.LIVE_MONITOR_ARTIFACT_JOBS)
        self.assertEqual(evidence.WORKFLOW, collector.LIVE_MONITOR_WORKFLOW)

    def test_wrong_release_bytes_are_rejected_even_when_evidence_says_pass(self):
        self.core.write_bytes(b"different core")
        self.rejected()

    def test_wrong_embedded_source_cannot_pass_with_matching_metadata_and_bytes(self):
        tested = self.collected / "live-identity-monitor-core" / evidence.CORE_NAME
        raw = io.BytesIO()
        with zipfile.ZipFile(raw, "w") as jar:
            jar.writestr("git.properties", f"git.source.commit={'b'*40}\ngit.commit.id={SOURCE}\ngit.build.version={VERSION}\n")
            jar.writestr("plugin.yml", f"version: {VERSION}\n")
        tested.write_bytes(raw.getvalue())
        self.core.write_bytes(raw.getvalue())
        write_json(tested.parent / "metadata.json", {"schema": 1, "source_commit": SOURCE,
            "core_version": VERSION, "core_sha256": sha(raw.getvalue())})
        self.rejected()

    def test_wrong_or_unfinished_workflow_never_reuses_prior_evidence(self):
        for key, value in (("head_sha", "b" * 40), ("head_branch", "other"), ("event", "pull_request"),
                           ("conclusion", "failure"), ("status", "in_progress"), ("path", collector.NATIVE_WORKFLOW)):
            with self.subTest(field=key):
                run = deepcopy(self.run)
                run[key] = value
                write_json(self.collected / "run.json", run)
                self.rejected()
        write_json(self.collected / "run.json", self.run)

    def test_missing_skipped_or_wrong_attempt_job_is_rejected(self):
        for kind in ("missing", "skipped", "source", "attempt"):
            rows = deepcopy(self.jobs)
            if kind == "missing": rows["jobs"].pop(); rows["total_count"] -= 1
            if kind == "skipped": rows["jobs"][2]["conclusion"] = "skipped"
            if kind == "source": rows["jobs"][1]["head_sha"] = "b" * 40
            if kind == "attempt": rows["jobs"][0]["run_attempt"] = 2
            with self.subTest(kind=kind):
                write_json(self.collected / "jobs.json", rows)
                self.rejected()
        write_json(self.collected / "jobs.json", self.jobs)

    def test_missing_expired_duplicate_or_foreign_artifact_is_rejected(self):
        for kind in ("missing", "expired", "duplicate", "source", "branch"):
            data = deepcopy(self.artifacts)
            if kind == "missing": data["artifacts"].pop(); data["total_count"] -= 1
            if kind == "expired": data["artifacts"][2]["expired"] = True
            if kind == "duplicate": data["artifacts"][2] = deepcopy(data["artifacts"][1])
            if kind == "source": data["artifacts"][1]["workflow_run"]["head_sha"] = "b" * 40
            if kind == "branch": data["artifacts"][1]["workflow_run"]["head_branch"] = "other"
            with self.subTest(kind=kind):
                write_json(self.collected / "artifacts.json", data)
                self.rejected()
        write_json(self.collected / "artifacts.json", self.artifacts)

    def test_each_raw_boot_file_is_bound_to_its_receipt(self):
        lane = self.lane()
        paths = [lane / f"{phase}-{kind}.log" for phase in ("seed", "restart")
                 for kind in ("console", "clients", "native")]
        paths += [lane / "plugins" / evidence.probe.PLUGIN / f"{phase}-{kind}.json"
                  for phase in ("seed", "restart") for kind in ("result", "shutdown")]
        for path in paths:
            original = path.read_bytes()
            with self.subTest(file=path.name):
                path.write_bytes(original + b"changed")
                self.rejected()
            path.write_bytes(original)

    def test_coherently_rehashed_missing_source_case_is_rejected(self):
        data = self.receipt()
        del data["boots"][1]["result"]["cases"]["machine_1"]
        path = self.lane() / "plugins" / evidence.probe.PLUGIN / "restart-result.json"
        write_json(path, data["boots"][1]["result"])
        data["boots"][1]["result_sha256"] = sha(path.read_bytes())
        self.save(data)
        self.rejected()

    def test_rehashed_receipt_cannot_omit_the_automatic_repair_regression(self):
        data = self.receipt()
        del data["boots"][1]["result"]["automatic_open_repair"]
        path = self.lane() / "plugins" / evidence.probe.PLUGIN / "restart-result.json"
        write_json(path, data["boots"][1]["result"])
        data["boots"][1]["result_sha256"] = sha(path.read_bytes())
        self.save(data)
        self.rejected()

    def test_rehashed_receipt_cannot_omit_or_forge_knowledge_tome_evidence(self):
        original = self.receipt()
        path = self.lane() / "plugins" / evidence.probe.PLUGIN / "restart-result.json"
        variants = [None]
        for fact in evidence.probe.KNOWLEDGE_TOME_FACTS:
            for invalid in (False, 1, "true"):
                changed = {name: True for name in evidence.probe.KNOWLEDGE_TOME_FACTS}
                changed[fact] = invalid
                variants.append(changed)
        for variant in variants:
            with self.subTest(variant=variant):
                data = deepcopy(original)
                if variant is None:
                    del data["boots"][1]["result"]["knowledge_tome_transfer"]
                else:
                    data["boots"][1]["result"]["knowledge_tome_transfer"] = variant
                write_json(path, data["boots"][1]["result"])
                data["boots"][1]["result_sha256"] = sha(path.read_bytes())
                self.save(data)
                self.rejected()

    def test_bad_runtime_log_rehashed_into_receipt_remains_fatal(self):
        data = self.receipt()
        path = self.lane() / "restart-native.log"
        path.write_text("Thread failed main thread check\n")
        data["boots"][1]["native_log_sha256"] = sha(path.read_bytes())
        self.save(data)
        self.rejected()

    def test_empty_or_wrong_phase_native_file_log_is_not_positive_evidence(self):
        original = self.receipt()
        path = self.lane() / "restart-native.log"
        for raw in (b"", (self.lane() / "seed-native.log").read_bytes()):
            with self.subTest(raw_length=len(raw)):
                data = deepcopy(original)
                path.write_bytes(raw)
                data["boots"][1]["native_log_sha256"] = sha(raw)
                self.save(data)
                self.rejected()

    def test_wrong_boot_order_token_or_shutdown_is_rejected(self):
        original = self.receipt()
        for kind in ("order", "missing", "token", "shutdown", "core", "server", "client", "bridge"):
            data = deepcopy(original)
            if kind == "order": data["boots"].reverse()
            if kind == "missing": data["boots"].pop()
            if kind == "token": data["boots"][1]["result"]["token"] = "old-token"
            if kind == "shutdown": data["boots"][1]["normal_shutdown_exit_code"] = 1
            if kind == "core": data["core_sha256"] = "d" * 64
            if kind == "server": data["server_sha256"] = "d" * 64
            if kind == "client": data["client_lock_sha256"] = "d" * 64
            if kind == "bridge": data["test_only_protocol_bridge"][0]["sha256"] = "d" * 64
            with self.subTest(kind=kind):
                self.save(data)
                self.rejected()
        self.save(original)

    def test_each_persisted_baseline_must_exist_with_original_bytes(self):
        proof = self.lane() / "plugins" / evidence.probe.PLUGIN
        for name in evidence.BASELINES:
            path = proof / name
            original = path.read_bytes()
            with self.subTest(name=name):
                path.write_bytes(original + b"rewritten")
                self.rejected()
            path.write_bytes(original)
        (proof / "unexpected.bin").write_bytes(b"foreign")
        self.rejected()

    def test_failure_file_or_duplicate_json_key_cannot_hide_behind_pass(self):
        proof = self.lane() / "plugins" / evidence.probe.PLUGIN
        failure = proof / "seed-failure.txt"
        failure.write_text("late failure")
        self.rejected()
        failure.unlink()
        path = self.lane() / "evidence.json"
        path.write_text(path.read_text().replace('"schema": 1,', '"schema": 1, "schema": 1,', 1))
        self.rejected()

    def test_persisted_drop_identity_files_are_required_and_bound_to_original_bytes(self):
        proof = self.lane() / "plugins" / evidence.probe.PLUGIN
        for name in evidence.IDENTITIES:
            path = proof / name
            original = path.read_bytes()
            with self.subTest(name=name, change="missing"):
                path.unlink()
                self.rejected()
            with self.subTest(name=name, change="different_uuid"):
                path.write_text("aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa")
                self.rejected()
            path.write_bytes(original)
        (proof / "unexpected.uuid").write_text("aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa")
        self.rejected()

    def test_rehashed_invalid_or_duplicate_drop_identities_are_rejected(self):
        original = self.receipt()
        proof = self.lane() / "plugins" / evidence.probe.PLUGIN
        path = proof / "drop-1.uuid"
        for raw in (b"not-a-uuid", b"AAAAAAAA-AAAA-4AAA-8AAA-AAAAAAAAAAAA",
                    (proof / "drop-0.uuid").read_bytes()):
            with self.subTest(raw=raw):
                data = deepcopy(original)
                path.write_bytes(raw)
                data["fixture_identity_sha256"][path.name] = sha(raw)
                self.save(data)
                self.rejected()

    def test_identity_hash_map_cannot_omit_or_add_a_persisted_drop(self):
        original = self.receipt()
        for identities in ({}, original["fixture_identity_sha256"] | {"unexpected.uuid": "a" * 64}):
            with self.subTest(names=list(identities)):
                data = deepcopy(original)
                data["fixture_identity_sha256"] = identities
                self.save(data)
                self.rejected()

    def test_changed_probe_bytes_cannot_hide_behind_successful_receipts(self):
        path = self.lane() / "plugins" / f"{evidence.probe.PLUGIN}.jar"
        path.write_bytes(path.read_bytes() + b"replacement")
        self.rejected()

    def test_coherently_rehashed_probe_must_retain_descriptor_classes_and_java21(self):
        path = self.lane() / "plugins" / f"{evidence.probe.PLUGIN}.jar"
        original = path.read_bytes()
        with zipfile.ZipFile(io.BytesIO(original)) as jar:
            entries = {name: jar.read(name) for name in jar.namelist()}
        for kind in ("missing_class", "missing_repair_class", "missing_tome_class", "descriptor", "bytecode"):
            changed = dict(entries)
            if kind == "missing_class": changed.pop(next(iter(evidence.PROBE_CLASSES)))
            if kind == "missing_repair_class": changed.pop("io/github/wickidcow/validation/NativeAutomaticInventoryRepairProbe.class")
            if kind == "missing_tome_class": changed.pop("io/github/wickidcow/validation/NativeKnowledgeTomeProbe.class")
            if kind == "descriptor": changed["plugin.yml"] = changed["plugin.yml"].replace(b"folia-supported: true", b"folia-supported: false")
            if kind == "bytecode": changed[next(iter(evidence.PROBE_CLASSES))] = bytes.fromhex("cafebabe00000045")
            output = io.BytesIO()
            with zipfile.ZipFile(output, "w") as jar:
                for name, value in changed.items(): jar.writestr(name, value)
            path.write_bytes(output.getvalue())
            receipt = self.receipt()
            receipt["probe_sha256"] = sha(output.getvalue())
            self.save(receipt)
            with self.subTest(kind=kind):
                self.rejected()

    def test_workflow_preserves_probe_and_runner_checks_original_hash_after_both_boots(self):
        workflow = (evidence.ROOT / evidence.WORKFLOW).read_text()
        self.assertIn("/native-live-monitor/plugins/NativeLiveIdentityMonitorProbe.jar", workflow)
        self.assertIn("/native-live-monitor/plugins/NativeLiveIdentityMonitorProbe/*.uuid", workflow)
        runner = (evidence.probe.HERE / "run_probe.py").read_text()
        captured = runner.index("probe_sha256 = digest(probe)")
        seed = runner.index('seed = boot(')
        restart = runner.index('restart = boot(')
        checks = [match.start() for match in re.finditer(r'digest\(probe\) == probe_sha256', runner)]
        self.assertTrue(captured < seed < checks[0] < restart < checks[1])

    def test_rehashed_empty_unavailable_or_invented_classifications_are_rejected(self):
        original = self.receipt()
        path = self.lane() / "plugins" / evidence.probe.PLUGIN / "restart-result.json"
        for counts in ({"EMPTY": 100}, {"UNAVAILABLE": 100}, {"INVENTED_MATCH": 1},
                       {"OTHER_DIFFERENCE": 1, "UNAVAILABLE": 1}):
            with self.subTest(counts=counts):
                data = deepcopy(original)
                data["boots"][1]["result"]["cases"]["drop_1"]["stats"]["observations"] = counts
                write_json(path, data["boots"][1]["result"])
                data["boots"][1]["result_sha256"] = sha(path.read_bytes())
                self.save(data)
                self.rejected()

    def test_live_unload_cannot_pass_with_unavailable_or_empty_observations(self):
        original = self.receipt()
        path = self.lane() / "plugins" / evidence.probe.PLUGIN / "restart-result.json"
        for counts in ({"EMPTY": 100}, {"UNAVAILABLE": 100}, {"OTHER_DIFFERENCE": 1, "UNAVAILABLE": 1}):
            with self.subTest(counts=counts):
                data = deepcopy(original)
                data["boots"][1]["result"]["cases"]["live_unload"]["stats"]["observations"] = counts
                write_json(path, data["boots"][1]["result"])
                data["boots"][1]["result_sha256"] = sha(path.read_bytes())
                self.save(data)
                self.rejected()


if __name__ == "__main__":
    unittest.main()
