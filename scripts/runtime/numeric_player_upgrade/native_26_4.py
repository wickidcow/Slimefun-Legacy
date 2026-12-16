"""Two fixed non-operators for the isolated 26.4 Doctor fixture. Never connects off loopback.

Packet IDs follow net.minecraft.data.Main --reports for Java 26.4 protocol 778.
Only join, initial absolute position, keepalive and chunk flow control are implemented.
Inventory checks run on the server. There is no online authentication or rendering.
"""

import asyncio
import hashlib
import signal
import struct
import sys
import uuid
import zlib

PLAYERS = ("DoctorProbeA", "DoctorProbeB")
PROTOCOL = 778
HOST = "127.0.0.1"
MAX_FRAME = 2**21 - 1
MAX_PLAIN = 8 * 1024 * 1024


def varint(value):
    if not 0 <= value < 2**31:
        raise ValueError("Expected a nonnegative VarInt")
    encoded = bytearray()
    while value > 127:
        encoded.append(128 | (value & 127))
        value >>= 7
    encoded.append(value)
    return bytes(encoded)


def take_varint(data):
    value = 0
    for i, byte in enumerate(data[:5]):
        value |= (byte & 127) << (7 * i)
        if byte < 128 and value < 2**31:
            return value, data[i + 1 :]
    raise ValueError("Invalid positive VarInt")


def string(value):
    data = value.encode()
    return varint(len(data)) + data


def decompress(data):
    size, body = take_varint(data)
    if not size:
        return body
    if size > MAX_PLAIN:
        raise ValueError("Oversized packet")
    decoder = zlib.decompressobj()
    result = decoder.decompress(body, size + 1)
    if len(result) != size or not decoder.eof or decoder.unused_data:
        raise ValueError("Unexpected compressed length")
    return result


async def receive(reader, compressed):
    length = 0
    for shift in (0, 7, 14):
        byte = (await reader.readexactly(1))[0]
        length |= (byte & 127) << shift
        if byte < 128:
            break
    if byte >= 128 or not 0 < length <= MAX_FRAME:
        raise ValueError("Invalid frame length")
    data = await reader.readexactly(length)
    return take_varint(decompress(data) if compressed else data)


def teleport_acknowledgement(data):
    # 26.4 requires ID + XYZ doubles + rotation floats. Skip the velocity vector.
    teleport_id, position = take_varint(data)
    if len(position) != 60 or any(position[56:]):
        raise ValueError("Expected an absolute spawn position")
    return varint(teleport_id) + position[:24] + position[48:56]


async def client(name, port):
    reader, writer = await asyncio.open_connection(HOST, port)
    phase = "login"
    pending_position = None
    compressed = requested = positioned = logged = chunks = loaded = False

    def send(packet_id, payload=b""):
        frame = varint(packet_id) + payload
        if compressed:
            if len(frame) >= 256:
                raise ValueError("Fixture sends only small acknowledgements")
            frame = b"\0" + frame
        writer.write(varint(len(frame)) + frame)

    try:
        send(0, varint(PROTOCOL) + string(HOST) + struct.pack(">H", port) + varint(2))
        profile = uuid.UUID(bytes=hashlib.md5(("OfflinePlayer:" + name).encode()).digest(), version=3)
        send(0, string(name) + profile.bytes)
        while True:
            packet, data = await receive(reader, compressed)
            if phase == "login":
                if packet == 3:
                    if requested or data != varint(256):
                        raise ValueError("Unexpected compression threshold")
                    requested = True
                elif packet == 2:
                    if data[:16] != profile.bytes or not data[16:].startswith(string(name)):
                        raise ValueError("Unexpected test profile")
                    # Compression takes effect after acknowledging login in 26.4.
                    send(3)
                    compressed = requested
                    phase = "configuration"
                else:
                    raise ValueError(f"Unexpected login packet {packet}")
            elif phase == "configuration":
                if packet == 15:
                    send(7, varint(0))  # Request all registry data.
                elif packet in (4, 5):
                    send(packet, data)  # keep_alive, ping
                elif packet == 3:
                    send(3)
                    phase = "play"
                elif packet == 2:
                    raise RuntimeError("Disconnected during configuration")
            elif packet == 51:
                if logged:
                    raise RuntimeError("Duplicate login")
                logged = True
                print("LIVE_MONITOR_CLIENT_LOGIN", name, "native 778", flush=True)
            elif packet == 74:
                if pending_position is not None:
                    raise RuntimeError("Second position before initial chunk")
                pending_position = teleport_acknowledgement(data)
            elif packet == 12:
                send(11, struct.pack(">f", 2.0))  # Chunk batch received
            elif packet == 47:  # Paper can deliver level_chunk_with_light without batch markers.
                chunks = True
            elif packet == 46:
                send(28, data)
            elif packet == 63:
                send(45, data)
            elif packet == 33:
                raise RuntimeError("Unexpected play disconnect")
            # A busy server may still be initializing the player after one wall-clock tick.
            # Wait for actual world data before acknowledging the initial spawn.
            if logged and chunks and pending_position is not None:
                await asyncio.sleep(1 / 20)
                send(0, pending_position)
                pending_position = None
                positioned = True
            if not loaded and logged and positioned and chunks:
                send(44)  # Player loaded
                loaded = True
                print("NATIVE_POSITION", name, flush=True)
            await writer.drain()
    finally:
        writer.close()
        await writer.wait_closed()


async def main(port):
    if not 0 < port < 65536:
        raise ValueError("Invalid disposable server port")
    stop = asyncio.Event()
    asyncio.get_running_loop().add_signal_handler(signal.SIGTERM, stop.set)
    tasks = [asyncio.create_task(client(name, port)) for name in PLAYERS]
    waiter = asyncio.create_task(stop.wait())
    done, _ = await asyncio.wait([*tasks, waiter], return_when=asyncio.FIRST_COMPLETED)
    for task in done:
        if task != waiter:
            await task
            raise RuntimeError("A client exited before the server completed the check")
    for task in tasks:
        task.cancel()
    results = await asyncio.gather(*tasks, return_exceptions=True)
    for result in results:
        if isinstance(result, asyncio.CancelledError):
            continue
        raise RuntimeError(f"Unexpected client termination {result!r}")


if __name__ == "__main__":
    asyncio.run(main(int(sys.argv[1])))
