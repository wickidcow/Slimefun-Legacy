# Ordinary block relocation operation

**Design proposal.** The legacy synchronous move now preserves the ordinary source on a synchronous refusal to queue the parent write. An accepted write still has no commit receipt. The operation proposed here would also coordinate physical movement, persistence and recovery.

## Compatibility boundary

Keep the existing void descriptors for BlockDataController.move, its deprecated setBlockDataLocation alias, and StorageCacheUtils.move. Their callers can inspect destination cache ownership immediately after return, and external callers may already have changed physical blocks. The controller cannot transparently insert an asynchronous authoritative read and commit while preserving that observable return boundary.

Do not block an owner thread waiting for SQL, return early with silently deferred publication, disable established ordinary moves, or treat earlier enqueue as a successful commit. A safe operation requires explicit caller adoption **before its first physical mutation**. The existing Android movement uses the separate universal path and does not qualify an ordinary caller migration. [Controller][controller]

## Proposed additive API

    OrdinaryRelocation beginOrdinaryRelocation(
        SlimefunBlockData source,
        Location destination,
        OwnerRelocationAction worldAction);

    interface OrdinaryRelocation {
        UUID operationId();
        RelocationState state();
        CompletableFuture<RelocationResult> completion();
    }

These names describe a proposed API, not an implemented interface. The handle exposes defensive observations; caller cancellation or completion of an observed future does not cancel execution or release reservations. The controller invokes the supplied world action in its qualified owner context after confirmed persistence. Final success means the documented world/cache/menu/ticker publication has completed.

Capture immutable endpoint keys, coordinates and world identity immediately; Bukkit Location is mutable. Initially support loaded endpoints that can be handled by one qualified owner context. Refuse unsupported cross-region work during admission. One Folia region task does not authorize access to both endpoints.

## Required protocol

1. **Reserve exact owners.** Pin the source container and chunk generation, plus the target slot/absence generation. Acquire both reservations atomically in a short ordered section. Hold no Java monitor, writer lock or connection across asynchronous waits.

2. **Quiesce mutations and settle predecessors.** Admission must cover first metadata/inventory mutation, create/remove, delayed work, inventory-stage registration, loaders, actual callback delivery, bulk operations and eviction. Allow previously admitted work to finish registering its children through an explicit permit or lease. Unknown-scope generic writes intersect both endpoints; if their transitive work cannot be bounded, refuse as busy before world mutation.

   getCurrentWriteCompletion is a snapshot, not a continuing barrier. A delayed task returning successfully may mean only that its write was queued. Wait for both endpoints' actual predecessors and inventory save chains, and retain uncertain-baseline holds. [Write controller][write-controller]

3. **Prove source readiness and target absence.** Require successful hydration of this exact source generation, completed menu activation, and no recovery, retirement, pending-removal or active callback hold. The loaded flag alone does not establish that result.

   After predecessors settle, and while reservations continue, query BLOCK_RECORD with a literal exact LOCATION selector. Include preserved parents for unavailable item IDs. Cache miss, chunk loaded state, unsupported selectors and failed reads cannot become target absence. Verify the persisted source identity as well. [Controller][controller]

4. **Execute one qualified parent operation.** Use the exact-entry execution receipt and an operation-owned parent record. Preserve update-existing-parent semantics, one affected row and cascading child ownership; never fall back to INSERT/upsert.

   The present SQL relocation path explicitly refuses literal relocation keys. A stronger transaction needs a separately qualified optional adapter operation, default-refused by external adapters until implemented. Merely changing the current selector to addExactCondition is insufficient. [SQL adapter][sql]

5. **Publish on the owner.** Record committed-but-unpublished state before scheduling. At actual owner-task entry, claim only the matching operation and endpoint generations. Execute the caller's world action and the specified cache/menu/ticker handoff through that protocol. Preserve inventory bytes, dirty state and persistence baselines, and retire the old generation. Run arbitrary callbacks outside Java monitors.

6. **Retain incomplete outcomes.** A failed world action or initializer may have partial effects. Report reconciliation-required with the operation ID and retain endpoint ownership; do not report clean rejection, unconditionally restore the old cache, or issue an inverse SQL update.

## Exact execution outcomes

| Observation | Meaning | Operation action |
|---|---|---|
| Validation refuses before parent submission | Parent not submitted | Preserve world/cache owners; release only this operation's reservations |
| Receipt reports NOT_EXECUTED | Exact parent retired before claim | Preserve owners and release its reservation |
| Receipt reports RETURNED | That body returned normally | Apply the qualified adapter's success contract, then begin owner publication |
| Receipt reports FAILED after claim, including CancellationException | Parent outcome may be uncertain | Retain reservations and recovery state |
| Database confirmed, owner publication refused/cancelled/failed | Committed, publication incomplete | Retain commit fact and reconcile |
| Observer cancelled or timed out | Observation ended | Do not infer rollback or cancel execution |

An unrelated aggregate queue failure must not overwrite the exact parent result. The receipt is an execution observation, not an independent atomic-commit guarantee. [Execution receipt][receipt]

## Menu ownership and positive hydration

The legacy move leaves the original ticker registration, pause and circuit state in place until the queue accepts the parent write. It then removes the source registration if the source slot remains empty in the same chunk owner. It enables the target only if the moved owner is still current after menu construction. These checks cannot revoke queued callbacks or restore runtime state after a later SQL failure.

BlockMenu construction invokes preset logic. The default location initializer schedules its per-block callback later and catches its failures. Constructor return, a menu reference and isDataLoaded therefore cannot establish successful initialization. Unit-test runSyncAt executes inline, whereas production normally queues the callback. [Menus][menus]

A future readiness receipt must distinguish stored-data installation from activation. Bind initialization to the exact owner and load attempt before callbacks can run. Claim a short logical in-flight lease at callback entry, run addon code outside the state monitor, and settle in finally. Concurrent detach must refuse/retry while the lease is active, rather than block an owner waiting for its own callback. A stale queued initializer must never modify a replacement obtained through a fresh location lookup.

Guard both successful installation and failure cleanup by generation/attempt identity. Old attempts must not change a replacement's snapshot or recovery hold. Recheck ordinary read callbacks at actual delivery; the read executor's completion does not include separately queued callback execution.

## Shutdown and recovery

The scheduler currently quiesces before database shutdown drains writers. A parent can therefore commit after owner publication becomes unavailable. Close operation admission before that boundary and make unresolved operations affect clean-shutdown reporting. Do not synchronously wait for owner continuations from the same shutdown owner. [Scheduler integration][scheduler]

Crash recovery requires a durable operation identity and intent bound to the transaction, with startup reconciliation before either endpoint becomes an active machine. An in-memory reservation alone is insufficient. Recovery must establish exact source, target and operation identity; an identical Slimefun ID does not identify the same machine generation. A read seeing no marker while an earlier transaction may remain in flight is not proof that it cannot commit later.

A bounded first implementation may preserve uncertain holds for explicit repair instead of resolving every case automatically. It must retain enough durable state to prevent unsafe activation after restart.

## Current synchronous behavior

The current batch isolates stale ordinary metadata handles and rejects obsolete loader results and read callbacks. It does not implement the proposed operation. Metadata admission runs before the first cache mutation under the existing container monitor (`C`). Once a current owner has changed its cache, its admitted write retains responsibility for persistence even if a later non-destructive cache eviction removes that owner. The existing retirement guards remain distinct from cache identity: a late cache-current check must not discard an already-admitted write. [Container mutation][container]

The move captures both locations and refuses a busy menu. Locking the menu can close viewers and run addon code. A refusal does not reopen viewers or undo writes those callbacks already queued. After closing the menu the controller flushes delayed metadata again under the source container monitor (`C`). It then takes the inventory-persistence monitor (`P`), rechecks the owner, menu, load state and both inventory save chains, and copies the source into a detached destination. [Ordinary owner][ordinary-owner]

The final destination check, parent submission, source retirement and cache transfer share a short target chunk monitor, acquired after `C` and `P`. A synchronous submission refusal exits before retirement. The source keeps its existing inventory, snapshot and ticker. The caller sees the refusal and can retry after correcting the cause. SQL loader insertions take the same target monitor only for cache publication, so a reader that sees an early commit cannot install a second cold owner during this handoff. An insertion also rejects a retained owner that has already retired. Queries, menu construction and ticker changes occur outside this monitor. [Controller][controller] [Chunk cache][chunk]

On acceptance, the destination becomes visible immediately, even while the writer is busy. There is no wait for SQL. This narrow ordering does not reserve both endpoints against creation, removal, eviction or stale database reads. It cannot prove that a cache miss means the stored target is empty, order writes in independent queues, or recover an accepted write that fails later. The proposed operation above is still required for those guarantees.

Ordinary load recovery holds use an exact attempt map alongside the existing universal/migration holds. Pure cache installation and failure cleanup use `P`; menu code remains outside it. An obsolete attempt cannot remove a successor's attempt hold or install its snapshot. Read callbacks recheck owner identity at actual delivery. List requests capture immutable request membership at submission but deliver a separate mutable result list. Obsolete request-load results clear their loading bookkeeping through the not-found callback. [Controller][controller] [Compatibility helpers][helpers]

Successful ordinary-to-universal conversion has a separate compatibility result: the generic load callback captures the exact converted universal owner and verifies that same cached UUID owner and source location at delivery. It does not resolve a replacement by location. A typed ordinary callback receives not-found after conversion retires its requested ordinary owner. The legacy execute-after-load helper uses the generic route so a successful conversion still executes its callback. These checks establish neither complete menu initialization readiness nor endpoint reservations. [Controller][controller] [Compatibility helpers][helpers]

## Delivery and caller migration

Implement the new operation separately, then migrate each qualified ordinary caller to submit its world action before mutation and observe the final result. A controlled caller fixture can establish ordering; it is not proof of all external scripts or gameplay.

Acceptance requires deterministic predecessor/admission races, persisted occupied targets, queue refusal, claimed failures, post-UPDATE connection errors, duplicate owner delivery, same-ID replacement, shutdown between commit/publication, initializer failures and native restart recovery. Cross-region Folia and broad gameplay remain separate qualifications.

[controller]: ../src/main/java/com/xzavier0722/mc/plugin/slimefun4/storage/controller/BlockDataController.java
[write-controller]: ../src/main/java/com/xzavier0722/mc/plugin/slimefun4/storage/controller/ADataController.java
[sql]: ../src/main/java/com/xzavier0722/mc/plugin/slimefun4/storage/adapter/sqlcommon/SqlCommonAdapter.java
[receipt]: ../src/main/java/com/xzavier0722/mc/plugin/slimefun4/storage/task/BlockRecordWriteReceipt.java
[container]: ../src/main/java/com/xzavier0722/mc/plugin/slimefun4/storage/controller/ASlimefunDataContainer.java
[chunk]: ../src/main/java/com/xzavier0722/mc/plugin/slimefun4/storage/controller/SlimefunChunkData.java
[ordinary-owner]: ../src/main/java/com/xzavier0722/mc/plugin/slimefun4/storage/controller/SlimefunBlockData.java
[helpers]: ../src/main/java/com/xzavier0722/mc/plugin/slimefun4/storage/util/StorageCacheUtils.java
[menus]: ../src/main/java/me/mrCookieSlime/Slimefun/api/inventory/BlockMenuPreset.java
[scheduler]: ../src/main/java/io/github/thebusybiscuit/slimefun4/implementation/Slimefun.java
