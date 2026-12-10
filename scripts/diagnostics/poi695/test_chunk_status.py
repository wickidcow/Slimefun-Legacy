import unittest
import struct
from chunk_status import single_nbt_status


def tag(name, value):
    return bytes([8 if isinstance(value, bytes) else 3]) + struct.pack(">H", len(name)) + name + (
        struct.pack(">H", len(value)) + value if isinstance(value, bytes) else struct.pack(">i", value))


ROOT = b"\x0a\0\0" + tag(b"xPos", 256) + tag(b"zPos", 255)
UPPER = tag(b"Status", b"minecraft:full")
LOWER = tag(b"status", b"minecraft:full")


class ChunkStatus(unittest.TestCase):
    def test_distinct_fields(self):
        for key, name in (("Status", UPPER), ("status", LOWER)):
            self.assertEqual(single_nbt_status(ROOT + name + b"\0", key, (256, 255)), "minecraft:full")

    def test_bad_status(self):
        for content in (b"", UPPER, UPPER + LOWER, LOWER + UPPER, LOWER * 2,
                        tag(b"status", 42), tag(b"status", b"minecraft:"),
                        tag(b"status", b"other:full"), tag(b"xPos", 256) + LOWER,
                        b"\x0a\0\1a" + LOWER + b"\0", LOWER + b"\0abc", LOWER[:-1]):
            with self.subTest(data=content), self.assertRaises(RuntimeError):
                single_nbt_status(ROOT + content + b"\0", "status", (256, 255))

    def test_no_reading_a_different_chunk(self):
        with self.assertRaises(RuntimeError):
            single_nbt_status(ROOT + LOWER + b"\0", "status", (255, 256))
