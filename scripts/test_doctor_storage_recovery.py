import base64
import contextlib
import gzip
from pathlib import Path
import shutil
import sys
import sqlite3
import tempfile
import unittest
import uuid
from unittest.mock import patch

import doctor_storage_recovery as tool


IE_MARKER = b"\x01\0\x1finfinityexpansion2:display_item\x05"


def string(value):
    return len(value).to_bytes(2, "big") + value


def text(name, value):
    return b"\x08" + string(name) + string(value)


def integer(name, value):
    return b"\x03" + string(name) + value.to_bytes(4, "big", signed=True)


def container(entries):
    contents = [slot + b"\x0a" + string(b"item") + gzip.decompress(item[4:])[3:] + b"\0"
                for slot, item in entries]
    return native(material=b"minecraft:shulker_box", components=compound_list(b"minecraft:container", contents))


def compound_list(name, items):
    return b"\x09" + string(name) + b"\x0a" + len(items).to_bytes(4, "big") + b"".join(items)


def native(count=1, material=b"minecraft:diamond", extra=b"", components=b""):
    prefix = b"\x0a\0\0\x03\0\x0bDataVersion\0\0\x14\x15"
    raw = prefix + text(b"id", material) + b"\x03\0\x05count" + count.to_bytes(4, "big")
    if extra:
        components += b"\x0a\0\x15minecraft:custom_data\x0a\0\x12PublicBukkitValues" + extra + b"\0\0"
    if components:
        raw += b"\x0a\0\x0acomponents" + components + b"\0"
    return b"SF2\0" + gzip.compress(raw + b"\0", mtime=0)


def quantum(amount=5000000043, limit=6000000000, custom=True, components=b"", **kwargs):
    def part(color, message):
        return text(b"color", color) + text(b"text", message) + b"\0"

    def line(title, parts):
        return text(b"color", b"gray") + compound_list(b"extra", parts) + text(b"text", title) + b"\0"

    maximum = f"{limit:,}".encode()
    footer = [
        text(b"", b"") + b"\0",
        line(b"Stored: ", [part(b"yellow", f"{amount:,}".encode()), part(b"gray", b" / "), part(b"gold", maximum)]),
        line(b"Void excess: ", [part(b"red", b"Disabled")]),
    ]
    if custom:
        footer.append(line(b"Capacity limit: ", [part(b"aqua", maximum)]))
    return native(components=components + compound_list(b"minecraft:lore", footer), **kwargs)


def bag(key, owner, count=1):
    return native(count, b"minecraft:player_head",
                  text(b"slimefun:slimefun_item", b"BOUND_BACKPACK") + text(b"slimefun:b_uuid", key.encode())
                  + text(b"slimefun:owner_uuid", owner.encode()))


class StorageRecoveryTest(unittest.TestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.current, self.baseline, self.out = [Path(tmp.name) / name for name in ("now.db", "good.db", "new.db")]
        self.pair = ["w%;1:2:3", "w%;2:2:3"]
        self.pack, self.owner = str(uuid.uuid4()), str(uuid.uuid4())
        with self.open(self.baseline) as db:
            db.executescript("""
            CREATE TABLE block_record(loc TEXT PRIMARY KEY,chunk TEXT,sf_id TEXT);
            CREATE TABLE block_data(loc TEXT,data_key TEXT,data_val TEXT,PRIMARY KEY(loc,data_key));
            CREATE TABLE block_inventory(loc TEXT,i_slot INTEGER,i_item BLOB,PRIMARY KEY(loc,i_slot));
            INSERT INTO block_record VALUES ('w%;1:2:3','w%;0:0','NTW_QUANTUM_STORAGE_14'),
                ('w%;2:2:3','w%;0:0','IE_STORAGE_UNIT_1');
            INSERT INTO block_data VALUES ('w%;1:2:3','stored_amount','5000000043'),
                ('w%;1:2:3','void_excess','false'),('w%;1:2:3','custom_max_amount','6000000000'),
                ('w%;2:2:3','stored_amount','731'),('w%;2:2:3','void_excess','false');
            INSERT INTO block_inventory VALUES ('w%;1:2:3',4,x'AB'),('w%;2:2:3',13,x'BC'),
                ('w%;2:2:3',16,x'25'),('w_;2:2:3',16,x'DD');
            CREATE TABLE player_profile(p_uuid TEXT PRIMARY KEY,p_name TEXT,b_num INTEGER);
            CREATE TABLE player_backpack(b_id TEXT PRIMARY KEY,p_uuid TEXT,b_num INTEGER,b_name TEXT,b_size INTEGER);
            CREATE TABLE backpack_inventory(b_id TEXT REFERENCES player_backpack(b_id),i_slot INTEGER,i_item BLOB,
                PRIMARY KEY(b_id,i_slot));
            """)
            db.execute("UPDATE block_inventory SET i_item=? WHERE i_slot=4", (quantum(),))
            db.execute("UPDATE block_inventory SET i_item=? WHERE i_slot=13", (native(extra=IE_MARKER),))
            db.execute("UPDATE block_inventory SET i_item=? WHERE loc=? AND i_slot=16", (native(37), self.pair[1]))
            db.execute("INSERT INTO player_profile VALUES(?, 'Fixture', 4)", (self.owner,))
            db.execute("INSERT INTO player_backpack VALUES(?,?,2,'original',36)", (self.pack, self.owner))
            db.execute("INSERT INTO backpack_inventory VALUES(?,35,?)", (self.pack, native(3)))
        shutil.copyfile(self.baseline, self.current)

    @staticmethod
    @contextlib.contextmanager
    def open(file):
        with contextlib.closing(sqlite3.connect(file)) as db, db:
            yield db

    def preview(self, action="pair", keys=None):
        return tool.recover(self.current, self.baseline, action, keys or self.pair, True)["fingerprint"]

    def stage(self, action="pair", keys=None):
        token = self.preview(action, keys)
        self.assertFalse(self.out.exists())
        before = [p.read_bytes() for p in (self.current, self.baseline)]
        tool.recover(self.current, self.baseline, action, keys or self.pair, True, token, self.out)
        self.assertEqual(before, [p.read_bytes() for p in (self.current, self.baseline)])

    def test_ie2_barrier_placeholder_is_never_a_storage_template(self):
        # IE2 treats its marked barrier as empty or ambiguous regardless of the ledger.
        for path in (self.baseline, self.current):
            with self.open(path) as db:
                db.execute("UPDATE block_inventory SET i_item=? WHERE i_slot=4",
                           (quantum(material=b"minecraft:barrier"),))
                db.execute("UPDATE block_inventory SET i_item=? WHERE i_slot=13",
                           (native(material=b"minecraft:barrier", extra=IE_MARKER),))
                db.execute("UPDATE block_inventory SET i_item=? WHERE loc=? AND i_slot=16",
                           (native(1, material=b"minecraft:barrier"), self.pair[1]))
        with self.open(self.current) as db:
            db.execute("UPDATE block_data SET data_val='730' WHERE loc=? AND data_key='stored_amount'",
                       (self.pair[1],))
        with self.assertRaisesRegex(ValueError, "barrier"):
            self.preview()
        with self.open(self.current) as db:
            db.execute("UPDATE block_data SET data_val='731' WHERE loc=? AND data_key='stored_amount'",
                       (self.pair[1],))
            db.execute("DELETE FROM block_inventory WHERE i_slot=13")
        with self.assertRaisesRegex(ValueError, "barrier"):
            self.preview("unit", self.pair[1:])
        self.assertFalse(self.out.exists())

    def test_nonphysical_air_items_never_prove_a_pending_deposit(self):
        for material in (b"minecraft:air", b"minecraft:void_air", b"minecraft:cave_air"):
            for index, slot in enumerate((1, 10)):
                with self.subTest(material=material, slot=slot):
                    loc = self.pair[index]
                    for path in (self.baseline, self.current):
                        with self.open(path) as db:
                            db.execute("INSERT OR REPLACE INTO block_inventory VALUES(?,?,?)",
                                       (loc, slot, native(material=material)))
                    with self.open(self.current) as db:
                        db.execute("UPDATE block_data SET data_val='730' WHERE loc=? AND data_key='stored_amount'",
                                   (self.pair[1],))
                    with self.assertRaisesRegex(ValueError, "material"):
                        self.preview()
                    for path in (self.baseline, self.current):
                        with self.open(path) as db:
                            db.execute("DELETE FROM block_inventory WHERE loc=? AND i_slot=?", (loc, slot))

    def test_private_templates_in_pending_inputs_block_pair_and_missing_display(self):
        for index, slot in enumerate((1, 10)):
            with self.subTest(slot=slot):
                key = self.pair[index]
                with self.open(self.baseline) as db:
                    db.execute("INSERT INTO block_inventory VALUES(?,?,?)", (key, slot, native(extra=IE_MARKER)))
                    if not index:
                        db.execute("INSERT INTO block_inventory VALUES(?,7,?)", (key, native(5)))
                shutil.copyfile(self.baseline, self.current)
                with self.open(self.current) as db:
                    db.execute("UPDATE block_data SET data_val='729' WHERE loc=? AND data_key='stored_amount'",
                               (self.pair[1],))
                with self.assertRaisesRegex(ValueError, "private IE2 display"):
                    self.preview()
                shutil.copyfile(self.baseline, self.current)
                with self.open(self.current) as db:
                    db.execute("DELETE FROM block_inventory WHERE loc=? AND i_slot=?", (key, (4, 13)[index]))
                with self.assertRaisesRegex(ValueError, "private IE2 display"):
                    self.preview("unit", [key])
                self.assertFalse(self.out.exists())
                with self.open(self.baseline) as db:
                    db.execute("DELETE FROM block_inventory WHERE loc=? AND i_slot=?", (key, slot))

    def test_unrelated_readable_pending_input_stays_byte_identical(self):
        pending = native(7, b"minecraft:emerald", text(b"custom:test", b"keep"))
        for path in (self.current, self.baseline):
            with self.open(path) as db:
                db.execute("INSERT INTO block_inventory VALUES(?,1,?)", (self.pair[0], pending))
        with self.open(self.current) as db:
            db.execute("UPDATE block_data SET data_val='729' WHERE loc=? AND data_key='stored_amount'",
                       (self.pair[1],))
        self.stage()
        with self.open(self.out) as db:
            self.assertEqual(tool.unit(db, self.pair[0])[2][1], pending)

    def test_only_unambiguous_native_container_slots_can_link_an_empty_orphan(self):
        root, leaf = self.make_chain(2, empty_leaf=True)
        with self.open(self.current) as db:
            db.execute("DELETE FROM player_backpack WHERE b_id=?", (leaf,))
        child = bag(leaf, self.owner)
        first = integer(b"slot", 0)

        def install(item):
            for path in (self.current, self.baseline):
                with self.open(path) as db:
                    db.execute("UPDATE backpack_inventory SET i_item=? WHERE b_id=? AND i_slot=4", (item, root))

        for bad in (first, integer(b"slot", -1), integer(b"slot", 256), text(b"slot", b"4"), b""):
            with self.subTest(bad=bad):
                install(container([(first, child), (bad, native())]))
                with self.assertRaisesRegex(ValueError, "container slot|mistyped"):
                    self.preview("chain", [leaf])
                self.assertFalse(self.out.exists())

        # Container slot numbers are local, independent of backpack slot limits.
        wrapped = container([(first, container([(first, native()), (integer(b"slot", 255), child)]))])
        install(wrapped)
        self.stage("chain", [leaf])
        with self.open(self.out) as db:
            self.assertEqual(tool.slots(db, "backpack_inventory", "b_id", root)[4], wrapped)
            self.assertFalse(tool.slots(db, "backpack_inventory", "b_id", leaf))

    def test_explicit_native_stack_limit_protects_quantum_and_ie2_pending_inputs(self):
        for key, slot in zip(self.pair, (1, 10)):
            for limit in (integer(b"minecraft:max_stack_size", 0), integer(b"minecraft:max_stack_size", 1),
                          integer(b"minecraft:max_stack_size", 100), text(b"minecraft:max_stack_size", b"4")):
                with self.subTest(slot=slot, limit=limit):
                    with self.open(self.baseline) as db:
                        db.execute("INSERT OR REPLACE INTO block_inventory VALUES(?,?,?)",
                                   (key, slot, native(2, components=limit)))
                    shutil.copyfile(self.baseline, self.current)
                    with self.open(self.current) as db:
                        db.execute("DELETE FROM block_data WHERE loc=? AND data_key='stored_amount'", (key,))
                    with self.assertRaisesRegex(ValueError, "stack limit|mistyped"):
                        self.preview("unit", [key])
                    with self.open(self.current) as db:
                        db.execute("INSERT INTO block_data VALUES(?, 'stored_amount', '42')", (key,))
                    with self.assertRaisesRegex(ValueError, "stack limit|mistyped"):
                        self.preview()
            with self.open(self.baseline) as db:
                db.execute("DELETE FROM block_inventory WHERE loc=? AND i_slot=?", (key, slot))
        self.assertFalse(self.out.exists())

    def test_count_at_explicit_limit_survives_a_real_buffer_delta(self):
        limit = integer(b"minecraft:max_stack_size", 16)
        with self.open(self.baseline) as db:
            db.execute("UPDATE block_inventory SET i_item=? WHERE i_slot=4", (quantum(components=limit),))
            db.execute("UPDATE block_inventory SET i_item=? WHERE i_slot=13", (native(extra=IE_MARKER, components=limit),))
            db.execute("UPDATE block_inventory SET i_item=? WHERE loc=? AND i_slot=16",
                       (native(16, components=limit), self.pair[1]))
        shutil.copyfile(self.baseline, self.current)
        with self.open(self.current) as db:
            db.execute("UPDATE block_inventory SET i_item=? WHERE loc=? AND i_slot=16",
                       (native(17, components=limit), self.pair[1]))
        with self.assertRaisesRegex(ValueError, "stack limit"):
            self.preview()
        with self.open(self.current) as db:
            db.execute("UPDATE block_inventory SET i_item=? WHERE loc=? AND i_slot=16",
                       (native(15, components=limit), self.pair[1]))
        self.stage()
        with self.open(self.out) as db, self.open(self.baseline) as baseline:
            for location in self.pair:
                self.assertEqual(tool.unit(db, location), tool.unit(baseline, location))

    def test_unresolved_container_loot_cannot_prove_an_empty_nested_backpack(self):
        parent, leaf = self.make_chain(2, empty_leaf=True)
        child = container([(integer(b"slot", 4), bag(leaf, self.owner))])
        with self.open(self.current) as db:
            db.execute("DELETE FROM player_backpack WHERE b_id=?", (leaf,))
        for name, field in ((b"minecraft:container_loot", b"loot_table"), (b"minecraft:block_entity_data", b"LootTable")):
            with self.subTest(component=name):
                loot = b"\x0a" + string(name) + text(field, b"minecraft:chests/simple_dungeon") + b"\0"
                content = integer(b"slot", 2) + b"\x0a" + string(b"item") + gzip.decompress(child[4:])[3:] + b"\0"
                wrapped = native(material=b"minecraft:chest", components=loot +
                                 compound_list(b"minecraft:container", [content]))
                for path in (self.current, self.baseline):
                    with self.open(path) as db:
                        db.execute("UPDATE backpack_inventory SET i_item=? WHERE b_id=? AND i_slot=4", (wrapped, parent))
                with self.assertRaisesRegex(ValueError, "unresolved loot"):
                    self.preview("chain", [leaf])
                self.assertFalse(self.out.exists())

    def test_pending_loot_in_a_block_holds_only_the_affected_tree(self):
        blocks = self.block_copies()
        with self.open(self.current) as db:
            db.execute("DELETE FROM player_backpack")
        for key in (str(uuid.uuid4()), self.pack):
            child = gzip.decompress(bag(key, self.owner)[4:])[3:]
            loot = b"\x0a" + string(b"minecraft:container_loot") + text(b"loot_table", b"minecraft:empty") + b"\0"
            entry = integer(b"slot", 1) + b"\x0a" + string(b"item") + child + b"\0"
            chest = native(material=b"minecraft:chest", components=loot + compound_list(b"minecraft:container", [entry]))
            for path in blocks:
                with self.open(path) as db:
                    db.execute("INSERT OR REPLACE INTO block_inventory VALUES('w;5:2:3',3,?)", (chest,))
            args = self.current, self.baseline, "chain", [self.pack]
            if key != self.pack:
                self.assertEqual([], tool.recover(*args, blocks=blocks)["saved_block_references"])
            else:
                with self.assertRaisesRegex(ValueError, "Block reference.*unresolved loot"):
                    tool.recover(*args, blocks=blocks)
                self.assertFalse(self.out.exists())

    def test_private_display_cannot_authenticate_an_empty_orphan_in_a_bundle(self):
        root, leaf = self.make_chain(2, empty_leaf=True)
        child = gzip.decompress(bag(leaf, self.owner)[4:])[3:]
        wrapped = native(material=b"minecraft:bundle", extra=IE_MARKER,
                         components=compound_list(b"minecraft:bundle_contents", [child]))
        for path in (self.current, self.baseline):
            with self.open(path) as db:
                db.execute("UPDATE backpack_inventory SET i_item=? WHERE b_id=? AND i_slot=4", (wrapped, root))
        with self.open(self.current) as db:
            db.execute("DELETE FROM player_backpack WHERE b_id=?", (leaf,))
        with self.assertRaisesRegex(ValueError, "private IE2 display"):
            self.preview("chain", [leaf])
        self.assertFalse(self.out.exists())

    def test_unrelated_private_display_does_not_block_a_separate_tree(self):
        blocks = self.block_copies()
        other = str(uuid.uuid4())
        marked = native(material=b"minecraft:player_head", extra=IE_MARKER +
                        text(b"slimefun:slimefun_item", b"BOUND_BACKPACK") +
                        text(b"slimefun:b_uuid", other.encode()) + text(b"slimefun:owner_uuid", self.owner.encode()))
        with self.open(self.current) as db:
            db.execute("DELETE FROM player_backpack")
        for path in blocks:
            with self.open(path) as db:
                db.execute("UPDATE block_inventory SET i_item=? WHERE i_slot=13", (marked,))
        result = tool.recover(self.current, self.baseline, "chain", [self.pack], blocks=blocks)
        self.assertEqual(result["backpacks"][0]["backpack"], self.pack)
        for path in blocks:
            with self.open(path) as db:
                db.execute("INSERT INTO block_inventory VALUES('w;5:2:3',7,?)",
                           (native(material=b"minecraft:bundle", extra=IE_MARKER,
                                   components=compound_list(b"minecraft:bundle_contents",
                                                            [gzip.decompress(bag(self.pack, self.owner)[4:])[3:]])),))
        with self.assertRaisesRegex(ValueError, "private IE2 display"):
            tool.recover(self.current, self.baseline, "chain", [self.pack], blocks=blocks)

    def test_debit_without_credit_and_unrelated_owner(self):
        with self.open(self.current) as db:
            db.execute("UPDATE block_data SET data_val='5000000036' WHERE loc=? AND data_key='stored_amount'",
                       (self.pair[0],))
            db.execute("UPDATE block_inventory SET i_item=x'CAFE' WHERE loc='w_;2:2:3'")
        self.stage()
        with self.open(self.out) as db, self.open(self.baseline) as ref:
            for key in self.pair:
                self.assertEqual(tool.unit(db, key), tool.unit(ref, key))
            self.assertEqual(tool.slots(db, "block_inventory", "loc", "w_;2:2:3"), {16: b"\xca\xfe"})

    def test_credit_without_debit_and_rollback_on_failed_verification(self):
        with self.open(self.current) as db:
            db.execute("INSERT INTO block_inventory VALUES(?,10,?)", (self.pair[1], native(7)))
        token = self.preview()
        real = tool.unit
        with patch.object(tool, "unit") as read:
            read.side_effect = lambda db, key: None if read.call_count == 5 else real(db, key)
            with self.assertRaisesRegex(ValueError, "readback"):
                tool.recover(self.current, self.baseline, "pair", self.pair, True, token, self.out)
        self.assertFalse(self.out.exists())
        self.stage()
        with self.open(self.out) as db:
            self.assertNotIn(10, tool.slots(db, "block_inventory", "loc", self.pair[1]))

    def test_ambiguous_pair_and_changed_template_are_refused(self):
        with self.assertRaises(ValueError):
            self.preview()
        with self.open(self.current) as db:
            db.execute("UPDATE block_data SET data_val='1' WHERE data_key='stored_amount'")
        with self.assertRaises(ValueError):
            self.preview()
        with self.open(self.current) as db:
            db.execute("UPDATE block_inventory SET i_item=? WHERE i_slot=4", (quantum(1, extra=text(b"other", b"x")),))
        with self.assertRaisesRegex(ValueError, "template"):
            self.preview()

    def test_quantum_display_allows_only_the_generated_counter(self):
        def display(value, suffix=b""):
            return quantum(int(value), 4096, False, extra=text(b"other", suffix) if suffix else b"")

        for path, amount in [(self.baseline, "43"), (self.current, "36")]:
            with self.open(path) as db:
                db.execute("UPDATE block_record SET sf_id='NTW_QUANTUM_STORAGE_1' WHERE loc=?", (self.pair[0],))
                db.execute("DELETE FROM block_data WHERE data_key='custom_max_amount'")
                db.execute("UPDATE block_data SET data_val=? WHERE loc=? AND data_key='stored_amount'",
                           (amount, self.pair[0]))
                db.execute("UPDATE block_inventory SET i_item=? WHERE i_slot=4", (display(amount.encode()),))
        self.stage()
        with self.open(self.out) as db:
            self.assertEqual(tool.unit(db, self.pair[0])[2][4], display(b"43"))
        for changed in (display(b"35"), display(b"36", b"other"), display(b"36") + b"junk", b"SF2\0bad"):
            with self.open(self.current) as db:
                db.execute("UPDATE block_inventory SET i_item=? WHERE i_slot=4", (changed,))
            with self.assertRaises(ValueError):
                self.preview()

    def test_buffer_quantity_delta_requires_matching_material_id_and_other_bytes(self):
        with self.open(self.current) as db:
            db.execute("UPDATE block_inventory SET i_item=? WHERE loc=? AND i_slot=16", (native(30), self.pair[1]))
        plan = tool.recover(self.current, self.baseline, "pair", self.pair, True)
        self.assertEqual([unit["current_minus_checkpoint"] for unit in plan["units"]], [0, -7])
        self.assertEqual(plan["units"][1]["material"], "minecraft:diamond")
        for bad in (native(30, b"minecraft:emerald"), native(30, extra=b"\x01\0\x05other\x01"),
                    native(30, extra=b"\x08\0\x16slimefun:slimefun_item\0\x04WIRE"),
                    native(0), native(30) + b"trailing", b"unverified legacy"):
            with self.subTest(payload=bad), self.open(self.current) as db:
                db.execute("UPDATE block_inventory SET i_item=? WHERE loc=? AND i_slot=16", (bad, self.pair[1]))
                db.commit()
                with self.assertRaises(ValueError):
                    self.preview()
        self.assertFalse(self.out.exists())

    def test_refuses_backpack_or_nested_contents_and_conflicting_templates(self):
        for marker in (b"slimefun:b_uuid", b"slimefun:owner_uuid", b"BOUND_BACKPACK", b"minecraft:bundle_contents",
                       b"minecraft:container"):
            with self.subTest(marker=marker), self.open(self.current) as db:
                db.execute("INSERT OR REPLACE INTO block_inventory VALUES(?,10,?)",
                           (self.pair[1], native(extra=marker)))
                db.commit()
                with self.assertRaisesRegex(ValueError, "separate recovery"):
                    self.preview()
        for path in [self.baseline, self.current]:
            with self.open(path) as db:
                db.execute("UPDATE block_inventory SET i_item=? WHERE i_slot=4", (quantum(material=b"minecraft:emerald"),))
        with self.assertRaisesRegex(ValueError, "templates disagree"):
            self.preview()

    def test_reordered_quantum_tiers_and_conflicting_changes(self):
        for tier, capacity in [(1, 4096), (8, 2147483647), (9, 256), (10, 1024)]:
            with self.subTest(tier=tier):
                self.assertEqual(tool.TIERS[f"NTW_QUANTUM_STORAGE_{tier}"][2], capacity)
        with self.open(self.current) as db:
            db.execute("UPDATE block_data SET data_val='723' WHERE loc=? AND data_key='stored_amount'", (self.pair[1],))
            db.execute("DELETE FROM block_inventory WHERE loc=? AND i_slot=16", (self.pair[1],))
        with self.assertRaisesRegex(ValueError, "Multiple transfer"):
            self.preview()
        with self.open(self.current) as db:
            db.execute("UPDATE block_data SET data_val='bad' WHERE data_key='void_excess'")
            db.execute("UPDATE block_data SET data_val='730' WHERE data_key='stored_amount'")
        with self.assertRaisesRegex(ValueError, "one damaged setting"):
            self.preview("unit", self.pair[:1])

    def test_modified_input_or_existing_output_cannot_be_used(self):
        with self.open(self.current) as db:
            db.execute("DELETE FROM block_inventory WHERE loc=? AND i_slot=16", (self.pair[1],))
        token = self.preview()
        with self.open(self.current) as db:
            db.execute("UPDATE player_profile SET p_name='later'")
        with self.assertRaisesRegex(ValueError, "changed"):
            tool.recover(self.current, self.baseline, "pair", self.pair, True, token, self.out)
        self.assertFalse(self.out.exists())
        with self.assertRaisesRegex(ValueError, "new file"):
            tool.recover(self.current, self.baseline, "pair", self.pair, True, self.preview(), self.baseline)

    def test_invalid_single_ledger_requires_matching_inventory(self):
        with self.open(self.current) as db:
            db.execute("UPDATE block_data SET data_val='-7' WHERE loc=? AND data_key='stored_amount'", (self.pair[1],))
        self.stage("unit", self.pair[1:])
        with self.open(self.out) as db:
            self.assertEqual(tool.unit(db, self.pair[1])[1]["stored_amount"], "731")
        with self.open(self.current) as db:
            db.execute("DELETE FROM block_inventory WHERE i_slot=16")
        with self.assertRaises(ValueError):
            self.preview("unit", self.pair[1:])

    def test_missing_display_needs_matching_physical_output_on_both_tiers(self):
        for path in (self.baseline, self.current):
            with self.open(path) as db:
                db.execute("INSERT INTO block_inventory VALUES(?,7,?)", (self.pair[0], native(7)))
        for loc, display, output in ((self.pair[0], 4, 7), (self.pair[1], 13, 16)):
            with self.subTest(loc=loc):
                self.out = self.out.with_name(f"restored-{display}.db")
                with self.open(self.current) as db:
                    db.execute("DELETE FROM block_inventory WHERE i_slot=?", (display,))
                plan = tool.recover(self.current, self.baseline, "unit", [loc], True)["units"][0]
                self.assertEqual((plan["unchanged_output_slot"], plan["current_minus_checkpoint"]), (output, 0))
                self.stage("unit", [loc])
                with self.open(self.out) as db, self.open(self.baseline) as ref:
                    self.assertEqual(tool.unit(db, loc), tool.unit(ref, loc))
                with self.open(self.current) as db:
                    db.execute("INSERT INTO block_inventory VALUES(?,?,?)", (loc, display, native()))
                with self.assertRaises(ValueError):
                    self.preview("unit", [loc])
                shutil.copyfile(self.baseline, self.current)

    def test_missing_display_refuses_unverified_stock(self):
        loc = self.pair[1]
        with self.open(self.current) as db:
            db.execute("DELETE FROM block_inventory WHERE i_slot=13")
        for payload in (native(37, extra=text(b"grade", b"other")), native(37, extra=IE_MARKER), None):
            for path in (self.current, self.baseline):
                with self.open(path) as db:
                    if payload:
                        db.execute("UPDATE block_inventory SET i_item=? WHERE loc=? AND i_slot=16", (payload, loc))
                    else:
                        db.execute("DELETE FROM block_inventory WHERE loc=? AND i_slot=16", (loc,))
            with self.assertRaises(ValueError):
                self.preview("unit", [loc])

    def test_unpadded_java_balances_cannot_be_replaced_as_damaged(self):
        for loc in self.pair:
            for value in (b"0", b"42", b"1025", b"5000000044"):
                with self.subTest(loc=loc, balance=value):
                    encoded = base64.b64encode(value).decode("ascii").rstrip("=")
                    with self.open(self.current) as db:
                        db.execute("UPDATE block_data SET data_val=? WHERE loc=? AND data_key='stored_amount'",
                                   (encoded, loc))
                    with self.assertRaisesRegex(ValueError, "Readable reserve"):
                        self.preview("unit", [loc])
                    self.assertFalse(self.out.exists())

    def test_invalid_padding_cannot_validate_a_storage_checkpoint(self):
        for malformed in ("MQ=", "MQ===", "MQ======", "MTIz====", "M=Q=", "M", "M Q"):
            with self.subTest(value=malformed), self.assertRaises(ValueError):
                tool.setting(malformed, False)

    def test_encoded_ledger_preserves_unpadded_quantities_and_flags(self):
        for path in (self.current, self.baseline):
            with self.open(path) as db:
                for loc, key, value in db.execute("SELECT * FROM block_data").fetchall():
                    encoded = base64.b64encode(value.encode("ascii")).decode("ascii").rstrip("=")
                    db.execute("UPDATE block_data SET data_val=? WHERE loc=? AND data_key=?", (encoded, loc, key))
        # Java's decoder accepts these intact ledgers. A real output change is still recoverable.
        with self.open(self.current) as db:
            db.execute("UPDATE block_inventory SET i_item=? WHERE loc=? AND i_slot=16", (native(12), self.pair[1]))
        args = self.current, self.baseline, "pair", self.pair
        before = self.current.read_bytes()
        token = tool.recover(*args)["fingerprint"]
        tool.recover(*args, confirm=token, output=self.out)
        self.assertEqual(before, self.current.read_bytes())
        with self.open(self.out) as db, self.open(self.baseline) as ref:
            for loc in self.pair:
                self.assertEqual(tool.unit(ref, loc), tool.unit(db, loc))

    def test_readable_over_capacity_or_noncanonical_quantities_are_preserved(self):
        for value in ("1025", "0001", "+730", "MTAyNQ==", "MTAyNQ=", "MTAyNQ===", "9" * 65):
            with self.open(self.current) as db:
                db.execute("UPDATE block_data SET data_val=? WHERE loc=? AND data_key='stored_amount'",
                           (value, self.pair[1]))
            with self.assertRaisesRegex(ValueError, "reserve"):
                self.preview("unit", self.pair[1:])

    def test_new_stack_must_match_entire_typed_template(self):
        identity = text(b"slimefun:slimefun_item", b"WIRE")
        quality = text(b"quality", b"fine")
        for path in (self.current, self.baseline):
            with self.open(path) as db:
                db.execute("UPDATE block_inventory SET i_item=? WHERE i_slot=4", (quantum(extra=identity + quality),))
                db.execute("UPDATE block_inventory SET i_item=? WHERE i_slot=13",
                           (native(extra=IE_MARKER + quality + identity),))
                db.execute("UPDATE block_inventory SET i_item=? WHERE loc=? AND i_slot=16",
                           (native(37, extra=identity + quality), self.pair[1]))
        for extra in (identity, identity + text(b"quality", b"poor"), identity + quality * 2):
            with self.open(self.current) as db:
                db.execute("INSERT OR REPLACE INTO block_inventory VALUES(?,10,?)",
                           (self.pair[1], native(7, extra=extra)))
            with self.assertRaises(ValueError):
                self.preview()
        with self.open(self.current) as db:
            db.execute("UPDATE block_inventory SET i_item=? WHERE i_slot=10", (native(7, extra=identity + quality),))
        self.stage()

    def test_embedded_marker_and_truncated_tag_do_not_prove_ie2_identity(self):
        for display in (native(extra=text(b"note", IE_MARKER)), native(extra=IE_MARKER[:-1])):
            for path in (self.current, self.baseline):
                with self.open(path) as db:
                    db.execute("UPDATE block_inventory SET i_item=? WHERE i_slot=13", (display,))
            with self.open(self.current) as db:
                db.execute("DELETE FROM block_inventory WHERE loc=? AND i_slot=16", (self.pair[1],))
            with self.assertRaises(ValueError):
                self.preview()

    def test_buffer_recovery_refuses_cascade_to_other_data(self):
        with self.open(self.current) as db:
            db.execute("INSERT INTO block_inventory VALUES(?,10,?)", (self.pair[1], native(7)))
            db.execute("CREATE TABLE dependent(loc TEXT, slot INTEGER, FOREIGN KEY(loc,slot) "
                       "REFERENCES block_inventory(loc,i_slot) ON DELETE CASCADE)")
            db.execute("INSERT INTO dependent VALUES(?,10)", (self.pair[1],))
        with self.assertRaisesRegex(ValueError, "cascading"):
            self.stage()
        self.assertFalse(self.out.exists())

    def test_unchanged_foreign_output_blocks_balance_and_pair_recovery(self):
        for path in (self.current, self.baseline):
            with self.open(path) as db:
                db.execute("UPDATE block_inventory SET i_item=? WHERE loc=? AND i_slot=16",
                           (native(37, extra=text(b"quality", b"other")), self.pair[1]))
        with self.open(self.current) as db:
            db.execute("UPDATE block_data SET data_val='732' WHERE loc=? AND data_key='stored_amount'", (self.pair[1],))
        with self.assertRaisesRegex(ValueError, "Physical output"):
            self.preview()
        with self.open(self.current) as db:
            db.execute("DELETE FROM block_data WHERE loc=? AND data_key='stored_amount'", (self.pair[1],))
        with self.assertRaisesRegex(ValueError, "Physical output"):
            self.preview("unit", self.pair[1:])

    def make_chain(self, length=4, empty_leaf=False, wrapped=False):
        keys = [self.pack] + [str(uuid.uuid4()) for _ in range(length - 1)]
        for path in (self.baseline, self.current):
            with self.open(path) as db:
                db.execute("UPDATE player_profile SET b_num=?", (length + 1,))
                for i, child in enumerate(keys[1:], 1):
                    db.execute("INSERT INTO player_backpack VALUES(?,?,?,'child',9)", (child, self.owner, i + 2))
                    link = bag(child, self.owner)
                    if wrapped and i == 1:
                        nested = gzip.decompress(link[4:])[3:]
                        link = native(material=b"minecraft:bundle",
                                      components=compound_list(b"minecraft:bundle_contents", [nested]))
                    db.execute("INSERT INTO backpack_inventory VALUES(?,4,?)", (keys[i - 1], link))
                if not empty_leaf:
                    db.execute("INSERT INTO backpack_inventory VALUES(?,0,?)", (keys[-1], native(11)))
        return keys

    def block_copies(self):
        paths = [self.out.with_name(name) for name in ("blocks.db", "before-blocks.db")]
        for path in paths:
            shutil.copyfile(self.baseline, path)
            with self.open(path) as db:
                db.execute("DELETE FROM block_inventory WHERE loc='w_;2:2:3'")
                db.execute("INSERT INTO block_record VALUES('w;5:2:3','w;0:0','CHEST')")
        return paths

    def test_ordinary_stack_can_shadow_a_link_in_a_damaged_parent_table(self):
        root, leaf = self.make_chain(2, empty_leaf=True)
        with self.open(self.current) as db:
            db.execute("DELETE FROM player_backpack WHERE b_id=?", (leaf,))
            db.execute("ALTER TABLE backpack_inventory RENAME TO saved_slots")
            db.execute("CREATE TABLE backpack_inventory AS SELECT * FROM saved_slots")
            db.execute("INSERT INTO backpack_inventory VALUES(?,4,?)", (root, native()))
        original = self.current.read_bytes()
        with self.assertRaisesRegex(ValueError, "Ambiguous.*slot"):
            self.preview("chain", [leaf])
        self.assertEqual(original, self.current.read_bytes())
        self.assertFalse(self.out.exists())

    def test_damaged_block_checkpoint_cannot_hide_a_second_row_in_the_same_slot(self):
        keys = self.make_chain()
        blocks = self.block_copies()
        with self.open(self.current) as db:
            db.execute("DELETE FROM player_backpack WHERE b_id=?", (keys[-1],))
        for path in blocks:
            with self.open(path) as db:
                db.execute("INSERT INTO block_inventory VALUES('w;5:2:3',9,?)", (bag(keys[0], self.owner),))
        with self.open(blocks[1]) as db:
            db.execute("ALTER TABLE block_inventory RENAME TO saved_slots")
            db.execute("CREATE TABLE block_inventory AS SELECT * FROM saved_slots")
            db.execute("INSERT INTO block_inventory VALUES('w;5:2:3',9,?)", (native(),))
        with self.assertRaisesRegex(ValueError, "Ambiguous.*slot"):
            tool.recover(self.current, self.baseline, "chain", keys[-1:], blocks=blocks)
        self.assertFalse(self.out.exists())

    def test_block_snapshot_check_binds_every_input_and_preserves_the_root(self):
        keys = self.make_chain()
        blocks = self.block_copies()
        with self.open(self.current) as db:
            db.execute("DELETE FROM player_backpack")
        for path in blocks:
            with self.open(path) as db:
                db.execute("INSERT INTO block_inventory VALUES('w;5:2:3',9,?)", (bag(keys[0], self.owner),))
        args = self.current, self.baseline, "chain", [keys[2]]
        plain = tool.recover(*args)
        self.assertFalse(plain["block_snapshots_checked"])
        with self.assertRaisesRegex(ValueError, "scope changed"):
            tool.recover(*args, blocks=blocks, confirm=plain["fingerprint"], output=self.out)
        plan = tool.recover(*args, blocks=blocks)
        self.assertTrue(plan["block_snapshots_checked"])
        self.assertEqual([row["backpack"] for row in plan["saved_block_references"]], keys[:1])
        with self.open(blocks[0]) as db:
            db.execute("INSERT INTO block_inventory VALUES('w;5:2:3',1,?)", (native(8),))
        with self.assertRaisesRegex(ValueError, "scope changed"):
            tool.recover(*args, blocks=blocks, confirm=plan["fingerprint"], output=self.out)
        self.assertFalse(self.out.exists())
        token = tool.recover(*args, blocks=blocks)["fingerprint"]
        inputs = [self.current, self.baseline, *blocks]
        original = [p.read_bytes() for p in inputs]
        tool.recover(*args, blocks=blocks, confirm=token, output=self.out)
        self.assertEqual(original, [p.read_bytes() for p in inputs])
        with self.open(self.out) as db:
            self.assertEqual(db.execute("SELECT count(*) FROM player_backpack").fetchone()[0], 4)

    def test_nested_copy_in_a_bundle_inside_block_inventory_is_not_a_second_root(self):
        keys = self.make_chain()
        blocks = self.block_copies()
        with self.open(self.current) as db:
            db.execute("DELETE FROM player_backpack WHERE b_id=?", (keys[-1],))
        child = gzip.decompress(bag(keys[-1], self.owner)[4:])[3:]
        wrapped = native(material=b"minecraft:bundle", components=compound_list(b"minecraft:bundle_contents", [child]))
        for path in blocks:
            with self.open(path) as db:
                db.execute("INSERT INTO block_inventory VALUES('w;5:2:3',9,?)", (wrapped,))
        for mode in ("chain", "backpack"):
            with self.assertRaisesRegex(ValueError, "also referenced"):
                tool.recover(self.current, self.baseline, mode, keys[-1:], blocks=blocks)

    def test_block_check_refuses_ambiguous_roots_and_storage_templates(self):
        with self.open(self.current) as db:
            db.execute("DELETE FROM player_backpack")
        for location, slot, reason in (("w;5:2:3", 4, "Duplicate block"),
                                       (self.pair[0], 4, "Quantum"), (self.pair[1], 13, "IE2")):
            blocks = self.block_copies()
            for path in blocks:
                with self.open(path) as db:
                    db.execute("INSERT OR REPLACE INTO block_inventory VALUES(?,?,?)",
                               (location, slot, bag(self.pack, self.owner)))
                    if reason == "Duplicate block":
                        db.execute("INSERT INTO block_inventory VALUES(?,5,?)", (location, bag(self.pack, self.owner)))
            with self.assertRaisesRegex(ValueError, reason):
                tool.recover(self.current, self.baseline, "chain", [self.pack], blocks=blocks)
        with self.assertRaisesRegex(ValueError, "two block snapshots"):
            tool.recover(self.current, self.baseline, "pair", self.pair, blocks=blocks)
        with self.assertRaisesRegex(ValueError, "distinct"):
            tool.recover(self.current, self.baseline, "chain", [self.pack], blocks=[blocks[0], blocks[0]])

    def test_block_reference_must_retain_owner_location_slot_and_identity(self):
        with self.open(self.current) as db:
            db.execute("DELETE FROM player_backpack")
        args = self.current, self.baseline, "backpack", [self.pack]
        blocks = self.block_copies()
        for path in blocks:
            with self.open(path) as db:
                db.execute("INSERT INTO block_inventory VALUES('w;5:2:3',4,?)", (bag(self.pack, self.owner),))
        for sql, reason in (("UPDATE block_inventory SET i_slot=3 WHERE loc='w;5:2:3'", "reference"),
                            ("UPDATE block_record SET sf_id='OTHER' WHERE loc='w;5:2:3'", "identity"),
                            ("UPDATE block_inventory SET i_item=x'00' WHERE i_slot=13", "Cannot verify")):
            with self.subTest(reason=reason):
                shutil.copyfile(blocks[1], blocks[0])
                with self.open(blocks[0]) as db:
                    db.execute(sql)
                with self.assertRaisesRegex(ValueError, reason):
                    tool.recover(*args, blocks=blocks)
        wrong = bag(self.pack, str(uuid.uuid4()))
        for blob, reason in ((wrong, "owner mismatch"),
                             (native(extra=text(b"note", self.owner.encode() + b"#2")), "Legacy block")):
            for path in blocks:
                with self.open(path) as db:
                    db.execute("UPDATE block_inventory SET i_item=? WHERE loc='w;5:2:3'", (blob,))
            shutil.copyfile(blocks[1], blocks[0])
            with self.assertRaisesRegex(ValueError, reason):
                tool.recover(*args, blocks=blocks)

    def test_chain_rejects_a_checkpoint_number_outside_the_java_int_range(self):
        keys = self.make_chain()
        with self.open(self.current) as db:
            db.execute("DELETE FROM player_backpack WHERE b_id=?", (keys[-1],))
        for path in (self.current, self.baseline):
            with self.open(path) as db:
                db.execute("UPDATE player_profile SET b_num=4294967298")
        with self.open(self.baseline) as db:
            db.execute("UPDATE player_backpack SET b_num=4294967298 WHERE b_id=?", (keys[-1],))
        for action, selected in (("chain", keys[:1]), ("backpack", keys[-1:])):
            with self.subTest(action=action), self.assertRaisesRegex(ValueError, "backpack number|owner counter"):
                self.preview(action, selected)
        self.assertFalse(self.out.exists())

    def test_owner_counter_must_fit_java_in_both_copies(self):
        with self.open(self.current) as db:
            db.execute("DELETE FROM player_backpack")
        for path in (self.current, self.baseline):
            with self.open(path) as db:
                db.execute("UPDATE player_profile SET b_num=2147483648")
            with self.subTest(path=path.name), self.assertRaisesRegex(ValueError, "owner counter"):
                self.preview("backpack", [self.pack])
            with self.open(path) as db:
                db.execute("UPDATE player_profile SET b_num=4")
        self.assertFalse(self.out.exists())

    def test_largest_java_backpack_number_is_preserved(self):
        for path in (self.current, self.baseline):
            with self.open(path) as db:
                db.execute("UPDATE player_profile SET b_num=2147483647")
        with self.open(self.baseline) as db:
            db.execute("UPDATE player_backpack SET b_num=2147483647")
        with self.open(self.current) as db:
            db.execute("DELETE FROM player_backpack")
        self.stage("backpack", [self.pack])
        with self.open(self.out) as db:
            self.assertEqual(db.execute("SELECT b_num FROM player_backpack").fetchall(), [(2147483647,)])
            self.assertEqual(tool.slots(db, "backpack_inventory", "b_id", self.pack), {35: native(3)})

    def test_chain_from_inside_restores_four_profiles_and_no_items(self):
        keys = self.make_chain(wrapped=True)
        with self.open(self.current) as db:
            db.execute("DELETE FROM player_backpack")
        with self.assertRaisesRegex(ValueError, "Select all"):
            self.preview("backpack", keys[1:])
        plan = tool.recover(self.current, self.baseline, "chain", [keys[2]])
        self.assertEqual((plan["layers"], plan["profiles_checked"]), (4, 4))
        self.assertEqual([p["backpack"] for p in plan["backpacks"]], keys)
        self.assertEqual([p["parent_slot"] for p in plan["backpacks"]], [None, 4, 4, 4])
        self.stage("chain", [keys[2]])
        with self.open(self.out) as db, self.open(self.baseline) as ref:
            for table in ("player_backpack", "backpack_inventory", "player_profile"):
                sql = f"SELECT * FROM {table} ORDER BY 1,2"
                self.assertEqual(db.execute(sql).fetchall(), ref.execute(sql).fetchall())
        with self.assertRaisesRegex(ValueError, "No missing"):
            tool.recover(self.out, self.baseline, "chain", [keys[0]])

    def test_empty_orphan_requires_unchanged_link_and_empty_checkpoint(self):
        root, leaf = self.make_chain(2, empty_leaf=True)
        with self.open(self.current) as db:
            db.execute("DELETE FROM player_backpack WHERE b_id=?", (leaf,))
            db.execute("UPDATE player_backpack SET b_name='retained'")
        self.stage("chain", [root])
        with self.open(self.out) as db:
            self.assertEqual(tool.one(db, tool.PROFILE, root)[3], "retained")
            self.assertEqual(tool.slots(db, "backpack_inventory", "b_id", leaf), {})
        with self.open(self.baseline) as db:
            db.execute("INSERT INTO backpack_inventory VALUES(?,0,?)", (leaf, native(8)))
        with self.assertRaisesRegex(ValueError, "byte for byte"):
            self.preview("chain", [root])

    def test_reject_duplicate_moved_opaque_and_legacy_references(self):
        root, middle, leaf = self.make_chain(3)
        with self.open(self.current) as db:
            db.execute("DELETE FROM player_backpack WHERE b_id=?", (leaf,))
        for other, reason in ((bag(leaf, self.owner), "Duplicate backpack"),
                              (bag(leaf, self.owner, 2), "Stacked"),
                              (native(extra=text(b"name", self.owner.encode() + b"#4")), "Legacy owner"),
                              (b"unknown", "Cannot verify")):
            with self.subTest(reason=reason):
                with self.open(self.current) as db:
                    db.execute("INSERT OR REPLACE INTO backpack_inventory VALUES(?,5,?)", (root, other))
                with self.assertRaisesRegex(ValueError, reason):
                    self.preview("backpack", [leaf])
        with self.open(self.current) as db:
            db.execute("DELETE FROM backpack_inventory WHERE i_slot=5")
            db.execute("UPDATE backpack_inventory SET i_slot=7 WHERE b_id=?", (middle,))
        with self.assertRaisesRegex(ValueError, "parent slot"):
            self.preview("chain", [leaf])

    def test_owner_alias_and_wrong_owner_cannot_rebind(self):
        root, leaf = self.make_chain(2)
        with self.open(self.current) as db:
            db.execute("UPDATE player_backpack SET b_id=upper(b_id) WHERE b_id=?", (leaf,))
        with self.assertRaisesRegex(ValueError, "alias"):
            self.preview("chain", [leaf])
        with self.open(self.current) as db:
            db.execute("DELETE FROM player_backpack WHERE b_id<>?", (root,))
        wrong = bag(leaf, str(uuid.uuid4()))
        for path in (self.current, self.baseline):
            with self.open(path) as db:
                db.execute("UPDATE backpack_inventory SET i_item=? WHERE i_slot=4", (wrong,))
        with self.assertRaisesRegex(ValueError, "owner mismatch"):
            self.preview("chain", [root])

    def test_conflicting_legacy_identity_in_verified_parent_blocks_empty_leaf(self):
        root, leaf = self.make_chain(2, empty_leaf=True)
        raw = gzip.decompress(bag(leaf, self.owner)[4:])
        mixed = b"SF2\0" + gzip.compress(raw[:-1] + text(b"name", self.owner.encode() + b"#99") + b"\0")
        for path in (self.current, self.baseline):
            with self.open(path) as db:
                db.execute("UPDATE backpack_inventory SET i_item=? WHERE i_slot=4", (mixed,))
        with self.open(self.current) as db:
            db.execute("DELETE FROM player_backpack WHERE b_id=?", (leaf,))
        with self.assertRaisesRegex(ValueError, "Mixed UUID"):
            self.preview("chain", [root])

    def test_cycle_and_fifth_layer_are_never_truncated(self):
        keys = self.make_chain(5)
        with self.open(self.current) as db:
            db.execute("DELETE FROM player_backpack")
        with self.assertRaisesRegex(ValueError, "four backpack"):
            self.preview("chain", [keys[-1]])
        for path in (self.current, self.baseline):
            with self.open(path) as db:
                db.execute("UPDATE backpack_inventory SET i_item=? WHERE b_id=?", (bag(keys[0], self.owner), keys[2]))
        with self.assertRaisesRegex(ValueError, "cycle"):
            self.preview("chain", [keys[0]])

    def test_only_exact_orphan_link_is_recovered(self):
        with self.open(self.current) as db:
            db.execute("DELETE FROM player_backpack")
        self.stage("backpack", [self.pack])
        with self.open(self.out) as db:
            self.assertEqual(db.execute("SELECT * FROM player_backpack").fetchall(),
                             [(self.pack, self.owner, 2, "original", 36)])
            self.assertEqual(db.execute("PRAGMA foreign_key_check").fetchall(), [])
        with self.open(self.current) as db:
            db.execute("UPDATE backpack_inventory SET i_item=?", (native(4),))
        with self.assertRaisesRegex(ValueError, "byte for byte"):
            self.preview("backpack", [self.pack])

    def test_multiple_orphans_require_a_complete_verified_set(self):
        second = str(uuid.uuid4())
        for path in (self.baseline, self.current):
            with self.open(path) as db:
                db.execute("INSERT INTO player_backpack VALUES(?,?,3,'nested',36)", (second, self.owner))
                db.execute("INSERT INTO backpack_inventory VALUES(?,6,?)", (second, native(8)))
        with self.open(self.current) as db:
            db.execute("DELETE FROM player_backpack")
        with self.assertRaisesRegex(ValueError, "foreign keys"):
            self.stage("backpack", [self.pack])
        self.assertFalse(self.out.exists())
        with self.assertRaisesRegex(ValueError, "scope"):
            self.preview("backpack", [second, second])
        self.stage("backpack", [self.pack, second])
        with self.open(self.out) as db:
            self.assertEqual(db.execute("SELECT count(*) FROM player_backpack").fetchone()[0], 2)
            self.assertEqual(tool.slots(db, "backpack_inventory", "b_id", second), {6: native(8)})

    def test_conflicting_backpack_and_missing_player_fail_closed(self):
        with self.assertRaisesRegex(ValueError, "existing profile"):
            self.preview("backpack", [self.pack])
        with self.open(self.current) as db:
            db.execute("UPDATE player_backpack SET b_id=?", (str(uuid.uuid4()),))
        with self.assertRaisesRegex(ValueError, "number"):
            self.preview("backpack", [self.pack])
        with self.open(self.current) as db:
            db.execute("DELETE FROM player_profile")
        with self.assertRaisesRegex(ValueError, "owner"):
            self.preview("backpack", [self.pack])


if __name__ == "__main__":
    if len(sys.argv) == 2 and Path(sys.argv[1]).is_dir():
        sys.argv.pop()
    unittest.main()
