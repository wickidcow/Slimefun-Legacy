import hashlib
import json
import unittest
from unittest.mock import patch

from quickshop_h2_projection import validate_projection


class ProjectionTest(unittest.TestCase):
    def setUp(self):
        self.doc = {
            "format": "hikari-6.3.0.4-h2-schema21-projection-v1",
            "parents": [["1", "7"], ["2", "7"], ["3", "9"], ["4", "7"]],
            "mapped": [["1", "world", "1", "7", "vanilla"],
                       ["2", "world", "2", "7", "vanilla"],
                       ["3", "world", "3", None, None],
                       ["5", "missing", None, None, None]],
        }

    def parse(self, doc=None):
        raw = json.dumps(self.doc if doc is None else doc).encode("utf-8")
        return validate_projection(raw, hashlib.sha256(raw).hexdigest())

    def test_nonempty_union_and_aliases(self):
        mapped, unmapped, shared = self.parse()
        self.assertEqual(set(mapped), {1, 2, 3, 5})
        self.assertEqual(unmapped, {4})
        self.assertEqual(shared, {1, 2, 4})
        self.assertEqual(mapped[3], ("world", True, False, None))
        self.assertEqual(mapped[5], ("missing", False, False, None))

    def test_empty(self):
        self.doc.update(parents=[], mapped=[])
        self.assertEqual(self.parse(), ({}, set(), set()))

    def test_long_precision(self):
        sid = "9223372036854775807"
        self.doc.update(parents=[[sid, "9007199254740993"]], mapped=[])
        self.assertEqual(self.parse()[1], {9223372036854775807})

    def test_ids_are_not_coerced(self):
        for value in (0, 1, True, None, "0", "01", "-1", "9223372036854775808", "1.0"):
            with self.subTest(value=value), self.assertRaises(ValueError):
                self.parse(self.doc | {"parents": [[value, "7"]]})

    def test_duplicate_parents(self):
        self.doc["parents"].append(["1", "7"])
        with self.assertRaises(ValueError):
            self.parse()

    def test_duplicate_mappings(self):
        self.doc["mapped"].append(self.doc["mapped"][0])
        with self.assertRaises(ValueError):
            self.parse()

    def test_missing_parent_cannot_have_join(self):
        self.doc["mapped"][3][2] = "5"
        with self.assertRaises(ValueError):
            self.parse()

    def test_parent_projection_cannot_contradict_join(self):
        for parent in (None, "2"):
            with self.subTest(parent=parent), self.assertRaises(ValueError):
                self.doc["mapped"][0][2] = parent
                self.parse()

    def test_pointer_mismatch(self):
        self.doc["mapped"][0][3] = "8"
        with self.assertRaises(ValueError):
            self.parse()

    def test_shared_data_inconsistent(self):
        for data, provider in ((None, None), ("7", "other")):
            with self.subTest(data=data), self.assertRaises(ValueError):
                self.doc["mapped"][1][3:] = [data, provider]
                self.parse()

    def test_shared_missing_data_is_allowed(self):
        self.doc["mapped"][0][3:] = [None, None]
        self.doc["mapped"][1][3:] = [None, None]
        self.assertEqual(self.parse()[2], {1, 2, 4})

    def test_invalid_keys(self):
        for key in (None, "", "x" * 256, "\x00", "\ud800"):
            with self.subTest(key=key), self.assertRaises(ValueError):
                self.doc["mapped"][0][4] = key
                self.parse()

    def test_provider_without_data(self):
        self.doc["mapped"][2][4] = "vanilla"
        with self.assertRaises(ValueError):
            self.parse()

    def test_hash_and_byte_limit(self):
        with self.assertRaises(ValueError):
            validate_projection(b"{}", "0" * 64)
        with patch("quickshop_h2_projection.MAX_BYTES", 2), self.assertRaises(ValueError):
            self.parse()

    def test_row_bounds(self):
        with patch("quickshop_h2_projection.MAX_ROWS", 3), self.assertRaises(ValueError):
            self.parse()

    def test_wrong_format_and_duplicate_key(self):
        with self.assertRaises(ValueError):
            self.parse(self.doc | {"format": "unknown"})
        raw = b'{"format":"a","format":"b"}'
        with self.assertRaises(ValueError):
            validate_projection(raw, hashlib.sha256(raw).hexdigest())

    def test_extra_fields_refused(self):
        with self.assertRaises(ValueError):
            self.parse(self.doc | {"migration_verified": True})


if __name__ == "__main__":
    unittest.main()
