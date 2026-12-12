"""Reject incomplete, stale, synthetic-only or wrong-source native monitor receipts."""
from __future__ import annotations

import copy
import importlib.util
import json
from pathlib import Path
import tempfile
import unittest

PATH = Path(__file__).parent / "runtime/live_identity_monitor/run_probe.py"
SPEC = importlib.util.spec_from_file_location("native_live_monitor_probe", PATH)
probe = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(probe)


class NativeLiveMonitorReceiptTest(unittest.TestCase):
    def setUp(self):
        self.args = dict(source="a" * 40, version="4.1.82", software="Folia", build="30",
                         token="d9830c9a-c399-4626-a8f8-ded8bbc210b1", phase="seed")
        self.data = {"schema": 1, "status": "PASS", "token": self.args["token"], "phase": "seed",
                     "core_source": self.args["source"], "core_version": "4.1.82", "software": "Folia",
                     "server_version": "26.3-30-fixture", "folia": True, "two_connected_players": True,
                     "distinct_regions": True, "native_open_events": 7, "native_spawn_events": 6,
                     "stopped_sessions": 11, "cases": {},
                     "automatic_open_repair": {fact: True for fact in probe.AUTOMATIC_REPAIR_FACTS},
                     "knowledge_tome_transfer": {fact: True for fact in probe.KNOWLEDGE_TOME_FACTS}}
        cases = self.data["cases"]
        for index in range(2):
            cases[f"persisted_baseline_region_{index}"] = {
                "verified": True, "phase": "seed", "player_chest_machine": True}
        cases["disabled"] = {"native_open_and_spawn": True, "zero_observations": True}
        cases["cancelled_spawn"] = {"native_event": True, "zero_admission": True}
        for name, (source, index) in probe.SOURCE_CASES.items():
            cases[name] = {"source": source, "region": index, "native_bytes_preserved": True,
                           "stats": {"completedPasses": 2 if name == "players" else 1,
                                     "schedulingFailures": 0, "capacityRejections": 0,
                                     "unavailableTargets": 1 if name in ("replacement", "retirement") else 0,
                                     "observations": {expected: 2 if name == "players" else 1
                                                      for expected in probe.EXPECTED_CLASSIFICATIONS[name]}}}
            if source == "MACHINE_MENU":
                cases[name].update(dirty_sequence_unchanged=True, database_row_unchanged=True)
        cases["live_unload"] = {"source": "DROPPED_ITEM",
                                "stats": {"completedPasses": 1, "schedulingFailures": 0,
                                          "capacityRejections": 0, "observations": {"OTHER_DIFFERENCE": 1}},
                                "unload_event": True, "load_event": True, "absent_ticks": 60,
                                "other_player_work_progressed": True, "native_bytes_preserved": True}

    def validate(self):
        probe.validate_result(self.data, **self.args)

    def rejected(self):
        with self.assertRaises(RuntimeError):
            self.validate()

    def test_complete_native_receipt_is_accepted(self):
        self.validate()

    def test_automatic_open_repair_phase_is_mandatory(self):
        del self.data["automatic_open_repair"]
        self.rejected()

    def test_knowledge_tome_phase_is_mandatory(self):
        del self.data["knowledge_tome_transfer"]
        self.rejected()

    def test_knowledge_tome_requires_every_native_fact(self):
        original = copy.deepcopy(self.data)
        for fact in probe.KNOWLEDGE_TOME_FACTS:
            for value in (False, 1, "true", None):
                with self.subTest(fact=fact, value=value):
                    self.data = copy.deepcopy(original)
                    self.data["knowledge_tome_transfer"][fact] = value
                    self.rejected()
            with self.subTest(missing=fact):
                self.data = copy.deepcopy(original)
                del self.data["knowledge_tome_transfer"][fact]
                self.rejected()

    def test_automatic_open_repair_requires_every_native_fact(self):
        original = copy.deepcopy(self.data)
        for fact in probe.AUTOMATIC_REPAIR_FACTS:
            for value in (False, 1, "true", None):
                with self.subTest(fact=fact, value=value):
                    self.data = copy.deepcopy(original)
                    self.data["automatic_open_repair"][fact] = value
                    self.rejected()
            with self.subTest(missing=fact):
                self.data = copy.deepcopy(original)
                del self.data["automatic_open_repair"][fact]
                self.rejected()

    def test_every_source_region_case_is_mandatory(self):
        original = copy.deepcopy(self.data)
        for name in probe.CASES:
            with self.subTest(case=name):
                self.data = copy.deepcopy(original)
                del self.data["cases"][name]
                self.rejected()

    def test_wrong_source_or_version_is_rejected(self):
        self.data["core_source"] = "b" * 40
        self.rejected()
        self.data["core_source"] = self.args["source"]
        self.data["core_version"] = "4.1.81"
        self.rejected()

    def test_wrong_token_or_old_boot_is_rejected(self):
        self.data["token"] = "old-token"
        self.rejected()
        self.data["token"] = self.args["token"]
        self.data["phase"] = "restart"
        self.rejected()

    def test_wrong_platform_or_build_is_rejected(self):
        self.data["server_version"] = "26.3-3-fixture"
        self.rejected()
        self.data["server_version"] = "26.3-30-fixture"
        self.data["software"] = "Paper"
        self.rejected()

    def test_one_player_or_shared_region_is_rejected(self):
        self.data["two_connected_players"] = False
        self.rejected()
        self.data["two_connected_players"] = True
        self.data["distinct_regions"] = False
        self.rejected()

    def test_fake_events_without_native_counts_are_rejected(self):
        self.data["native_open_events"] = 0
        self.rejected()
        self.data["native_open_events"] = 7
        self.data["native_spawn_events"] = 0
        self.rejected()

    def test_incomplete_stop_cycle_is_rejected(self):
        self.data["stopped_sessions"] = 10
        self.rejected()

    def test_wrong_source_or_region_receipt_is_rejected(self):
        self.data["cases"]["container_1"]["region"] = 0
        self.rejected()
        self.data["cases"]["container_1"]["region"] = 1
        self.data["cases"]["machine_1"]["source"] = "ACCESSED_CONTAINER"
        self.rejected()

    def test_unobserved_native_source_is_rejected(self):
        self.data["cases"]["drop_0"]["stats"]["completedPasses"] = 0
        self.rejected()
        self.data["cases"]["drop_0"]["stats"]["completedPasses"] = 1
        self.data["cases"]["drop_0"]["stats"]["observations"] = {}
        self.rejected()

    def test_empty_or_unavailable_only_never_proves_a_seeded_source(self):
        original = copy.deepcopy(self.data)
        for name in probe.EXPECTED_CLASSIFICATIONS:
            for counts in ({"EMPTY": 54}, {"UNAVAILABLE": 54}, {"NOT_SLIMEFUN": 54},
                           {"EMPTY": 53, "UNAVAILABLE": 1}):
                with self.subTest(case=name, counts=counts):
                    self.data = copy.deepcopy(original)
                    self.data["cases"][name]["stats"]["observations"] = counts
                    self.rejected()

    def test_each_expected_native_classification_is_mandatory(self):
        original = copy.deepcopy(self.data)
        for name, expected in probe.EXPECTED_CLASSIFICATIONS.items():
            for classification in expected:
                with self.subTest(case=name, classification=classification):
                    self.data = copy.deepcopy(original)
                    self.data["cases"][name]["stats"]["observations"].pop(classification)
                    self.rejected()

    def test_unrecognized_observation_label_is_rejected_even_if_zero(self):
        self.data["cases"]["drop_0"]["stats"]["observations"]["INVENTED_PASS"] = 0
        self.rejected()

    def test_unavailable_is_rejected_even_with_expected_classifications(self):
        original = copy.deepcopy(self.data)
        for name in probe.EXPECTED_CLASSIFICATIONS:
            with self.subTest(case=name):
                self.data = copy.deepcopy(original)
                self.data["cases"][name]["stats"]["observations"]["UNAVAILABLE"] = 1
                self.rejected()

    def test_both_player_passes_must_observe_each_seeded_class(self):
        self.data["cases"]["players"]["stats"]["observations"]["MATCH"] = 1
        self.rejected()

    def test_boolean_or_negative_observation_count_is_rejected(self):
        counts = self.data["cases"]["drop_0"]["stats"]["observations"]
        counts["OTHER_DIFFERENCE"] = True
        self.rejected()
        counts["OTHER_DIFFERENCE"] = -1
        self.rejected()

    def test_omission_and_schedule_failure_are_rejected(self):
        stats = self.data["cases"]["machine_0"]["stats"]
        stats["capacityRejections"] = 1
        self.rejected()
        stats["capacityRejections"] = 0
        stats["schedulingFailures"] = 1
        self.rejected()

    def test_changed_stack_or_dirty_menu_is_rejected(self):
        self.data["cases"]["machine_0"]["native_bytes_preserved"] = False
        self.rejected()
        self.data["cases"]["machine_0"]["native_bytes_preserved"] = True
        self.data["cases"]["machine_0"]["dirty_sequence_unchanged"] = False
        self.rejected()

    def test_lost_machine_database_row_proof_is_rejected(self):
        del self.data["cases"]["machine_1"]["database_row_unchanged"]
        self.rejected()

    def test_restart_without_live_unload_is_rejected(self):
        self.data["cases"]["live_unload"]["unload_event"] = False
        self.rejected()
        self.data["cases"]["live_unload"]["unload_event"] = True
        self.data["cases"]["live_unload"]["load_event"] = False
        self.rejected()

    def test_unload_requires_dropped_item_source_stats(self):
        self.data["cases"]["live_unload"]["source"] = "PLAYER_STORAGE"
        self.rejected()
        self.data["cases"]["live_unload"]["source"] = "DROPPED_ITEM"
        del self.data["cases"]["live_unload"]["stats"]
        self.rejected()

    def test_forced_reload_or_stalled_work_is_rejected(self):
        self.data["cases"]["live_unload"]["absent_ticks"] = 0
        self.rejected()
        self.data["cases"]["live_unload"]["absent_ticks"] = 60
        self.data["cases"]["live_unload"]["other_player_work_progressed"] = False
        self.rejected()

    def test_removal_without_rejection_evidence_is_rejected(self):
        self.data["cases"]["retirement"]["stats"]["unavailableTargets"] = 0
        self.rejected()

    def test_cancelled_event_admission_is_rejected(self):
        self.data["cases"]["cancelled_spawn"]["zero_admission"] = False
        self.rejected()

    def test_stale_restart_baseline_is_rejected(self):
        self.data["cases"]["persisted_baseline_region_1"]["phase"] = "restart"
        self.rejected()

    def test_paper_requires_native_paper_identity(self):
        self.args.update(software="Paper", build="145")
        self.data.update(software="Paper", server_version="26.3-145-fixture", folia=False, distinct_regions=False)
        self.validate()

    def logs(self):
        output = "\n".join(f"LIVE_MONITOR_PLAYER_READY {name} phase=seed" for name in probe.PLAYERS)
        output += f"\nLIVE_IDENTITY_MONITOR_PASS phase=seed token={self.args['token']}\n"
        clients = "\n".join("LIVE_MONITOR_CLIENT_LOGIN " + name for name in probe.PLAYERS)
        return output, clients

    def test_log_requires_both_actual_logins(self):
        output, clients = self.logs()
        probe.validate_logs(output, clients, phase="seed", token=self.args["token"])
        with self.assertRaises(RuntimeError):
            probe.validate_logs(output, clients.splitlines()[0], phase="seed", token=self.args["token"])

    def test_duplicate_or_wrong_boot_marker_is_rejected(self):
        output, clients = self.logs()
        for changed in (output + output, output.replace("phase=seed", "phase=restart")):
            with self.assertRaises(RuntimeError):
                probe.validate_logs(changed, clients, phase="seed", token=self.args["token"])

    def test_empty_or_incomplete_native_log_is_rejected(self):
        output, clients = self.logs()
        for changed in ("", output.split("LIVE_IDENTITY_MONITOR_PASS")[0],
                        output[output.index("LIVE_IDENTITY_MONITOR_PASS"):],
                        output.replace(self.args["token"], "wrong-token")):
            with self.subTest(output=changed), self.assertRaises(RuntimeError):
                probe.validate_logs(changed, clients, phase="seed", token=self.args["token"])

    def test_native_scheduler_failures_remain_fatal(self):
        output, clients = self.logs()
        for failure in ("Thread failed main thread check", "LIVE_IDENTITY_MONITOR_FAIL",
                        "Entity task for Slimefun generated an exception",
                        "Location task for NativeLiveIdentityMonitorProbe generated an exception"):
            with self.subTest(failure=failure), self.assertRaises(RuntimeError):
                probe.validate_logs(output + failure, clients, phase="seed", token=self.args["token"])

    def test_client_error_is_not_hidden_by_later_success(self):
        output, clients = self.logs()
        with self.assertRaises(RuntimeError):
            probe.validate_logs(output, clients + "\nLIVE_MONITOR_CLIENT_ERROR DoctorProbeA failure",
                                phase="seed", token=self.args["token"])


class NativeLiveMonitorServerConfigTest(unittest.TestCase):
    def test_folia_login_recheck_has_headroom_with_exact_loopback_whitelist(self):
        with tempfile.TemporaryDirectory() as folder:
            work = Path(folder)
            probe.write_server_config(work, 25591)
            settings = dict(line.split("=", 1) for line in (work / "server.properties").read_text().splitlines())
            # Both pending connections are counted again during native configuration.
            self.assertGreater(int(settings["max-players"]), len(probe.PLAYERS))
            self.assertEqual(settings["difficulty"], "peaceful")
            self.assertEqual(settings["server-ip"], "127.0.0.1")
            self.assertEqual(settings["server-port"], "25591")
            self.assertEqual(settings["white-list"], "true")
            self.assertEqual(json.loads((work / "whitelist.json").read_text()), [
                {"name": "DoctorProbeA", "uuid": "87ba0aff-afa4-3b15-b443-ad00c3c952c9"},
                {"name": "DoctorProbeB", "uuid": "d623904a-5977-31e0-a10b-87b8c46d36d1"},
            ])


class NativeLiveMonitorIdentityTest(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.addCleanup(self.temp.cleanup)
        self.proof = Path(self.temp.name)
        (self.proof / "drop-0.uuid").write_text("d9830c9a-c399-4626-a8f8-ded8bbc210b1", encoding="ascii")
        (self.proof / "drop-1.uuid").write_text("5db8432a-817a-4c8c-82e0-23f97e6400c3", encoding="ascii")

    def test_two_original_identities_survive_restart(self):
        hashes = probe.fixture_identity_hashes(self.proof)
        self.assertEqual(hashes, {name: probe.digest(self.proof / name)
                                  for name in ("drop-0.uuid", "drop-1.uuid")})
        self.assertEqual(probe.fixture_identity_hashes(self.proof, hashes), hashes)

    def test_replaced_identity_is_rejected(self):
        hashes = probe.fixture_identity_hashes(self.proof)
        (self.proof / "drop-1.uuid").write_text("e9b2b2f8-0479-4d2c-a11c-9cde06f55381", encoding="ascii")
        with self.assertRaises(RuntimeError):
            probe.fixture_identity_hashes(self.proof, hashes)

    def test_missing_or_extra_identity_file_is_rejected(self):
        original = self.proof / "drop-1.uuid"
        extra = self.proof / "drop-2.uuid"
        extra.write_bytes(original.read_bytes())
        with self.assertRaises(RuntimeError):
            probe.fixture_identity_hashes(self.proof)
        extra.unlink()
        original.unlink()
        with self.assertRaises(RuntimeError):
            probe.fixture_identity_hashes(self.proof)

    def test_noncanonical_or_duplicate_identity_is_rejected(self):
        original = (self.proof / "drop-0.uuid").read_bytes()
        for value in (b"", b"not-a-uuid", original.upper(), original + b"\n", original):
            with self.subTest(value=value):
                (self.proof / "drop-1.uuid").write_bytes(value)
                with self.assertRaises(RuntimeError):
                    probe.fixture_identity_hashes(self.proof)

    def test_symlink_identity_is_rejected(self):
        path = self.proof / "drop-1.uuid"
        path.unlink()
        path.symlink_to(self.proof / "drop-0.uuid")
        with self.assertRaises(RuntimeError):
            probe.fixture_identity_hashes(self.proof)


if __name__ == "__main__":
    unittest.main()
