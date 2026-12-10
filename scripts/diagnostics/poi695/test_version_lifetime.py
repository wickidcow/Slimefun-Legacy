"""Offline checks for the #695 no-addon, fixed-seed control."""
from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch

import version_lifetime as v

WORLD = "ec0c7ace-de86-47af-9416-baf9fa2e0dbb"
PAPER = "paper-26.3-273"
POI = ("[11:57:33 ERROR]: [ca.spottedleaf.moonrise.common.util.TickThread] Thread failed main thread check: "
       "Accessing poi chunk off-main, context=thread=Paper Common Worker #0, world=minecraft:overworld, chunk_pos=[253, 253]")


def console(runtime, label):
    name, version, build = runtime.split("-")
    pin = v.PINS[runtime]
    rev = "main@" + pin["revision"] if "revision" in pin else "HEAD@aabbccd"
    desc = f"{version}-{build}-{rev} (timestamp)"
    arm = label in v.matched.MODES
    rows = [f"[bootstrap] Loading {name.title()} {desc} for Minecraft {version}",
            f"[PluginInitializerManager] Initialized {1 if arm else 0} plugin" + ("" if arm else "s"),
            f"This server is running {name.title()} version {desc} (Implementing API version "
            f"{version}.build.{build}-{pin['channel'].lower()})", "Starting Minecraft server on 127.0.0.1:0"]
    helper = "[POI695MatchedTicket] "
    pair = helper + v.matched.PREFIX
    if arm:
        rows.extend([helper + "Enabling POI695MatchedTicket v1.0.0", pair + "READY"])
    rows.append("Done (1.234s)!")
    if arm:
        rows.extend([pair + f"BEGIN {label} world={WORLD} seed={v.paper.SEED}", pair + "FIRST 256,256",
                     pair + ("SECOND 256,256" if label == "lookup" else "ADD true")])
        if label == "release":
            rows.append(pair + "RELEASE true")
        rows.append(pair + "PASS " + label)
    rows.extend(["[Not Secure] [Server] POI695_ACK_" + label.upper(), "Stopping server"])
    if arm:
        rows.extend([helper + "Disabling POI695MatchedTicket v1.0.0",
                     pair + {"lookup": "NO_PLUGIN_TICKET", "release": "DISABLED_RELEASED", "ticket": "REMOVE true"}[label]])
    rows += ["Halted I/O scheduler for world 'minecraft:overworld'", "All RegionFile I/O tasks to complete",
             "Awaiting termination of I/O pool for up to 60s..."]
    return "".join("[09:12:34 INFO]: " + s + "\n" for s in rows)


class Controls(unittest.TestCase):
    def check(self, label, raw, runtime=PAPER, **updates):
        row = dict(label=label, complete_clean=True, exit_code=0, forced_kill=False, stop_sent=True,
                   ready_wait_seconds=15)
        row.update(updates)
        v.audit(raw, row, runtime, WORLD)
        return row

    def test_all_versions_phases(self):
        for runtime in v.PINS:
            for label in v.matched.BOOTS + v.matched.MODES:
                self.check(label, console(runtime, label), runtime)

    def test_zero_exit_cannot_hide_error_after_helper_pass(self):
        raw = console(PAPER, "ticket")
        for error in (POI, "[10:23:38 ERROR]: problem", "java.lang.IllegalStateException: problem"):
            with self.assertRaisesRegex(RuntimeError, "strict runtime"):
                self.check("ticket", raw + error)

    def test_no_stale_identity_or_wrong_command(self):
        raw = console(PAPER, "release")
        for old, wrong in (("273-main", "2730-main"), ("273-stable", "273-alpha"), ("127.0.0.1", "0.0.0.0"),
                           ("Initialized 1", "Initialized 2"), ("RELEASE true", "RELEASE false"),
                           ("DISABLED_RELEASED", "REMOVE true"), ("ACK_RELEASE", "ACK_TICKET"),
                           ("Stopping server", ""), ("Awaiting termination", "missing"),
                           ("BEGIN release", "BEGIN ticket"), ("seed=-59", "seed=59"), (WORLD, WORLD[::-1])):
            with self.assertRaises((RuntimeError, ValueError)):
                self.check("release", raw.replace(old, wrong))

    def test_process_rejections(self):
        for change in ({"exit_code": 1}, {"forced_kill": True}, {"stop_sent": False}, {"execution_error": "late"},
                       {"complete_clean": False}, {"ready_wait_seconds": 14.99}):
            with self.assertRaises(RuntimeError):
                self.check("lookup", console(PAPER, "lookup"), **change)

    def test_metadata_bound_to_single_build(self):
        name = "paper-26.4-58"
        pin = v.PINS[name]
        asset = {"name": name + ".jar", "url": v.endpoints(name)[1], "size": pin["bytes"],
                 "checksums": {"sha256": pin["sha256"]}}
        row = {"id": 58, "channel": "ALPHA", "downloads": {"server:default": asset}}
        v.check_metadata(name, [row])
        for bad in ([], [row, row], [dict(row, channel="STABLE")], [dict(row, id=59)]):
            with self.assertRaises(RuntimeError):
                v.check_metadata(name, bad)
        for key, value in (("name", "different"), ("url", "unreviewed"), ("size", 1), ("checksums", {"sha256": "0"*64})):
            with patch.dict(asset, {key: value}), self.assertRaises(RuntimeError):
                v.check_metadata(name, [row])

    def test_purpur_is_experimental_and_has_both_digests(self):
        name = "purpur-26.4-2663"
        meta = dict(project="purpur", version="26.4", build="2663", result="SUCCESS",
                    metadata={"type": "experimental"}, md5=v.PINS[name]["md5"])
        v.check_metadata(name, meta)
        for change in ({"md5": "0"*32}, {"sha256": "0"*64}, {"result": "FAIL"},
                       {"build": "2664"}, {"metadata": {"type": "stable"}}):
            with self.assertRaises(RuntimeError):
                v.check_metadata(name, dict(meta, **change))

    def test_failed_arm_frozen_and_recorded(self):
        with tempfile.TemporaryDirectory() as tmp:
            out = Path(tmp)
            work = out / "ticket"
            (work / v.paper.WORLD_NAME).mkdir(parents=True)
            (work / "server.properties").write_text("level-name=poi695-world\n")
            log = work / "ticket.console.log"
            log.write_text(console(PAPER, "ticket") + POI)
            row = {**v.paper.audit_log(log, 0, False), "stop_sent": True, "ready_wait_seconds": 15, "label": "ticket"}
            with patch.object(v, "check_server"), patch.object(v.matched, "verify_jars"), \
                    patch.object(v.paper, "run_server", return_value=row):
                result = v.phase(work, out, Path("java"), PAPER, "ticket", WORLD)
            self.assertFalse(result["accepted"])
            self.assertEqual(1, result["primary_poi_events"])
            self.assertEqual([POI], result["fault_lines"])
            self.assertEqual(v.paper.sha(out / "ticket-stopped.zip"), result["stopped_world"]["sha256"])


if __name__ == "__main__":
    unittest.main()
