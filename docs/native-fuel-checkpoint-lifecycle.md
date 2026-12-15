# Native fuel checkpoint lifecycle — first bounded contract

This document records the staged design for UltimateGenerators 3.0.0. Earlier sections describe historical experiments. The current runtime scope is below.

## Guarded EnergyNet burns on clean restarts

The native fixed-rate provider must declare the admission hook and inherit all native generation bridges. EnergyNet binds its processor instance to the loaded block, validates ignition and each progress-to-energy delta, and confirms distribution during the normal buffer pass. A finished operation with a full output stays pending in the native processor. The network reattaches the remaining work after validating the checkpoint and completing any required standby claim. A successful restore neither consumes another input nor pays any historical joules. Ordinary charge distribution remains authoritative.

At shutdown or cache eviction the block controller queues live-fuel-owner, live-fuel-burn and live-fuel-checkpoint in its usual drain, or removes all three for a completed operation. These are independent of the experimental native-fuel transaction namespace. The two paths cannot claim the same record. There is no per-tick item encoding, checkpoint write or world scan. Keep the whole storage directory together, including .fuel-lineage, .fuel-standby, the database and shutdown markers. Missing continuity invalidates checkpoints unless a matching unused proof exists. A mismatched owner, rate, recipe, processor, charge or lineage holds the operation for inspection.

A permanently retired block discards only the native operation registered to its exact storage owner. This also covers controller removals that bypass the normal break listener. Late retirement after the normal break callback cannot cancel an equivalent operation on a replacement block. Retirement never refunds consumed fuel or transfers pending output to a new machine. An unloading chunk stages pending fuel on its owning thread before normal inventory and metadata draining. A cancelled unload keeps the processor. A successful cache eviction detaches the old operation only after the write barrier, so a fresh owner can recover remaining work. The same clean-session lineage is required. An uncertain inventory baseline or observed write failure prevents fuel-owner eviction.

### Dormant checkpoints after a process interruption

A successful full storage drain publishes .fuel-standby using an atomic rename. This bounded file holds up to 65,536 SHA-256 payload fingerprints with their lineage and a checksum. Fresh shutdown snapshots take priority. Unused proofs can carry over. Records beyond this limit and snapshots saved only by eviction retain clean-session recovery.

A single background worker invalidates matching proofs in batches and forces those changes before the native processor can resume on its owning thread. There is no per-tick file write. If the process stops before activation, an untouched proof can authorize its exact saved operation after lineage rotation. Once claimed, that old checkpoint cannot authorize interrupted-session payment. A crash between claiming and the first payment can strand the operation. Back up and restore the complete data directory together. Never transplant the index or recreate a clean marker to force recovery.

### Quiet intervals in a resumed burn

A partial operation restored from a clean checkpoint can earn a new one-use proof. Each observed payment must go to the same single ordinary capacitor, with no other generators, consumers or generator buffer and an exact charge increase. After two ticker intervals without progress (at least 12 server ticks), a delayed owner callback rechecks the live operation and receiver. If progress changed during the interval it observes again. No timer advances a generator.

The controller flushes the observed charge and rated checkpoint through the usual location queues. Only after both queues acknowledge their writes may the worker replace the spent slot with the new fingerprint and force it to disk. The processor cannot advance again until that proof has been invalidated. Recovery uses the stored charge as is. It never adds a historical delta. A partial write or missing proof cannot authorize a restart across an interruption.

After a quiet checkpoint is claimed, the first new payment gets one early owner callback. The callback checks the same source, operation, receiver and charge before submitting the pair. If the operation already advanced, the stale callback can only start another quiet observation. A successful activation checkpoint does not schedule another activation. Continued production returns to ordinary delayed storage. The provider waits for publication and revocation before another payment, which can defer the following tick.

Recovery covers unused proofs and these settled intervals. A process killed before the two writes and forced proof finish, or after the next revocation, can still lose unsaved work. Never infer credit from the elapsed time or replay a spent record. It does not provide transactional crash recovery, cross-server moves, downgrade safety, or a guarantee for custom providers, direct provider calls, or reactors. An unclean shutdown can strand fuel. Test on a copy of the complete server before deployment. The work remains isolated from the v84 release.

## Version 1 payload

Base64 of a big-endian binary envelope: magic SFFC, version byte 1, world UUID and block XYZ, bounded Slimefun ID, independently assigned block-generation UUID and operation UUID, committed long charge, total ticks and elapsed ticks, bounded native Paper ingredient and optional result bytes, SHA-256 of the preceding bytes. Zero result length means no byproduct; progress equal to total means finished awaiting native completion, not a new operation. The digest detects accidental corruption, not malicious database edits. The decoder checks the independently expected identity and charge before decoding items, rejects unknown versions, invalid bounds and trailing bytes, uses only modern Paper item bytes, and does not normalize corrupt data or deserialize arbitrary Java classes. Non-native operation subclasses and overrun progress are refused instead of dropping their extra state. The 1 MiB/item bound is a fail-closed checkpoint limit, not an item/inventory deletion rule.

## Integration gates (not implemented here)

1. Assign and persist stable generation IDs per new block and operation IDs per admitted fuel cycle; never infer either from a checkpoint or reuse on replacement. Handle older records lacking these fields without inventing consumed fuel. The existing block-record ordering and retired-generation work in PR #730 is a dependency; do not attach this draft to an unsafe writer.
2. Capture on the actual owning thread after stopping the relevant ticks and transfers. Freeze operation, menu, charge and reactor-specific state together. Use a single reviewed storage transaction for checkpoint, charge, inventory and operation identity at the same durable boundary. Existing independent deferred metadata and inventory acknowledgements are not such a transaction.
3. Restore only after a complete valid load, with independent generation/operation and charge verification. Install exactly once in the native MachineProcessor. Never consume a second ingredient or repay elapsed energy. A duplicate load callback, removal, move, unload, disabled plugin, unknown ID or failed checkpoint must not activate a stale operation. Preserve the original bytes and expose a recovery hold rather than fall back to an idle machine on a failed active restore.
4. Finish/consume the pending result and clear the operation checkpoint as one transaction-backed lifecycle. No standalone refund or full-result retry. A detached decode can be repeated intentionally for inspection, so it is **not** the exactly-once admission guard.
5. Explicitly separate clean-shutdown/unload guarantees from crash guarantees. The energy network's actual debit/credit transaction boundaries and reactor coolant/water/hazard state need additional work; the codec does not claim to capture reactor-specific hazards or every subclass. Do not wire thermal reactors before the native hazard contract is reviewed.
6. Add native clean-restart, full-buffer, blocked-output, unload/reload, replacement, failure/duplicate callback, quantity/identity and aggregate-energy conservation tests across supported server builds. Measure storage submissions; no per-tick database or item serialization overhead. Keep old public FuelOperation and MachineProcessor APIs unchanged.

Unit fixtures exercise the actual native item codec under MockBukkit and detached reconstruction, including wrong owners, corrupt/unknown envelopes, progress bounds, long charge, nullable results, and unsupported subclasses. They do not qualify persistent-world recovery.

## First SQL compare-and-commit primitive

This draft additionally contains `FuelCheckpointBatch` and the package-private `SqlFuelCheckpointTransaction`. They are not called by an adapter or live machine. The batch requires a provisioned generation, an independently assigned fresh durable revision, a complete expected reserved-state map and exact stored inventory bytes. Values are opaque database representations, with normal metadata encoding applied by the eventual coordinator. Required reserved fields are generation, revision and explicit charge; operation and checkpoint are present or absent together. A still-active operation cannot silently become a different operation. The full inventory is compared before mutation; only changed slots (new native envelopes) and reserved fields are changed. Unchanged historical rows and unrelated metadata remain untouched. No legacy record is provisioned automatically.

For a dedicated serializable SQLite connection, the transaction checks the existing parent and compares the complete before state, mutates only the staged differences, then verifies the complete after state before committing. If the original exact after state is already stored, an identical retry returns ALREADY_COMMITTED without writing. A different revision, generation, parent or inventory refuses the plan. The caller must retain the same revision and bytes on uncertain commit, never allocate a new revision to retry. The revision must be unique across every successful transaction in a generation. This is a storage primitive, not a gameplay transaction or proof that the before/after payloads are valid operations. It cannot prevent independent old writers after commit, so the queue/lifecycle integration remains mandatory. MySQL and PostgreSQL are deliberately unimplemented in this primitive; their SQL dialect and actual TEXT capacity (notably MySQL TEXT) need separate qualification. No schema/version changes or fallback to separate writes. JDBC tests exercise exact completion/reopen/retry, rollback after reserved writes, lost commit acknowledgement, stale generation/inventory, caller transaction refusal and immutable snapshots. No actual database is modified outside disposable test fixtures.

## External SQL contracts under qualification

The first exact SQLite build 47981687341 retained XML for all ten checkpoint/transaction tests (five each, zero failures/errors/skips). This successor extends the same isolated transaction to dedicated serializable PostgreSQL and MySQL/MariaDB connections. MySQL requires all three actual tables to be InnoDB and rejects oversized encoded values before mutating existing TEXT columns. SQL owner comparisons also require exact returned location text rather than accepting a collation-equivalent alias. No table schema change, adapter hookup, retry policy that invents new revisions, or live runtime activation. The existing disposable MySQL 8.4/PostgreSQL 16 workflow now requires both real fuel checkpoint test cases, including rollback after a real product INSERT, lost-commit acknowledgement, exact retry, stale revision and wrong-location rejection; MySQL additionally tests TEXT capacity refusal. These are new unqualified contracts until the external database workflow passes. MariaDB uses the checked MySQL dialect contract but is not separately runtime-certified. Existing migration and backpack gates remain mandatory. The previous 22-workflow cycle passed 19, with a dependency HTTP 429 in 1.21.11 compatibility and separate native rune/full-stack runtime-log failures retained; no release waiver.

## December 13 restart evidence and deferred lifecycle integration

UltimateGenerators run [49148958708](https://github.com/wickidcow/SF_UltimateGen/actions/runs/49148958708), artifact 16689844601, observed an actual persistence gap against the reviewed v84 draft #747 head d2926513 (raw core build 49056501671) and original addon 19a9c362. Ordinary Dragon Breath retained 13/40 elapsed ticks before stop; expanded Lava retained 26/80. On the next JVM, both operations were absent and no remaining energy was produced. Two fully burned cases with blocked outputs also lost their pending bottle/bucket. All four persisted parents, exact stored 73 J, inventory byte digests, unrelated sentinel items, clean shutdown and SQLite integrity/foreign keys were preserved. Receipt status is OBSERVED_PERSISTENCE_GAP, not a release pass. Direct provider calls are not a native aggregate network accounting test.

The isolated post-v84 branch now supplies an explicit `FuelCheckpointBatch.provisionIdle` plan for an exact, already quiesced and fenced normal block with no existing fuel-tracking metadata. Generation and initial revision come from the lifecycle coordinator, not from the checkpoint. Only generation, revision and an explicit zero charge when the old charge is absent can be added; the existing raw or Base64 value and all old inventory byte representations remain unchanged. A mismatch with the quiesced charge, invalid charge, partial metadata, or a competing plan must fail closed. The existing compare/commit transaction checks the complete prior reserved metadata and inventory and accepts exact lost-ack replay. Normal checkpoint transitions cannot use the unprovisioned state. This does not infer idle from a missing checkpoint, assign IDs to live worlds, or solve an unprovisioned same-coordinate ABA race on its own. The controller must hold the actual generation/retirement and prior-writer fence until commit and owner-side readback; old writers must never target a replacement. Live adapter/controller wiring, recipe/progress validation, exactly-once processor activation/completion, and native restart/network proof remain mandatory.

A dedicated branch-only JDBC validation compiles only the production SQL batch/transaction and existing storage fixtures on Java 21; it exercises all SQLite and both external database contracts using the existing pinned dependency versions and disposable MySQL 8.4/PostgreSQL 16. It does not rebuild, merge or publish Legacy, alter #747 or change any UltimateGenerators distribution. This branch is held outside the v84 release integration, pending focused validation and subsequent lifecycle review. No separate public release PR is created.

## Database-adapter entry point and pooled connection boundary

The previous isolated focused run 49150489896 passed all 12 cases, including actual MySQL/PostgreSQL provisioning, with zero failures/errors/skips (artifact 16691243613). This successor adds the opt-in `IDataSourceAdapter.commitFuelCheckpoint` entry point and actual `SqlCommonAdapter` delegation; old external implementations reject by default rather than issue separate writes. The SQL store borrows one Hikari lease, refuses non-auto-commit or read-only leases, temporarily selects serializable isolation, executes the exact validated transaction, restores prior isolation, and returns a typed COMMITTED/ALREADY_COMMITTED acknowledgement only on complete success. A failed lease is evicted, exceptions are preserved, and the caller must reconcile the identical plan after any ambiguous error. There are no automatic retries or live controller calls. This acknowledges the SQL boundary only, not a live operation, machine owner, or restored menu.

Five focused real Hikari cases cover SQLite success/exact retry, actual rollback and lease replacement, non-auto-commit refusal, MySQL original isolation restoration, and PostgreSQL original isolation restoration. The latter both check stale-plan rejection and unchanged committed rows. A separate targeted root Gradle test compiles the actual Legacy adapter API and exercises the real SqliteAdapter and default unsupported-adapter contract (two tests). Retain all existing 12 focused JDBC tests. No full addon bundle or full-stack CI, no changes to production core integration #747 or original #746. Root compilation is deliberately limited to the targeted tests, not a release artifact. Runtime quiescence, current generation/queue fences, authoritative semantic progress/recipe and inventory transition validation, and exact owner-thread readback remain prerequisites before any live call is introduced. No publication or new persistence claim yet.

## Detached semantic fuel transitions and exact SQLite reopen

The previous branch-only workflow 49151124595 completed SUCCESS: 12 transaction tests, 5 pooled SQLite/MySQL/PostgreSQL tests and 2 actual adapter integration tests, no failures/errors/skips. The new `FuelCheckpointPlanner` binds a typed machine identity and disjoint registered slot layout to the existing checkpoint codec and exact SQL plan. It stages an idle native admission only after exact canonical fuel availability and output-space preflight; stages progress only when the independently observed paid tick count matches the saved-to-live progress difference; and stages completion only for a finished operation with a full result fitting the registered outputs. Changes are detached, preserve all unrelated historical inventory bytes, reject wrong generations/recipes/rewound progress and refuse opaque changed slots. No fallback to dropping an item, refunding fuel, or partially committing an output. Stored charge is supplied from the owning energy boundary, not manufactured from a tick count. The current recipe and owner must be independently established by the eventual controller. Strict item similarity is deliberate for this initial supported subset; variants and historical changed slots need separately qualified admission.

The new four native-item/MockBukkit JDBC tests join the existing five codec tests and 19 SQL/adapter tests in the targeted workflow. They exercise actual native serialization, SQL admission, progress, clean database connection reopen, completion and exact retry with raw and Base64 metadata, negative progress/recipe/owner controls, blocked/opaque output and canonical stack limits. This is a two-connection database lifecycle, not two running Minecraft servers or a completed live restoration feature. Do not wire it into AGenerator or Reactor until the current-generation quiescence/queue fence, network payment proof, revision ownership and exact owner-thread application are implemented. No changes to #747, no new production JAR or recipe balance, no full stack run. Final native two-JVM restart evidence still mandatory.

## Consistent adapter snapshot and readback

Run 49151575892 passed its existing 12 transaction and five pooled tests, but compilation of the new lifecycle fixture failed: the numeric constant CHARGE shadowed the imported String database field name. This commit renames the fixture numeric constant EXPECTED_CHARGE and uses the new SQL snapshot API in its reopen assertions. No lifecycle test success is inferred from the failed build.

The optional adapter readFuelCheckpoint entry point now returns an immutable exact-parent reserved-metadata/inventory snapshot from one serializable SQL transaction and pooled lease. A missing parent, incorrect item/chunk, incomplete tracking metadata, or inexact reserved key alias fails closed. Unprovisioned observations are distinct from tracked states; a missing checkpoint does not prove that an existing machine is idle. No item deserialization or DML occurs during a read. The shared connection contract preserves serializable isolation, exact retry, rollback, and failed-lease retirement. The coordinator must still hold the exact live owner and all writer fences across snapshot, transaction and readback; reading matching storage does not grant permission to resume. Existing unsupported adapter implementations refuse both read and commit. New pool checks verify pre-/post-commit snapshots and detached bytes on all three databases, rejection of mismatched parents, incomplete tracking metadata and case-alias reserved keys, with the same actual SQLite adapter tests. The focused run requires 12 transaction, 6 pooled, 2 adapter, 4 lifecycle and 5 checkpoint codec tests (29 total). No live controller/ticker/energy activation, no v84 integration changes or official release.

## One-shot native processor load handoff

Focused run 49152675071 passed all 29 cases (12 transaction, 6 pool/snapshot, 2 adapter, 4 semantic lifecycle, 5 codec), no failures/errors/skips; retained report 16692631965. This successor adds `FuelCheckpointHandoff` for an independently qualified ordinary AGenerator load. The production factory verifies the actual registered generator and slot layout, and checks owning-region, physical material, cache owner, world UUID/coordinates and loaded exact menu identity before mutation. It compares all reserved raw SQL fields against the decoded live cache using the configured encoding, checks the complete loaded persistent inventory semantically against the native bytes, reconstructs exact progress and pending result using the independently selected native recipe, and rechecks the external fence and owner before calling the existing native MachineProcessor.startOperation (putIfAbsent). A single ticket is consumed once; it cannot recreate a completed operation on a repeated callback. Existing operations are never replaced. No output insertion, fuel debit, energy credit, database write or ticker change occurs here. Opaque historical changed or compared slots fail closed.

This is an internal processor admission component, NOT the controller's ownership fence. The eventual controller must create exactly one ticket per authorized load, prove quiescence, exclude all older writes/transfers/energy ticks and retirement, hold that reservation through acknowledgement, and retain a recovery hold on rejection or exception. Calling it with an invented fence or creating multiple tickets for a stale load is not supported. The current production branch has no runtime call site. Six new MockBukkit/real MachineProcessor tests check exact partial and finished-blocked activation, duplicate callback after end, missing fence/owner/menu, changed revision/charge/inventory, occupied processor, idle receipt, coordinate change and final fence recheck. Fresh 35-test targeted CI is required. No live suspension, native server restart or aggregate energy conservation claim. #747, #746 and UltimateGenerators production source remain unchanged.

## Reviewed v84 base alignment

The owner resumed UltimateGenerators and explicitly requires eventual inclusion of its qualified stable raw JAR in the official Legacy addon ZIP. The previous handoff-focused run [49154256805](https://github.com/wickidcow/Slimefun-Legacy/actions/runs/49154256805) passed 35/35 (12 transactions, six pool/snapshot, two adapter, four semantics, five codec, six handoff), no failures/errors/skips, artifact 16693470749. This merge aligns the isolated fuel work at 6c827ad11f4ab67d8f21f205846fcc116f8b75a3 with exact v84 draft head d292651344294a522132d04d666e18ca5acb7d5d, not the published release or any future v84 source. Of 19 fuel-changed paths, 17 carry exact fuel blobs without overlap; the two shared adapters are merged additively, retaining v84 literal record selection, inventory-parent reads and relocation behavior. No existing v84 lifecycle implementation is replaced. This branch remains outside #747; only the branch-specific focused workflow should run. No release assets or production addon distribution changes. Review a later official v84 revision or successor before final qualification.

Controller audit of that exact v84 source: isCurrentBlockData is explicitly a lock-free admission check, not a retirement reservation; inventoryMutationBlocked currently denotes incomplete inventory recovery, not fuel quiescence. saveBlockInventoryAsync stages outside its per-owner lock and executes through a per-location chain; a delayed custom-data task may retain a stale snapshot, and a completed queue-wide receipt is not exact transaction acknowledgement. Therefore neither a matching location nor a queue-wide barrier can authorize the handoff. The future integration needs a controller-owned admission reservation covering exact block generation, menu/transfer/energy ticks, prior delayed and queued writers, move/remove/unload and shutdown, with an exact transaction receipt plus independent readback and owner-side publication. Use the existing FIFO reservation/retirement semantics, not a global monitor or blocking database wait on a region thread. Never treat the BooleanSupplier in the handoff as a lock or turn a failed restore into idle. Existing 35-test proof is for the pre-alignment branch; fresh focused CI required. No live fuel lifecycle activation yet.

Bundle gate: preserve old immutable releases and the current v84 exclusion until stable UltimateGenerators publication. After actual native restart and energy conservation, qualified platform scope and remaining release gates, verify the exact published raw addon SHA, then coordinate canonical source matrix, official asset lock, support routing, inventory/count and notes together in the next eligible official Legacy bundle. Verify public download; do not add a development jar or change #747 prematurely. Track #714 and addon PR #1.

## Consolidated rate and registration qualification proposal (December 13)

The detached successor combines the previously reviewed v2 rate-bound checkpoint and exact registered ordinary recipe proposals. The rate comes independently from the generator, is covered by the envelope digest, and must match during detached planning and handoff. An active v1 envelope without a rate remains readable through the legacy inspection codec but cannot authorize planner restoration. The handoff rechecks the actual external reservation and owner after the final menu readback before processor admission. This does not create that reservation or make independent callback checks atomic.

The branch-only workflow now requires 41 tests: 12 transaction, 6 pool, 2 adapter, 4 semantic lifecycle, 6 codec, 8 handoff and 3 registration cases. The new method names are required in the retained reports, not merely a count. These tests and formatting have not yet qualified this successor. The previous 35/35 receipt applies to the parent only. No branch movement, broad CI or live runtime activation is authorized by this proposal. Live rate stability, independent network accounting, exact owner/retirement/writer fence and native restart remain required.

## Exact acknowledged suspension (December 13)

The aligned branch 566a9dbe79c40ea8c7b1afb3cdd3dd90d713a512 passed all 35 focused tests (run 49155071098; artifact 16693204012). The previously detached consolidated rate/registration proposal 967deca8520e8c01d6ea4969014b7fd6f4cf335e is the parent of this single qualification batch, not separately replayed. Its 41 cases still require actual execution. This successor additionally provides a distinct suspension operation on the checkpoint handoff and native processor: an operation with a confirmed checkpoint is detached by exact reference identity without the normal cancellation or completion callbacks. A partial or finished-but-blocked burn is not canceled, credited, completed or re-created. The suspension ticket compares the saved rated operation, live progress, recipe, menu, metadata and externally held owner fence, then removes only the captured processor instance. A stale acknowledgement cannot detach a replacement, even when the operation compares equal. Each ticket is single-use across restoration and suspension. Existing endOperation remains unchanged. This is an internal lifecycle boundary, not a new ticking mechanism or authorization to unload a live owner.

Seven new regression tests exercise the actual native processor and handoff with MockBukkit and fixtures, including partial/finished-blocked suspension and restoration, stale equivalent replacement, exact durable progress and charge disagreement, final fence invalidation, silent detachment without invoking operation hooks, and the unchanged legacy cancellation callback. The branch-only focused workflow must execute 48 total cases (12 SQL, 6 pooled, 2 adapter, 4 semantic, 6 codec, 12 handoff, 3 registered recipe, 3 processor detach). No broad core/full-stack/addon build is requested. This still requires actual controller reservation and writer/tick/transfer quiescence, owner-side exact commit/readback, unload/shutdown integration and network payment. Rate-bound planning is for independently qualified fixed-rate ordinary generators; variable bonus production, thermal reactors and unqualified addon overrides are not admitted by these tests. No live caller or release publication. #747 remains independent. Keep #714's exact stable published addon admission as the completion requirement.

## Tracked fuel load admission and recovery hold (December 13)

The exact consolidated suspension/rate/registration branch 63460a7a7efa4d95bc4680e7bfd4bd1a83379dff passed all 48 tests in run 49173003509, report artifact 16700188524, zero failures/errors/skips. This successor introduces the first actual ordinary controller-load safeguard: a stored native-fuel-* field (including unknown future fields, case/whitespace aliases and incomplete or idle tracking) refuses ordinary hydration before inventory decoding, metadata cache publication, menu construction, ticker registration, or universal conversion. The existing exact load-attempt recovery guard stays installed; normal inventory saves and guarded destructive operations reject while that known owner is held. A regular legacy energy-charge without tracking and unrelated addon metadata continue through the old load path. The transactional SQL reader/committer also refuses unknown reserved tracking fields rather than treating them as absent. There is no automatic provisioning, metadata erasure, repair command or silent idle fallback. The hold applies to tracked records encountered on ordinary load; it is not proof of a comprehensive offline-world census, full controller fence, or prevention of every external mutation.

The new targeted suite requires 52 cases (previous 48, one unknown-key JDBC test and three actual MockBukkit controller fixture tests with SQLite-backed reads and intercepted writes). Five tracked-state variants are retried after closing and reopening the disposable database, checking unchanged bytes, no inventory read, no cached menu/ticker, guarded save/remove/create, and retained recovery report. Untracked charge and addon metadata serve as the normal-load control; a direct ordinary-to-universal migration preflight must refuse tracked data. These are protective load tests, not native Minecraft restoration. The recovery hold remains mandatory until a real owner-qualified restore path can consume an independently validated state under the writer/tick/transfer/retirement fence. The new code is only on the post-v84 branch; no source or pin change to #747, no production addon or release. All qualification and #714 exact stable bundle admission remain required.

## Shared controller write custody — newer v84 alignment (December 13)

Exact previous branch f1fb4f218b5426f04a75d847c6d3f240055ab9fb passed all 52 focused cases, run 49173805742, artifact 16701570564. The main v84 integration independently advanced to 96387227ab39b2c2ea86f9424041d9f6043ea742. The isolated alignment commit 5d0c96dac34df9476794896a1ba2a711c6ff1fab starts from that exact newer tree and overlays 25 reviewed fuel paths, with 22 unchanged fuel blobs and three additive overlaps. Existing verified relocation, parent receipt, literal selection and external DB checks remain intact. This is not qualification of the unpublished v84 source or a change to #747.

The new ADataController single-endpoint fuel write fence shares existing relocation admission, refusing intersecting queued, aborting and unknown-scope writers while allowing independent locations. A fenced immutable plan uses the existing exact uncompacted parent queue. The same adapter commits and independently reads the exact reserved metadata and full inventory before a defensive typed confirmation settles after custody bookkeeping. The fence stays held until explicit owner-side release. A settled ambiguous execution can retry only the identical plan object against the original adapter, once its queue retired. No new revision, forged/canceled observation, foreign token, overlapping relocation, or adapter substitution may resolve uncertainty. Synchronous submission failure without an exact retained receipt retains uncertainty and refuses a live retry. Four added actual ADataController fixture tests cover admission, readback, spoofed future, mismatch and exact retry, adapter substitution, stale/foreign token and existing writers. All 16 pre-existing relocation/execution cases are included, with the prior 52 fuel cases, for 72 focused tests. No whole-addon/full-stack workflow.

This is the database-controller queue boundary, not an entire machine ownership reservation. A future live caller still must exclude delayed writers and inventory chain staging, live ticks, transfers, menus, relocation, break/unload and retirement, and publish the confirmed state on the actual owner thread. The ordinary tracked-load hold remains. No live automatic restoration, independent native network settlement or server restart proof yet. Preserve #714 as the stable published exact JAR plus verified official ZIP completion gate. No changes to #747, current public releases, or production addon bytes.

## Single-generator checkpoint admission during ordinary writes

Single-generator saves now use the same preparation checks as network settlements.
An in-progress inventory capture, metadata mutation or retirement callback blocks
a save for that owner. A held checkpoint also blocks those callbacks, including
overlapping chunk or world removal. Ordinary relocation keeps its existing
two-location rules.

The block controller checks delayed metadata, unsettled inventory saves, recovery
holds and pending migration at admission, submission and worker execution. A
worker that observes new pending work refuses the SQL call. The checkpoint
retains custody until its original plan succeeds with verified readback.
Unrelated locations remain eligible when the affected scope is known.

These checks protect the database handoff. A live coordinator must still own the
generator, exclude ticks and transfers, settle energy and publish restored state
before the machine resumes. No active save or automatic restore is enabled here.

## Controlled restore from a consistent database snapshot

A worker can call readFuelRestore with the expected raw reserved metadata from
an independently identified owner. The single-location reservation covers the
adapter read, scheduling gap and one owner-thread callback. Missing, untracked
or changed state cannot produce a usable ticket. If scheduling fails or the
owner task is cancelled, the coordinator must close the ticket.

BlockDataController.restoreLoadedFuel consumes the ticket for the same controller,
location, chunk and item. It requires a separate live reservation and a current
cache owner before delegating to FuelCheckpointHandoff. The callback runs outside
the submission lock. The reservation guard is valid only on its consuming thread.
Returning or throwing releases the database reservation. A rejected or interrupted
restore must keep the machine offline.

This path requires an already qualified, loaded owner. No automatic hydration
of tracked rows, menu publication, energy settlement or ticker resumption is
enabled. The ordinary recovery hold remains in place. The coordinator must prevent
a second independent read from replaying a previously consumed operation.

## Staging an inventory that ordinary loading has refused

A tracked ordinary load stays offline. For a complete reserved record the failed
attempt retains a weak reference to its owner and the expected raw fuel fields.
Incomplete or ambiguous records stay in ordinary recovery. Only the matching
read request can share the exact hold. The controller still blocks checkpoint
writes, network settlements, saves and removals. An ordinary retry replaces
the attempt and invalidates any older pending request.

On a database worker, readHeldFuel verifies the exact owner before and after the
consistent adapter read. The caller must close an abandoned request. On the
owning region, HeldFuelRestore.stage checks the current chunk, machine identity,
generation, registered recipe supplied by the caller and checkpoint progress.
It decodes the entire detached inventory before invoking the staging callback.
The callback gets a short-lived check for current ownership. It must never use
a staging result as permission to publish, pay energy or deliver an output.

The focused fixture reopens a SQLite database and uses the production adapter
with synthetic Dragon Breath and Lava recipes. These tests cover detached
partial progress and finished results with blocked output. They do not boot
a server. The ordinary owner stays unloaded, without a menu or ticker, even
on success. Durable single admission, controlled menu initialization and live
energy settlement are still required before activating recovery.

## Durable admission for one saved burn

The isolated claim transaction reserves an active operation with a new revision.
It stores the prior revision in native-fuel-restore-claim and leaves the raw
inventory, charge, operation identity and checkpoint intact. The planner checks
the current recipe and native inventory before proposing this change. An idle
generator has no operation to claim.

Only the original controller fence and a freshly committed, independently
verified receipt can supply one storage admission. A second contender sees a
different revision. An exact retry can report ALREADY_COMMITTED but cannot
authorize a callback. A marker found after a restart keeps the owner offline
for reconciliation. Never delete the marker by hand or infer unpaid ticks from
a missing acknowledgement.

The original winner can bind its next qualified progress or completion plan
to the exact claimed state. Settlement clears the marker together with that
transaction. Ordinary writes cannot forge or remove a marker through the
checkpoint constructor. Acquiring a claim cannot itself transfer energy.

These storage operations remain isolated from automatic hydration. A live
coordinator still needs to move directly from the unpublished load reservation
to the write fence, confirm the owner's menu and processor, and reconcile
abandoned claims. This change introduces no live writes or background ticks.

## Transferring one held read to a durable claim

HeldFuelRestore.claim validates the owner region, the caller's live reservation,
the selected recipe and the complete inventory. It submits the exact snapshot
through the original database fence. Only that plan can share that specific
unpublished load attempt. The SQL worker checks the cached block identity
without resolving a Bukkit location. An ordinary retry or a replacement at the
same position invalidates the request.

Wait asynchronously for confirmation, then schedule HeldFuelRestore.admit on
the owner region. A copied future cannot grant admission. The controller
requires the original fresh receipt and rechecks the live reservation before
delivering the operation and inventory to one synchronous callback. The block
stays protected and unpublished. The callback guard expires on return.

Close the request if owner scheduling fails or is cancelled. An already queued
transaction may still commit, but closing disarms delivery and keeps the
database reservation until execution settles. A verified pre-SQL refusal can
release the reservation. An uncertain SQL outcome retains it. Reconcile only
the same claim using the original adapter, then close the request. Reconciliation
cannot activate an operation. A durable marker with no active owner stays offline.

The focused tests use the SQLite adapter, a single writer, MockBukkit and an
isolated native MachineProcessor. They exercise the transfer, cancellation,
stale loads, replacement, executor refusal and lost acknowledgement. No normal
gameplay path submits these claims yet. Live menu readiness, addon registration,
energy accounting and native server restart validation remain separate.

## Native tick admission for guarded addons

AGenerator.permitsNativeFuelTick is an optional read-only predicate. The default
permits ordinary ticks. An addon can check owner identity and idle capacity
without replacing the native generation method. A refusal returns zero before
menu access, progress or byproduct handling. Addons must permit completion of
an existing operation when only idle capacity is insufficient.

The fixed-rate handoff still rejects classes overriding energy generation or
its long bridges, processor access or the nominal rate. The presence of the
predicate does not grant storage ownership or enable live restoration.

## Preparing a claimed generator menu

A held owner can now use claimNative with the current generator, an independently
selected recipe and the live owner reservation. The preflight checks the
original preset, slot layout, every occupied row and the fixed production path.
It refuses custom instance callbacks, occupied processors and stale or replaced
registrations. The SQL worker still handles only storage data.

Only the matching admitNative callback can receive this claim. On the owner
region it verifies the generator again, restores the complete saved inventory
into a detached locked menu and checks the physical contents. The stock
generator preset has no per-instance work. Its layout and click handlers are
copied synchronously without queueing a callback against an unloaded owner.
Ordinary menu construction retains its existing initialization path.

The callback cannot publish the owner through this interface. The caller must
keep the machine quiescent. A stale admission leaves the durable marker for
reconciliation. Publication, processor installation and durable energy
settlement still need coordination before ordinary gameplay can resume a burn.

The isolated SQLite fixture uses a mock generator registration, real menu and
machine processor, 45-slot and 54-slot layouts, and both partial and blocked
finished burns. The separate Paper guard diagnostic on the preceding core
revision tested dispatch and ordinary gameplay only.

## Recovering an enrolled generator with no available network

NativeFuelRecovery.restoreAndSuspend is the controlled owner-region path for
a tracked generator when normal network settlement cannot yet begin. Supply
independent generation, revision, operation and charge evidence plus the current
registered recipe. The initial worker acquires an existing recovery hold or
takes a lazy, unloaded owner through the same metadata and reserved-row checks.
An untracked or already published owner is never eligible.

A fresh claim allows one owner task to prepare a locked native menu, install
the exact saved operation in the registered processor, verify its identity and
progress and immediately detach that same instance. The controller keeps the
original write fence across a second, verified transaction. The new suspended
revision preserves the exact encoded checkpoint, charge and inventory bytes.
The old revision no longer grants admission. Keep the returned revision with
the independent ownership evidence. A lost reply can reconcile the identical
SQL plan but cannot authorize a second installation or report a fresh success.

Neither transaction runs on a game thread. The caller receives a defensive
future. Dropped owner tasks expire before they can run late, while submitted
writes keep custody until they settle. On any ambiguous failure keep the
owner offline. This path never enables a ticker or pays energy. It does not
automatically enroll ordinary active burns or rejoin a live network.

## Cache reads during recovery

An energy, cargo or menu lookup can request a background load when it finds
an unloaded ordinary block. Duplicate requests now share one queued read per
cached owner. The worker checks the owner and recovery hold again under the
normal block data lock. A late cache miss cannot supersede a claim already
being processed. A tracked record stays offline and its menu stays hidden.

A failed inventory read also leaves that generation protected. Repair the
underlying cause before using the controller's explicit load path to retry.
The cache never loops on a corrupt row. A rejected task can be submitted again.
A replacement at the same coordinates has its own identity and must pass the
normal ownership and inventory checks.

The [controlled Paper restart](https://github.com/wickidcow/SF_UltimateGen/actions/runs/49445610920)
on core `5436810d` exercised the suspension path before the cache change.
Four explicitly enrolled fixtures each retained 73 J, their exact slots and
fuel progress through suspension and two further boots on each server.
Network tickers were paused. Ordinary enrollment and live energy settlement
remain separate release requirements.

The [follow-up on core da80d187](https://github.com/wickidcow/SF_UltimateGen/actions/runs/49447031931)
ran 4,096 energy and menu lookups, attempted 24 charge mutations and retried
four old revisions per server. The held owners stayed private, the four old
revisions were rejected and all three Paper lanes retained their exact stored
balances, slot bytes and progress. The first checkpoint was still test-seeded.

## Fixed-rate receiver deposits after a restore claim

FuelCheckpointPlanner.settleClaimedProduction prepares a single transaction
for a recovered ordinary generator and prequalified receivers in its world.
The caller supplies the observed operation, an independent count of paid ticks,
measured output and exact receiver credits. The planner checks the saved rate,
recipe and progress and requires all observed joules to fit the receivers.
The source keeps its existing buffer. A successful transaction records the
new progress, clears the claim and credits the receivers together, leaving
any finished byproduct pending until a separate completion can fit it.

The SQLite tests use detached operations, actual item serialization and two
charge accounts. They cover a partial interval, full remaining production,
refused deposits, transaction rollback, reopen, replay and one final item.
These tests do not exercise live EnergyNet payments. Before using a plan,
the network coordinator must retain all owner reservations through readback,
guard capacity and registration, and reconcile an uncertain result using the
same immutable plan. Do not reissue a payment with a new revision or derive
live energy from the number of elapsed ticks alone.

## Transferring a claimed operation to a receiver transaction

HeldFuelRestore.settleNative connects the fixed-rate planner to the actual
controller queue. The source must already hold a fresh verified claim.
The caller supplies prequalified receivers and a synchronous observation
of the restored operation. Each ordinary receiver must be loaded into the
chunk cache but still have no hydrated data or menu. The caller must own
every region, reserve all live participants and establish the current
recipe, demand and receiver capacities before invoking this internal path.

The payment reserves all storage endpoints before releasing the original
generator reservation. Explicit loads and cache requests cannot expose the
old balances while the group is held. The worker checks the precise owner
handles, storage adapter and expected SQL rows before writing. A confirmed
transaction advances the source revision and keeps it offline. The receiver
cache can then hydrate normally. A completed operation still owes its item.

A failed write followed by an exact before-state leaves the durable claim
in place and releases receiver custody. A lost reply followed by the exact
after-state reports ALREADY_COMMITTED. Never issue a second deposit on this
result. Mixed or unreadable state retains custody of the entire group for
reconciliation. Cancellation of the caller's future cannot unlock it.

The focused tests use real SQLite and a controlled production observation.
They exercise the storage handoff only. Ordinary gameplay still needs the
live EnergyNet demand and observation path, source enrollment, receiver
provisioning and owner-safe publication. No per-tick SQL writes are enabled.
