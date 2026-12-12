"""Read-only arithmetic check for isolated QuickShop trade snapshots.

Use integer minor units at the actual provider's exact currency precision.
The fee counter is a distinct account balance or a measured cumulative sink;
unknown/unmeasurable fees and overlapping account roles are unsupported.
No database access, identity authentication, or runtime qualification is implied.
"""
import argparse
import json
from pathlib import Path

MAX_BYTES = 1024 * 1024
MAX_INT = (1 << 63) - 1
COUNTERS = ("player_balance", "owner_balance", "fee_counter", "stock",
            "player_items", "other_stock", "other_player_items")
STAGES = ("before", "after", "restart", "nonmatch_after")


def unique_object(pairs):
    result = {}
    for key, value in pairs:
        if key in result:
            raise ValueError("Duplicate field")
        result[key] = value
    return result


def fields(value, expected):
    if not isinstance(value, dict) or set(value) != set(expected):
        raise ValueError("Missing or unexpected fields")
    return value


def integer(value, minimum=0):
    if type(value) is not int or not minimum <= value <= MAX_INT:
        raise ValueError("Invalid exact integer counter")
    return value


def snapshot(value):
    fields(value, COUNTERS)
    return {key: integer(value[key], -MAX_INT if key.endswith("_balance") else 0)
            for key in COUNTERS}


def check_case(case, player_buys):
    fields(case, ("quantity", "unit_price", "buyer_fee", "seller_fee", "baseline",
                  "candidate", "pre_migration"))
    quantity = integer(case["quantity"], 1)
    gross = quantity * integer(case["unit_price"], 1)
    buyer_fee = integer(case["buyer_fee"])
    seller_fee = integer(case["seller_fee"])
    if gross > MAX_INT or buyer_fee + gross > MAX_INT or seller_fee > gross:
        raise ValueError("Unsupported trade amount or fee")
    debit, credit = -gross - buyer_fee, gross - seller_fee
    delta = dict.fromkeys(COUNTERS, 0)
    delta.update(player_balance=debit if player_buys else credit,
                 owner_balance=credit if player_buys else debit,
                 fee_counter=buyer_fee + seller_fee,
                 stock=-quantity if player_buys else quantity,
                 player_items=quantity if player_buys else -quantity)
    controls = []
    for key in ("baseline", "candidate"):
        stages = fields(case[key], STAGES)
        before, after, restart, nonmatch = (snapshot(stages[s]) for s in STAGES)
        if any(after[k] - before[k] != delta[k] for k in COUNTERS):
            raise ValueError("Unexpected trade item or currency delta")
        if restart != after or nonmatch != restart:
            raise ValueError("Restart or rejected nonmatch changed counters")
        controls.append(before)
    if controls[0] != controls[1] or snapshot(case["pre_migration"]) != controls[1]:
        raise ValueError("Control initial state or migration conservation differs")


def reconcile(receipt):
    fields(receipt, ("minor_unit_scale", "player_buys", "player_sells"))
    if integer(receipt["minor_unit_scale"]) > 18:
        raise ValueError("Unsupported currency precision")
    check_case(receipt["player_buys"], True)
    check_case(receipt["player_sells"], False)
    return {"arithmetic_consistent": True, "trade_cases_checked": 4,
            "runtime_authenticated": False, "migration_verified": False}


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("receipt", type=Path, help="Private counter-only JSON; do not publish")
    args = parser.parse_args()
    try:
        with args.receipt.open("rb") as stream:
            data = stream.read(MAX_BYTES + 1)
        if len(data) > MAX_BYTES:
            raise ValueError("Receipt too large")
        result = reconcile(json.loads(data, object_pairs_hook=unique_object))
    except (OSError, ValueError, TypeError, RecursionError):
        parser.exit(2, "Invalid trade arithmetic receipt; no qualification inferred.\n")
    print(json.dumps(result, sort_keys=True))


if __name__ == "__main__":
    main()
