package com.xzavier0722.mc.plugin.slimefun4.storage.adapter;

import com.xzavier0722.mc.plugin.slimefun4.storage.common.OrdinaryRelocationIntent;
import java.util.UUID;

/**
 * Optional exact-snapshot storage contract for ordinary relocation.
 * Controller callers must fence both endpoints and settle prior writes before
 * invoking these methods off the owner tick. No best-effort adapter fallback.
 */
public interface OrdinaryRelocationStore {

    enum Observation {
        SOURCE_MATCHES,
        TARGET_MATCHES,
        CONFLICT
    }

    /** Captures the exact persisted source only when the destination is empty. */
    OrdinaryRelocationIntent captureRelocation(
            UUID operationId, String source, String target, String sourceChunk, String targetChunk, String slimefunId);

    /** Executes the staged transaction; an exception can indicate an ambiguous commit. */
    void relocateOrdinaryBlock(OrdinaryRelocationIntent intent);

    /**
     * Observes both endpoints in one consistent read transaction. Never replays
     * a relocation, releases a hold, or proves the identity of a live world generation.
     */
    Observation inspectRelocation(OrdinaryRelocationIntent intent);
}
