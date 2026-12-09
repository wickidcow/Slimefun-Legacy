import hashlib
import sqlite3
import tempfile
import unittest
from contextlib import closing
from pathlib import Path
from unittest.mock import patch

from quickshop_census import census, read_persisted, unique_ids, unique_object


class QuickShopCensusTest(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.addCleanup(self.tmp.cleanup)
        self.path = Path(self.tmp.name) / "clone.db"
        with closing(sqlite3.connect(self.path)) as db, db:
            db.executescript("""
                CREATE TABLE qs_shop_map (shop INTEGER, world TEXT);
                CREATE TABLE qs_shops (id INTEGER PRIMARY KEY, data INTEGER);
                CREATE TABLE qs_data (id INTEGER PRIMARY KEY, inv_wrapper TEXT);
                INSERT INTO qs_data VALUES (1,'vanilla'),(2,'missing_provider');
                INSERT INTO qs_shops VALUES (1,1),(2,1),(3,1),(4,2),(5,99),(6,1),(8,1);
                INSERT INTO qs_shop_map VALUES (1,'world'),(2,'world'),(3,'missing_world'),
                    (4,'world'),(5,'world'),(6,'world'),(7,'world');
            """)
        self.snapshot = {"version": "6.3.0.4", "registered": ["1", "2", "9"], "loaded": ["1"],
                         "available_worlds": ["world"], "available_providers": ["vanilla"]}

    def test_real_sqlite_census_and_read_only(self):
        before = hashlib.sha256(self.path.read_bytes()).digest()
        result = census(self.snapshot, read_persisted(self.path, "qs_"))
        self.assertEqual(result["persisted_mapped"], 7)
        self.assertEqual(result["persisted_unmapped_parents"], 1)
        self.assertEqual(result["persisted_incomplete_rows"], 2)
        self.assertEqual(result["persisted_registered"], 2)
        self.assertEqual(result["persisted_loaded"], 1)
        self.assertEqual(result["persisted_unrepresented"], 5)
        self.assertEqual(result["registered_not_persisted"], 1)
        self.assertEqual(result["registered_not_loaded"], 2)
        self.assertEqual(result["unrepresented_world_unavailable"], 1)
        self.assertEqual(result["unrepresented_provider_unavailable"], 1)
        self.assertEqual(result["unrepresented_missing_record"], 2)
        self.assertEqual(result["unrepresented_unknown"], 1)
        self.assertFalse(result["migration_verified"])
        self.assertEqual(before, hashlib.sha256(self.path.read_bytes()).digest())
        self.assertEqual(list(self.path.parent.iterdir()), [self.path])

    def test_unknown_denominator_never_claims_total(self):
        result = census(self.snapshot)
        self.assertEqual(result["total_coverage"], "UNVERIFIED")
        self.assertNotIn("persisted_mapped", result)

    def test_unavailable_classification_needs_evidence(self):
        del self.snapshot["available_worlds"], self.snapshot["available_providers"]
        result = census(self.snapshot, read_persisted(self.path, "qs_"))
        self.assertEqual(result["unrepresented_unknown"], 3)

    def test_invalid_runtime_evidence(self):
        for change in ({"version": "6.3.0.3"}, {"loaded": ["8"]}, {"registered": [1, "1"]},
                       {"registered": None}, {"available_worlds": "world"}):
            with self.subTest(change=change), self.assertRaises(ValueError):
                census(self.snapshot | change)

    def test_long_ids_and_invalid_ids(self):
        self.assertEqual(unique_ids(["9007199254740993", "9223372036854775807"]),
                         {9007199254740993, 9223372036854775807})
        for value in (True, 1.0, 0, -1, "01", "9223372036854775808"):
            with self.subTest(value=value), self.assertRaises(ValueError):
                unique_ids([value])

    def test_sidecars_and_bad_prefix_refused(self):
        with self.assertRaises(ValueError):
            read_persisted(self.path, 'qs_"')
        Path(str(self.path) + "-wal").touch()
        with self.assertRaises(ValueError):
            read_persisted(self.path, "qs_")

    def test_duplicate_map_is_not_deduplicated(self):
        with closing(sqlite3.connect(self.path)) as db, db:
            db.execute("INSERT INTO qs_shop_map VALUES (1,'other')")
        with self.assertRaises(ValueError):
            read_persisted(self.path, "qs_")

    def test_duplicate_json_keys_refused(self):
        with self.assertRaises(ValueError):
            unique_object([("loaded", []), ("loaded", [1])])

    def test_missing_schema_and_limit(self):
        with self.assertRaises(ValueError):
            read_persisted(self.path, "wrong_")
        with patch("quickshop_census.MAX_ROWS", 2), self.assertRaises(ValueError):
            read_persisted(self.path, "qs_")


    def test_unmapped_registered_is_not_absent_persistence(self):
        self.snapshot["registered"].append("8")
        self.snapshot["loaded"].append("8")
        result = census(self.snapshot, read_persisted(self.path, "qs_"))
        self.assertEqual(result["persisted_id_union"], 8)
        self.assertEqual(result["persisted_total_unrepresented"], 5)
        self.assertEqual(result["persisted_unmapped_registered"], 1)
        self.assertEqual(result["persisted_unmapped_unrepresented"], 0)
        self.assertEqual(result["registered_not_persisted"], 1)
        self.assertEqual(result["persisted_loaded"], 1)
        self.assertFalse(result["migration_verified"])

    def test_shared_pointer_counts_include_unmapped_parent(self):
        before = hashlib.sha256(self.path.read_bytes()).digest()
        result = census(self.snapshot, read_persisted(self.path, "qs_"))
        self.assertEqual(result["persisted_shared_pointer_parents"], 5)
        self.assertEqual(result["persisted_shared_pointer_registered"], 2)
        self.assertEqual(result["persisted_shared_pointer_unmapped"], 1)
        self.assertEqual(result["persisted_total_unrepresented"], 6)
        self.assertEqual(result["persisted_unmapped_unrepresented"], 1)
        self.assertEqual(before, hashlib.sha256(self.path.read_bytes()).digest())
        self.assertEqual(list(self.path.parent.iterdir()), [self.path])

    def test_shared_missing_data_pointer_is_not_proof_of_data_row(self):
        with closing(sqlite3.connect(self.path)) as db, db:
            db.execute("UPDATE qs_shops SET data=99 WHERE id=8")
        result = census(self.snapshot, read_persisted(self.path, "qs_"))
        self.assertEqual(result["persisted_shared_pointer_parents"], 6)
        self.assertEqual(result["persisted_incomplete_rows"], 2)
        self.assertFalse(result["migration_verified"])

    def test_malformed_parent_pointer_refused(self):
        for value in (None, 0, -1, "invalid", 1.5):
            with self.subTest(value=value):
                with closing(sqlite3.connect(self.path)) as db, db:
                    db.execute("UPDATE qs_shops SET data=? WHERE id=8", (value,))
                with self.assertRaises(ValueError):
                    read_persisted(self.path, "qs_")

    def test_unmapped_parents_cannot_exceed_bound(self):
        with closing(sqlite3.connect(self.path)) as db, db:
            db.execute("INSERT INTO qs_shops VALUES (10,1),(11,1)")
        with patch("quickshop_census.MAX_ROWS", 8), self.assertRaises(ValueError):
            read_persisted(self.path, "qs_")


if __name__ == "__main__":
    unittest.main()
