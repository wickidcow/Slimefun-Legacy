"""The two local probe clients must reject malformed or incompatible protocol data."""

import asyncio
import importlib.util
import struct
import unittest
import zlib
from pathlib import Path
from unittest.mock import AsyncMock, Mock, patch

PATH = Path(__file__).parent / "runtime/numeric_player_upgrade/native_26_4.py"
SPEC = importlib.util.spec_from_file_location("native_numeric_client", PATH)
client = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(client)


class NativeProtocolTests(unittest.TestCase):
    def test_nonnegative_varint_roundtrip(self):
        for n in (0, 1, 127, 128, 778, 16384, 2**31 - 1):
            self.assertEqual((n, b"rest"), client.take_varint(client.varint(n) + b"rest"))
        for n in (-1, 2**31):
            with self.assertRaises(ValueError):
                client.varint(n)
        for data in (b"", b"\x80", b"\x80" * 5, b"\xff\xff\xff\xff\x08"):
            with self.assertRaises(ValueError):
                client.take_varint(data)

    def test_compression_limits_and_trailing_bytes(self):
        plain = b"x" * 512
        body = zlib.compress(plain)
        self.assertEqual(plain, client.decompress(client.varint(512) + body))
        self.assertEqual(b"hello", client.decompress(b"\x00hello"))
        for size, payload in ((513, body), (511, body), (512, body[:-1]),
                              (512, body + body), (client.MAX_PLAIN + 1, b"")):
            with self.assertRaises(ValueError):
                client.decompress(client.varint(size) + payload)

    def test_ack_includes_position_and_rotation_without_velocity(self):
        packet = client.varint(300) + struct.pack(">6d2fI", 3.5, -60, -0.5, 1, 2, 3, 45, -10, 0)
        self.assertEqual(client.varint(300) + struct.pack(">3d2f", 3.5, -60, -0.5, 45, -10),
                         client.teleport_acknowledgement(packet))
        for bad in (packet[:-1], packet + b"\0", packet[:-1] + b"\1"):
            with self.assertRaises(ValueError):
                client.teleport_acknowledgement(bad)

    def test_spawn_waits_for_both_chunk_and_position(self):
        name = client.PLAYERS[0]
        position = client.varint(300) + struct.pack(">6d2fI", 3.5, -60, -0.5, 0, 0, 0, 45, -10, 0)
        for first, second in ((74, 47), (47, 74)):
            with self.subTest(first=first):
                writer = Mock(drain=AsyncMock(), wait_closed=AsyncMock())
                packets = iter((2, 3, 51, first, second, 33))

                async def receive(reader, compressed):
                    packet = next(packets)
                    if packet == 2:
                        profile = writer.write.call_args.args[0][-16:]
                        return packet, profile + client.string(name)
                    if packet == second:
                        self.assertEqual(4, writer.write.call_count)  # Only handshake, login and config
                    return packet, position if packet == 74 else b""

                with patch.object(client.asyncio, "open_connection", return_value=(None, writer)), \
                        patch.object(client, "receive", receive):
                    with self.assertRaisesRegex(RuntimeError, "Unexpected play disconnect"):
                        asyncio.run(client.client(name, 25565))
                frames = [client.take_varint(call.args[0])[1] for call in writer.write.call_args_list[4:]]
                self.assertEqual([client.varint(0) + client.teleport_acknowledgement(position),
                                  client.varint(44)], frames)

    def test_packet_boundaries(self):
        async def read():
            reader = asyncio.StreamReader()
            reader.feed_data(b"\x02\x03x\x03\0\x0cy\0\x80\x80\x80")
            reader.feed_eof()
            self.assertEqual((3, b"x"), await client.receive(reader, False))
            self.assertEqual((12, b"y"), await client.receive(reader, True))
            for _ in range(2):
                with self.assertRaises(ValueError):
                    await client.receive(reader, False)

        asyncio.run(read())

    def test_client_is_scoped_to_fixture(self):
        self.assertEqual(client.PLAYERS, ("DoctorProbeA", "DoctorProbeB"))
        self.assertEqual(client.HOST, "127.0.0.1")
        self.assertEqual(client.PROTOCOL, 778)
        for port in (0, -1, 65536):
            with self.assertRaises(ValueError):
                asyncio.run(client.main(port))


if __name__ == "__main__":
    unittest.main()
