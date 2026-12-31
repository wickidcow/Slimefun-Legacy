"""Bounded, read-only comparisons of Paper's native item tags for offline Doctor recovery."""

import base64
import re
import uuid
import zlib

MAX_BYTES = 1 << 20
BYTE, INT, STRING, LIST, COMPOUND = 1, 3, 8, 9, 10
BAG = b"slimefun:b_uuid"
OWNER = b"slimefun:owner_uuid"
SF_ID = b"slimefun:slimefun_item"
IE_MARKER = b"infinityexpansion2:display_item"
PDC = b"PublicBukkitValues"
CUSTOM = b"minecraft:custom_data"
LORE = b"minecraft:lore"
LEGACY_LINK = re.compile(rb"([0-9a-fA-F-]{36})#([0-9]{1,10})")


def require(condition, reason):
    if not condition:
        raise ValueError(reason)


def unpack(blob):
    require(isinstance(blob, (bytes, str)) and len(blob) <= MAX_BYTES, "Invalid item size")
    if isinstance(blob, str) or not blob.startswith(b"SF2\0"):
        blob = base64.b64decode(blob, validate=True)
    require(blob.startswith(b"SF2\0"), "Unsupported item encoding. Review the original record")
    decoder = zlib.decompressobj(31)
    try:
        raw = decoder.decompress(blob[4:], MAX_BYTES + 1)
    except zlib.error as error:
        raise ValueError("Unreadable storage item") from error
    require(decoder.eof and not decoder.unused_data and len(raw) <= MAX_BYTES, "Invalid storage item")
    return raw


class NativeTags:
    """Read a named NBT compound. Keep tag types, raw strings, arrays and float bits. Never encode new items."""

    def __init__(self, raw):
        self.raw = raw
        self.cursor = 0
        self.remaining = 65536

    def read(self, size):
        end = self.cursor + size
        require(0 <= size and end <= len(self.raw), "Truncated native item")
        data = self.raw[self.cursor:end]
        self.cursor = end
        return data

    def integer(self, size, signed=False):
        return int.from_bytes(self.read(size), "big", signed=signed)

    def string(self):
        return self.read(self.integer(2))

    def value(self, kind, depth):
        self.remaining -= 1
        require(depth <= 48 and self.remaining >= 0, "Excessive native item nesting or size")
        if 1 <= kind <= 4:
            return self.integer(1 << (kind - 1), signed=True)
        if kind in (5, 6):
            return self.read(4 if kind == 5 else 8)
        if kind in (7, 11, 12):
            return self.read(self.integer(4, signed=True) * {7: 1, 11: 4, 12: 8}[kind])
        if kind == STRING:
            return self.string()
        if kind == LIST:
            subtype, size = self.integer(1), self.integer(4, signed=True)
            require(0 <= size <= self.remaining and subtype <= 12 and (subtype or not size), "Invalid native list")
            return subtype, tuple(self.value(subtype, depth + 1) for _ in range(size))
        if kind == COMPOUND:
            fields = {}
            while (child := self.integer(1)) != 0:
                name = self.string()
                require(name not in fields, "Duplicate native item field")
                fields[name] = (child, self.value(child, depth + 1))
            return fields
        raise ValueError("Unknown native tag type")

    def root(self):
        require(self.read(3) == b"\x0a\0\0", "Unrecognized native item header")
        result = self.value(COMPOUND, 0)
        require(self.cursor == len(self.raw), "Trailing native item data")
        require(tag(result, b"DataVersion", INT) > 0, "Missing item data version")
        return result


def tag(fields, name, kind, default=None):
    if name not in fields and default is not None:
        return default
    require(name in fields and fields[name][0] == kind, "Missing or mistyped native item field")
    return fields[name][1]


def item_fields(root, nested=False):
    material = tag(root, b"id", STRING)
    require(material not in (b"minecraft:air", b"minecraft:cave_air", b"minecraft:void_air")
            and re.fullmatch(rb"minecraft:[a-z0-9_./-]+", material),
            "Unrecognized native material")
    count = tag(root, b"count", INT, 1 if nested else None)
    require(1 <= count <= 99, "Invalid physical stack count")
    components = tag(root, b"components", COMPOUND, {})
    # A written component can lower or raise the normal material limit. Do not infer a
    # material default from an offline snapshot when the component is absent.
    limit = tag(components, b"minecraft:max_stack_size", INT, 99)
    require(count <= limit <= 99, "Invalid explicit stack limit or overfull physical stack")
    custom = tag(components, CUSTOM, COMPOUND, {})
    return material, count, components, custom, tag(custom, PDC, COMPOUND, {})


def strip_quantum_status(components, balance, capacity, voiding, custom_limit):
    """Remove only a complete, ledger-matched Networks status footer from the comparison copy."""
    def part(color, text):
        return {b"color": (STRING, color), b"text": (STRING, text)}

    def line(title, *parts):
        return {**part(b"gray", title), b"extra": (LIST, (COMPOUND, parts))}

    limit = f"{capacity:,}".encode("ascii")
    status = [
        {b"": (STRING, b"")},
        line(b"Stored: ", part(b"yellow", f"{balance:,}".encode("ascii")), part(b"gray", b" / "), part(b"gold", limit)),
        line(b"Void excess: ", part(b"green", b"Enabled") if voiding else part(b"red", b"Disabled")),
    ]
    if custom_limit:
        status.append(line(b"Capacity limit: ", part(b"aqua", limit)))
    subtype, lore = tag(components, LORE, LIST)
    require(subtype == COMPOUND and lore[-len(status):] == tuple(status),
            "Quantum display template does not match the ledger")
    if len(lore) == len(status):
        del components[LORE]
    else:
        components[LORE] = (LIST, (subtype, lore[:-len(status)]))


def stock_item(blob, display=None, settings=None):
    """Compare every typed field except the root count and the owner's verified display decorations."""
    raw = unpack(blob)
    for marker in (BAG, OWNER, b"BACKPACK", b"minecraft:bundle_contents", b"minecraft:container",
                   b"minecraft:block_entity_data"):
        require(marker not in raw, "Backpack or container identity requires separate recovery")
    require(not LEGACY_LINK.search(raw), "Legacy backpack identity requires separate recovery")
    root = NativeTags(raw).root()
    material, count, components, custom, pdc = item_fields(root)
    sf_id = tag(pdc, SF_ID, STRING) if SF_ID in pdc else None
    require(sf_id is None or re.fullmatch(rb"[A-Za-z0-9_.:-]{1,128}", sf_id), "Invalid Slimefun ID")
    if display is not None:
        require(count == 1, "Expected exactly one display item")
    if display == 13:
        # StorageUnit decodes its barrier as empty or ambiguous, even with a valid private byte.
        require(material != b"minecraft:barrier", "IE2 barrier cannot establish a storage template")
        require(IE_MARKER in pdc and pdc[IE_MARKER][0] == BYTE, "Missing typed IE2 display marker")
        del pdc[IE_MARKER]
        if not pdc:
            del custom[PDC]
        if not custom:
            del components[CUSTOM]
    else:
        require(IE_MARKER not in pdc, "Unexpected private IE2 display")
        if display == 4:
            strip_quantum_status(components, *settings)
    if display is not None and not components:
        root.pop(b"components", None)
    del root[b"count"]
    return (material, sf_id), count, root


def backpack_links(blob):
    """Collect typed references including those in vanilla container and bundle slots."""
    raw = unpack(blob)
    root = NativeTags(raw).root()
    links = []

    def inspect(item, depth, single, hold):
        _, count, components, _, pdc = item_fields(item, nested=depth > 0)
        single = single and count == 1
        # Match the live link audit. Keep the link visible as a competing
        # reference, but never use a pending loot roll to establish ownership.
        if IE_MARKER in pdc:
            hold = "a private IE2 display"
        if b"minecraft:container_loot" in components or b"LootTable" in tag(
                components, b"minecraft:block_entity_data", COMPOUND, {}):
            hold = "a container with unresolved loot"
        if BAG in pdc:
            require(single and depth <= 4, "Stacked or deeply wrapped backpack link")
            sf_id = tag(pdc, SF_ID, STRING)
            require(b"BACKPACK" in sf_id or sf_id == b"COOLER", "Unverified backpack binding")
            target = tag(pdc, BAG, STRING).decode("ascii")
            owner = tag(pdc, OWNER, STRING).decode("ascii")
            require(str(uuid.UUID(target)) == target and str(uuid.UUID(owner)) == owner, "Malformed backpack link")
            links.append((target, owner, hold))
        for name in (b"minecraft:bundle_contents", b"minecraft:container"):
            if name in components:
                subtype, contents = tag(components, name, LIST)
                require(subtype == COMPOUND or not contents, "Unsupported container contents")
                slots = set()
                for child in contents:
                    if name == b"minecraft:container":
                        # A second entry can shadow the only surviving link when the game
                        # rebuilds a container. Slot numbers are local to each container.
                        slot = tag(child, b"slot", INT)
                        require(0 <= slot <= 255 and slot not in slots, "Invalid or duplicate native container slot")
                        slots.add(slot)
                        child = tag(child, b"item", COMPOUND)
                    inspect(child, depth + 1, single, hold)

    inspect(root, 0, True, None)
    require(raw.count(BAG) == len(links), "Unresolved nested backpack reference")
    # An old owner#number reference is ambiguous without the server's historical lore reader.
    aliases = {(str(uuid.UUID(owner.decode("ascii"))), int(number))
               for owner, number in LEGACY_LINK.findall(raw)}
    require(not (links and aliases), "Mixed UUID and legacy backpack references need manual review")
    return links, aliases
