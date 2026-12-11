"""Synthetic census controls, not native shop migration evidence."""
import json
import unittest

from quickshop_census import reconcile, unique_object


def fixture():
    return {"persisted_ids": ["1", "2", "3", "4", "5"],
            "registered_ids": ["1", "2", "6"], "loaded_ids": ["1"],
            "persisted_complete": True, "registered_complete": True,
            "loaded_complete": True, "coherent_capture": True,
            "unrepresented_reasons": {"3": "unavailable_world", "4": "unavailable_provider"}}


class CensusTests(unittest.TestCase):
    def test_distinct_unrepresented_and_unloaded(self):
        result = reconcile(fixture())
        self.assertEqual(result["persisted_not_registered_observed"],
                         {"unavailable_world": 1, "unavailable_provider": 1, "unknown": 1})
        self.assertEqual(result["registered_not_loaded_observed"], 2)
        self.assertEqual(result["registered_not_in_persisted_sample"], 1)
        self.assertFalse(result["migration_verified"])
        self.assertFalse(result["persistence_authenticated"])

    def test_missing_denominator_never_reports_full_coverage(self):
        result = reconcile(dict(fixture(), persisted_ids=None, persisted_complete=False,
                                unrepresented_reasons={}))
        self.assertIsNone(result["persisted_observed"])
        self.assertIsNone(result["persisted_not_registered_observed"])
        self.assertEqual(result["coverage"], "unverified_total_coverage")
        with self.assertRaises(ValueError):
            reconcile(dict(fixture(), persisted_ids=None, unrepresented_reasons={}))

    def test_partial_or_incoherent_capture(self):
        for flag in ("persisted_complete", "registered_complete", "loaded_complete", "coherent_capture"):
            with self.subTest(flag=flag):
                self.assertEqual(reconcile(dict(fixture(), **{flag: False}))["coverage"],
                                 "unverified_total_coverage")

    def test_incomplete_views_do_not_establish_unloaded_or_unregistered_status(self):
        result = reconcile(dict(fixture(), registered_complete=False, loaded_complete=False))
        self.assertEqual(result["persisted_not_in_registered_sample"], 3)
        self.assertEqual(result["registered_not_in_loaded_sample"], 2)
        self.assertIsNone(result["persisted_not_registered_observed"])
        self.assertIsNone(result["registered_not_loaded_observed"])

    def test_refuse_duplicates_bad_ids_and_loaded_outside_registered(self):
        for changes in ({"persisted_ids": ["1", "1"]}, {"registered_ids": [1]},
                        {"loaded_ids": ["missing"]}, {"loaded_ids": ["1", "1"]},
                        {"registered_ids": ["x y"]}, {"coherent_capture": 1}):
            with self.subTest(changes=changes), self.assertRaises(ValueError):
                reconcile(dict(fixture(), **changes))
        with self.assertRaises(ValueError):
            json.loads('{"x": 1, "x": 2}', object_pairs_hook=unique_object)

    def test_no_reason_invention_or_private_id_output(self):
        for reasons in ({"1": "unavailable_world"}, {"3": "unproven"}, {"9": "unknown"}):
            with self.subTest(reasons=reasons), self.assertRaises(ValueError):
                reconcile(dict(fixture(), unrepresented_reasons=reasons))
        snap = dict(fixture(), persisted_ids=["private-id"], unrepresented_reasons={})
        self.assertNotIn("private-id", json.dumps(reconcile(snap)))


if __name__ == "__main__":
    unittest.main()
