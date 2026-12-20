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
            db.execute("INSERT INTO player_profile VALUES(?, 'Fixture', 4)", (self.owner,))
            db.execute("INSERT INTO player_backpack VALUES(?,?,2,'original',36)", (self.pack, self.owner))
            db.execute("INSERT INTO backpack_inventory VALUES(?,35,x'00DEADBEEF')", (self.pack,))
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
            db.execute("INSERT INTO block_inventory VALUES(?,10,x'07')", (self.pair[1],))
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
            db.execute("UPDATE block_inventory SET i_item=x'55' WHERE i_slot=4")
        with self.assertRaisesRegex(ValueError, "template"):
            self.preview()

    def test_quantum_display_allows_only_the_generated_counter(self):
        # Synthetic SF2 payload with the Paper 26.4.1 Stored lore component.
        def display(value, suffix=b"metadata"):
            encoded = (b"\x08\0\x05color\0\x04gray\x09\0\x05extra\x0a\0\0\0\x03"
                       b"\x08\0\x05color\0\x06yellow\x08\0\x04text\0\x02" + value + b"\0"
                       b"\x08\0\x05color\0\x04gray\x08\0\x04text\0\x03 / \0"
                       b"\x08\0\x05color\0\x04gold\x08\0\x04text\0\x054,096\0"
                       b"\x08\0\x04text\0\x08Stored: \0")
            return b"SF2\0" + gzip.compress(b"diamond" + encoded + suffix, mtime=0)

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

    def test_only_exact_orphan_link_is_recovered(self):
        with self.open(self.current) as db:
            db.execute("DELETE FROM player_backpack")
        self.stage("backpack", [self.pack])
        with self.open(self.out) as db:
            self.assertEqual(db.execute("SELECT * FROM player_backpack").fetchall(),
                             [(self.pack, self.owner, 2, "original", 36)])
            self.assertEqual(db.execute("PRAGMA foreign_key_check").fetchall(), [])
        with self.open(self.current) as db:
            db.execute("UPDATE backpack_inventory SET i_item=x'00'")
        with self.assertRaisesRegex(ValueError, "byte for byte"):
            self.preview("backpack", [self.pack])

    def test_multiple_orphans_require_a_complete_verified_set(self):
        second = str(uuid.uuid4())
        for path in (self.baseline, self.current):
            with self.open(path) as db:
                db.execute("INSERT INTO player_backpack VALUES(?,?,3,'nested',36)", (second, self.owner))
                db.execute("INSERT INTO backpack_inventory VALUES(?,6,x'F1')", (second,))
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
            self.assertEqual(tool.slots(db, "backpack_inventory", "b_id", second), {6: b"\xf1"})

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
