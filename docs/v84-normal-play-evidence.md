# Checking ordinary play after an upgrade

Use disposable copies of the same stopped server snapshot. Keep player data,
recordings and the evidence directory private. The checker reads local files
and prints a JSON summary. It never runs a server or changes a repair setting.

## What to record

1. Use the same workload on the baseline and candidate copies. Join with a
   non-operator client. Record cold and steady tick durations in nanoseconds
   separately. Use the same count of steady samples and compare the output.
2. On the candidate, verify after restart and again after the workload that
   live repair is off and no operation is pending. Capture repair counters
   and the backup and journal file hashes before and after play. Record the
   same old stack before login, after joining, and through a chest, backpack,
   hopper and cargo. Its serialized contents must stay unchanged.
3. Craft a new item without operator privileges. Record the effective pack
   delivered to the client, the item ID, its numeric model and how it renders.
   Choose the expected ID and number independently from the reviewed mapping.
4. On a separate candidate copy, start with the identical old stack. Confirm
   the upgrade repair prompt and verify that the counters detect repair work.
   Check the change is limited to the intended model data and the quantity
   is conserved.

Use the field layout in [the synthetic fixture](../scripts/test_verify_v84_normal_play.py)
for the `v84-normal-play-2` receipt. Replace every synthetic value with an
observation. Missing instrumentation leaves that result unverified.

## Checking retained files

Place the following eight nonempty files in a private directory outside the
repository. Use regular files on a stopped copy.

| File | Contents |
| --- | --- |
| `baseline.jar`, `candidate.jar` | Exact core plugins used by each run |
| `workload` | Shared workload definition |
| `served-pack.zip` | Actual pack delivered to the candidate client |
| `baseline-evidence`, `candidate-evidence` | Separate raw observations for each run |
| `positive-control-evidence` | Isolated confirmed repair observations |
| `client-evidence` | Candidate client recording, which may also be part of the candidate observations |

Supply independently checked lowercase SHA-256 values for the four inputs.
Run from the repository root with the receipt and evidence directory paths.

```sh
python3 scripts/verify_v84_normal_play.py "$RECEIPT" \
  --candidate "$CANDIDATE_SHA256" --baseline "$BASELINE_SHA256" \
  --workload "$WORKLOAD_SHA256" --served-pack "$SERVED_PACK_SHA256" \
  --item-id "$ITEM_ID" --model "$MODEL_NUMBER" --evidence-dir "$PRIVATE_DIR"
```

A successful run with `local_evidence_bytes_verified` set to true confirms
that the file hashes agree. Omitting the directory checks receipt consistency
alone. Inspect the original records and client images separately. Compare the
steady p95 difference with the server's tick budget before drawing a performance
conclusion. Synthetic fixtures cannot establish release readiness.
