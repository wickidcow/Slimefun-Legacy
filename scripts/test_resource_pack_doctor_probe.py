#!/usr/bin/env python3
"""Fail-closed checks for the disposable Doctor connected-player retirement probe."""
import json
from pathlib import Path
import tempfile
import unittest

from scripts.resource_pack_doctor_probe import (
    confirmed_retirement_reset,
    require_container_attempt_marker,
    require_container_loot_guard_marker,
    require_entity_loot_guard_marker,
    require_adjacent_hopper_guard_marker,
    require_clean_completed_log,
    require_completed_probe_log,
    write_disposable_server_properties,
)


class DisposableFlatWorldTest(unittest.TestCase):
    def test_serialized_flat_world_has_valid_layers_before_boot(self):
        with tempfile.TemporaryDirectory() as temporary:
            path = Path(temporary) / "server.properties"
            write_disposable_server_properties(path, 0)
            properties = dict(line.split("=", 1) for line in path.read_text().splitlines())
        self.assertEqual("minecraft:flat", properties["level-type"])
        generator = json.loads(properties["generator-settings"])
        self.assertTrue(generator["layers"])
        self.assertTrue(all(isinstance(layer["block"], str) and layer["block"].startswith("minecraft:")
                            and type(layer["height"]) is int and layer["height"] > 0
                            for layer in generator["layers"]))
        self.assertEqual("minecraft:bedrock", generator["layers"][0]["block"])
        self.assertEqual("minecraft:grass_block", generator["layers"][-1]["block"])
        self.assertEqual(4, sum(layer["height"] for layer in generator["layers"]))
        self.assertFalse(generator["features"])
        self.assertFalse(generator["lakes"])

    def test_every_mode_writes_layers_before_compiling_or_booting_the_fixture(self):
        from unittest.mock import patch
        from scripts.resource_pack_doctor_probe import main

        class SetupComplete(Exception):
            pass

        with tempfile.TemporaryDirectory() as temporary:
            base = Path(temporary)
            template = base / "template"
            template.mkdir()
            for name in ("libraries", "cache", "versions"):
                (template / name).mkdir()
            (template / "server.jar").write_bytes(b"unused before compilation")
            core = base / "core.jar"
            core.write_bytes(b"unused before compilation")
            modes = ([], ["--fresh-model-defaults-only"], ["--numeric-refresh-only"],
                     ["--numeric-refresh-only", "--expect-folia"])
            for index, flags in enumerate(modes):
                work = base / ("fixture-" + str(index))
                args = ["probe", "--core", str(core), "--work-dir", str(work),
                        "--java-home", str(base / "java"), "--server-template", str(template), *flags]
                with self.subTest(mode=flags), patch("sys.argv", args):
                    with patch("scripts.resource_pack_doctor_probe.subprocess.run",
                               side_effect=SetupComplete) as compile_fixture:
                        with self.assertRaises(SetupComplete):
                            main()
                    self.assertEqual("javac", Path(compile_fixture.call_args.args[0][0]).name)
                    properties = dict(line.split("=", 1) for line in (work / "server.properties").read_text().splitlines())
                    self.assertTrue(json.loads(properties["generator-settings"])["layers"])
                    if "--numeric-refresh-only" in flags:
                        self.assertIn("STEEL_INGOT: 0\n", (work / "plugins/Slimefun/item-models.yml").read_text())
                    if "--fresh-model-defaults-only" in flags:
                        self.assertEqual([], list((work / "plugins/Slimefun").iterdir()))


class CompletedBootLogTest(unittest.TestCase):
    clean = (
        '[14:28:11 INFO]: Done (12.0s)! For help, type "help"\n'
        '[14:28:13 INFO]: RESOURCE_PACK_DOCTOR_PROBE_PASS numeric-checkpoint | 26.3\n'
        '[14:28:27 INFO]: Stopping server\n'
        '[14:28:28 INFO]: All RegionFile I/O tasks to complete\n'
    )

    def test_normal_completed_log_and_unrelated_warning_are_accepted(self):
        require_clean_completed_log(self.clean + '[14:28:28 WARN]: This is an offline fixture\n', "Numeric probe")

    def test_invalid_or_missing_flat_layers_are_not_hidden_by_phase_success(self):
        for message in ('No key layers in MapLike[{}]', 'Unknown registry key in ResourceKey[minecraft:block]: bad:block'):
            with self.subTest(message=message), self.assertRaises(RuntimeError):
                require_clean_completed_log('[14:28:10 ERROR]: ' + message + '\n' + self.clean, "Numeric probe")

    def test_errors_before_and_after_success_and_during_shutdown_are_rejected(self):
        failures = (
            '[14:28:10 ERROR]: Fixture startup failed\n',
            '[14:28:28 FATAL]: Native storage shutdown failed\n',
            '[14:28:28] [Region Shutdown Thread/ERROR]: Native shutdown failed\n',
            'java.lang.IllegalStateException: Accessing poi chunk off-main\n',
            '[14:28:28 WARN]: Watchdog detected a stalled server\n',
        )
        lines = self.clean.splitlines(keepends=True)
        for label in ("Numeric probe", "Fresh-model probe"):
            for failure in failures:
                for position in (0, 2, len(lines)):
                    with self.subTest(label=label, failure=failure, position=position), self.assertRaises(RuntimeError):
                        require_clean_completed_log(''.join(lines[:position]) + failure
                                                    + ''.join(lines[position:]), label)


class CompletedProbeLogTest(unittest.TestCase):
    clean = CompletedBootLogTest.clean.replace("numeric-checkpoint", "identity")
    deliberate_policy_error = (
        "[23:26:42 ERROR]: [Slimefun] Unable to load CraftingRestrictions.yml; retaining previous policy\n"
        "[23:26:42 INFO]: [Slimefun] CraftingRestrictions native lifecycle PASS: "
        "startup, reload, malformed retention, restore\n"
    )
    modes = (
        ("ordinary", False, False),
        ("numeric", True, False),
        ("fresh", False, True),
    )

    def test_clean_completed_boot_and_unrelated_warning_remain_accepted_in_all_modes(self):
        for mode, numeric, fresh in self.modes:
            with self.subTest(mode=mode):
                require_completed_probe_log(
                    self.clean + "[14:28:28 WARN]: This is an offline fixture\n",
                    mode, strict=numeric or fresh)

    def test_watchdog_poi_and_fatal_cannot_be_hidden_by_phase_success_or_shutdown(self):
        failures = (
            "[23:26:47 ERROR]: [io.papermc.paper.threadedregions.FoliaWatchdogThread] "
            "Tick region has not responded in 5.457744527s:\n",
            "[14:28:28 WARN]: watchdog detected a stalled server\n",
            "java.lang.IllegalStateException: Accessing poi chunk off-main\n",
            "[14:28:28 FATAL]: Native storage shutdown failed\n",
            "[14:28:28] [Region Shutdown Thread/FATAL]: Native shutdown failed\n",
        )
        lines = self.clean.splitlines(keepends=True)
        for mode, numeric, fresh in self.modes:
            for failure in failures:
                for position in (0, 2, len(lines)):
                    with self.subTest(mode=mode, failure=failure, position=position):
                        with self.assertRaisesRegex(RuntimeError, "completed-log"):
                            require_completed_probe_log(
                                "".join(lines[:position]) + failure + "".join(lines[position:]),
                                mode, strict=numeric or fresh)

    def test_existing_probe_and_owner_failure_checks_apply_in_all_modes(self):
        failures = ("RESOURCE_PACK_DOCTOR_PROBE_FAIL", "Thread failed main thread check",
                    "Thread failed region check", "Region task for Slimefun", "Entity task for Slimefun")
        for mode, numeric, fresh in self.modes:
            for failure in failures:
                for output in (failure + "\n" + self.clean, self.clean + failure + "\n"):
                    with self.subTest(mode=mode, failure=failure, output=output):
                        with self.assertRaisesRegex(RuntimeError, "task/ownership failure"):
                            require_completed_probe_log(output, mode, strict=numeric or fresh)

    def test_deliberate_policy_error_stays_ordinary_only_and_cannot_mask_watchdog(self):
        output = self.deliberate_policy_error + self.clean
        require_completed_probe_log(output, "ordinary")
        for mode in ("numeric", "fresh"):
            with self.subTest(mode=mode), self.assertRaisesRegex(RuntimeError, "completed-log"):
                require_completed_probe_log(output, mode, strict=True)
        watchdog = "[23:26:47 ERROR]: FoliaWatchdogThread: Tick region has not responded\n"
        for combined in (watchdog + output, output + watchdog):
            with self.subTest(output=combined), self.assertRaisesRegex(RuntimeError, "completed-log"):
                require_completed_probe_log(combined, "ordinary")

    def test_numeric_and_fresh_still_reject_other_errors_anywhere_in_completed_log(self):
        error = "[14:28:28 ERROR]: Unrelated fixture startup or shutdown failure\n"
        for mode in ("numeric", "fresh"):
            for output in (error + self.clean, self.clean + error):
                with self.subTest(mode=mode, output=output), self.assertRaisesRegex(RuntimeError, "completed-log"):
                    require_completed_probe_log(output, mode, strict=True)

    def run_actual_stop(self, numeric, fresh, appended_output, exit_code=0):
        """Execute the real nested stop body with a controlled, non-JVM process."""
        import ast
        from types import SimpleNamespace
        from unittest.mock import Mock
        from scripts import resource_pack_doctor_probe as probe

        module = ast.parse(Path(probe.__file__).read_text())
        main = next(node for node in module.body if isinstance(node, ast.FunctionDef) and node.name == "main")
        stop = next(node for node in main.body if isinstance(node, ast.FunctionDef) and node.name == "stop")
        function = ast.fix_missing_locations(ast.Module(body=[stop], type_ignores=[]))
        command = Mock()
        namespace = {
            "Path": Path,
            "command": command,
            "args": SimpleNamespace(numeric_refresh_only=numeric, fresh_model_defaults_only=fresh),
            "require_completed_probe_log": require_completed_probe_log,
        }
        exec(compile(function, probe.__file__, "exec"), namespace)
        with tempfile.TemporaryDirectory() as temporary:
            log = (Path(temporary) / "console.log").open("w", encoding="utf-8")
            log.write(self.clean)

            def finish(*, timeout):
                self.assertEqual(60, timeout)
                self.assertFalse(log.closed)
                # A late diagnostic appears only while the real stop body waits
                # for shutdown. It must be checked after the stream is closed.
                log.write(appended_output)
                return exit_code

            process = SimpleNamespace(returncode=exit_code, wait=Mock(side_effect=finish))
            try:
                try:
                    namespace["stop"](process, log)
                finally:
                    self.assertTrue(log.closed)
                    command.assert_called_once_with(process, "stop")
                    process.wait.assert_called_once_with(timeout=60)
            finally:
                log.close()

    def test_actual_stop_rejects_late_watchdog_and_poi_for_every_mode(self):
        failures = (
            "[14:28:28 ERROR]: [FoliaWatchdogThread] Tick region has not responded\n",
            "java.lang.IllegalStateException: Accessing poi chunk off-main\n",
        )
        for mode, numeric, fresh in self.modes:
            for failure in failures:
                with self.subTest(mode=mode, failure=failure), self.assertRaisesRegex(RuntimeError, "completed-log"):
                    self.run_actual_stop(numeric, fresh, failure)

    def test_actual_stop_preserves_ordinary_policy_error_but_numeric_and_fresh_reject_it(self):
        self.run_actual_stop(False, False, self.deliberate_policy_error)
        for mode, numeric, fresh in self.modes[1:]:
            with self.subTest(mode=mode), self.assertRaisesRegex(RuntimeError, "completed-log"):
                self.run_actual_stop(numeric, fresh, self.deliberate_policy_error)

    def test_actual_stop_keeps_nonzero_exit_refusal(self):
        with self.assertRaisesRegex(RuntimeError, "Server exited with 137"):
            self.run_actual_stop(False, False, "", exit_code=137)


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
