"""Bounded, version-specific extension of the d337630b stopped-world reader."""
from collections import Counter
from pathlib import Path
import re
import zlib

from paper_only_ab import TARGET_CHUNK, require


def single_nbt_status(data: bytes, field: str, expected: tuple[int, int]) -> str:
    """Read one top-level Minecraft chunk Status with bounded standard NBT."""
    limit = len(data)
    pos = 0

    def read(n: int) -> bytes:
        nonlocal pos
        require(0 <= n <= limit - pos, "truncated chunk NBT")
        out = data[pos:pos + n]
        pos += n
        return out

    def i16() -> int:
        return int.from_bytes(read(2), "big")

    def i32() -> int:
        return int.from_bytes(read(4), "big", signed=True)

    def string() -> str:
        n = i16()
        require(n < 16384, "invalid NBT string")
        return read(n).decode("utf-8")

    def skip(tag: int, depth: int) -> None:
        require(depth <= 64, "NBT nesting too deep")
        if tag in (1, 2, 3, 4, 5, 6):
            read({1: 1, 2: 2, 3: 4, 4: 8, 5: 4, 6: 8}[tag])
        elif tag in (7, 11, 12):
            n = i32()
            require(n >= 0, "invalid NBT array length")
            read(n * {7: 1, 11: 4, 12: 8}[tag])
        elif tag == 8:
            string()
        elif tag == 9:
            element = read(1)[0]
            n = i32()
            require(0 <= n <= 1000000 and (element != 0 or n == 0),
                    "invalid NBT list")
            for _ in range(n):
                skip(element, depth + 1)
        elif tag == 10:
            while True:
                typ = read(1)[0]
                if typ == 0:
                    break
                string()
                skip(typ, depth + 1)
        else:
            raise RuntimeError(f"unsupported chunk NBT tag {tag}")

    require(read(1) == b"\x0a", "NBT root not a compound")
    string()
    require(field in ("Status", "status"), "unknown generation field")
    coordinates = {}
    statuses = []
    while True:
        typ = read(1)[0]
        if typ == 0:
            break
        name = string()
        if name in ("Status", "status"):
            require(name == field, "unexpected generation field for this server")
            require(typ == 8, "non-string Minecraft chunk Status")
            statuses.append(string())
        elif name in ("xPos", "zPos"):
            require(typ == 3 and name not in coordinates, "duplicate or non-integer coordinate")
            coordinates[name] = i32()
        else:
            skip(typ, 0)
    require(pos == limit and (coordinates.get("xPos"), coordinates.get("zPos")) == expected,
            "trailing bytes or wrong chunk position")
    require(len(statuses) == 1,
            "missing/duplicate top-level Minecraft chunk Status")
    require(re.fullmatch(r"minecraft:[a-z0-9_]+", statuses[0]) is not None,
            "invalid chunk generation status")
    return statuses[0]


def region_statuses(world: Path, radius: int, runtime: str) -> dict:
    # Match the native schema independently. Never accept a mixed-case fallback.
    field = {"paper-26.3-273": "Status", "paper-26.4-58": "status", "purpur-26.4-2663": "status"}[runtime]
    require(0 <= radius <= 8, "pregen radius outside bounded range")
    region = world / "dimensions/minecraft/overworld/region"
    if not region.is_dir():
        region = world / "region"
    require(region.is_dir(), "missing generated overworld region directory")
    files: dict[tuple[int, int], bytes] = {}
    result = {}
    for dx in range(-radius, radius + 1):
        for dz in range(-radius, radius + 1):
            x, z = TARGET_CHUNK + dx, TARGET_CHUNK + dz
            rx, rz = x // 32, z // 32
            key = rx, rz
            if key not in files:
                file = region / f"r.{rx}.{rz}.mca"
                files[key] = file.read_bytes() if file.is_file() else b""
            raw = files[key]
            status = "NOT_SAVED"
            require(not raw or (len(raw) >= 8192 and len(raw) % 4096 == 0), "invalid region file")
            if raw:
                position = 4 * ((x % 32) + 32 * (z % 32))
                sector = int.from_bytes(raw[position:position + 3], "big")
                sectors = raw[position + 3]
                require((sector == sectors == 0) or (sector >= 2 and sectors and
                        (sector + sectors) * 4096 <= len(raw)), "invalid region sector allocation")
                if sector and sectors:
                    offset = sector * 4096
                    length = int.from_bytes(raw[offset:offset + 4], "big")
                    require(1 < length <= sectors * 4096 - 4
                            and offset + length + 4 <= len(raw),
                            "invalid region chunk record")
                    method = raw[offset + 4]
                    compressed = raw[offset + 5:offset + 4 + length]
                    if method in (1, 2):
                        stream = zlib.decompressobj(31 if method == 1 else 15)
                        decoded = stream.decompress(compressed, 16 * 1024 * 1024 + 1)
                        require(stream.eof and not stream.unused_data, "truncated or multiple streams")
                    elif method == 3:
                        decoded = compressed
                    else:
                        raise RuntimeError(
                            f"unsupported Minecraft region compression {method}")
                    require(len(decoded) <= 16 * 1024 * 1024,
                            "unbounded chunk NBT")
                    status = single_nbt_status(decoded, field, (x, z))
            result[f"{x},{z}"] = status
    return {"total": len(result),
            "histogram": dict(Counter(result.values())),
            "central_status": result[f"{TARGET_CHUNK},{TARGET_CHUNK}"],
            "statuses": result}
