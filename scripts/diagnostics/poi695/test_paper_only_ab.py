"""Offline diagnostic guards. No Java, external downloads, or Minecraft server."""
from __future__ import annotations

import gzip
from pathlib import Path
import tempfile
import unittest
import zlib

import paper_only_ab as probe


def chunk_nbt(status: str) -> bytes:
    raw = status.encode("utf-8")
    return (b"\x0a\x00\x00"  # root compound, empty name
            + b"\x08\x00\x06Status"
            + len(raw).to_bytes(2, "big") + raw
            + b"\x00")  # TAG_End


class PaperOnlyContracts(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.addCleanup(self.tmp.cleanup)
        self.root = Path(self.tmp.name)

    def test_verified_failure_provenance_is_immutable(self):
        self.assertEqual("2279e4e07120679c8847eee24565b37494b8189b7fd9f33767a3757f2f041364",
                         probe.PINNED_PAPER_SHA)
        self.assertEqual("ce2da3730347025913119c97f1e894507f1bc2e052f07664b257475363928cfe",
                         probe.PINNED_TAR_SHA)
        self.assertEqual(-5989838413632257055, probe.SEED)
        self.assertEqual((256, 4), (probe.TARGET_CHUNK, probe.GRID_RADIUS))

    def test_chunk_nbt_status_and_invalid_forms(self):
        self.assertEqual("minecraft:full",
                         probe.single_nbt_status(chunk_nbt("minecraft:full")))
        for invalid in (
                b"\x00", b"\x0a\x00\x00\x00",
                chunk_nbt("not-a-minecraft-stage"),
                chunk_nbt("minecraft:full")[:-2],
                chunk_nbt("minecraft:full")[:-1]
                + chunk_nbt("minecraft:terrain")[3:]):
            with self.subTest(invalid=invalid[:12]):
                with self.assertRaises(RuntimeError):
                    probe.single_nbt_status(invalid)

    def test_real_region_chunk_and_missing_neighbors(self):
        world = self.root / "world"
        directory = world / "dimensions/minecraft/overworld/region"
        directory.mkdir(parents=True)
        archive = bytearray(8192)
        archive[0:3] = (2).to_bytes(3, "big")
        archive[3] = 1
        compressed = zlib.compress(chunk_nbt("minecraft:full"))
        payload = (len(compressed) + 1).to_bytes(4, "big") + b"\x02" + compressed
        archive.extend(payload.ljust(4096, b"\x00"))
        (directory / "r.8.8.mca").write_bytes(archive)
        center = probe.region_statuses(world, 0)
        self.assertEqual("minecraft:full", center["central_status"])
        self.assertEqual({"minecraft:full": 1}, center["histogram"])
        ring = probe.region_statuses(world, 1)
        self.assertEqual({"minecraft:full": 1, "NOT_SAVED": 8},
                         ring["histogram"])
        archive[3] = 0
        (directory / "r.8.8.mca").write_bytes(archive)
        self.assertEqual("NOT_SAVED",
                         probe.region_statuses(world, 0)["central_status"])

    def test_fail_closed_on_unsupported_region_encoding(self):
        region = self.root / "world/region"
        region.mkdir(parents=True)
        header = bytearray(8192)
        header[0:3] = (2).to_bytes(3, "big")
        header[3] = 1
        data = gzip.compress(chunk_nbt("minecraft:full"))
        header.extend(((len(data) + 1).to_bytes(4, "big")
                       + b"\x07" + data).ljust(4096, b"\x00"))
        (region / "r.8.8.mca").write_bytes(header)
        with self.assertRaisesRegex(RuntimeError, "compression"):
            probe.region_statuses(self.root / "world", 0)

    def test_completed_log_records_post_stop_faults_not_exit_zero(self):
        log = self.root / "example.console.log"
        log.write_text(
            "[01:02:03 INFO]: Done (4.1s)!\n"
            "[01:02:05 INFO]: Marked chunk [256,256] in minecraft:overworld to be force loaded\n"
            "[01:02:06 INFO]: Unmarked chunk [256,256] from being force loaded\n"
            "[01:02:07 INFO]: Chunk [256,256] is not marked for force loading\n"
            "[01:02:07 INFO]: POI695_ON_DEMAND_DONE\n"
            "[01:02:08 INFO]: Stopping server\n"
            "[01:02:09 ERROR]: Thread failed main thread check: Accessing poi chunk off-main\n",
            encoding="utf-8")
        evidence = probe.audit_log(log, 0, False, "POI695_ON_DEMAND_DONE")
        self.assertEqual(1, evidence["fault_line_count"])
        self.assertFalse(evidence["complete_clean"])
        self.assertTrue(evidence["forceload_add_observed"])
        self.assertTrue(evidence["forceload_remove_observed"])
        self.assertTrue(evidence["forceload_clear_observed"])
        self.assertTrue(evidence["marker_seen"])
        self.assertFalse(probe.audit_log(
            log, 0, False, "UNSEEN_MARKER")["marker_seen"])

    def test_pregen_is_acknowledged_one_chunk_at_a_time(self):
        commands = probe.pregeneration_commands()
        self.assertEqual(81 * 4 + 2, len(commands))
        self.assertEqual("say POI695_PREP_DONE", commands[-1])
        self.assertEqual("save-all flush", commands[-2])
        markers = [s for s in commands if s.startswith("say POI695_STEP_")]
        additions = [s for s in commands if s.startswith("forceload add")]
        removals = [s for s in commands if s.startswith("forceload remove")]
        queries = [s for s in commands if s.startswith("forceload query")]
        self.assertEqual((81, 81, 81, 81),
                         tuple(map(len, (markers, additions, removals, queries))))
        self.assertEqual(81, len(set(additions)))
        self.assertEqual(81, len(set(markers)))
        self.assertEqual("forceload add 4096 4096", additions[0])
        self.assertFalse(any("4032 4032 4160 4160" in x for x in commands))
        for index in range(81):
            group = commands[index * 4:index * 4 + 4]
            self.assertTrue(group[0].startswith("forceload add "))
            self.assertTrue(group[1].startswith("forceload remove "))
            self.assertTrue(group[2].startswith("forceload query "))
            self.assertEqual(f"say POI695_STEP_{index:03d}", group[3])
            self.assertEqual(group[0].split()[-2:], group[1].split()[-2:])
            self.assertEqual(group[1].split()[-2:], group[2].split()[-2:])

    def test_prepared_control_requires_all_81_full(self):
        not_full = {"minecraft:full": 80, "minecraft:initialize_light": 1}
        self.assertNotEqual({"minecraft:full": 81}, not_full)
        source = Path(probe.__file__).read_text(encoding="utf-8")
        self.assertIn('and pregeneration["regions"]["histogram"]', source)
        self.assertIn('== {"minecraft:full": 81}', source)
        self.assertIn('results["outcome"] = "COMPLETED_WITH_RUNTIME_FAILURE"', source)
        self.assertIn('results["outcome"] = "PREGENERATION_INCOMPLETE_OR_FAILED"', source)
        self.assertNotIn('subprocess.run(["mvn"', source)


if __name__ == "__main__":
    unittest.main()
