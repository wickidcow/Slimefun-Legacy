#!/usr/bin/env python3
"""Fail-closed checks for the disposable Doctor connected-player retirement probe."""
import hashlib
import json
from pathlib import Path
import tempfile
import unittest
from types import SimpleNamespace
from unittest.mock import Mock, patch

from scripts.resource_pack_doctor_probe import (
    confirmed_retirement_reset,
    require_container_attempt_marker,
    require_container_loot_guard_marker,
    require_entity_loot_guard_marker,
    require_adjacent_hopper_guard_marker,
    require_clean_completed_log,
    require_completed_probe_log,
    require_manual_pass_count,
    require_phase_proof,
    read_quickshop_snapshot,
    read_commerce_counts,
    verify_commerce_counts,
    require_quickshop_pair,
    require_quickshop_numeric,
    require_quickshop_sql,
    require_quickshop_restart,
    require_identity_timing,
    wait_for_native_probe,
    wait_for_player_probe,
    execute_probe_phase,
    write_disposable_server_properties,
)


class LeafBootstrapTest(unittest.TestCase):
    def test_only_pinned_leaf_repeats_version_and_checks_materialized_bytes(self):
        from scripts import resource_pack_doctor_probe as probe

        with tempfile.TemporaryDirectory() as tmp, patch.object(probe.subprocess, "run") as run:
            root = Path(tmp)
            (root / "server.jar").write_bytes(b"other")
            probe.bootstrap_runtime(root, Path("java"), None)
            self.assertEqual(1, run.call_count)
            run.reset_mock()
            digest = hashlib.sha256(b"leaf").hexdigest()
            (root / "server.jar").write_bytes(b"leaf")
            with patch.object(probe, "LEAF_39", digest), patch.object(probe, "LEAF_CONFIG", digest), \
                    patch.object(probe, "LEAF_FILES", {"patched.jar": digest}):
                with self.assertRaisesRegex(ValueError, "leaf-loader.yml"):
                    probe.bootstrap_runtime(root, Path("java"), None)
                self.assertEqual(1, run.call_count)
                (root / "config").mkdir()
                (root / "config/leaf-loader.yml").write_bytes(b"leaf")
                (root / "patched.jar").write_bytes(b"wrong")
                with self.assertRaisesRegex(ValueError, "patched.jar"):
                    probe.bootstrap_runtime(root, Path("java"), None)
                (root / "patched.jar").write_bytes(b"leaf")
                run.reset_mock()
                probe.bootstrap_runtime(root, Path("java"), None)
                self.assertEqual(2, run.call_count)
                self.assertTrue(all(c.args[0][-1] == "--version" for c in run.call_args_list))


class NumericRestartTest(unittest.TestCase):
    def test_restarted_checkpoint_requires_only_manual_passes(self):
        line = "[INFO] Resource-pack Doctor pass: 12 live/backpack stacks scanned\n"
        require_manual_pass_count("Live repair is OFF.", 0)
        require_manual_pass_count(line * 2, 2)
        for seen, expected in ((1, 0), (1, 2), (3, 2)):
            with self.subTest(seen=seen, expected=expected), self.assertRaises(RuntimeError):
                require_manual_pass_count(line * seen, expected)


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


class QuickShopSnapshotTest(unittest.TestCase):
    def setUp(self):
        temporary = tempfile.TemporaryDirectory()
        self.addCleanup(temporary.cleanup)
        self.proof = Path(temporary.name)
        self.prepare = self.proof / "quickshop-db-prepare.json"
        self.restart = self.proof / "quickshop-db-restart.json"
        self.prepare.write_text(json.dumps(self.snapshot("prepare")))
        self.restart.write_text(json.dumps(self.snapshot("restart")))
        self.prepared = read_quickshop_snapshot(self.proof, "prepare")

    @staticmethod
    def snapshot(phase):
        slots = [{"amount": 0, "sha256": ""} for _ in range(27)]
        for index, amount in ((0, 23), (8, 7), (13, 11), (18, 5), (26, 13)):
            slots[index] = {"amount": amount, "sha256": f"{index + 1:064x}"}
        result = {"phase": phase, "sql_id": 53, "loaded_id": 53, "total_items": 59, "slots": slots}
        if phase == "prepare":
            result["registered_id"] = 53
        return result

    def test_all_slots_and_original_registration_survive_two_distinct_boots(self):
        require_quickshop_restart(self.proof, self.prepared)
        for path in (self.prepare, self.restart):
            original = path.read_bytes()
            path.unlink()
            with self.subTest(missing=path.name), self.assertRaises(RuntimeError):
                require_quickshop_restart(self.proof, self.prepared)
            path.write_bytes(original)

    def test_changed_database_and_runtime_ids_cannot_agree_on_a_different_row(self):
        for changed in ({"loaded_id": 54}, {"sql_id": 54}, {"loaded_id": 54, "sql_id": 54},
                        {"sql_id": True, "loaded_id": 1}, {"sql_id": 0, "loaded_id": 0},
                        {"phase": "prepare"}, {"registered_id": 53}):
            self.restart.write_text(json.dumps(self.snapshot("restart") | changed))
            with self.subTest(changed=changed), self.assertRaises(RuntimeError):
                require_quickshop_restart(self.proof, self.prepared)
        self.prepare.write_text(json.dumps(self.snapshot("prepare") | {"registered_id": 99}))
        with self.assertRaises(RuntimeError):
            read_quickshop_snapshot(self.proof, "prepare")

    def test_duplicates_missing_slots_and_incorrect_totals_rejected_on_each_boot(self):
        for phase, path in (("prepare", self.prepare), ("restart", self.restart)):
            for change in (
                lambda s: s["slots"].pop(1),
                lambda s: s["slots"].__setitem__(1, s["slots"][0]),
                lambda s: s["slots"][13].update(sha256=s["slots"][8]["sha256"]),
                lambda s: s["slots"][26].update(amount=12),
                lambda s: s["slots"][9].update(sha256="a" * 64),
                lambda s: s["slots"][7].update(amount=False),
                lambda s: s["slots"][18].update(sha256="bad"),
                lambda s: s.update(total_items=58),
            ):
                changed = self.snapshot(phase)
                change(changed)
                path.write_text(json.dumps(changed))
                with self.subTest(phase=phase, line=change.__code__.co_firstlineno), self.assertRaises(RuntimeError):
                    read_quickshop_snapshot(self.proof, phase)

    def test_metadata_swap_and_unrelated_item_change_preserve_counts_but_must_fail(self):
        swapped = self.snapshot("restart")
        a, b = swapped["slots"][8], swapped["slots"][13]
        a["sha256"], b["sha256"] = b["sha256"], a["sha256"]
        unrelated = self.snapshot("restart")
        unrelated["slots"][26]["sha256"] = "b" * 64
        for changed in (swapped, unrelated):
            self.restart.write_text(json.dumps(changed))
            with self.assertRaises(RuntimeError):
                require_quickshop_restart(self.proof, self.prepared)

    def test_preparation_receipt_cannot_be_replaced_or_replayed(self):
        altered = self.snapshot("prepare")
        altered["slots"][0]["sha256"] = "c" * 64
        self.prepare.write_text(json.dumps(altered))
        with self.assertRaises(RuntimeError):
            require_quickshop_restart(self.proof, self.prepared)
        self.prepare.write_text(json.dumps(self.prepared))
        for value in ("{", json.dumps(self.prepared), '{"sql_id": 9,' + json.dumps(self.snapshot("restart"))[1:]):
            self.restart.write_text(value)
            with self.assertRaises(RuntimeError):
                require_quickshop_restart(self.proof, self.prepared)


class QuickShopEconomyTest(unittest.TestCase):
    def test_stage_only_preverified_dependencies(self):
        import hashlib
        from scripts import resource_pack_doctor_probe as probe
        with tempfile.TemporaryDirectory() as temp:
            source = Path(temp)
            plugins = source / "plugins"
            plugins.mkdir()
            pins = {name: hashlib.sha256(name.encode()).hexdigest() for name in probe.QUICKSHOP_ECONOMY}
            first, second = pins
            (source / first).write_bytes(first.encode())
            with patch.object(probe, "QUICKSHOP_ECONOMY", pins):
                for broken in ("missing", "wrong", "link"):
                    with self.subTest(broken=broken):
                        path = source / second
                        if broken == "wrong":
                            path.write_bytes(b"wrong")
                        if broken == "link":
                            path.symlink_to(source / first)
                        with self.assertRaises(RuntimeError):
                            probe.install_quickshop_economy(source, plugins)
                        self.assertEqual([], list(plugins.iterdir()))
                        path.unlink(missing_ok=True)
                (source / second).write_bytes(second.encode())
                self.assertEqual(pins, probe.install_quickshop_economy(source, plugins))
                with self.assertRaises(RuntimeError):
                    probe.install_quickshop_economy(source, plugins)
                self.assertEqual(set(pins), {p.name for p in plugins.iterdir()})


class QuickShopCiTest(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.addCleanup(self.temp.cleanup)
        self.root = Path(self.temp.name)
        self.plugins = self.root / "plugins"
        self.plugins.mkdir()

    def test_26_4_requires_explicit_mode_correct_hikari_and_server_before_setup(self):
        import contextlib
        import io
        from scripts import resource_pack_doctor_probe as probe

        server = self.root / "server.jar"
        hikari = self.root / "hikari.jar"
        server.write_bytes(b"26.4")
        hikari.write_bytes(b"164ae744")
        args = ["probe", "--core", "unused", "--java-home", "unused", "--work-dir", "unused",
                "--server-jar", str(server), "--quickshop-jar", str(hikari)]
        ci = ["--quickshop-26-4-ci"]
        with patch.object(probe, "HIKARI_26_4_CI", hashlib.sha256(b"164ae744").hexdigest()), \
                patch.object(probe, "PAPER_26_4_CI", hashlib.sha256(b"26.4").hexdigest()), \
                contextlib.redirect_stderr(io.StringIO()), patch("pathlib.Path.mkdir", side_effect=RuntimeError("setup")):
            for flags in (ci, ci + ["--quickshop-api-only"]):
                with patch("sys.argv", args + flags), self.assertRaises(SystemExit):
                    probe.main()
            for mode in ("numeric", "transaction", "commerce"):
                shop = [f"--quickshop-{mode}-only", "--quickshop-economy-dir", str(self.root)]
                with self.subTest(mode=mode), patch("sys.argv", args + shop), self.assertRaises(SystemExit):
                    probe.main()
                with patch("sys.argv", args + shop + ci):
                    with self.assertRaisesRegex(RuntimeError, "setup"):
                        probe.main()
                    for path in (server, hikari):
                        saved = path.read_bytes()
                        path.write_bytes(b"wrong")
                        with self.assertRaises(SystemExit):
                            probe.main()
                        path.write_bytes(saved)

    def test_26_4_economy_and_every_boot_require_exact_inputs(self):
        from scripts import resource_pack_doctor_probe as probe

        self.assertEqual({"VaultUnlocked.jar", "MeowEco.jar"}, set(probe.QUICKSHOP_26_4_ECONOMY))
        pins = {name: hashlib.sha256(name.encode()).hexdigest() for name in probe.QUICKSHOP_26_4_ECONOMY}
        for name in (*pins, "banco.jar"):
            (self.root / name).write_bytes(name.encode())
        with patch.object(probe, "QUICKSHOP_26_4_ECONOMY", pins), \
                patch.object(probe, "PAPER_26_4_CI", hashlib.sha256(b"26.4").hexdigest()), \
                patch.object(probe, "HIKARI_26_4_CI", hashlib.sha256(b"164ae744").hexdigest()):
            self.assertEqual(pins, probe.install_quickshop_economy(self.root, self.plugins, ci_26_4=True))
            self.assertEqual(set(pins), {p.name for p in self.plugins.iterdir()})
            (self.root / "server.jar").write_bytes(b"26.4")
            (self.plugins / "QuickShop-Hikari.jar").write_bytes(b"164ae744")
            probe.require_quickshop_ci_inputs(self.root)
            for path in (self.root / "server.jar", *self.plugins.iterdir()):
                saved = path.read_bytes()
                path.write_bytes(b"stale")
                with self.subTest(name=path.name), self.assertRaisesRegex(RuntimeError, path.name):
                    probe.require_quickshop_ci_inputs(self.root)
                path.write_bytes(saved)

    def test_26_4_ledger_seed_requires_one_reviewed_default(self):
        import zipfile
        from scripts import resource_pack_doctor_probe as probe

        with zipfile.ZipFile(self.plugins / "QuickShop-Hikari.jar", "w") as jar:
            jar.writestr("config.yml", "tax:\n  account: tax\n    rate: 0.05\nuse-crowdin-ota: true\n")
        for count in (0, 2, 1):
            with zipfile.ZipFile(self.plugins / "MeowEco.jar", "w") as jar:
                jar.writestr("config.yml", "currencies:\n  coins:\n" + "    initial-balance: 100.0\n" * count)
            if count != 1:
                with self.assertRaisesRegex(RuntimeError, "starting balance"):
                    probe.configure_quickshop_commerce(self.plugins, ci_26_4=True)
                continue
            probe.configure_quickshop_commerce(self.plugins, ci_26_4=True)
            self.assertEqual("currencies:\n  coins:\n    initial-balance: 0.0\n",
                             (self.plugins / "MeowEco/config.yml").read_text())

    def test_pinned_economy_must_be_active(self):
        from scripts import resource_pack_doctor_probe as probe

        log = self.root / "console.log"
        bridge = "[QuickShop-Hikari] Selected economy bridge: BuiltIn-VaultUnlocked\n"
        for ci, provider in ((True, "MeowEco"), (False, "banco")):
            active = f"[QuickShop-Hikari] Using economy system: {provider}\n"
            log.write_text(active + bridge)
            probe.require_quickshop_provider(log, ci_26_4=ci)
            with self.assertRaises(RuntimeError):
                probe.require_quickshop_provider(log, ci_26_4=not ci)
            log.write_text(active)
            with self.assertRaises(RuntimeError):
                probe.require_quickshop_provider(log, ci_26_4=ci)

    def test_loopback_protocol_login_compression_and_play_ids(self):
        import io
        import struct
        import uuid
        from unittest.mock import MagicMock
        from scripts import quickshop_client as client

        name = "SFLShopBot"
        login = b"\x02" + uuid.UUID("d447f2c9-cf79-3b6a-963e-22de4f71fe2e").bytes + client.string(name)
        position = client.varint(7) + struct.pack(">ddd24xffI", 2.5, -60, -3.5, 0, 0, 0)
        for protocol, prefix, join, teleport in ((777, b"\0", 50, 73), (778, b"", 51, 74)):
            # The login acknowledgement is still uncompressed in 778. Both compress configuration.
            packets = (b"\x03" + client.varint(256), prefix + login, b"\0\x03",
                       bytes([0, join]), bytes([0, teleport]) + position)
            stream = io.BytesIO(b"".join(map(client.sized, packets)))
            sock = MagicMock()
            sock.__enter__.return_value = sock
            sock.makefile.return_value = stream
            sock.recv.side_effect = stream.read
            ready = [([sock], [], [])] * len(packets) + [([client.sys.stdin], [], [])]
            with self.subTest(protocol=protocol), patch.object(client.socket, "create_connection", return_value=sock), \
                    patch.object(client.select, "select", side_effect=ready), patch.object(client.time, "sleep"), \
                    patch.object(client.os, "read", return_value=b"quit\n"), patch("builtins.print"), \
                    patch.object(client.sys.stdin, "fileno", return_value=0):
                self.assertEqual(0, client.run(25565, name, protocol))
            frames = [call.args[0] for call in sock.sendall.call_args_list]
            self.assertEqual(client.sized(prefix + b"\x03"), frames[2])
            self.assertEqual(client.sized(b"\0\x03"), frames[4])
            self.assertIn(client.sized(b"\0\x2c"), frames)


class QuickShopNumericTest(unittest.TestCase):
    phases = ("prepare", "preview", "checkpoint", "active", "resume", "restart", "idempotent")

    def setUp(self):
        temporary = tempfile.TemporaryDirectory()
        self.addCleanup(temporary.cleanup)
        self.proof = Path(temporary.name)
        self.captured = {}
        for phase in self.phases:
            self.write(phase, self.snapshot(phase))

    def snapshot(self, phase):
        data = QuickShopSnapshotTest.snapshot(phase)
        data.update(sql_type=0, loaded_type=0, owner_offline=True)
        active = phase in ("active", "resume", "restart", "idempotent")
        data["numeric"] = {
            "control_sha256": "b" * 64 if active else data["slots"][0]["sha256"],
            "control_before_images": int(active),
            "managed_deferrals": int(phase != "prepare"),
            "steel_candidates": int(phase in ("preview", "checkpoint", "active")),
            "repairs": int(phase == "active"),
        }
        return data

    def write(self, phase, data):
        (self.proof / f"quickshop-numeric-{phase}.json").write_text(json.dumps(data))
        self.captured[phase] = data

    def test_requires_all_seven_fresh_sql_snapshots_across_three_boots(self):
        require_quickshop_numeric(self.proof, self.captured)
        for phase in self.phases:
            (self.proof / f"quickshop-numeric-{phase}.json").unlink()
            with self.subTest(phase=phase), self.assertRaises(RuntimeError):
                require_quickshop_numeric(self.proof, self.captured)
            self.write(phase, self.snapshot(phase))
        with self.assertRaises(RuntimeError):
            require_quickshop_numeric(self.proof, dict(reversed(list(self.captured.items()))))
        with self.assertRaises(RuntimeError):
            require_quickshop_sql(self.proof)

    def test_unvisited_owner_missing_control_duplicate_journal_or_repeat_repair_fail(self):
        for phase, field, value in (
            ("preview", "managed_deferrals", 0), ("preview", "steel_candidates", 0),
            ("checkpoint", "control_before_images", 1), ("checkpoint", "control_sha256", "b" * 64),
            ("active", "control_sha256", self.captured["prepare"]["slots"][0]["sha256"]),
            ("active", "managed_deferrals", 0), ("active", "control_before_images", 0),
            ("resume", "managed_deferrals", True), ("resume", "repairs", 1),
            ("restart", "control_before_images", 2), ("restart", "control_sha256", "c" * 64),
            ("idempotent", "repairs", 1), ("idempotent", "managed_deferrals", 0),
        ):
            changed = self.snapshot(phase)
            changed["numeric"][field] = value
            self.write(phase, changed)
            with self.subTest(phase=phase, field=field, value=value), self.assertRaises(RuntimeError):
                require_quickshop_numeric(self.proof, self.captured)
            self.write(phase, self.snapshot(phase))

    def test_one_plain_control_explains_every_candidate_and_repair_on_both_sides(self):
        for side, shop_type in (("SELLING", 0), ("BUYING", 1)):
            for phase in self.phases:
                expected = self.snapshot(phase)
                expected.update(loaded_type=shop_type, sql_type=shop_type)
                self.write(phase, expected)
                self.assertEqual(expected, read_quickshop_snapshot(self.proof, phase, numeric=True, side=side))
                for field in ("steel_candidates", "repairs"):
                    for count in (0, 1, 2):
                        if count == expected["numeric"][field]:
                            continue
                        changed = self.snapshot(phase)
                        changed.update(loaded_type=shop_type, sql_type=shop_type)
                        changed["numeric"][field] = count
                        self.write(phase, changed)
                        with self.subTest(side=side, phase=phase, field=field, count=count), self.assertRaises(RuntimeError):
                            read_quickshop_snapshot(self.proof, phase, numeric=True, side=side)

    def test_each_sweep_must_keep_original_identity_and_every_item_byte(self):
        for phase in self.phases[1:]:
            for mode in ("sql", "stock"):
                changed = self.snapshot(phase)
                if mode == "sql":
                    changed.update(sql_id=82, loaded_id=82)
                else:
                    changed["slots"][26]["sha256"] = "c" * 64
                self.write(phase, changed)
                with self.subTest(phase=phase, mode=mode), self.assertRaises(RuntimeError):
                    require_quickshop_numeric(self.proof, self.captured)
                self.write(phase, self.snapshot(phase))

    def test_buying_requires_the_expected_sql_and_runtime_type_at_every_restart(self):
        for phase in self.phases:
            self.write(phase, self.snapshot(phase) | {"sql_type": 1, "loaded_type": 1})
        require_quickshop_numeric(self.proof, self.captured, side="BUYING")
        with self.assertRaises(RuntimeError):
            require_quickshop_numeric(self.proof, self.captured, side="SELLING")
        for phase in self.phases:
            valid = self.captured[phase]
            for change in ({"sql_type": 0}, {"loaded_type": 0}, {"owner_offline": False},
                           {"owner_offline": 1}, {"sql_type": True}, {"loaded_type": 1.0}):
                self.write(phase, valid | change)
                with self.subTest(phase=phase, change=change), self.assertRaises(RuntimeError):
                    require_quickshop_numeric(self.proof, self.captured, side="BUYING")
                self.write(phase, valid)

    def test_side_option_requires_a_disposable_numeric_or_pair_fixture(self):
        import contextlib
        import io
        from scripts.resource_pack_doctor_probe import main
        args = ["probe", "--core", "unused.jar", "--java-home", "unused", "--server-jar", "unused.jar",
                "--work-dir", "unused-world", "--quickshop-side"]
        for flags in (["BUYING"], ["SELLING", "--quickshop-api-only", "--quickshop-jar", "unused"],
                      ["OTHER", "--quickshop-numeric-only", "--quickshop-economy-dir", "unused"]):
            with self.subTest(flags=flags), patch("sys.argv", args + flags), patch("pathlib.Path.mkdir") as mkdir:
                with contextlib.redirect_stderr(io.StringIO()), self.assertRaises(SystemExit) as caught:
                    main()
                self.assertEqual(2, caught.exception.code)
                mkdir.assert_not_called()

    def test_quickshop_numeric_requires_its_own_paper_fixture_before_setup(self):
        import contextlib
        import io
        from scripts.resource_pack_doctor_probe import main
        args = ["probe", "--core", "unused.jar", "--java-home", "unused", "--server-jar", "unused.jar",
                "--work-dir", "unused-world", "--quickshop-numeric-only", "--quickshop-economy-dir", "unused"]
        for conflict in (None, "--numeric-refresh-only", "--quickshop-api-only", "--fresh-model-defaults-only",
                         "--expect-folia", "--verify-paxel-player"):
            flags = [] if conflict is None else ["--quickshop-jar", "unused.jar", conflict]
            with self.subTest(flag=conflict), patch("sys.argv", args + flags), patch("pathlib.Path.mkdir") as mkdir:
                with contextlib.redirect_stderr(io.StringIO()), self.assertRaises(SystemExit) as caught:
                    main()
                self.assertEqual(2, caught.exception.code)
                mkdir.assert_not_called()


class QuickShopPairTest(unittest.TestCase):
    phases = ("prepare", "before", "veto", "apply", "reopen", "rollback", "restored",
              "partial", "mixed", "recover", "recovered")

    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.proof = Path(temp.name)
        self.image = self.proof / "quickshop-pair-before.bin"
        self.image.write_bytes(b"synthetic-only")
        self.captured = {}
        for phase in self.phases:
            self.write(phase, self.snapshot(phase))

    def snapshot(self, phase, side="SELLING"):
        data = QuickShopSnapshotTest.snapshot(phase)
        listing = 1 if side == "BUYING" else 0
        data.update(sql_type=listing, loaded_type=listing, owner_offline=True)
        if phase in ("before", "reopen", "restored", "recovered"):
            data["transfer"] = ({"shop": [28, 4, 28], "counterparty": [0, 24, 0]} if side == "SELLING" else
                                {"shop": [28, 52, 28], "counterparty": [28, 4, 28]})
        mixed = phase in ("partial", "mixed")
        changed = mixed or phase in ("apply", "reopen")
        data["pair"] = {
            "matching_slots": [0] if mixed else [0, 18], "model": 2200080 if changed else 0,
            "before_sha256": hashlib.sha256(b"synthetic-only").hexdigest(),
            "settings_sha256": "a" * 64, "sale_sha256": ("c" if changed else "b") * 64,
        }
        if changed:
            data["slots"][0]["sha256"] = "d" * 64
        if changed and not mixed:
            data["slots"][18]["sha256"] = "e" * 64
        return data

    def write(self, phase, data):
        (self.proof / f"quickshop-pair-{phase}.json").write_text(json.dumps(data))
        self.captured[phase] = data

    def test_connected_trade_requires_exact_receipt_and_before_image(self):
        totals = dict(player_balance=98100, owner_balance=0, fee_counter=0,
                      stock=28, player_items=0, other_stock=31, other_player_items=18)
        reference = self.captured["prepare"]
        path = self.proof / "quickshop-trade-seed.json"
        original = dict(stage=path.stem, sql_id=reference["sql_id"], pair=reference["pair"],
                        counts={"pre_migration": totals})
        path.write_text(json.dumps(original))
        self.assertEqual(original["counts"], read_commerce_counts(self.proof, "seed", reference))
        for key, value in (("stage", "quickshop-trade-baseline"), ("pair", self.captured["reopen"]["pair"]),
                           ("sql_id", True), ("sql_id", reference["sql_id"] + 1), ("counts", {"before": totals}),
                           ("counts", {"pre_migration": dict(totals, stock=True)})):
            path.write_text(json.dumps(dict(original, **{key: value})))
            with self.subTest(key=key), self.assertRaises(ValueError):
                read_commerce_counts(self.proof, "seed", reference)
        path.write_text('{"stage":"extra",' + json.dumps(original)[1:])
        with self.assertRaises(ValueError):
            read_commerce_counts(self.proof, "seed", reference)
        path.unlink()
        path.symlink_to(self.image)
        with self.assertRaises(ValueError):
            read_commerce_counts(self.proof, "seed", reference)

    def test_actual_commerce_prices_and_restart_deltas(self):
        for side, buy, gross in (("SELLING", True, 65400), ("BUYING", False, 35400)):
            start = dict(player_balance=98100 if buy else 0, owner_balance=0 if buy else 53100,
                         fee_counter=0, stock=28, player_items=0 if buy else 28, other_stock=31,
                         other_player_items=18 if buy else 46)
            money = -gross if buy else gross
            end = dict(start, player_balance=start["player_balance"] + money,
                       owner_balance=start["owner_balance"] - money, stock=4 if buy else 52,
                       player_items=24 if buy else 4)
            receipts = {"seed": {"pre_migration": start}}
            for branch in ("baseline", "candidate"):
                receipts[branch] = dict(before=start, after=end)
                receipts[branch + "-restart"] = dict(restart=end, nonmatch_after=end)
            verify_commerce_counts(receipts, side)
            with self.assertRaises(ValueError):
                verify_commerce_counts(receipts, "BUYING" if buy else "SELLING")
            receipts["candidate-restart"]["nonmatch_after"] = dict(end, stock=end["stock"] - 1)
            with self.assertRaises(ValueError):
                verify_commerce_counts(receipts, side)

    def test_all_observations_and_verified_readback(self):
        require_quickshop_pair(self.proof, self.captured)
        partial = {}
        for phase in self.phases:
            partial[phase] = self.captured[phase]
            require_quickshop_pair(self.proof, partial, through=phase)
            if phase != "recovered":
                with self.assertRaises(RuntimeError):
                    require_quickshop_pair(self.proof, partial)
        with self.assertRaises(RuntimeError):
            require_quickshop_pair(self.proof, dict(reversed(list(partial.items()))))
        (self.proof / "quickshop-pair-veto.json").unlink()
        with self.assertRaises(RuntimeError):
            require_quickshop_pair(self.proof, self.captured)

    def test_reopened_buying_listing_cannot_be_replaced_by_a_selling_row(self):
        for phase in self.phases:
            self.write(phase, self.snapshot(phase, "BUYING"))
            partial = {k: self.captured[k] for k in self.phases[:self.phases.index(phase) + 1]}
            require_quickshop_pair(self.proof, partial, through=phase, side="BUYING")
        for phase in self.phases:
            valid = self.captured[phase]
            for change in ({"sql_type": 0}, {"loaded_type": 0}, {"sql_type": 0, "loaded_type": 0},
                           {"owner_offline": False}, {"loaded_type": True}):
                self.write(phase, valid | change)
                with self.subTest(phase=phase, change=change), self.assertRaises(RuntimeError):
                    require_quickshop_pair(self.proof, self.captured, side="BUYING")
                self.write(phase, valid)
        with self.assertRaises(ValueError):
            read_quickshop_snapshot(self.proof, "reopen", paired=True, side="OTHER")

    def test_transfer_requires_both_exact_deltas_and_restoration_at_each_reopen(self):
        for side, other in (("SELLING", "BUYING"), ("BUYING", "SELLING")):
            for phase in self.phases:
                valid = self.snapshot(phase, side)
                failures = []
                if "transfer" in valid:
                    failures.extend((None, self.snapshot(phase, other)["transfer"]))
                    for key, counts in valid["transfer"].items():
                        for index, value in enumerate(counts):
                            for wrong in (value + 1, float(value)):
                                changed = counts.copy()
                                changed[index] = wrong
                                failures.append(valid["transfer"] | {key: changed})
                    if side == "SELLING":
                        failures.append(valid["transfer"] | {"counterparty": [False, 24, 0]})
                else:
                    failures.append(self.snapshot("before", side)["transfer"])
                for wrong in failures:
                    data = valid.copy()
                    if wrong is None:
                        data.pop("transfer")
                    else:
                        data["transfer"] = wrong
                    self.write(phase, data)
                    with self.subTest(phase=phase, side=side, wrong=wrong), self.assertRaises(RuntimeError):
                        read_quickshop_snapshot(self.proof, phase, paired=True, side=side)
                self.write(phase, valid)
            require_quickshop_pair(self.proof, self.captured, side=side)

    def test_missing_or_changed_before_image_stops_transition(self):
        for contents in (None, b"", b"other", b"x" * 131073):
            if contents is None:
                self.image.unlink()
            else:
                self.image.write_bytes(contents)
            with self.subTest(size=len(contents) if contents is not None else None), self.assertRaises(RuntimeError):
                require_quickshop_pair(self.proof, self.captured)

    def test_stock_only_template_only_incomplete_rollback_and_metadata_loss_rejected(self):
        for phase in self.phases:
            for index in (0, 8, 13, 18, 26):
                changed = self.snapshot(phase)
                changed["slots"][index]["sha256"] = "f" * 64
                if phase == "apply" and index in (0, 18):
                    changed["slots"][index] = self.captured["prepare"]["slots"][index]
                self.write(phase, changed)
                with self.subTest(phase=phase, slot=index), self.assertRaises(RuntimeError):
                    require_quickshop_pair(self.proof, self.captured)
                self.write(phase, self.snapshot(phase))
            changed = self.snapshot(phase)
            changed["pair"]["sale_sha256"] = ("b" if phase in ("apply", "reopen", "partial", "mixed") else "c") * 64
            self.write(phase, changed)
            with self.subTest(phase=phase), self.assertRaises(RuntimeError):
                require_quickshop_pair(self.proof, self.captured)
            self.write(phase, self.snapshot(phase))

    def test_substitution_stale_proof_changed_terms_or_wrong_matcher_cannot_pass(self):
        for key, value in (("matching_slots", [False, 18]), ("matching_slots", [0, 13]),
                           ("model", 0), ("before_sha256", "a" * 64), ("settings_sha256", "e" * 64),
                           ("sale_sha256", "f" * 64)):
            changed = self.snapshot("reopen")
            changed["pair"][key] = value
            self.write("reopen", changed)
            with self.subTest(field=key), self.assertRaises(RuntimeError):
                require_quickshop_pair(self.proof, self.captured)
        self.write("reopen", self.snapshot("reopen"))
        self.write("restored", self.snapshot("restored") | {"loaded_id": 81, "sql_id": 81})
        with self.assertRaises(RuntimeError):
            require_quickshop_pair(self.proof, self.captured)

    def test_recovery_reopens_split_stock_and_checks_before_second_mutation(self):
        from scripts.resource_pack_doctor_probe import SHOP_PAIR_BOOTS
        self.assertEqual(SHOP_PAIR_BOOTS[-3:], (("restored", "partial"), ("mixed", "recover"), ("recovered",)))
        for side in ("BUYING", "SELLING"):
            for phase in self.phases:
                self.write(phase, self.snapshot(phase, side))
            require_quickshop_pair(self.proof, self.captured, side=side)
            for phase in ("partial", "mixed"):
                valid = self.captured[phase]
                for key, value in (("matching_slots", [0, 18]), ("matching_slots", [False]),
                                   ("matching_slots", [18]), ("model", 0), ("sale_sha256", "f" * 64)):
                    self.write(phase, valid | {"pair": valid["pair"] | {key: value}})
                    prefix = {k: self.captured[k] for k in self.phases[:self.phases.index(phase) + 1]}
                    with self.subTest(side=side, phase=phase, key=key), self.assertRaises(RuntimeError):
                        require_quickshop_pair(self.proof, prefix, through=phase, side=side)
                    self.write(phase, valid)

    def test_persistent_wrong_slot_or_template_cannot_qualify_as_an_interrupted_write(self):
        for side in ("SELLING", "BUYING"):
            for phase in self.phases:
                self.write(phase, self.snapshot(phase, side))
            for key in (0, 18, "sale_sha256", "settings_sha256", "before_sha256"):
                for phase in ("partial", "mixed"):
                    data = self.snapshot(phase, side)
                    if type(key) is int:
                        data["slots"][key]["sha256"] = "f" * 64
                    else:
                        data["pair"][key] = "f" * 64
                    self.write(phase, data)
                with self.subTest(side=side, key=key), self.assertRaises(RuntimeError):
                    require_quickshop_pair(self.proof, self.captured, side=side)
                for phase in ("partial", "mixed"):
                    self.write(phase, self.snapshot(phase, side))

    def test_pair_mode_rejects_wrong_inputs_before_creating_a_server(self):
        import contextlib
        import io
        from scripts.resource_pack_doctor_probe import main
        args = ["probe", "--core", "unused.jar", "--java-home", "unused", "--server-jar", "unused.jar",
                "--work-dir", "unused-world", "--quickshop-transaction-only", "--quickshop-jar", str(self.image)]
        for extra in ([], ["--quickshop-economy-dir", "unused"],
                      ["--quickshop-economy-dir", "unused", "--quickshop-numeric-only"],
                      ["--quickshop-economy-dir", "unused", "--quickshop-api-only"]):
            with self.subTest(flags=extra), patch("sys.argv", args + extra), patch("pathlib.Path.mkdir") as mkdir:
                with contextlib.redirect_stderr(io.StringIO()), self.assertRaises(SystemExit) as caught:
                    main()
                self.assertEqual(2, caught.exception.code)
                mkdir.assert_not_called()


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

    def test_late_shutdown_error_reports_the_failing_line_without_dumping_the_log(self):
        output = ("RESOURCE_PACK_DOCTOR_PROBE_PASS numeric-idempotent\n"
                  "[21:10:44 INFO]: [Slimefun] Disabling Slimefun\n"
                  "[21:10:44 ERROR]: [Slimefun] Failed to schedule a Folia-owned machine chunk tick.\n"
                  "unrelated line\n")
        with self.assertRaisesRegex(RuntimeError, "completed-log error at line 3") as caught:
            require_completed_probe_log(output, "second boot", strict=True)
        self.assertIn("Folia-owned machine chunk tick", str(caught.exception))
        self.assertNotIn("unrelated line", str(caught.exception))

    def test_numeric_and_fresh_still_reject_other_errors_anywhere_in_completed_log(self):
        error = "[14:28:28 ERROR]: Unrelated fixture startup or shutdown failure\n"
        for mode in ("numeric", "fresh"):
            for output in (error + self.clean, self.clean + error):
                with self.subTest(mode=mode, output=output), self.assertRaisesRegex(RuntimeError, "completed-log"):
                    require_completed_probe_log(output, mode, strict=True)

    def run_actual_stop(self, numeric, fresh, appended_output, exit_code=0, *, shop_numeric=False, paired=False, commerce=False, boot=None):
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
            "args": SimpleNamespace(numeric_refresh_only=numeric, fresh_model_defaults_only=fresh,
                                    quickshop_numeric_only=shop_numeric, quickshop_transaction_only=paired,
                                    quickshop_commerce_only=commerce),
            "require_completed_probe_log": require_completed_probe_log,
            "require_manual_pass_count": require_manual_pass_count,
        }
        exec(compile(function, probe.__file__, "exec"), namespace)
        with tempfile.TemporaryDirectory() as temporary:
            log = (Path(temporary) / (f"console-{boot}.log" if boot else "console.log")).open("w", encoding="utf-8")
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

    def test_commerce_rejects_late_errors_in_both_copies(self):
        for boot in (1, 2, 3, 4, 5, 6):
            with self.subTest(boot=boot), self.assertRaisesRegex(RuntimeError, "completed-log"):
                self.run_actual_stop(False, False, self.deliberate_policy_error, commerce=True, boot=boot)

    def test_third_boot_rejects_a_late_extra_sweep_even_at_shutdown(self):
        line = "[INFO] Resource-pack Doctor pass: 3 stacks scanned\n"
        for shop in (False, True):
            expected = 2 if shop else 5
            self.run_actual_stop(not shop, False, line * expected, shop_numeric=shop, boot=3)
            for unexpected in (expected - 1, expected + 1):
                with self.assertRaisesRegex(RuntimeError, "manual Doctor passes"):
                    self.run_actual_stop(not shop, False, line * unexpected, shop_numeric=shop, boot=3)

    def test_configured_restart_requires_exactly_one_explicit_resume_through_shutdown(self):
        line = "[INFO] Resource-pack Doctor pass: 3 stacks scanned\n"
        self.run_actual_stop(True, False, line, boot=4)
        for unexpected in (0, 2):
            with self.assertRaisesRegex(RuntimeError, "manual Doctor passes"):
                self.run_actual_stop(True, False, line * unexpected, boot=4)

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

    def test_numeric_shop_rejects_shutdown_errors(self):
        with self.assertRaisesRegex(RuntimeError, "completed-log"):
            self.run_actual_stop(False, False, self.deliberate_policy_error, shop_numeric=True)
        with self.assertRaisesRegex(RuntimeError, "completed-log"):
            self.run_actual_stop(False, False, self.deliberate_policy_error, paired=True)


class NativeProbeCompletionTest(unittest.TestCase):
    def setUp(self):
        self.temporary = tempfile.TemporaryDirectory()
        self.addCleanup(self.temporary.cleanup)
        self.proof = Path(self.temporary.name)
        self.log = self.proof / "console.log"
        self.log.write_text("[10:00:00 INFO]: Done (1s)!\n", encoding="utf-8")
        self.process = SimpleNamespace(poll=Mock(return_value=None))
        self.submitted = set()

    def publish(self, action="prepare", *, duplicate=False, failure=False):
        line = "RESOURCE_PACK_DOCTOR_PROBE_PASS " + action + " | Paper 26.3\n"
        (self.proof / (action + ".pass")).write_text(line, encoding="utf-8")
        with self.log.open("a", encoding="utf-8") as out:
            out.write("[10:00:01 INFO]: [ResourcePackDoctorProbe] " + line)
            if duplicate:
                out.write("[10:00:02 INFO]: [ResourcePackDoctorProbe] " + line)
            if failure:
                out.write("[10:00:02 ERROR]: RESOURCE_PACK_DOCTOR_PROBE_FAIL late\n")
        return line.rstrip("\n")

    def execute(self, command, number=1, action="prepare"):
        return execute_probe_phase(self.process, number, action, self.proof, self.log,
                                   self.submitted, command)

    def test_live_true_predicate_is_checked_before_and_after_completion(self):
        predicate = Mock(return_value=True)
        wait_for_native_probe(predicate, self.process, self.log)
        self.assertEqual(2, self.process.poll.call_count)
        predicate.assert_called_once_with()

    def test_dead_process_cannot_pass_an_already_true_predicate(self):
        self.process.poll.return_value = 0
        predicate = Mock(return_value=True)
        with self.assertRaisesRegex(RuntimeError, "Native probe failed"):
            wait_for_native_probe(predicate, self.process, self.log)
        predicate.assert_not_called()

    def test_existing_failure_cannot_pass_an_already_true_predicate(self):
        self.log.write_text("RESOURCE_PACK_DOCTOR_PROBE_FAIL earlier\n", encoding="utf-8")
        predicate = Mock(return_value=True)
        with self.assertRaisesRegex(RuntimeError, "Native probe failed"):
            wait_for_native_probe(predicate, self.process, self.log)
        predicate.assert_not_called()

    def test_process_exit_during_success_observation_is_rejected(self):
        self.process.poll.side_effect = (None, 0)
        with self.assertRaisesRegex(RuntimeError, "Native probe failed"):
            wait_for_native_probe(lambda: True, self.process, self.log)

    def test_failure_written_by_success_observation_is_rejected(self):
        def predicate():
            self.log.write_text("RESOURCE_PACK_DOCTOR_PROBE_FAIL concurrent\n", encoding="utf-8")
            return True

        with self.assertRaisesRegex(RuntimeError, "Native probe failed"):
            wait_for_native_probe(predicate, self.process, self.log)

    def test_missing_completion_retains_the_120_second_deadline(self):
        with patch("scripts.resource_pack_doctor_probe.time.monotonic", side_effect=(1, 121)):
            with patch("scripts.resource_pack_doctor_probe.time.sleep") as sleep:
                with self.assertRaises(TimeoutError):
                    wait_for_native_probe(lambda: False, self.process, self.log)
                sleep.assert_not_called()

    def test_success_observed_after_deadline_is_not_accepted(self):
        with patch("scripts.resource_pack_doctor_probe.time.monotonic", side_effect=(1, 121)):
            with self.assertRaises(TimeoutError):
                wait_for_native_probe(lambda: True, self.process, self.log)

    def test_fresh_phase_requires_exact_file_and_console_proof(self):
        command = Mock(side_effect=lambda process, text: self.publish())
        line = self.execute(command)
        self.assertEqual("RESOURCE_PACK_DOCTOR_PROBE_PASS prepare | Paper 26.3", line)
        command.assert_called_once_with(self.process, "rpdoctorprobe prepare")
        self.assertEqual({(1, "prepare")}, self.submitted)

    def test_existing_proof_is_preserved_and_command_is_not_sent(self):
        marker = self.proof / "prepare.pass"
        marker.write_text("stale evidence\n", encoding="utf-8")
        command = Mock()
        with self.assertRaisesRegex(RuntimeError, "Existing native phase proof"):
            self.execute(command)
        command.assert_not_called()
        self.assertEqual("stale evidence\n", marker.read_text(encoding="utf-8"))
        self.assertFalse(self.submitted)

    def test_same_boot_cannot_repeat_phase_even_if_marker_was_removed(self):
        self.execute(lambda process, text: self.publish())
        (self.proof / "prepare.pass").unlink()
        command = Mock()
        with self.assertRaisesRegex(RuntimeError, "Duplicate native phase invocation"):
            self.execute(command)
        command.assert_not_called()

    def test_documented_new_boot_may_repeat_after_explicit_marker_reset(self):
        self.execute(lambda process, text: self.publish())
        (self.proof / "prepare.pass").unlink()
        self.log.write_text("[10:01:00 INFO]: New boot\n", encoding="utf-8")
        self.process = SimpleNamespace(poll=Mock(return_value=None))
        self.execute(lambda process, text: self.publish(), number=2)
        self.assertEqual({(1, "prepare"), (2, "prepare")}, self.submitted)

    def test_submission_failure_does_not_authorize_an_unrecorded_retry(self):
        with self.assertRaisesRegex(OSError, "closed stdin"):
            self.execute(Mock(side_effect=OSError("closed stdin")))
        self.assertEqual({(1, "prepare")}, self.submitted)
        command = Mock()
        with self.assertRaisesRegex(RuntimeError, "Duplicate native phase invocation"):
            self.execute(command)
        command.assert_not_called()

    def test_duplicate_console_marker_is_rejected(self):
        with self.assertRaisesRegex(RuntimeError, "Duplicate native phase console proof"):
            self.execute(lambda process, text: self.publish(duplicate=True))

    def test_phase_marker_cannot_hide_a_concurrent_fail_record(self):
        with self.assertRaisesRegex(RuntimeError, "Native probe failed"):
            self.execute(lambda process, text: self.publish(failure=True))

    def test_file_before_logger_flush_waits_for_matching_console_line(self):
        line = "RESOURCE_PACK_DOCTOR_PROBE_PASS prepare | Paper 26.3\n"

        def command(process, text):
            (self.proof / "prepare.pass").write_text(line, encoding="utf-8")

        def flush_logger(delay):
            self.assertEqual(0.25, delay)
            with self.log.open("a", encoding="utf-8") as out:
                out.write("[10:00:01 INFO]: [ResourcePackDoctorProbe] " + line)

        with patch("scripts.resource_pack_doctor_probe.time.sleep", side_effect=flush_logger) as sleep:
            self.assertEqual(line.rstrip(), self.execute(command))
            sleep.assert_called_once_with(0.25)

    def test_phase_proof_changed_while_waiting_for_console_is_rejected(self):
        def command(process, text):
            (self.proof / "prepare.pass").write_text(
                "RESOURCE_PACK_DOCTOR_PROBE_PASS prepare | First runtime\n", encoding="utf-8")

        with patch("scripts.resource_pack_doctor_probe.time.sleep", side_effect=lambda delay: self.publish()):
            with self.assertRaisesRegex(RuntimeError, "proof changed during acceptance"):
                self.execute(command)

    def test_unattributed_or_wrong_logger_text_cannot_stand_in_for_console_proof(self):
        for prefix in ("printed text ", "[10:00:01 INFO]: [OtherPlugin] "):
            with self.subTest(prefix=prefix):
                marker = self.proof / "prepare.pass"
                marker.unlink(missing_ok=True)
                self.submitted.clear()
                self.log.write_text("[10:00:00 INFO]: Done\n", encoding="utf-8")

                def command(process, text):
                    line = "RESOURCE_PACK_DOCTOR_PROBE_PASS prepare | Paper 26.3\n"
                    marker.write_text(line, encoding="utf-8")
                    with self.log.open("a", encoding="utf-8") as out:
                        out.write(prefix + line)

                with patch("scripts.resource_pack_doctor_probe.time.monotonic", side_effect=(1, 121)):
                    with self.assertRaises(TimeoutError):
                        self.execute(command)

    def test_wrong_action_empty_runtime_and_multiline_proofs_are_rejected(self):
        valid = "RESOURCE_PACK_DOCTOR_PROBE_PASS prepare | Paper 26.3\n"
        for text in ("", valid + "\n", valid + valid, valid.replace("prepare", "prepared"),
                     valid.replace("Paper 26.3", "   "), "prefix " + valid):
            with self.subTest(text=text), self.assertRaisesRegex(RuntimeError, "Malformed native phase proof"):
                require_phase_proof(text, "prepare")


class PlayerProbeLifecycleTest(unittest.TestCase):
    def setUp(self):
        self.temporary = tempfile.TemporaryDirectory()
        self.addCleanup(self.temporary.cleanup)
        self.root = Path(self.temporary.name)
        self.log = self.root / "console-2.log"
        self.log.write_text("[10:00:00 INFO]: Done\n", encoding="utf-8")
        self.server = SimpleNamespace(poll=Mock(return_value=None))
        self.client = SimpleNamespace(poll=Mock(return_value=None))

    def wait(self, predicate, retirement=False):
        wait_for_player_probe(predicate, self.server, self.client, self.log, retirement=retirement)

    def test_live_client_and_server_can_complete_both_lifecycles(self):
        for retirement in (False, True):
            with self.subTest(retirement=retirement):
                self.wait(lambda: True, retirement)

    def test_retirement_can_observe_server_proof_after_clean_client_exit(self):
        self.client.poll.return_value = 0
        self.wait(lambda: True, retirement=True)

    def test_retirement_wait_does_not_treat_an_exit_code_as_completion(self):
        self.client.poll.return_value = 1
        with patch("scripts.resource_pack_doctor_probe.time.monotonic", side_effect=(1, 121)):
            with self.assertRaises(TimeoutError):
                self.wait(lambda: False, retirement=True)

    def test_normal_player_cannot_complete_after_client_exit(self):
        for exit_code in (0, 1, 137):
            with self.subTest(exit_code=exit_code):
                self.client.poll.return_value = exit_code
                with self.assertRaisesRegex(RuntimeError, "Native probe failed"):
                    self.wait(lambda: True)

    def test_neither_lifecycle_accepts_a_stopped_server(self):
        self.server.poll.return_value = 0
        for retirement in (False, True):
            with self.subTest(retirement=retirement), self.assertRaisesRegex(RuntimeError, "Native probe failed"):
                self.wait(lambda: True, retirement)

    def test_server_exit_during_completion_is_rejected_for_both_lifecycles(self):
        def completed():
            self.server.poll.return_value = 0
            return True

        for retirement in (False, True):
            self.server.poll.return_value = None
            with self.subTest(retirement=retirement), self.assertRaisesRegex(RuntimeError, "Native probe failed"):
                self.wait(completed, retirement)

    def test_client_exit_during_completion_is_only_allowed_while_retiring(self):
        def completed():
            self.client.poll.return_value = 0
            return True

        with self.assertRaisesRegex(RuntimeError, "Native probe failed"):
            self.wait(completed)
        self.client.poll.return_value = None
        self.wait(completed, retirement=True)

    def test_probe_failure_before_or_during_completion_is_never_accepted(self):
        for retirement in (False, True):
            for concurrent in (False, True):
                self.log.write_text("" if concurrent else "RESOURCE_PACK_DOCTOR_PROBE_FAIL earlier\n")

                def completed():
                    self.log.write_text("RESOURCE_PACK_DOCTOR_PROBE_FAIL concurrent\n")
                    return True

                with self.subTest(retirement=retirement, concurrent=concurrent):
                    with self.assertRaisesRegex(RuntimeError, "Native probe failed"):
                        self.wait(completed, retirement)

    def test_retirement_proof_after_original_deadline_is_rejected(self):
        self.client.poll.return_value = 0
        with patch("scripts.resource_pack_doctor_probe.time.monotonic", side_effect=(1, 121)):
            with self.assertRaises(TimeoutError):
                self.wait(lambda: True, retirement=True)

    def run_actual_connect(self, stage):
        """Exercise the actual driver wiring when the client exits before polling."""
        import ast
        from scripts import resource_pack_doctor_probe as probe

        module = ast.parse(Path(probe.__file__).read_text())
        main = next(node for node in module.body if isinstance(node, ast.FunctionDef) and node.name == "main")
        connect = next(node for node in main.body if isinstance(node, ast.FunctionDef) and node.name == "connect_player")
        function = ast.fix_missing_locations(ast.Module(body=[connect], type_ignores=[]))
        self.client.poll.return_value = 0

        def launch(*args, **kwargs):
            (self.root / "player-connected.ready").touch()
            (self.root / f"player-{stage}.pass").write_text("server phase proof\n", encoding="utf-8")
            self.addCleanup(kwargs["stdout"].close)
            return self.client

        namespace = {
            "proof": self.root, "root": self.root, "repo": self.root, "port": 12345, "clients": [],
            "args": SimpleNamespace(protocol_module=self.root), "print": Mock(),
            "subprocess": SimpleNamespace(Popen=launch, PIPE=-1, STDOUT=-2),
            "wait_for_player_probe": wait_for_player_probe,
        }
        exec(compile(function, probe.__file__, "exec"), namespace)
        return namespace["connect_player"](self.server, 2, stage)

    def test_actual_retirement_connection_accepts_already_exited_clean_client(self):
        client, stream = self.run_actual_connect("retire")
        self.assertIs(self.client, client)
        self.assertFalse(stream.closed)

    def test_actual_normal_connections_still_reject_already_exited_client(self):
        for stage in ("seed", "join"):
            with self.subTest(stage=stage), self.assertRaisesRegex(RuntimeError, "Native probe failed"):
                self.run_actual_connect(stage)


class IdentityTimingProofTest(unittest.TestCase):
    def setUp(self):
        self.temporary = tempfile.TemporaryDirectory()
        self.addCleanup(self.temporary.cleanup)
        self.proof = Path(self.temporary.name)
        self.path = self.proof / "identity-timings.json"
        self.log = self.proof / "console.log"
        self.log.write_text("[10:00:00 INFO]: Done\n", encoding="utf-8")
        self.process = SimpleNamespace(poll=Mock(return_value=None))

    def document(self, action="identity"):
        row = {"start_nanos": 100, "end_nanos": 105, "elapsed_nanos": 5, "successful": True}
        return {"schema": 1, "action": action, "run_id": "11111111-2222-3333-4444-555555555555",
                "status": "COMPLETE", "slice_count": 1, "unit_count": 1, "operation_count": 1,
                "max_slice_nanos": 5, "max_unit_nanos": 5, "max_operation_nanos": 5,
                "slices": [dict(row)], "units": [dict(row)], "operations": [dict(row)]}

    def write(self, data):
        self.path.write_text(json.dumps(data), encoding="utf-8")

    def publish(self, *, timing=True):
        if timing:
            self.write(self.document())
        line = "RESOURCE_PACK_DOCTOR_PROBE_PASS identity | Paper 26.3\n"
        (self.proof / "identity.pass").write_text(line, encoding="utf-8")
        with self.log.open("a", encoding="utf-8") as output:
            output.write("[10:00:01 INFO]: [ResourcePackDoctorProbe] " + line)

    def test_complete_identity_artifact_and_terminal_proof_are_required_together(self):
        result = execute_probe_phase(self.process, 1, "identity", self.proof, self.log, set(),
                                     lambda process, text: self.publish())
        self.assertEqual("RESOURCE_PACK_DOCTOR_PROBE_PASS identity | Paper 26.3", result)
        self.assertEqual(self.document(), require_identity_timing(self.path, "identity"))

    def test_terminal_marker_without_timing_evidence_is_rejected(self):
        with self.assertRaisesRegex(RuntimeError, "Missing or unreadable native identity timing"):
            execute_probe_phase(self.process, 1, "identity", self.proof, self.log, set(),
                                lambda process, text: self.publish(timing=False))

    def test_stale_timing_cannot_be_reused_with_a_new_marker(self):
        self.write(self.document())
        command = Mock()
        with self.assertRaisesRegex(RuntimeError, "Existing native identity timing"):
            execute_probe_phase(self.process, 1, "identity", self.proof, self.log, set(), command)
        command.assert_not_called()
        self.assertEqual(self.document(), json.loads(self.path.read_text(encoding="utf-8")))

    def test_incomplete_wrong_action_and_wrong_run_identity_are_rejected(self):
        for field, value in (("status", "PENDING"), ("action", "identity-restart"),
                             ("run_id", ""), ("schema", 2), ("schema", True)):
            data = self.document()
            data[field] = value
            self.write(data)
            with self.subTest(field=field), self.assertRaisesRegex(RuntimeError, "timing identity"):
                require_identity_timing(self.path, "identity")

    def test_count_types_missing_work_and_false_maxima_are_rejected(self):
        for field, value in (("slice_count", True), ("unit_count", 0), ("operation_count", 2),
                             ("slices", []), ("max_unit_nanos", 4)):
            data = self.document()
            data[field] = value
            self.write(data)
            with self.subTest(field=field), self.assertRaises(RuntimeError):
                require_identity_timing(self.path, "identity")

    def test_failed_or_inconsistent_measured_work_is_rejected(self):
        for collection in ("slices", "units", "operations"):
            for field, value in (("successful", 1), ("elapsed_nanos", -1),
                                 ("end_nanos", 110), ("start_nanos", "100")):
                data = self.document()
                data[collection][0][field] = value
                self.write(data)
                with self.subTest(collection=collection, field=field), self.assertRaisesRegex(
                        RuntimeError, "timing row"):
                    require_identity_timing(self.path, "identity")

    def test_failed_slice_or_assertion_unit_cannot_pass(self):
        for collection in ("slices", "units"):
            data = self.document()
            data[collection][0]["successful"] = False
            self.write(data)
            with self.subTest(collection=collection), self.assertRaisesRegex(RuntimeError, "timing row"):
                require_identity_timing(self.path, "identity")

    def test_expected_native_operation_failure_remains_diagnostic_in_passing_unit(self):
        data = self.document()
        data["operations"][0]["successful"] = False
        self.write(data)
        self.assertEqual(data, require_identity_timing(self.path, "identity"))

    def test_unreadable_or_partial_timing_never_passes(self):
        self.path.write_text('{"schema": 1,', encoding="utf-8")
        with self.assertRaisesRegex(RuntimeError, "Missing or unreadable native identity timing"):
            require_identity_timing(self.path, "identity")


CLIENT = (
    "Doctor client reached play: SFLDoctorBot 015cac31-2c45-3f43-86e1-6e94914a0e79\n"
    "Error: read ECONNRESET\n"
    "    at TCP.onStreamRead (node:internal/stream_base_commons:221:20)\n"
)
WRITE_CLIENT = (
    "Doctor client reached play: SFLDoctorBot 015cac31-2c45-3f43-86e1-6e94914a0e79\n"
    "Error: write ECONNRESET\n"
    "    at afterWriteDispatched (node:internal/stream_base_commons:138:10)\n"
    "    at writeGeneric (node:internal/stream_base_commons:126:10)\n"
    "    at Socket._writeGeneric (node:net:1324:11)\n"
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

    def test_only_one_confirmed_socket_write_reset_after_play_is_accepted(self):
        self.assertTrue(confirmed_retirement_reset(1, WRITE_CLIENT, SERVER, PROOF))
        for client in (
                WRITE_CLIENT.replace("write ECONNRESET", "write EPIPE"),
                WRITE_CLIENT.replace("write ECONNRESET", "connect ECONNRESET"),
                WRITE_CLIENT.replace("015cac31", "deadbeef"),
                WRITE_CLIENT.replace("afterWriteDispatched", "otherFailure"),
                WRITE_CLIENT + "TypeError: unexpected packet\n",
                WRITE_CLIENT + "Error: read ECONNRESET\n",
                WRITE_CLIENT + "Unexpected client disconnect: socket closed\n",
                WRITE_CLIENT + WRITE_CLIENT,
                "\n".join(WRITE_CLIENT.splitlines()[::-1])):
            with self.subTest(client=client):
                self.assert_rejected(client=client)

    def test_write_reset_requires_one_exact_ordered_server_disconnect(self):
        for server in (
                SERVER.replace("SFLDoctorBot joined the game", "Somebody joined the game"),
                SERVER.replace("retirement probe", "retirement probe timed out"),
                SERVER.replace("left the game", "is still online"),
                SERVER.replace(PROOF, ""),
                SERVER + "RESOURCE_PACK_DOCTOR_PROBE_FAIL ownership\n",
                "[INFO]: SFLDoctorBot lost connection: Timed out\n" + SERVER,
                SERVER + SERVER):
            with self.subTest(server=server):
                self.assert_rejected(client=WRITE_CLIENT, server=server)
        self.assert_rejected(client=WRITE_CLIENT, proof=PROOF.replace("26.2-7", "26.3-30"))
        self.assert_rejected(client=WRITE_CLIENT, exit_code=2)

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
