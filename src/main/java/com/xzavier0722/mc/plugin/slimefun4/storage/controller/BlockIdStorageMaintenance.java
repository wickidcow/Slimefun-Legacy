package com.xzavier0722.mc.plugin.slimefun4.storage.controller;

import com.xzavier0722.mc.plugin.slimefun4.storage.adapter.BlockIdentityStore;
import com.xzavier0722.mc.plugin.slimefun4.storage.common.DataScope;
import com.xzavier0722.mc.plugin.slimefun4.storage.common.FieldKey;
import com.xzavier0722.mc.plugin.slimefun4.storage.common.RecordKey;
import com.xzavier0722.mc.plugin.slimefun4.storage.common.RecordSet;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import javax.annotation.Nonnull;
import javax.annotation.Nullable;
import org.bukkit.util.NumberConversions;

/**
 * Narrow administrative access to persisted Slimefun identities.
 *
 * <p>This helper deliberately lives beside {@link ADataController} so it can use the controller's protected
 * read/write maintenance gates without widening the normal storage API. It never resolves Bukkit locations or
 * loads chunks. Loaded records are not rewritten because cached data containers keep their Slimefun id immutable
 * for their lifetime.</p>
 */
public final class BlockIdStorageMaintenance {

    public static final String BLOCK_SCOPE = DataScope.BLOCK_RECORD.name();
    public static final String UNIVERSAL_SCOPE = DataScope.UNIVERSAL_RECORD.name();

    private final BlockDataController controller;

    public BlockIdStorageMaintenance(@Nonnull BlockDataController controller) {
        this.controller = Objects.requireNonNull(controller, "controller");
    }

    /**
     * Takes a storage-level identity snapshot while controller reads and writes are idle.
     *
     * @return a snapshot, or an unavailable result when the controller is busy
     */
    public @Nonnull SnapshotResult snapshot() {
        AtomicReference<List<PersistedBlockIdentity>> snapshot = new AtomicReference<>();
        AtomicBoolean readGateAcquired = new AtomicBoolean();

        boolean writeGateAcquired = controller.runIfAllWriteWorkIdle(
                () -> readGateAcquired.set(controller.runIfReadExecutorIdle(() -> snapshot.set(readAllIdentities()))));

        if (!writeGateAcquired || !readGateAcquired.get()) {
            return new SnapshotResult(false, List.of());
        }
        List<PersistedBlockIdentity> identities = snapshot.get();
        return new SnapshotResult(true, identities == null ? List.of() : identities);
    }

    /**
     * Rewrites a fingerprint-authorized batch while all normal controller reads and writes are gated.
     *
     * <p>Every request is rechecked against the current persisted id. Loaded records are skipped rather than
     * mutating an immutable cache identity. Require one verified transaction and check the persisted originals
     * before reporting rollback after an uncertain commit.</p>
     */
    public @Nonnull RewriteSummary rewrite(@Nonnull List<RewriteRequest> requests) {
        Objects.requireNonNull(requests, "requests");
        if (requests.isEmpty()) {
            return new RewriteSummary(false, 0, 0, 0, 0, 0, true);
        }

        AtomicReference<RewriteSummary> result = new AtomicReference<>();
        AtomicBoolean readGateAcquired = new AtomicBoolean();
        boolean writeGateAcquired = controller.runIfAllWriteWorkIdle(() ->
                readGateAcquired.set(controller.runIfReadExecutorIdle(() -> result.set(rewriteWhileGated(requests)))));

        if (!writeGateAcquired || !readGateAcquired.get()) {
            return RewriteSummary.busyResult();
        }
        RewriteSummary summary = result.get();
        return summary == null ? RewriteSummary.busyResult() : summary;
    }

    private List<PersistedBlockIdentity> readAllIdentities() {
        List<PersistedBlockIdentity> result = new ArrayList<>();
        readBlockIdentities(result);
        readUniversalIdentities(result);
        result.sort((left, right) -> {
            int scope = left.storageScope().compareTo(right.storageScope());
            return scope != 0 ? scope : left.recordKey().compareTo(right.recordKey());
        });
        return List.copyOf(result);
    }

    private void readBlockIdentities(List<PersistedBlockIdentity> result) {
        RecordKey key = new RecordKey(DataScope.BLOCK_RECORD);
        key.addField(FieldKey.LOCATION);
        key.addField(FieldKey.CHUNK);
        key.addField(FieldKey.SLIMEFUN_ID);

        Set<String> loadedLocations = loadedLocationKeys();
        Map<String, PersistedBlockIdentity> owners = new HashMap<>();
        for (RecordSet record : controller.getData(key)) {
            String location = stringValue(record, FieldKey.LOCATION);
            if (location == null) continue;

            // Mirror LocationUtils.toLocation and getLocKey without resolving a world. The loader
            // reads only the first coordinate triple and floors doubles, including negative values.
            String[] parts = location.split(";", 3);
            if (parts.length < 2 || parts[0].isBlank()) continue;
            String[] coordinates = parts[1].split(":", 4);
            if (coordinates.length < 3) continue;

            int x;
            int y;
            int z;
            try {
                x = NumberConversions.floor(Double.parseDouble(coordinates[0]));
                y = NumberConversions.floor(Double.parseDouble(coordinates[1]));
                z = NumberConversions.floor(Double.parseDouble(coordinates[2]));
            } catch (NumberFormatException malformed) {
                continue;
            }

            String world = parts[0];
            String canonical = world + ";" + x + ":" + y + ":" + z;
            String owner = canonical.toLowerCase(Locale.ROOT);
            String chunk = stringValue(record, FieldKey.CHUNK);
            String slimefunId = stringValue(record, FieldKey.SLIMEFUN_ID);
            // Never select a winner among spellings, even if the alias lacks a usable ID.
            if (owners.containsKey(owner)
                    || !canonical.equals(location)
                    || !(world + ";" + (x >> 4) + ":" + (z >> 4)).equals(chunk)
                    || slimefunId == null
                    || slimefunId.isBlank()) {
                owners.put(owner, null);
                continue;
            }
            owners.put(
                    owner,
                    new PersistedBlockIdentity(
                            BLOCK_SCOPE, location, chunk, slimefunId, loadedLocations.contains(owner)));
        }
        for (var identity : owners.values()) {
            if (identity != null) result.add(identity);
        }
    }

    private void readUniversalIdentities(List<PersistedBlockIdentity> result) {
        RecordKey key = new RecordKey(DataScope.UNIVERSAL_RECORD);
        key.addField(FieldKey.UNIVERSAL_UUID);
        key.addField(FieldKey.SLIMEFUN_ID);

        // Universal data and inventories use UUID.toString() at runtime. Even malformed spellings
        // accepted by UUID.fromString can compete with a canonical row for that same cache entry.
        Map<UUID, RecordSet> owners = new HashMap<>();
        for (RecordSet record : controller.getData(key)) {
            String uuid = stringValue(record, FieldKey.UNIVERSAL_UUID);
            if (uuid == null || uuid.isBlank()) continue;

            UUID parsedUuid;
            try {
                parsedUuid = UUID.fromString(uuid);
            } catch (IllegalArgumentException malformedKey) {
                continue;
            }

            // A null value marks a collision permanently, including for a third spelling.
            owners.put(parsedUuid, owners.containsKey(parsedUuid) ? null : record);
        }

        owners.forEach((uuid, record) -> {
            if (record == null) return;
            String owner = uuid.toString();
            if (!owner.equals(stringValue(record, FieldKey.UNIVERSAL_UUID))) return;
            String slimefunId = stringValue(record, FieldKey.SLIMEFUN_ID);
            if (slimefunId == null || slimefunId.isBlank()) return;

            result.add(new PersistedBlockIdentity(
                    UNIVERSAL_SCOPE, owner, null, slimefunId, controller.getUniversalDataFromCache(uuid) != null));
        });
    }

    private RewriteSummary rewriteWhileGated(List<RewriteRequest> requests) {
        Map<String, PersistedBlockIdentity> live = new HashMap<>();
        for (PersistedBlockIdentity identity : readAllIdentities()) {
            live.put(identityKey(identity.storageScope(), identity.recordKey()), identity);
        }

        int stale = 0;
        int loaded = 0;
        int missing = 0;
        List<BlockIdentityStore.Change> changes = new ArrayList<>();

        try {
            for (RewriteRequest request : requests) {
                PersistedBlockIdentity current = live.get(identityKey(request.storageScope(), request.recordKey()));
                if (current == null) {
                    missing++;
                    continue;
                }
                if (!current.slimefunId().equals(request.expectedId())) {
                    stale++;
                    continue;
                }
                if (current.loaded()) {
                    loaded++;
                    continue;
                }

                changes.add(new BlockIdentityStore.Change(
                        parseScope(current.storageScope()),
                        current.recordKey(),
                        request.expectedId(),
                        request.replacementId()));
            }
            if (!changes.isEmpty()) controller.rewriteBlockIds(changes);
            return new RewriteSummary(false, changes.size(), stale, loaded, missing, 0, true);
        } catch (RuntimeException | LinkageError failure) {
            return new RewriteSummary(false, 0, stale, loaded, missing, 1, originalsIntact(changes));
        }
    }

    private boolean originalsIntact(List<BlockIdentityStore.Change> changes) {
        try {
            Map<String, String> actual = new HashMap<>();
            for (var row : readAllIdentities()) {
                if (actual.put(identityKey(row.storageScope(), row.recordKey()), row.slimefunId()) != null)
                    return false;
            }
            return changes.stream()
                    .allMatch(change -> change.expectedId()
                            .equals(actual.get(identityKey(change.scope().name(), change.key()))));
        } catch (RuntimeException | LinkageError uncertain) {
            return false;
        }
    }

    private Set<String> loadedLocationKeys() {
        Set<String> loaded = new HashSet<>();
        for (SlimefunChunkData chunkData : controller.getAllLoadedChunkData()) {
            for (SlimefunBlockData blockData : chunkData.getAllBlockData()) {
                loaded.add(blockData.getKey().toLowerCase(Locale.ROOT));
            }
        }
        return loaded;
    }

    private static DataScope parseScope(String storageScope) {
        if (BLOCK_SCOPE.equals(storageScope)) return DataScope.BLOCK_RECORD;
        if (UNIVERSAL_SCOPE.equals(storageScope)) return DataScope.UNIVERSAL_RECORD;
        throw new IllegalArgumentException("Unsupported persisted identity scope: " + storageScope);
    }

    private static String identityKey(String storageScope, String recordKey) {
        return storageScope + '\u0000' + recordKey;
    }

    @Nullable private static String stringValue(RecordSet record, FieldKey key) {
        Object value = record.getValue(key);
        return value == null ? null : String.valueOf(value);
    }

    public record PersistedBlockIdentity(
            String storageScope, String recordKey, @Nullable String chunkKey, String slimefunId, boolean loaded) {
        public PersistedBlockIdentity {
            storageScope = Objects.requireNonNull(storageScope, "storageScope");
            recordKey = Objects.requireNonNull(recordKey, "recordKey");
            slimefunId = Objects.requireNonNull(slimefunId, "slimefunId");
            parseScope(storageScope);
        }

        public PersistedBlockIdentity(
                String locationKey, @Nullable String chunkKey, String slimefunId, boolean loaded) {
            this(BLOCK_SCOPE, locationKey, chunkKey, slimefunId, loaded);
        }

        /** Backwards-compatible name for normal BLOCK_RECORD callers. */
        public String locationKey() {
            return recordKey;
        }
    }

    public record RewriteRequest(String storageScope, String recordKey, String expectedId, String replacementId) {
        public RewriteRequest {
            storageScope = Objects.requireNonNull(storageScope, "storageScope");
            recordKey = Objects.requireNonNull(recordKey, "recordKey");
            expectedId = Objects.requireNonNull(expectedId, "expectedId");
            replacementId = Objects.requireNonNull(replacementId, "replacementId");
            parseScope(storageScope);
        }

        public RewriteRequest(String locationKey, String expectedId, String replacementId) {
            this(BLOCK_SCOPE, locationKey, expectedId, replacementId);
        }

        /** Backwards-compatible name for normal BLOCK_RECORD callers. */
        public String locationKey() {
            return recordKey;
        }
    }

    public record SnapshotResult(boolean available, List<PersistedBlockIdentity> identities) {
        public SnapshotResult {
            identities = List.copyOf(identities);
        }
    }

    public record RewriteSummary(
            boolean busy, int rewritten, int stale, int loaded, int missing, int failures, boolean rollbackComplete) {
        static RewriteSummary busyResult() {
            return new RewriteSummary(true, 0, 0, 0, 0, 0, true);
        }
    }
}
