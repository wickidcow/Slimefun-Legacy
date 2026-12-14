# Post-v84 energy settlement: real network setter-failure witness

**Status: negative safety evidence, NOT a fix or a release qualification.**
No runtime owner coordinator, paid-fuel checkpoint activation, network
transfer changes, production data migration or durable cross-machine commit
is provided by this branch.

## Reproduced against actual EnergyNet

Exact diagnostic commit [47e58998](https://github.com/wickidcow/Slimefun-Legacy/commit/47e589980c42177dcdce26c13d1307c66c3b5069),
parented on isolated post-v84 fuel checkpoint source `f0f896fb`.
[Focused workflow 49212286132](https://github.com/wickidcow/Slimefun-Legacy/actions/runs/49212286132)
SUCCESS: 33/33 `EnergyNetAggregateConservationTest` JUnit cases, four
uniquely labeled injected-before/after controls, zero failures, errors or
skips. [Retained JUnit XML](https://github.com/wickidcow/Slimefun-Legacy/actions/runs/49212286132/artifacts/16716832957)
archive SHA-256 `509ec9f3bd269c0bd9bde17eea8d5858c28e1714210f4c9f281f40fc6f199d78`;
ZIP CRC and exact test names independently verified.

The tests exercise actual source/consumer distribution, remainder storage
and `setSafeCharge` error-reporting behavior through `EnergyNet`, not a
stand-in arithmetic simulator. They inject an error at the source or
receiver `setCharge` before/after a synthetic mutation. Test-only mocks
have an addon identity solely to allow the native error reporter to execute.
The representative **73 J stored source, 37 J transfer** yields:

| Failure point | Source after | Receiver after | Total stored | Meaning |
|---|---:|---:|---:|---|
| Receiver prewrite | 36 J | 0 J | 36 J | 37 J loss |
| Receiver postwrite | 36 J | 37 J | 73 J | conserved |
| Source prewrite | 73 J | 37 J | 110 J | 37 J duplicate |
| Source postwrite | 36 J | 37 J | 73 J | conserved |

These are injected setter outcomes in a controlled JUnit environment; they
are not evidence of a live-player dupe or the frequency of actual failures.
The test source is a charged capacitor. Fuel progress and actual paid
provider output are **not** transactionally committed by these tests.

## Specific boundaries seen in source

1. `EnergyNet.distributeEnergy` takes a recipient allocation out of
   `EnergyNetBalance` **before** calling `setSafeCharge`.
2. `EnergyNet.storeRemainingEnergy` then debits source capacitor/generator
   buffers; it does not atomically commit with the receiver.
3. `setSafeCharge` logs errors and returns no acknowledged applied delta.
   Exceptions alone do not distinguish before-write from after-write failures.
4. `tickAllGenerators` calls `getGeneratedOutputLong` before later
   distribution/storage; the provider may already have advanced fuel.
5. Existing `FuelCheckpointBatch` and `SqlFuelCheckpointTransaction`
   prove one **fuel-block endpoint** compare/write/readback, not an atomic
   commit of all network participants.

## Required next implementation, not yet present

- Define one durable, revisioned transaction **per affected network
  settlement boundary**, binding exact owner world/location/generation,
  provider operation IDs and paid progress, actual observed produced
  energy (including separately qualified optional bonuses), and the
  authoritative before/after energy of **all** affected consumers,
  capacitors and generator buffers. Do not infer total payment from
  configured generator rate.
- Acquire coordinated, nonblocking owner/retirement/menu/ticker/transfer
  reservations for every participant. Flush/retire old writers before
  using a consistent persisted snapshot. Fail closed on changed owner,
  incomplete inventory, unsafe region ownership or loaded state.
- Commit every changed persisted charge and the corresponding fuel
  checkpoint revision in **one** well-defined atomic storage
  transaction. Compare exact before-state, permit only byte-identical
  lost-ack retries and read back all affected participants before
  acknowledging the paid tick or releasing custody.
- If commit/readback outcome is ambiguous, retain the immutable same
  transaction/owner hold and require independently verified recovery.
  Never invent refund, replay a partially delivered byproduct, or
  silently allow a new fuel operation.
- Keep healthy-path runtime bounded: no unbounded waiting on a region
  thread, no per-item serialization, no unbounded task accumulation or
  per-fuel-item SQL transaction. Review the cost of a network-level
  batch before enabling; a mere in-memory aggregate is insufficient
  for crash atomicity.
- Preserve current native energy priorities, source buffers, fuel
  recipe and byproduct identities, existing user charge, and current
  accepted future/legacy platforms. The initial ordinary fixed-rate
  handoff intentionally refuses UltimateGenerators' guarded
  generators, crystal and Rainbow bonuses until their actual-output
  ledger is qualified.
- Add native disposable fault injection at receiver and source,
  before-write and after-write, unknown readback, old-owner
  replacement, interruption between debit/credit/commit, repeated
  callbacks, blocked output, two-JVM restart and cross-region Folia
  scheduling. Assert exact stored balances **and** operation progress
  from independently reopened database state. No error-log-only
  success criteria.

## Release hold

The initial fixed-rate handoff and 74-case focused core checkpoint suite
remain isolated on `feat/post-v84-fuel-checkpoint-lifecycle` at
`f0f896fb` ([run 49210680620](https://github.com/wickidcow/Slimefun-Legacy/actions/runs/49210680620) SUCCESS).
The v84 draft #747, UltimateGenerators PR #1, official addons ZIP and
published Legacy 4.1.83 remain untouched. UltimateGenerators 3.0.0 must not
be published/admitted by treating this diagnostic as a settlement fix.
