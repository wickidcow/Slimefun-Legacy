#!/usr/bin/env python3
"""Fail-closed checks for the disposable Doctor connected-player retirement probe."""
import unittest

from scripts.resource_pack_doctor_probe import (
    confirmed_retirement_reset,
    require_container_attempt_marker,
    require_container_loot_guard_marker,
    require_entity_loot_guard_marker,
    require_adjacent_hopper_guard_marker,
)


CLIENT = (
    "Doctor client reached play: SFLDoctorBot 015cac31-2c45-3f43-86e1-6e94914a0e79\n"
    "Error: read ECONNRESET\n"
    "    at TCP.onStreamRead (node:internal/stream_base_commons:221:20)\n"
)
PROOF = "RESOURCE_PACK_DOCTOR_PROBE_PASS player-retire | 26.2-7-14b7fee (MC: 26.2)\n"
SERVER = (
    "[INFO]: SFLDoctorBot joined the game\n"
    "[INFO]: SFLDoctorBot lost connection: Doctor retirement probe\n"
    "[INFO]: SFLDoctorBot left the game\n"
    "[INFO]: [ResourcePackDoctorProbe] " + PROOF
)


class RetirementResetProofTest(unittest.TestCase):
    def assert_rejected(self, *, exit_code=1, client=CLIENT, server=SERVER, proof=PROOF):
        self.assertFalse(confirmed_retirement_reset(exit_code, client, server, proof))

    def test_exact_server_confirmed_retirement_reset_is_accepted(self):
        self.assertTrue(confirmed_retirement_reset(1, CLIENT, SERVER, PROOF))

    def test_normal_exit_is_not_a_reset(self):
        self.assert_rejected(exit_code=0)

    def test_failed_or_missing_play_login_is_not_accepted(self):
        self.assert_rejected(client="Error: read ECONNRESET\n")
        self.assert_rejected(client=CLIENT.replace("SFLDoctorBot 015", "OtherPlayer 015"))

    def test_unrelated_client_error_or_multiple_errors_stays_fatal(self):
        self.assert_rejected(client=CLIENT.replace("read ECONNRESET", "connect ECONNREFUSED"))
        self.assert_rejected(client=CLIENT + "Error: Unexpected packet\n")

    def test_other_disconnect_failure_stays_fatal(self):
        self.assert_rejected(client=CLIENT + "Unexpected client disconnect: socket closed\n")
        self.assert_rejected(client=CLIENT + "Doctor client failed\n")

    def test_wrong_kick_or_missing_leave_is_not_accepted(self):
        self.assert_rejected(server=SERVER.replace("Doctor retirement probe", "Timed out"))
        self.assert_rejected(server=SERVER.replace("SFLDoctorBot left the game", "Player never left"))

    def test_explicit_server_failure_stays_fatal(self):
        self.assert_rejected(server=SERVER + "RESOURCE_PACK_DOCTOR_PROBE_FAIL ownership\n")

    def test_retirement_proof_must_be_present_and_correct(self):
        self.assert_rejected(proof="")
        self.assert_rejected(proof=PROOF.replace("player-retire", "player-join"))
        self.assert_rejected(server=SERVER.replace(PROOF, ""))

    def test_pass_cannot_precede_server_retirement(self):
        self.assert_rejected(server=SERVER.replace(
            "SFLDoctorBot lost connection: Doctor retirement probe\n", ""
        ) + "SFLDoctorBot lost connection: Doctor retirement probe\n")

    def test_non_reset_exit_codes_are_not_forgiven(self):
        for exit_code in (2, 137, -9):
            with self.subTest(exit_code=exit_code):
                self.assert_rejected(exit_code=exit_code)

    def test_proof_file_must_match_the_exact_server_proof(self):
        self.assert_rejected(proof=PROOF.replace("26.2-7", "26.3-145"))
        self.assert_rejected(server=SERVER.replace(PROOF, PROOF.rstrip() + " corrupted\n"))

    def test_multiline_or_empty_runtime_proof_is_rejected(self):
        self.assert_rejected(proof=PROOF + "unexpected additional proof\n")
        self.assert_rejected(proof="RESOURCE_PACK_DOCTOR_PROBE_PASS player-retire | \n")

    def test_leave_must_follow_the_kick_and_precede_the_exact_proof(self):
        self.assert_rejected(server=SERVER.replace("[INFO]: SFLDoctorBot left the game\n", "")
                             + "[INFO]: SFLDoctorBot left the game\n")
        self.assert_rejected(server="[INFO]: SFLDoctorBot left the game\n"
                             + SERVER.replace("[INFO]: SFLDoctorBot left the game\n", ""))

    def test_arbitrary_client_connection_reset_without_proof_is_fatal(self):
        self.assert_rejected(server="Server socket disconnected\n")


class ContainerAttemptProofTest(unittest.TestCase):
    def test_each_exact_native_boot_marker_is_required(self):
        for phase in ("SEED", "RESTART"):
            marker = "[23:19:00 INFO]: SFL_PHYSICAL_CHEST_SINGLE_USE_" + phase + "_PASS\n"
            require_container_attempt_marker(marker, phase)
            for invalid in ("", marker * 2, marker.replace("_PASS", "_PASS_suffix"),
                            "printed text " + marker, marker.replace(phase, "FAULT")):
                with self.subTest(phase=phase, output=invalid):
                    with self.assertRaises(RuntimeError):
                        require_container_attempt_marker(invalid, phase)

    def test_seed_cannot_stand_in_for_second_jvm_evidence(self):
        with self.assertRaises(RuntimeError):
            require_container_attempt_marker(
                "[23:19:00 INFO]: SFL_PHYSICAL_CHEST_SINGLE_USE_SEED_PASS\n", "RESTART")
        with self.assertRaises(ValueError):
            require_container_attempt_marker("", "UNKNOWN")


class ContainerLootGuardProofTest(unittest.TestCase):
    def test_exact_boot_marker_required(self):
        for phase, other in (("SEED", "RESTART"), ("RESTART", "SEED")):
            marker = "[23:19:00 INFO]: SFL_PHYSICAL_CONTAINER_LOOT_GUARD_" + phase + "_PASS\n"
            wrong = marker.replace(phase, other)
            require_container_loot_guard_marker(marker, phase)
            for invalid in ("", marker * 2, wrong, marker + wrong,
                            marker.replace("_PASS", "_PASS_suffix"), "printed text " + marker):
                with self.subTest(phase=phase, output=invalid):
                    with self.assertRaises(RuntimeError):
                        require_container_loot_guard_marker(invalid, phase)

    def test_unknown_phase_rejected(self):
        with self.assertRaises(ValueError):
            require_container_loot_guard_marker("", "UNKNOWN")


class EntityLootGuardProofTest(unittest.TestCase):
    def test_exact_boot_marker_required(self):
        for phase, other in (("SEED", "RESTART"), ("RESTART", "SEED")):
            marker = "[23:19:00 INFO]: SFL_ENTITY_LOOT_GUARD_" + phase + "_PASS\n"
            wrong = marker.replace(phase, other)
            require_entity_loot_guard_marker(marker, phase)
            for invalid in ("", marker * 2, wrong, marker + wrong,
                            marker.replace("_PASS", "_PASS_suffix"), "printed text " + marker):
                with self.subTest(phase=phase, output=invalid):
                    with self.assertRaises(RuntimeError):
                        require_entity_loot_guard_marker(invalid, phase)

    def test_unknown_phase_rejected(self):
        with self.assertRaises(ValueError):
            require_entity_loot_guard_marker("", "UNKNOWN")


class AdjacentHopperGuardProofTest(unittest.TestCase):
    def test_exact_boot_marker_required(self):
        for phase, other in (("SEED", "RESTART"), ("RESTART", "SEED")):
            marker = "[23:19:00 INFO]: SFL_ADJACENT_HOPPER_GUARD_" + phase + "_PASS\n"
            wrong = marker.replace(phase, other)
            require_adjacent_hopper_guard_marker(marker, phase)
            for invalid in ("", marker * 2, wrong, marker + wrong,
                            marker.replace("_PASS", "_PASS_suffix"), "printed text " + marker):
                with self.subTest(phase=phase, output=invalid):
                    with self.assertRaises(RuntimeError):
                        require_adjacent_hopper_guard_marker(invalid, phase)

    def test_unknown_phase_rejected(self):
        with self.assertRaises(ValueError):
            require_adjacent_hopper_guard_marker("", "UNKNOWN")


class PaxelPlayerGuardTest(unittest.TestCase):
    def test_paxel_requires_connected_player_before_creating_fixture(self):
        import contextlib
        import io
        from unittest.mock import patch
        from scripts.resource_pack_doctor_probe import main
        args = ["probe", "--core", "unused.jar", "--work-dir", "unused-world",
                "--java-home", "unused-java", "--server-jar", "unused-server.jar",
                "--verify-paxel-player"]
        with patch("sys.argv", args), patch("pathlib.Path.mkdir") as mkdir:
            with contextlib.redirect_stderr(io.StringIO()) as error:
                with self.assertRaises(SystemExit) as caught:
                    main()
            self.assertEqual(2, caught.exception.code)
            self.assertIn("requires --protocol-module", error.getvalue())
            mkdir.assert_not_called()


if __name__ == "__main__":
    unittest.main()
