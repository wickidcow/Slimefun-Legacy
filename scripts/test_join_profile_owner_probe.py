"""Negative controls for source-bound real JoinListener ownership receipts."""
import copy
import hashlib
import importlib.util
import json
from pathlib import Path
import tempfile
import unittest
import zipfile

PATH = Path(__file__).parent / "runtime/join_profile_owner/run_probe.py"
SPEC = importlib.util.spec_from_file_location("join_profile_owner_probe", PATH)
PROBE = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(PROBE)
SOURCE = "1" * 40
TOKEN = "26f46c26-3b92-49c9-935e-9f4f3df23a93"


def receipt(mode="candidate", exception=False):
    rows = {}
    counter = 0
    for name, player in PROBE.PLAYERS.items():
        defect = mode == "baseline" and name != "warm"
        before = ["a" * 64, "b" * 64, "c" * 64, "d" * 64]
        after = before[:3] + ["e" * 64] if name == "cold" else before.copy()
        calls = []
        failures = []
        if defect and exception:
            failures = [{"type": "java.lang.IllegalStateException", "message": "Accessing entity state off owning region's thread",
                         "stack": "java.lang.IllegalStateException: Accessing entity state off owning region's thread\n"
                                  "\tat " + PROBE.JOIN_CLASS + ".lambda$onJoin$0(JoinListener.java:37)",
                         "thread": PROBE.CALLBACK_THREAD + " #1", "join_listener": True}]
        elif name != "disconnect" or defect:
            calls = [{"owned": not defect, "thread": PROBE.CALLBACK_THREAD + " #1" if defect else "Region Scheduler Thread #1",
                      "caller": PROBE.JOIN_CLASS, "armor": [] if defect else after}]
        if name == "warm":
            names = ["load-event", "preload-completed", "join-lowest", "join-armor-call", "join-monitor", "observer-callback", "verified"]
        else:
            names = ["join-lowest", "load-event", "load-blocked", "join-monitor"]
            names += ["armor-replaced", "teleport-completed"] if name == "cold" else ["quit", "retirement-observed"]
            names += ["release-requested", "load-released"]
            if calls:
                names.append("join-armor-call")
            if failures:
                names.append("callback-exception")
            names += ["observer-callback", "verified"]
        events = []
        for event in names:
            counter += 1
            events.append({"sequence": counter, "event": event, "thread": "observed-thread"})
        rows[name] = {"case": name, "player_name": player, "uuid": PROBE.offline_uuid(player),
                      "counts": {"joins": 1, "loads": 1, "observer_callbacks": 1,
                                 "preload_callbacks": int(name == "warm"), "quits": int(name == "disconnect")},
                      "join_valid": True, "join_online": True, "profile_data_preserved": True,
                      "cached_at_join": name == "warm", "distant_region": name == "cold",
                      "retirement_observed": name == "disconnect", "cache_matches": name != "disconnect" and not defect,
                      "cache_empty": name == "disconnect" and not defect,
                      "observer_thread": "owner" if name == "warm" else PROBE.CALLBACK_THREAD + " #1",
                      "initial_armor": before, "expected_armor": after, "after_armor": after,
                      "join_calls": calls, "callback_failures": failures, "events": events,
                      "status": "EXPECTED_BASELINE_DEFECT" if defect else "PASS"}
    return {"schema": 1, "token": TOKEN, "mode": mode, "core_source": SOURCE, "core_version": "test-version",
            "software": "Folia", "minecraft": "26.3", "server_version": "26.3-30-test (MC: 26.3)", "folia": True,
            "status": "EXPECTED_BASELINE_DEFECT" if mode == "baseline" else "PASS", "cases": rows,
            "loaded_binaries": {name: {} for name in PROBE.CLASS_INPUTS}}


class NativeReceiptContracts(unittest.TestCase):
    def validate(self, data, mode="candidate"):
        PROBE.validate_result(data, source=SOURCE, version="test-version", runtime="folia-26.3-30", mode=mode, token=TOKEN)

    def test_three_actual_join_branches_pass(self):
        self.validate(receipt())

    def test_both_exact_baseline_oracles_are_separate_from_pass(self):
        for exception in (False, True):
            data = receipt("baseline", exception)
            self.validate(data, "baseline")
            with self.assertRaises(RuntimeError):
                self.validate(data)

    def test_baseline_requires_exact_source_bytes_and_size(self):
        PROBE.validate_mode("baseline", PROBE.BASELINE_SOURCE, PROBE.BASELINE_SHA, PROBE.BASELINE_SIZE)
        for source, sha, size in ((SOURCE, PROBE.BASELINE_SHA, PROBE.BASELINE_SIZE),
                                  (PROBE.BASELINE_SOURCE, "0" * 64, PROBE.BASELINE_SIZE),
                                  (PROBE.BASELINE_SOURCE, PROBE.BASELINE_SHA, PROBE.BASELINE_SIZE + 1)):
            with self.subTest(source=source, sha=sha, size=size), self.assertRaises(RuntimeError):
                PROBE.validate_mode("baseline", source, sha, size)
        with self.assertRaises(RuntimeError):
            PROBE.validate_mode("candidate", PROBE.BASELINE_SOURCE, PROBE.BASELINE_SHA, PROBE.BASELINE_SIZE)

    def test_result_cannot_reuse_a_different_run_or_runtime(self):
        for key, value in (("core_source", "2" * 40), ("core_version", "other"), ("token", "other"),
                           ("software", "Paper"), ("minecraft", "1.21.11"),
                           ("server_version", "26.3-31-test"), ("folia", False), ("schema", True)):
            data = receipt()
            data[key] = value
            with self.subTest(key=key), self.assertRaises(RuntimeError):
                self.validate(data)

    def test_missing_and_extra_cases_and_classes_are_rejected(self):
        for field in ("cases", "loaded_binaries"):
            for extra in (False, True):
                data = receipt()
                if extra:
                    data[field]["unexpected"] = {}
                else:
                    del data[field][next(iter(data[field]))]
                with self.subTest(field=field, extra=extra), self.assertRaises(RuntimeError):
                    self.validate(data)

    def test_periodic_armor_task_cannot_replace_the_join_listener(self):
        for mutation in ("missing", "wrong-caller", "duplicate", "off-owner"):
            data = receipt()
            calls = data["cases"]["cold"]["join_calls"]
            if mutation == "missing":
                calls.clear()
            elif mutation == "wrong-caller":
                calls[0]["caller"] = "SlimefunArmorTask"
            elif mutation == "duplicate":
                calls.append(copy.deepcopy(calls[0]))
            else:
                calls[0]["owned"] = False
            with self.subTest(mutation=mutation), self.assertRaises(RuntimeError):
                self.validate(data)

    def test_cold_load_must_really_be_async_and_uncached(self):
        for key, value in (("cached_at_join", True), ("observer_thread", "Server thread"),
                           ("distant_region", False), ("profile_data_preserved", False)):
            data = receipt()
            data["cases"]["cold"][key] = value
            with self.subTest(key=key), self.assertRaises(RuntimeError):
                self.validate(data)

    def test_warm_join_must_be_valid_online_and_initialized(self):
        for key in ("join_valid", "join_online", "cache_matches", "cached_at_join"):
            data = receipt()
            data["cases"]["warm"][key] = False
            with self.subTest(key=key), self.assertRaises(RuntimeError):
                self.validate(data)

    def test_disconnected_callback_cannot_touch_armor(self):
        for mutation in ("call", "cache", "quit", "retirement"):
            data = receipt()
            case = data["cases"]["disconnect"]
            if mutation == "call":
                case["join_calls"] = copy.deepcopy(data["cases"]["warm"]["join_calls"])
            elif mutation == "cache":
                case["cache_empty"] = False
            elif mutation == "quit":
                case["counts"]["quits"] = 0
            else:
                case["retirement_observed"] = False
            with self.subTest(mutation=mutation), self.assertRaises(RuntimeError):
                self.validate(data)

    def test_real_lifecycle_counts_reject_boolean_and_duplicates(self):
        for value in (True, 0, 2):
            data = receipt()
            data["cases"]["cold"]["counts"]["loads"] = value
            with self.subTest(value=value), self.assertRaises(RuntimeError):
                self.validate(data)

    def test_wrong_uuid_and_stale_or_mutated_items_fail(self):
        for mutation in ("uuid", "unchanged-cold", "stale-observation", "changed-after"):
            data = receipt()
            case = data["cases"]["cold"]
            if mutation == "uuid":
                case["uuid"] = PROBE.offline_uuid(PROBE.PLAYERS["warm"])
            elif mutation == "unchanged-cold":
                case["initial_armor"] = case["expected_armor"]
            elif mutation == "stale-observation":
                case["join_calls"][0]["armor"] = case["initial_armor"]
            else:
                case["after_armor"] = case["initial_armor"]
            with self.subTest(mutation=mutation), self.assertRaises(RuntimeError):
                self.validate(data)

    def test_gate_release_must_follow_join_and_actual_retirement(self):
        for name, event in (("cold", "teleport-completed"), ("disconnect", "retirement-observed")):
            data = receipt()
            events = data["cases"][name]["events"]
            early = next(row for row in events if row["event"] == event)
            release = next(row for row in events if row["event"] == "release-requested")
            early["sequence"], release["sequence"] = release["sequence"], early["sequence"]
            with self.subTest(name=name), self.assertRaises(RuntimeError):
                self.validate(data)

    def test_duplicate_or_extra_events_cannot_inflate_proof(self):
        for extra in (False, True):
            data = receipt()
            row = copy.deepcopy(data["cases"]["cold"]["events"][0])
            if extra:
                row.update(event="synthetic-join", sequence=1000)
            data["cases"]["cold"]["events"].append(row)
            with self.subTest(extra=extra), self.assertRaises(RuntimeError):
                self.validate(data)

    def test_baseline_cannot_accept_unrelated_exception(self):
        for key, value in (("type", "java.lang.NullPointerException"), ("message", "Broken fixture"),
                           ("join_listener", False), ("stack", "other stack"), ("thread", "Server thread")):
            data = receipt("baseline", True)
            data["cases"]["cold"]["callback_failures"][0][key] = value
            with self.subTest(key=key), self.assertRaises(RuntimeError):
                self.validate(data, "baseline")

    def test_native_logs_require_exact_completion_and_no_unrelated_failures(self):
        data = receipt()
        marker = "[12:00:00 INFO]: JOIN_PROFILE_PROBE PASS token=" + TOKEN
        PROBE.inspect_log(marker, data)
        for text in ("", marker + "\n" + marker, marker + "\n[12:00:01 ERROR]: unrelated failure",
                     marker + "\n[12:00:01 WARN]: Could not invoke PlayerProfile callback for " + data["cases"]["cold"]["uuid"]):
            with self.subTest(text=text), self.assertRaises(RuntimeError):
                PROBE.inspect_log(text, data)

    def test_only_exact_existing_authlib_dns_environment_record_is_classified(self):
        data = receipt()
        marker = "[12:00:00 INFO]: JOIN_PROFILE_PROBE PASS token=" + TOKEN
        dns = ("[12:00:01 ERROR]: Failed to request yggdrasil public key\n"
               "com.mojang.authlib.exceptions.MinecraftClientException: Failed to read from "
               "https://api.minecraftservices.com/publickeys due to api.minecraftservices.com\n"
               "Caused by: java.net.UnknownHostException: api.minecraftservices.com\n")
        result = PROBE.inspect_log(marker + "\n" + dns + dns, data)
        self.assertEqual(result["external_auth_key_dns_failures"], 2)
        self.assertEqual(result["callback_failures"], [])
        for changed in (dns.replace("api.minecraftservices.com", "other.example"),
                        dns.replace("UnknownHostException", "ConnectException"),
                        dns.replace("/publickeys", "/other"),
                        dns.replace("Failed to request yggdrasil public key", "Unrelated service error"),
                        dns + "\tat " + PROBE.JOIN_CLASS + ".onJoin(JoinListener.java:37)\n",
                        dns + "[Server thread/ERROR]: [UnrelatedPlugin] unrelated plugin error\n",
                        dns + "[ERROR]: Unexpected database write failure\n",
                        dns + "[Worker/SEVERE]: unexpected provider failure\n"):
            with self.subTest(changed=changed), self.assertRaises(RuntimeError):
                PROBE.inspect_log(marker + "\n" + changed, data)

    def test_baseline_exception_logs_must_match_exact_recorded_uuid_and_stack(self):
        data = receipt("baseline", True)
        lines = []
        for case in data["cases"].values():
            if case["callback_failures"]:
                lines.append("[12:00:00 WARN]: Could not invoke PlayerProfile callback for " + case["uuid"]
                             + "\n" + case["callback_failures"][0]["stack"])
        lines.append("[12:00:01 INFO]: JOIN_PROFILE_PROBE EXPECTED_BASELINE_DEFECT token=" + TOKEN)
        text = "\n".join(lines)
        PROBE.inspect_log(text, data)
        with self.assertRaises(RuntimeError):
            PROBE.inspect_log(text.replace(data["cases"]["cold"]["uuid"], "f" * 36), data)
        with self.assertRaises(RuntimeError):
            PROBE.inspect_log(text.replace("[12:00:01 INFO]", "[ERROR]: Unexpected database write failure\n[12:00:01 INFO]"), data)

    def test_disconnect_waits_for_both_server_markers_and_exact_wire_login(self):
        with tempfile.TemporaryDirectory() as temp:
            proof = Path(temp)
            ready, gate = proof / "disconnect-ready.json", proof / "disconnect-gate.json"
            log = proof / "clients.log"
            login = "JOIN_PROFILE_CLIENT_LOGIN JoinQuitProbe\n"
            log.write_text(login)
            for marker in (ready, gate):
                marker.touch()
                self.assertFalse(PROBE.disconnect_ready(proof, log))
                marker.unlink()
            ready.touch()
            gate.touch()
            earlier = "JOIN_PROFILE_CLIENT_LOGIN JoinWarmProbe\nJOIN_PROFILE_CLIENT_LOGIN JoinColdProbe\n"
            for extra in ("", "JOIN_PROFILE_CLIENT_END JoinQuitProbe\n", login.rstrip() + "Other\n", login * 2):
                log.write_text(earlier + extra)
                self.assertFalse(PROBE.disconnect_ready(proof, log))
            log.write_text(earlier + login)
            self.assertTrue(PROBE.disconnect_ready(proof, log))

    def test_client_receipts_require_all_three_actual_logins_and_normal_closes(self):
        text = "JOIN_PROFILE_CLIENT_READY 26.1 minecraft-protocol=1.68.0\n" + "\n".join(
            "JOIN_PROFILE_CLIENT_" + event + " " + name for name in PROBE.PLAYERS.values() for event in ("LOGIN", "END"))
        PROBE.validate_clients(text, "26.1")
        for changed in (text.replace("LOGIN JoinColdProbe", "FAKE JoinColdProbe"),
                        text.replace("LOGIN JoinQuitProbe", "LOGIN JoinQuitProbeOther"),
                        text.replace("END JoinColdProbe", "END JoinColdProbeOther"),
                        text.replace("LOGIN JoinQuitProbe\nJOIN_PROFILE_CLIENT_END JoinQuitProbe",
                                     "END JoinQuitProbe\nJOIN_PROFILE_CLIENT_LOGIN JoinQuitProbe"),
                        text + "\nJOIN_PROFILE_CLIENT_KICK JoinColdProbe",
                        text + "\nJOIN_PROFILE_CLIENT_LOGIN JoinColdProbe"):
            with self.assertRaises(RuntimeError):
                PROBE.validate_clients(changed, "26.1")

    def test_shutdown_cannot_accept_termination_or_a_different_run(self):
        PROBE.validate_shutdown({"token": TOKEN, "server_stopping": True}, TOKEN, 0)
        for data, code in (({"token": TOKEN, "server_stopping": False}, 0),
                           ({"token": "other", "server_stopping": True}, 0),
                           ({"token": TOKEN, "server_stopping": True}, 1)):
            with self.assertRaises(RuntimeError):
                PROBE.validate_shutdown(data, TOKEN, code)

    def test_retained_physical_captures_cannot_be_missing_changed_or_extra(self):
        for mutation in (None, "missing", "changed", "extra"):
            with self.subTest(mutation=mutation), tempfile.TemporaryDirectory() as temp:
                proof = Path(temp)
                data = receipt()
                for name, case in data["cases"].items():
                    groups = {"initial": case["initial_armor"],
                              "quit" if name == "disconnect" else "after": case["after_armor"]}
                    if name == "cold":
                        groups["replacement"] = case["expected_armor"]
                    if case["join_calls"]:
                        groups["join-call"] = case["join_calls"][0]["armor"]
                    for label, hashes in groups.items():
                        for slot, sha in enumerate(hashes):
                            content = (name + str(slot) + sha).encode()
                            (proof / f"{name}-{label}-slot-{slot}.bin").write_bytes(content)
                    # Build the expected per-label hashes from actual independently retained files.
                    case["initial_armor"] = [PROBE.digest(proof / f"{name}-initial-slot-{slot}.bin") for slot in range(4)]
                    after_label = "quit" if name == "disconnect" else "after"
                    case["after_armor"] = [PROBE.digest(proof / f"{name}-{after_label}-slot-{slot}.bin") for slot in range(4)]
                    if name == "cold":
                        case["expected_armor"] = [PROBE.digest(proof / f"{name}-replacement-slot-{slot}.bin") for slot in range(4)]
                    if case["join_calls"]:
                        case["join_calls"][0]["armor"] = [PROBE.digest(proof / f"{name}-join-call-slot-{slot}.bin") for slot in range(4)]
                target = proof / "cold-after-slot-3.bin"
                if mutation == "missing":
                    target.unlink()
                elif mutation == "changed":
                    target.write_bytes(b"different physical stack")
                elif mutation == "extra":
                    (proof / "unbound.bin").write_bytes(b"unbound")
                if mutation is None:
                    self.assertEqual(len(PROBE.verify_captures(data, proof)), 36)
                else:
                    with self.assertRaises(RuntimeError):
                        PROBE.verify_captures(data, proof)


class LoadedBinaryContracts(unittest.TestCase):
    def prepare(self, root, remapped=False):
        plugins = root / "plugins"
        plugins.mkdir()
        content = {}
        for _, (filename, class_name) in PROBE.CLASS_INPUTS.items():
            content.setdefault(filename, {})[class_name.replace(".", "/") + ".class"] = class_name.encode()
        supplied = {}
        for filename, entries in content.items():
            with zipfile.ZipFile(plugins / filename, "w") as jar:
                for name, value in entries.items():
                    jar.writestr(name, value)
            supplied[filename] = {"sha256": PROBE.digest(plugins / filename), "size": (plugins / filename).stat().st_size}
        actual = plugins
        if remapped:
            actual = plugins / ".paper-remapped"
            actual.mkdir()
            for filename, entries in content.items():
                with zipfile.ZipFile(actual / filename, "w") as jar:
                    for name, value in entries.items():
                        jar.writestr(name, value)
                    jar.writestr("remapped-marker", b"transformed by native loader")
            (actual / "index.json").write_text(json.dumps({"mappingsHash": "a" * 64,
                "hashes": {row["sha256"].upper(): name for name, row in supplied.items()}}))
        data = {"loaded_binaries": {}}
        for name, (filename, class_name) in PROBE.CLASS_INPUTS.items():
            path = actual / filename
            data["loaded_binaries"][name] = {"path": str(path), "class_name": class_name,
                "size": path.stat().st_size, "sha256": PROBE.digest(path),
                "class_sha256": hashlib.sha256(class_name.encode()).hexdigest()}
        return data, supplied

    def test_direct_and_original_hash_bound_remapped_classes_pass(self):
        for remapped in (False, True):
            with self.subTest(remapped=remapped), tempfile.TemporaryDirectory() as temp:
                root = Path(temp)
                data, supplied = self.prepare(root, remapped)
                result = PROBE.verify_loaded_binaries(data, supplied, root)
                self.assertEqual(set(result), set(PROBE.CLASS_INPUTS))
                self.assertTrue(all(row["mode"] == ("paper-remapped" if remapped else "direct") for row in result.values()))

    def test_modified_class_resource_or_original_input_fails(self):
        for mutation in ("class", "original"):
            with self.subTest(mutation=mutation), tempfile.TemporaryDirectory() as temp:
                root = Path(temp)
                data, supplied = self.prepare(root)
                if mutation == "class":
                    data["loaded_binaries"]["join_listener"]["class_sha256"] = "f" * 64
                else:
                    supplied[PROBE.CORE_NAME]["sha256"] = "f" * 64
                with self.assertRaises(RuntimeError):
                    PROBE.verify_loaded_binaries(data, supplied, root)

    def test_remap_index_must_bind_exact_original_sha_and_filename(self):
        for mutation in ("hash", "filename", "mappings"):
            with self.subTest(mutation=mutation), tempfile.TemporaryDirectory() as temp:
                root = Path(temp)
                data, supplied = self.prepare(root, True)
                path = root / "plugins/.paper-remapped/index.json"
                index = json.loads(path.read_text())
                if mutation == "hash":
                    index["hashes"] = {}
                elif mutation == "filename":
                    index["hashes"][supplied[PROBE.CORE_NAME]["sha256"].upper()] = "other.jar"
                else:
                    index["mappingsHash"] = "unbound"
                path.write_text(json.dumps(index))
                with self.assertRaises(RuntimeError):
                    PROBE.verify_loaded_binaries(data, supplied, root)

    def test_loaded_class_path_cannot_escape_the_actual_plugin_directory(self):
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp)
            data, supplied = self.prepare(root)
            outside = root / "other-core.jar"
            outside.write_bytes((root / "plugins" / PROBE.CORE_NAME).read_bytes())
            data["loaded_binaries"]["join_listener"]["path"] = str(outside)
            with self.assertRaises(RuntimeError):
                PROBE.verify_loaded_binaries(data, supplied, root)


if __name__ == "__main__":
    unittest.main()
