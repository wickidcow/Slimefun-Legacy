# Post-v84 network settlement — first atomic multi-endpoint storage primitive

**Not enabled on live servers.** The prior [actual native EnergyNet negative
witness](https://github.com/wickidcow/Slimefun-Legacy/actions/runs/49212286132)
demonstrated that the same exception can mean lost, conserved, or duplicated
energy after a source/receiver charge write. Merely persisting generator
progress or retrying a charge setter is unsafe.

This isolated branch adds a new **storage-only** step toward the required
solution: `NetworkSettlementBatch` and `SqlNetworkSettlementTransaction`.
They can atomically compare-and-write one already-provisioned fuel checkpoint
along with a bounded set of independently provisioned consumer, capacitor,
and generator-buffer charge transitions in **one serializable SQL transaction**.
They reuse the existing SQLite/PostgreSQL/transactional MySQL backend and
preserve the pre-existing database table layout.

## Strict admission contract

- One exact `FuelCheckpointBatch` source with its durable block generation,
  original expected revision, new revision, all reserved metadata, and full
  opaque inventory row expectations.
- 1–64 distinct charged participants (excluding the source), each with exact
  parent location/chunk/Slimefun ID and previously stored unique UUID in
  `energy-settlement-generation`. This separate metadata namespace is
  intentionally **not** the ordinary native fuel-operation tracking key.
  Missing generation tokens fail closed: no implicit provisioning or
  migration of historical machines. Charge-only participants must not carry
  any native-fuel tracking metadata (including unknown fields and aliases);
  a second tracked fuel owner requires a multi-checkpoint contract rather
  than a charge-only update that bypasses its own revision. This restriction
  also applies to independent readback and exact replay. The plan rejects a
  repeated generation UUID even when locations differ (including a copied
  source generation), and requires the source generation to decode to a
  canonical UUID. This is batch-local admission, not a global database census.
- Exact before/after raw SQL `energy-charge` values, with strict valid
  nonnegative long decoding (plain or Base64 as specified). A participant
  must have a numeric change; unknown formats and repeated/overlapping
  owners are rejected. A charge-only account with any unknown or inexact
  `energy-settlement-*` tracking key is quarantined even if its old
  generation and charge still match: older clients must never ignore
  a later network revision or custody protocol. This applies before
  committing and to independent all-after/idempotent readback; unrelated
  opaque metadata keys are preserved unchanged.
- The aggregate delta across source and all participants must equal
  **independently observed actual generated energy minus explicitly known
  unused generation**, not a configured generator rate. This is a
  numerical invariant, not independent proof of the observation.
- Before the **first** update, read exact parent/metadata/inventory states
  for **all** owners. Either **all** are at the expected before state
  (new commit), or **all** already match the exact after state
  (idempotent lost-ack retry). Mixed states, changed parent/generation,
  inexact metadata aliases, absent charge or stale revisions refuse with no
  partial replay. Every write and final readback happens within one
  existing serializable JDBC transaction.
- The transaction updates only the original fuel checkpoint reserved keys
  and changed inventory rows plus other participants' `energy-charge`
  values. Unchanged opaque inventory, unrelated metadata, Java item IDs,
  GUI layouts and existing fuel recipes remain intact. MySQL uses the
  same verified InnoDB table requirement and TEXT bounds.
- An exception or uncertain commit acknowledgement does **not** grant
  permission to refund energy, create a different revision or resume fuel.
  The owning coordinator must retain the *identical immutable plan* and
  all participants' actual ownership until independent recovery.

## Explicitly still missing

This is not yet an active network-settlement implementation. There is
**no live caller**, generation provisioning for normal consumers, scheduler
or menu owner fence, native server restart recovery, per-tick durability
decision, independent actual-output proof, support for multiple fuel
sources in a single batch, reactor state or Folia cross-region commit.
An ordinary EnergyNet invocation still uses its previous behavior.

The existing v84 draft #747, official addon ZIP, user inventories and
published Legacy/UltimateGenerators releases **must not be modified**
to deploy this incomplete API. The native fixed-rate handoff remains
closed for UltimateGenerators' guarded, crystal or weather-dependent
providers. The full release gate still requires a bounded, measured
owner-reservation coordinator, network-authoritative charge deltas,
unambiguous commit/readback, two-JVM fault-injected restart and exact
cross-platform native qualification without TPS regression.

## Test acceptance

A focused workflow tests actual SQLite (reopen/retry, rollback after
fuel and first participant write, lost acknowledgement, stale generation,
changed parent, mixed states, absent/aliased owner keys, invalid plans),
and the same SQL transaction contract on disposable MySQL 8.4/PostgreSQL
16. A second compilation/test under the actual Legacy build toolchain
guards API/classpath compatibility. These are **storage-only** tests,
not Paper native gameplay; any failed test keeps the feature unqualified.

## Storage adapter integration (next isolated candidate)

The SQL primitive can now be exposed through an **optional**
`IDataSourceAdapter.commitNetworkSettlement` capability. The base interface
must refuse by default (not emulate charges with separate writes). The actual
`SqlCommonAdapter` route uses the same validated Hikari lease as fuel
checkpoints: one writable connection, exact prior isolation restoration,
lease eviction on ambiguous write/commit/reset, and no implicit retries.
`SqlNetworkSettlementStore` maps the transaction's exact COMMITTED vs
ALREADY_COMMITTED outcomes without claiming game-thread authorization.
A focused root integration test must verify SQLite adapter success/exact
replay, whole-batch rollback and recovery after an injected account setter
error, and third-party adapter refusal; the tests must preserve all old
inventory and unrelated metadata. No live controller or EnergyNet invokes
this entry point until full owner-fencing, observed generation and
cross-participant durable readback are implemented and qualified.

## Independent all-owner readback (subsequent storage-only step)

`inspectNetworkSettlement(batch)` is an optional, fail-closed adapter
capability that borrows a **fresh** serializable database lease and reads
the complete planned fuel metadata/inventory and every generation-provisioned
account. It returns BEFORE if *all* exact states are old, AFTER if *all*
exact states are committed, and refuses changed parents, mixed states,
missing generations, malformed rows or uncertain database observations.
It performs **no DML**. A separate successful AFTER read is necessary but
not sufficient for owner-side publication: the caller must still hold
every exact live owner and its pending writers, ticks and transfers under
one durable reservation and independently prove actual paid generation.
BEFORE cannot authorize a new fuel revision or refund. Unsupported
storage adapters must refuse the method; never synthesize a multiblock
snapshot using separate per-block reads. Real SQLite adapter, SQLite
reopen, and MySQL/PostgreSQL direct SQL readback tests require exact
before/after classification and unchanged row snapshots.

## Controller database admission (next isolated candidate)

A protected controller entry point reserves the source and all charge
participants in one nonblocking database admission fence. Existing queued,
retiring or unknown-scope writers and overlapping fences refuse the whole
reservation. The exact plan is bound to the token; single-fuel and relocation
tokens cannot be substituted. The uncompacted source queue performs atomic
commit and independent all-owner AFTER inspection, with the same original
adapter and immutable plan required for an uncertain settled retry. Defensive
confirmation futures do not release custody; explicit close is required after
owner publication. This shares the existing single-fuel receipt handling.

This is database admission only. No live caller, delayed-writer, ticker,
menu, region or retirement reservation is added. Three controller regressions
are prepared; full focused compilation, tests and formatting are pending.

## Pre-queue admission (subsequent isolated candidate)

Database admission now additionally refuses already-known delayed custom-data
work (including unknown scopes), inventory save chains, uncertain inventory
baselines, incomplete ordinary loads and pending universal migrations for
any exact source or receiver. It checks these indexes again before submission;
unknown controller implementations refuse network admission by default.
Unrelated exact ordinary locations do not block admission. The observations
use concurrent indexes without acquiring another lock while under the writer
monitor. They do not drain, delete, acknowledge or run any delayed task.

This is intentionally not linearizable live ownership: the future caller
must independently prevent new owner/menu/ticker/region/retirement mutations,
including late pre-queue tasks, while reserving and publishing a settlement.
No runtime caller or automatic provisioning is added. Two actual-controller
regressions are staged, requiring 25 focused controller cases. The prior
23-case controller suite passed on f73c81bc; the new cases need qualification.

## Ordinary inventory preparation custody (reconciled detached follow-up)

The ordinary inventory save now registers its exact location before reading the
menu or its dirty sequence. Registration and network fence admission share
the existing database admission monitor. The snapshot/serialization callback
runs outside that monitor, so the lock ordering of the existing owner and
inventory-chain paths is unchanged. An active network fence refuses a new
intersecting snapshot with a failed future, before it can read or acknowledge
inventory state. Concurrent preparations for the same location remain
registered until the last preparation returns. Successful preparation hands
off to the existing inventory chain before releasing its registration;
exceptional preparation releases only its own registration without saving or
acknowledging the snapshot. Unrelated exact locations remain independent.

Two additional actual-controller regressions bring the combined candidate to
28 controller test cases. The already-qualified late SQL-worker recheck is
retained and also checks preparation custody. The seven loaded-owner witness
cases and unknown network namespace SQL quarantine remain intact.
Isolated monitor verification is not full controller or native qualification.
This changes neither ordinary relocation/fuel-only fences nor the existing
shutdown queue accounting. It does not fence live menu mutation, delayed
metadata creation, owner retirement/replacement, region ticks or addon energy
publication. Those remain required before any live network settlement caller
is admitted, including failure/retry and shutdown conservation.

## Loaded owner evidence (read-only, not a live settlement reservation)

A package-private `NetworkSettlementLoadedOwnerWitness` now captures a
complete set of caller-supplied, loaded `SlimefunBlockData` identities for the
fuel block and every charged account. It refuses extra/missing keys, reused
block handles, or changed coordinates; rechecks the exact current cache
generation, Slimefun ID, native fuel revision/operation/checkpoint/charge and
account generation/charge, loaded chunk, removal/inventory retirement, menu
identity and owning scheduler region without loading chunks or writing data.
The source and account raw SQL values are decoded using their explicit
preexisting Base64 flag; never infer a new generation UUID.

The snapshot is a **read-only observation**. It is deliberately not a
linearizable lock and cannot stop a GUI, ticker, callback, physical block
removal or cargo transfer immediately afterward. Cross-region Folia
participants refuse rather than accessing a foreign region. A future live
coordinator must reserve each owner under the actual region scheduling and
menu/operation/transfer lifecycle, check before/after callbacks and durable
commit, and keep all holds on ambiguous outcomes. No runtime caller,
automatic provisioning, historical migration or stable addon admission is
created by this evidence component.

## All-region admission before menu capture

A further synchronous-witness correction preflights `isOwnedByCurrentRegion`
for **every** participant location using only its stored handle/location
identity before reading any world name, chunk state, menu or cached metadata.
If any participant lies in a foreign Folia region, it refuses the entire
capture before inspecting even the otherwise-local participants' menus.
A dedicated regression verifies no cross-region menu, metadata, world or
controller reads occur on a rejected capture. This is still not a
cross-region reservation or owner-fenced settlement; every later owner
access must remain on the owning region and under a separate live hold.

## Late pre-queue work recheck at the claimed SQL worker

A network settlement worker repeats the known delayed/inventory work
inspection **after queue claim and before its first adapter call**. A task
that appeared between admission and worker execution fails the queued
transaction without a charge or fuel write, retaining the same immutable
fence for an independently quiesced exact retry. A deterministic blocked
writer JUnit regression verifies that no adapter method ran in the
rejected attempt and unrelated locations remained available.

This is not a live reservation: writes beginning after the worker's
recheck remain a separate risk until full owner/ticker/menu/transfer and
retirement fencing exists. The new check does not activate settlement.

## Exact live reserved-key evidence (detached follow-up)

The loaded-owner witness now compares the exact reserved-key set as well
as the expected values, both before and after virtual metadata reads.
Previously a charge-only receiver with newly cached native-fuel metadata,
an unknown network tracking field, or a charge alias could pass the live
observation although the corresponding SQL account reader would refuse.
An idle fuel before-image also refuses an unexpected operation/checkpoint.
This mirrors the role-specific SQL readers: fuel owners compare native-fuel
keys and charge; charge-only owners additionally compare the network
namespace. Unrelated metadata is not rewritten or compared. The witness
also preflights all participant regions on every revalidation, before
inspecting any local participant's menu or metadata, and repeats the
individual region check. Four focused witness regressions are prepared
(11 total); full qualification is pending. This still provides no lock,
physical retirement guard, live energy settlement or cross-region commit.

## Physical retirement preparation (isolated follow-up)

The shared ordinary preparation counter now admits retirement before cache removal
or event callbacks, and excludes overlapping network settlement until all nested
retirement calls have returned. Event refusal cancels the center break or ghost
placement before Slimefun callbacks or drops. The explicit sensitive-block-above
handler is also guarded before its drop/handler/physical mutation path. Direct
ordinary cached removal and direct record deletion are covered before their
existing preflight; existing recovery refusal behavior remains intact. Callback
exceptions propagate, and nested or failed callbacks release only their own count.
The admission monitor is never held across addon callbacks.

This is scoped preparation exclusion, not complete physical ownership: vanilla
application after event return, physics/explosions and other removal/placement,
bulk chunk/world retirement, relocation, menu/ticker mutation, transfer,
shutdown and live settlement callers still require coordinated qualification.
No native retirement or paid-energy conservation is claimed. Three actual
controller regressions are staged (33 cases), requiring focused compilation and
JUnit; the isolated JDK21 monitor harness passed 2,800 checks in each assertion
mode with stand-in fence and controller state. No live settlement is enabled.

## Paired support/dependent preparation (isolated follow-up)

A player break now checks the existing sensitive-materials tag for the block
directly above before entering the center retirement callback. When present,
both the support and its observed dependent must admit preparation. If the
dependent is already reserved for a settlement, the original break is canceled
before center callbacks, drops or direct retirement. Nested preparation of the
dependent by the existing explicit retirement handler retains the outer hold.
The support preparation is released on second-endpoint refusal or exception.
The callbacks still execute outside the admission monitor.

Two focused controller tests cover second-endpoint refusal, released admission,
nested custody of both endpoints, exceptional cleanup and same-location
deduplication (35 controller cases). A standalone JDK21 stand-in harness
exercised the same nested preparation method (20,000 checks in each assertion
mode); this is not the actual controller or event runtime. The actual JUnit,
full formatting and Bukkit event behavior remain to be qualified. The change
is limited to the previously observed directly-above tagged block and the
explicit player-break callback: callback-driven type changes, later event
priorities and vanilla application after event return, indirect physics,
explosions and other bulk paths still require live ownership qualification.
No live settlement caller is enabled.

## Whole-chunk and world retirement exclusion (post-v84 isolated)

The ordinary data removal paths `removeAllDataInChunk` and
`removeAllDataInWorld` now reserve a **scope-wide bulk-retirement
preparation** before enumerating, retiring, or deleting cached or persisted
owners. The scope includes unloaded block records in that world/chunk, not
only locations still represented by current Slimefun caches. Under the
existing short database-admission monitor, a conflicting network settlement
refuses bulk retirement without side effects; and network admission refuses
a new scope intersection until the whole removal callback returns. The
actual deletion callback never executes under the monitor, and nested or
exceptional preparations clean up their exact identity. Unrelated world
and chunk operations remain independent.

This closes the known bulk-data-retirement preparation bypass, but is not
a full live physical block, ticker or Cargo network lock. Existing world/
chunk deletion semantics, cleanup ordering and asynchronous callbacks
remain unchanged when no network settlement fence exists. A future live
settlement coordinator still needs independent region and owner custody,
two-JVM recovery and energy conservation tests.
