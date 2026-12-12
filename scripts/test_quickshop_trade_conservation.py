"""Synthetic arithmetic controls only, not native shop evidence."""
import copy
import json
import unittest

from quickshop_trade_conservation import reconcile, unique_object


def fixture():
    before = dict(player_balance=1000, owner_balance=1000, fee_counter=100,
                  stock=10, player_items=10, other_stock=2, other_player_items=3)
    result = {"minor_unit_scale": 2}
    for name, buy in (("player_buys", True), ("player_sells", False)):
        after = dict(before, player_balance=938 if buy else 1057,
                     owner_balance=1057 if buy else 938, fee_counter=105,
                     stock=7 if buy else 13, player_items=13 if buy else 7)
        phases = dict(before=before, after=after, restart=after, nonmatch_after=after)
        result[name] = dict(quantity=3, unit_price=20, buyer_fee=2, seller_fee=3,
                            baseline=phases, candidate=phases, pre_migration=before)
    # JSON copy separates all snapshots so mutations cannot affect another phase.
    return json.loads(json.dumps(result))


class TradeTests(unittest.TestCase):
    def test_both_directions_and_fees(self):
        result = reconcile(fixture())
        self.assertTrue(result["arithmetic_consistent"])
        self.assertEqual(result["trade_cases_checked"], 4)
        self.assertFalse(result["runtime_authenticated"])
        self.assertFalse(result["migration_verified"])

    def test_every_counter_in_every_phase(self):
        original = fixture()
        for direction in ("player_buys", "player_sells"):
            for run in ("baseline", "candidate"):
                for stage, counters in original[direction][run].items():
                    for counter in counters:
                        value = copy.deepcopy(original)
                        value[direction][run][stage][counter] += 1
                        with self.subTest(direction=direction, run=run, stage=stage,
                                          counter=counter), self.assertRaises(ValueError):
                            reconcile(value)

    def test_migration_and_rejection_controls(self):
        for counter in fixture()["player_buys"]["pre_migration"]:
            value = fixture()
            value["player_buys"]["pre_migration"][counter] += 1
            with self.subTest(counter=counter), self.assertRaises(ValueError):
                reconcile(value)

    def test_reject_ambiguous_numbers_and_overflow(self):
        for key, invalid in (("quantity", True), ("quantity", 0), ("unit_price", 0.1),
                             ("unit_price", 1 << 63), ("unit_price", (1 << 63) - 1),
                             ("seller_fee", 61), ("buyer_fee", -1), ("buyer_fee", "2")):
            value = fixture()
            value["player_sells"][key] = invalid
            with self.subTest(key=key, invalid=invalid), self.assertRaises(ValueError):
                reconcile(value)

    def test_missing_and_duplicate_fields(self):
        value = fixture()
        del value["player_buys"]["candidate"]["restart"]
        with self.assertRaises(ValueError):
            reconcile(value)
        with self.assertRaises(ValueError):
            json.loads('{"x": 1, "x": 2}', object_pairs_hook=unique_object)
        with self.assertRaises(ValueError):
            reconcile(dict(fixture(), minor_unit_scale=19))


if __name__ == "__main__":
    unittest.main()
