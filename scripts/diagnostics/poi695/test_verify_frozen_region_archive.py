"""Offline structural-audit controls; no live world or release mutation."""
import hashlib
import io
import json
import struct
import tempfile
import unittest
from pathlib import Path
import zipfile
import zlib

from verify_frozen_region_archive import audit_capture, audit_outer, scan_region


def region(payload=b"\x0a\x00\x00\x00", method=2):
    raw = bytearray(3 * 4096)
    raw[:4] = b"\x00\x00\x02\x01"
    compressed = zlib.compress(payload) if method == 2 else payload
    record = bytes([method]) + compressed
    raw[8192:8196] = struct.pack(">I", len(record))
    raw[8196:8196 + len(record)] = record
    return bytes(raw)


def capture(files):
    out = io.BytesIO()
    with zipfile.ZipFile(out, "w") as z:
        for name, data in files.items():
            z.writestr(name, data)
        z.writestr("capture-inventory.json", json.dumps({
            "format": "poi695-minimal-stopped-v1",
            "files": [{"name": name, "size": len(data),
                       "sha256": hashlib.sha256(data).hexdigest()}
                      for name, data in files.items()]}))
    return out.getvalue()


class FrozenRegionAuditTests(unittest.TestCase):
    def test_valid_region(self):
        count, methods, found = scan_region("r.0.0.mca", region(), set())
        self.assertEqual((count, dict(methods), found), (1, {"2": 1}, {}))

    def test_overlap_rejected(self):
        data = bytearray(region())
        data[4:8] = data[:4]
        with self.assertRaisesRegex(ValueError, "Overlapping"):
            scan_region("r.0.0.mca", bytes(data), set())

    def test_outside_region_rejected(self):
        data = bytearray(region())
        data[:4] = b"\x00\x00\x03\x01"
        with self.assertRaisesRegex(ValueError, "Invalid sector"):
            scan_region("r.0.0.mca", bytes(data), set())

    def test_invalid_length_rejected(self):
        data = bytearray(region())
        data[8192:8196] = b"\xff\xff\xff\xff"
        with self.assertRaisesRegex(ValueError, "Invalid chunk record"):
            scan_region("r.0.0.mca", bytes(data), set())

    def test_unsupported_external_record_rejected(self):
        with self.assertRaisesRegex(ValueError, "Unsupported"):
            scan_region("r.0.0.mca", region(method=130), set())

    def test_invalid_nbt_rejected(self):
        with self.assertRaisesRegex(ValueError, "NBT compound"):
            scan_region("r.0.0.mca", region(b"\x01\x00\x00\x00"), set())

    def test_capture_is_negative_not_release_pass(self):
        files = {
            "on_demand.console.log": b"Accessing poi chunk off-main, chunk_pos=[253, 253]\n",
            "poi695-world/dimensions/minecraft/overworld/region/r.0.0.mca": region(),
        }
        data = capture(files)
        result = audit_capture(data)
        self.assertEqual(result["classification"], "STRUCTURAL_AUDIT_ONLY_NATIVE_FAILURE_RETAINED")
        self.assertEqual(result["counts"]["chunk_records"], 1)
        self.assertEqual(result["recorded_fault_chunk_statuses"], {"253,253": "NOT_SAVED"})
        with tempfile.TemporaryDirectory() as tmp:
            path = Path(tmp) / "outer.zip"
            with zipfile.ZipFile(path, "w") as z:
                z.writestr("on_demand-stopped-failure.zip", data)
            with self.assertRaisesRegex(ValueError, "Outer archive digest"):
                audit_outer(path, "0" * 64)
            self.assertEqual(audit_outer(path, hashlib.sha256(path.read_bytes()).hexdigest())[
                "counts"]["inventoried_files"], 2)

    def test_reject_traversal(self):
        with self.assertRaisesRegex(ValueError, "Unsafe archive"):
            audit_capture(capture({"../outside": b"wrong"}))


if __name__ == "__main__":
    unittest.main()
