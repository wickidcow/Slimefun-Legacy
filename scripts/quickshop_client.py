#!/usr/bin/env python3
"""One loopback-only offline probe player for Paper 26.3 and 26.4 (protocol 777 or 778).

Only accepts 'quit' over stdin. No commands or chat.
The server controls operator status. The client requests no permissions.
"""
import argparse
import hashlib
import io
import os
import select
import socket
import struct
import sys
import time
import uuid
import zlib

HOST = '127.0.0.1'
PROTOCOL = 777


def varint(value):
    if not 0 <= value < 1 << 31:
        raise ValueError('invalid VarInt')
    data = bytearray()
    while value >= 128:
        data.append(128 | value & 127)
        value >>= 7
    data.append(value)
    return bytes(data)


def read_int(stream):
    value = 0
    for shift in range(0, 35, 7):
        chunk = stream.read(1)
        if not chunk:
            raise EOFError('connection closed')
        value |= (chunk[0] & 127) << shift
        if chunk[0] < 128:
            return value
    raise ValueError('invalid VarInt')


def sized(data):
    return varint(len(data)) + data


def string(text):
    return sized(text.encode('utf-8'))


def read_string(stream):
    return stream.read(read_int(stream)).decode('utf-8')


class Wire:
    def __init__(self, sock):
        self.sock = sock
        self.threshold = None
        self.reader = sock.makefile('rb', buffering=0)

    def send(self, packet_id, payload=b''):
        data = varint(packet_id) + payload
        if self.threshold is not None:
            if len(data) >= self.threshold:
                data = varint(len(data)) + zlib.compress(data)
            else:
                data = b'\0' + data
        self.sock.sendall(sized(data))

    def receive(self):
        size = read_int(self.reader)
        if not 0 < size < 2**21:
            raise ValueError('invalid packet size')
        data = bytearray()
        while len(data) < size:
            chunk = self.sock.recv(size - len(data))
            if not chunk:
                raise EOFError('packet incomplete')
            data.extend(chunk)
        packet = io.BytesIO(data)
        if self.threshold is not None:
            expected = read_int(packet)
            if expected:
                if expected > 8 * 1024 * 1024:
                    raise ValueError('packet too large')
                plain = zlib.decompressobj().decompress(packet.read(), expected + 1)
                if len(plain) != expected:
                    raise ValueError('incorrect compression framing')
                packet = io.BytesIO(plain)
        return read_int(packet), packet


def run(port, name, protocol=PROTOCOL):
    # The play packets used here moved by one in 778. Serverbound IDs did not change.
    offset = 1 if protocol == 778 else 0
    threshold = None
    offline = uuid.UUID(bytes=hashlib.md5(('OfflinePlayer:' + name).encode()).digest(), version=3)
    info = string('en_us') + bytes([4, 0, 1, 127, 1, 0, 1, 0])
    pos = [0.] * 5
    joined = loaded = False
    state = 'login'
    with socket.create_connection((HOST, port), 10) as sock:
        sock.setsockopt(socket.IPPROTO_TCP, socket.TCP_NODELAY, 1)
        wire = Wire(sock)
        send = wire.send
        send(0, varint(protocol) + string(HOST) + struct.pack('>H', port) + varint(2))
        send(0, string(name) + offline.bytes)
        inputs, pending = [sock, sys.stdin], b''
        deadline = time.monotonic() + 60
        next_tick = time.monotonic()
        while True:
            now = time.monotonic()
            if not joined and now > deadline:
                raise TimeoutError('timeout in ' + state)
            if state == 'play' and now >= next_tick:
                send(0x0D)
                next_tick = now + .05
            ready = select.select(inputs, [], [], max(0, next_tick - now) if state == 'play' else 1)[0]
            if sys.stdin in ready:
                data = os.read(sys.stdin.fileno(), 4096)
                if not data:
                    return 1
                pending += data
                if pending == b'quit\n':
                    return 0 if joined and loaded else 1
                if not b'quit\n'.startswith(pending):
                    raise ValueError('unexpected control input')
            if sock not in ready:
                continue
            pid, pkt = wire.receive()
            if pid == {'login': 0, 'config': 2, 'play': 0x20 + offset}[state]:
                raise ConnectionError(f'disconnected in {state}: {pkt.read(1024)!r}')
            if pid == {'login': 5, 'config': 0, 'play': 0x15 + offset}[state]:
                send({'login': 4, 'config': 1, 'play': 0x15}[state], pkt.read() + b'\0')
                continue
            if state == 'login':
                if pid == 1:
                    raise ValueError('probe requires offline mode')
                if pid == 2:
                    actual = uuid.UUID(bytes=pkt.read(16))
                    if actual != offline or read_string(pkt) != name:
                        raise ValueError('unexpected server login identity')
                    send(3)
                    # Protocol 778 activates compression after the login acknowledgement.
                    if protocol == 778:
                        wire.threshold = threshold
                    state = 'config'
                    send(0, info)
                elif pid == 3:
                    if protocol == 777:
                        wire.threshold = read_int(pkt)
                    elif threshold is not None or pkt.read() != varint(256):
                        raise ValueError('unexpected 778 compression threshold')
                    else:
                        threshold = 256
                elif pid == 4:
                    send(2, varint(read_int(pkt)) + b'\0')
            elif state == 'config':
                if pid == 0x0F:
                    send(7, b'\0')
                elif pid in (4, 5):
                    send(pid, pkt.read())
                elif pid == 3:
                    send(3)
                    state = 'play'
            elif pid == 0x32 + offset:
                joined = True
                print('CONNECTED', flush=True)
            elif pid == 0x49 + offset:
                teleport = read_int(pkt)
                x, y, z, yaw, pitch, relative = struct.unpack('>ddd24xffI', pkt.read())
                pos = [value + (pos[i] if relative & 1 << i else 0.)
                       for i, value in enumerate([x, y, z, yaw, pitch])]
                # Give Paper a tick to establish the initial spawn as the motion baseline.
                if not loaded:
                    time.sleep(.25)
                send(0, varint(teleport) + struct.pack('>dddff', *pos))
                if not loaded:
                    send(0x2C)
                    loaded = True
                print('POSITION', *pos, flush=True)
            elif pid == 0x0B + offset:
                send(0x0B, struct.pack('>f', 6.0))
            elif pid == 0x2D + offset:
                send(0x1C, pkt.read())
            elif pid == 0x3E + offset:
                send(0x2D, pkt.read())


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('port', type=int)
    parser.add_argument('--protocol', type=int, choices=(777, 778), default=PROTOCOL)
    args = parser.parse_args()
    if not 0 < args.port < 65536:
        parser.error('invalid local port')
    try:
        sys.exit(run(args.port, 'SFLShopBot', args.protocol))
    except (EOFError, OSError, ValueError, zlib.error, struct.error) as exc:
        print(f'ERROR {exc}', file=sys.stderr, flush=True)
        sys.exit(1)
