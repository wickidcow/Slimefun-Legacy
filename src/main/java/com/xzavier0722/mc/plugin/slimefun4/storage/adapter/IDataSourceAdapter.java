package com.xzavier0722.mc.plugin.slimefun4.storage.adapter;

import com.xzavier0722.mc.plugin.slimefun4.storage.common.BackpackInventoryBatch;
import com.xzavier0722.mc.plugin.slimefun4.storage.common.BlockStorageMigration;
import com.xzavier0722.mc.plugin.slimefun4.storage.common.DataType;
import com.xzavier0722.mc.plugin.slimefun4.storage.common.FuelCheckpointBatch;
import com.xzavier0722.mc.plugin.slimefun4.storage.common.NetworkSettlementBatch;
import com.xzavier0722.mc.plugin.slimefun4.storage.common.RecordKey;
import com.xzavier0722.mc.plugin.slimefun4.storage.common.RecordSet;
import java.util.List;

public interface IDataSourceAdapter<T> {
    /** Current database schema version. Increment this when persistent storage changes. */
    int DATABASE_VERSION = 3;

    void prepare(T config);

    void initStorage(DataType type);

    void shutdown();

    void setData(RecordKey key, RecordSet item);

    default List<RecordSet> getData(RecordKey key) {
        return getData(key, false);
    }

    List<RecordSet> getData(RecordKey key, boolean distinct);

    void deleteData(RecordKey key);

    /**
     * Validates record selection before a controller changes any cached owner state.
     * Legacy adapters can keep using the historical conditions API; new literal
     * criteria are refused until the adapter explicitly supports their semantics.
     */
    default void validateRecordKey(RecordKey key) {
        if (key.hasLiteralConditions()) {
            throw new UnsupportedOperationException("This storage adapter does not support literal record selection");
        }
        key.getConditions();
    }

    /**
     * Commits every changed slot of one backpack together, returning only after commit.
     * Existing external adapters remain linkable but must explicitly implement this contract.
     * A fallback to separate setData/deleteData calls would recreate item loss and duplication.
     */
    default void saveBackpackInventory(BackpackInventoryBatch batch) {
        throw new UnsupportedOperationException("This storage adapter does not support atomic backpack saves");
    }

    /**
     * Atomically persists a preflighted universal destination and removes its exact source.
     * Existing third-party adapters remain binary-compatible and refuse this optional operation
     * unless they explicitly implement its transactional contract. No best-effort fallback is safe.
     */
    default void migrateBlockToUniversal(BlockStorageMigration migration) {
        throw new UnsupportedOperationException("This storage adapter does not support atomic universal migration");
    }

    /**
     * Commit exactly one already validated and fenced native fuel checkpoint plan.
     * The controller must exclude competing writers and machine/transfer activity,
     * and must acknowledge the exact current owner separately on its owning thread.
     * A thrown exception may mean commit succeeded; retain the same plan for
     * reconciliation. Never fall back to independent metadata/inventory writes.
     * Existing third-party adapters remain binary-compatible and opt out by default.
     */
    default FuelCheckpointBatch.CommitResult commitFuelCheckpoint(FuelCheckpointBatch batch) {
        throw new UnsupportedOperationException("This storage adapter does not support atomic fuel checkpoints");
    }

    /**
     * Optional atomic multi-owner fuel/energy commit. This is a SQL-only backend
     * capability: the caller must already own every generator, account, menu,
     * ticker, and pending write across the full transaction and final readback.
     * Existing adapters must fail closed instead of writing charges individually.
     */
    default NetworkSettlementBatch.CommitResult commitNetworkSettlement(NetworkSettlementBatch batch) {
        throw new UnsupportedOperationException("This storage adapter does not support atomic network settlement");
    }

    /**
     * Independently inspect the complete, consistent settlement snapshot.
     * BEFORE is not permission to retry a different plan. AFTER does not
     * replace the caller's game-thread owner/processor/ticker validation.
     * Unsupported third-party adapters refuse rather than read each block
     * independently and permit an inconsistent snapshot.
     */
    default NetworkSettlementBatch.StoredState inspectNetworkSettlement(NetworkSettlementBatch batch) {
        throw new UnsupportedOperationException("This storage adapter does not support atomic network readback");
    }

    /**
     * Read an exact parent's reserved metadata and complete persisted inventory together.
     * This snapshot is not a live-owner fence; it may become stale after return.
     * Old implementations must refuse rather than combine independent reads.
     */
    default FuelCheckpointBatch.State readFuelCheckpoint(String location, String chunk, String slimefunId) {
        throw new UnsupportedOperationException("This storage adapter does not support consistent fuel checkpoint reads");
    }

    void patch();
}
