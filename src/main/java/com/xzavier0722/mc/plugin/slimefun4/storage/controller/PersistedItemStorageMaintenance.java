package com.xzavier0722.mc.plugin.slimefun4.storage.controller;

import com.xzavier0722.mc.plugin.slimefun4.storage.common.DataScope;
import com.xzavier0722.mc.plugin.slimefun4.storage.common.FieldKey;
import com.xzavier0722.mc.plugin.slimefun4.storage.common.RecordKey;
import com.xzavier0722.mc.plugin.slimefun4.storage.common.RecordSet;
import com.xzavier0722.mc.plugin.slimefun4.storage.util.DataUtils;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import javax.annotation.Nonnull;
import javax.annotation.Nullable;
import org.bukkit.inventory.ItemStack;

/**
 * Narrow administrative access to persisted Slimefun machine inventory items.
 *
 * <p>The maintenance view covers normal block inventories and universal inventories without resolving Bukkit
 * locations or loading chunks. Rows belonging to currently loaded data are excluded from snapshots and protected
 * again during rewrites so direct storage maintenance can never get ahead of an in-memory menu.
 *
 * <p>Snapshots retain the exact stored representation. This matters for migration from older Slimefun databases:
 * legacy inventory values may be ASCII Base64/Bukkit object streams while current values are versioned binary
 * payloads. A rewrite is accepted only when the exact persisted value still matches the value that was scanned.
 */
public final class PersistedItemStorageMaintenance {

    private final BlockDataController controller;

    public PersistedItemStorageMaintenance(@Nonnull BlockDataController controller) {
        this.controller = Objects.requireNonNull(controller, "controller");
    }

    /** Takes a read-only snapshot of inventory rows whose owning data is not currently loaded. */
    public @Nonnull SnapshotResult snapshot() {
        AtomicReference<List<PersistedItemRecord>> snapshot = new AtomicReference<>();
        AtomicBoolean readGateAcquired = new AtomicBoolean();

        boolean writeGateAcquired = controller.runIfAllWriteWorkIdle(() ->
                readGateAcquired.set(controller.runIfReadExecutorIdle(() -> snapshot.set(readAllUnloadedItems()))));

        if (!writeGateAcquired || !readGateAcquired.get()) {
            return new SnapshotResult(false, List.of());
        }
        List<PersistedItemRecord> records = snapshot.get();
        return new SnapshotResult(true, records == null ? List.of() : records);
    }

    /**
     * Captures the owning Slimefun ID in the same gated read as each unloaded
     * inventory row. A missing or ambiguous parent is deliberately represented
     * as unknown, so maintenance callers can defer rather than guess its owner.
     * This does not authorize mutation of addon-private storage.
     */
    public @Nonnull OwnedSnapshotResult snapshotOwned() {
        AtomicReference<OwnedSnapshotResult> snapshot = new AtomicReference<>();
        AtomicBoolean readGateAcquired = new AtomicBoolean();

        boolean writeGateAcquired = controller.runIfAllWriteWorkIdle(() ->
                readGateAcquired.set(controller.runIfReadExecutorIdle(() -> snapshot.set(readOwnedWhileGated()))));

        if (!writeGateAcquired || !readGateAcquired.get() || snapshot.get() == null) {
            return new OwnedSnapshotResult(false, List.of());
        }
        return snapshot.get();
    }

    private OwnedSnapshotResult readOwnedWhileGated() {
        Map<InventoryOwner, String> owners = readInventoryOwnerIds(new InventoryScopes(true, true));
        Set<String> cachedBlocks = new HashSet<>();
        Set<String> coldBlocks = new HashSet<>();
        Set<String> cachedUniversal = new HashSet<>();
        Set<String> coldUniversal = new HashSet<>();
        for (SlimefunChunkData chunk : controller.getAllLoadedChunkData()) {
            for (SlimefunBlockData block : chunk.getAllBlockData()) {
                cachedBlocks.add(block.getKey());
                if (!block.isDataLoaded()) coldBlocks.add(block.getKey());
            }
        }
        for (SlimefunUniversalData data : controller.getAllLoadedUniversalData()) {
            cachedUniversal.add(data.getKey());
            if (!data.isDataLoaded()) coldUniversal.add(data.getKey());
        }

        // Count rows belonging to cold cached owners while reading the same
        // database snapshot. Never hand their values to the rewrite path.
        ColdCachedRows cold = new ColdCachedRows();
        List<PersistedItemRecord> rows = new ArrayList<>();
        readScope(DataScope.BLOCK_INVENTORY, FieldKey.LOCATION, cachedBlocks, rows, coldBlocks, cold);
        readScope(DataScope.UNIVERSAL_INVENTORY, FieldKey.UNIVERSAL_UUID, cachedUniversal, rows, coldUniversal, cold);
        rows.sort((left, right) -> left.identity().compareTo(right.identity()));
        return new OwnedSnapshotResult(
                true,
                rows.stream()
                        .map(row -> new OwnedItemRecord(row, owners.get(InventoryOwner.of(row))))
                        .toList(),
                cold.rows,
                cold.owners.size());
    }

    private static final class ColdCachedRows {
        private long rows;
        private final Set<InventoryOwner> owners = new HashSet<>();
    }

    /**
     * Rewrites a batch of previously snapshotted rows while normal controller reads and writes are gated.
     *
     * <p>The gated batch checks exact values and cached ownership before writing and again before reporting success.
     * Stale, loaded and missing rows are skipped. After a write or verification failure, only uncached rows
     * still holding the attempted value are eligible for restoration. Always check rollbackComplete before retrying.
     */
    public @Nonnull RewriteSummary rewrite(@Nonnull List<RewriteRequest> requests) {
        var batch = List.copyOf(requests);
        Set<String> seen = new HashSet<>();
        for (RewriteRequest request : batch) {
            if (!seen.add(request.expected().identity())) {
                throw new IllegalArgumentException(
                        "Duplicate inventory row: " + request.expected().identity());
            }
        }
        return rewriteGated(batch, seen, null, null);
    }

    /**
     * Owner-bound variant for callers whose safe maintenance policy depends on
     * the registered block/universal type. Recheck the saved parent ID under the
     * same gates as the inventory bytes and loaded-owner test. The existing
     * rewrite API and historical readers remain unchanged.
     *
     * <p>This verifies saved owner IDs, not a block-generation token, a live
     * addon's private cache, or an addon's transfer/quantity invariants.
     */
    public @Nonnull RewriteSummary rewriteOwned(@Nonnull List<OwnedRewriteRequest> requests) {
        return rewriteOwnedWithReceipt(requests).summary();
    }

    /**
     * Returns exact identities only for rows independently read back under
     * the owner and controller gates. A failed/rolled-back batch has no
     * verified identities, including when restoration is uncertain.
     */
    public @Nonnull OwnedRewriteReceipt rewriteOwnedWithReceipt(@Nonnull List<OwnedRewriteRequest> requests) {
        Objects.requireNonNull(requests, "requests");
        Map<String, String> expectedOwners = new HashMap<>();
        List<RewriteRequest> plain = new ArrayList<>();
        for (OwnedRewriteRequest request : requests) {
            OwnedItemRecord expected = request.expected();
            PersistedItemRecord row = expected.record();
            if (expectedOwners.putIfAbsent(row.identity(), expected.ownerSlimefunId()) != null) {
                throw new IllegalArgumentException("Duplicate owner-bound inventory row: " + row.identity());
            }
            plain.add(new RewriteRequest(row, request.replacement()));
        }
        Set<String> verified = new HashSet<>();
        RewriteSummary summary =
                rewriteGated(List.copyOf(plain), expectedOwners.keySet(), Map.copyOf(expectedOwners), verified);
        return new OwnedRewriteReceipt(summary, verified);
    }

    private RewriteSummary rewriteGated(
            List<RewriteRequest> requests,
            Set<String> requested,
            @Nullable Map<String, String> expectedOwners,
            @Nullable Set<String> verifiedIdentities) {
        Objects.requireNonNull(requests, "requests");
        if (requests.isEmpty()) {
            return new RewriteSummary(false, 0, 0, 0, 0, 0, true);
        }

        AtomicReference<RewriteSummary> result = new AtomicReference<>();
        AtomicBoolean readGateAcquired = new AtomicBoolean();
        boolean writeGateAcquired =
                controller.runIfAllWriteWorkIdle(() -> readGateAcquired.set(controller.runIfReadExecutorIdle(
                        () -> result.set(rewriteWhileGated(requests, requested, expectedOwners, verifiedIdentities)))));

        if (!writeGateAcquired || !readGateAcquired.get()) {
            return RewriteSummary.busyResult();
        }
        RewriteSummary summary = result.get();
        return summary == null ? RewriteSummary.busyResult() : summary;
    }

    private List<PersistedItemRecord> readAllUnloadedItems() {
        Set<String> loadedBlocks = loadedBlockKeys();
        Set<String> loadedUniversal = loadedUniversalKeys();
        List<PersistedItemRecord> result = new ArrayList<>();
        readScope(DataScope.BLOCK_INVENTORY, FieldKey.LOCATION, loadedBlocks, result);
        readScope(DataScope.UNIVERSAL_INVENTORY, FieldKey.UNIVERSAL_UUID, loadedUniversal, result);
        result.sort((left, right) -> left.identity().compareTo(right.identity()));
        return List.copyOf(result);
    }

    private void readScope(
            DataScope scope, FieldKey ownerField, Set<String> loadedOwners, List<PersistedItemRecord> destination) {
        readScope(scope, ownerField, loadedOwners, destination, Set.of(), null);
    }

    private void readScope(
            DataScope scope,
            FieldKey ownerField,
            Set<String> loadedOwners,
            List<PersistedItemRecord> destination,
            Set<String> coldOwners,
            @Nullable ColdCachedRows cold) {
        RecordKey key = new RecordKey(scope);
        key.addField(ownerField);
        key.addField(FieldKey.INVENTORY_SLOT);
        key.addField(FieldKey.INVENTORY_ITEM);

        UniversalKeys keys = new UniversalKeys();
        for (RecordSet record : controller.getData(key)) {
            String owner = stringValue(record, ownerField);
            String slot = stringValue(record, FieldKey.INVENTORY_SLOT);
            Object rawValue = record.getValue(FieldKey.INVENTORY_ITEM);
            if (owner == null || owner.isBlank() || slot == null || slot.isBlank() || rawValue == null) {
                continue;
            }
            String cachedKey =
                    scope == DataScope.UNIVERSAL_INVENTORY && !loadedOwners.isEmpty() ? keys.canonical(owner) : owner;
            if (loadedOwners.contains(cachedKey)) {
                if (cold != null
                        && coldOwners.contains(cachedKey)
                        && (rawValue instanceof byte[] || rawValue instanceof String)) {
                    cold.rows++;
                    cold.owners.add(new InventoryOwner(scope, cachedKey));
                }
                continue;
            }

            StoredItemValue value = StoredItemValue.copyOf(rawValue);
            if (value != null) {
                destination.add(new PersistedItemRecord(scope, owner, slot, value));
            }
        }
    }

    private RewriteSummary rewriteWhileGated(
            List<RewriteRequest> requests,
            Set<String> requested,
            @Nullable Map<String, String> expectedOwners,
            @Nullable Set<String> verifiedIdentities) {
        InventoryScopes scopes = InventoryScopes.requested(requested);
        Map<InventoryOwner, String> currentOwners = expectedOwners == null ? Map.of() : readInventoryOwnerIds(scopes);
        Map<String, PersistedItemRecord> live = readPersistedRows(requested, scopes);

        Set<String> loadedBlocks = scopes.block() ? loadedBlockKeys() : Set.of();
        Set<String> loadedUniversal = scopes.universal() ? loadedUniversalKeys() : Set.of();
        int stale = 0;
        int loaded = 0;
        int missing = 0;
        List<PersistedItemRecord> applied = new ArrayList<>();
        Map<String, StoredItemValue> intended = new HashMap<>();

        try {
            for (RewriteRequest request : requests) {
                PersistedItemRecord expected = request.expected();
                PersistedItemRecord current = live.get(expected.identity());
                if (current == null) {
                    missing++;
                    continue;
                }
                if (!expected.sameSlot(current) || !current.storedValue().sameValue(expected.storedValue())) {
                    stale++;
                    continue;
                }
                if (expectedOwners != null
                        && !Objects.equals(
                                expectedOwners.get(expected.identity()),
                                currentOwners.get(InventoryOwner.of(current)))) {
                    stale++;
                    continue;
                }
                if (isLoaded(current, loadedBlocks, loadedUniversal)) {
                    loaded++;
                    continue;
                }

                // A wildcard in an invalid UUID or slot must never widen an update.
                // Refuse the row before recording it as an attempted write.
                if (current.ownerKey().indexOf('\0') >= 0
                        || (current.scope() == DataScope.UNIVERSAL_INVENTORY
                                && current.ownerKey().contains("%"))
                        || current.slotKey().contains("%")
                        || current.slotKey().indexOf('\0') >= 0) {
                    throw new IllegalArgumentException("Unsafe persisted inventory selector");
                }
                applied.add(current);
                // An adapter may commit before its acknowledgement throws.
                intended.put(current.identity(), request.replacement());
                writeValue(current, request.replacement());
            }
            // Both migration APIs need persisted evidence. A setter can return after updating zero rows.
            if (!applied.isEmpty()) {
                Map<String, PersistedItemRecord> verified = readEligibleRows(intended.keySet(), expectedOwners);
                for (PersistedItemRecord original : applied) {
                    PersistedItemRecord observed = verified.get(original.identity());
                    if (!original.sameSlot(observed)
                            || !intended.get(original.identity()).sameValue(observed.storedValue())) {
                        throw new IllegalStateException(
                                "Inventory write could not be verified: " + original.identity());
                    }
                }
            }
            if (verifiedIdentities != null) {
                for (PersistedItemRecord original : applied) {
                    verifiedIdentities.add(original.identity());
                }
            }
            return new RewriteSummary(false, applied.size(), stale, loaded, missing, 0, true);
        } catch (RuntimeException | LinkageError failure) {
            if (verifiedIdentities != null) verifiedIdentities.clear();
            boolean restored = restoreWrites(applied, intended, expectedOwners);
            return new RewriteSummary(false, 0, stale, loaded, missing, 1, restored);
        }
    }

    /** Display identities can collide. Never pick a winner from multiple matches. */
    private Map<String, PersistedItemRecord> readPersistedRows(Set<String> requested, InventoryScopes scopes) {
        Map<String, PersistedItemRecord> rows = new HashMap<>();
        if (scopes.block()) readScopeIncludingLoaded(DataScope.BLOCK_INVENTORY, FieldKey.LOCATION, requested, rows);
        if (scopes.universal())
            readScopeIncludingLoaded(DataScope.UNIVERSAL_INVENTORY, FieldKey.UNIVERSAL_UUID, requested, rows);
        rows.values().removeIf(Objects::isNull);
        return rows;
    }

    /**
     * Verify the persisted value, saved owner and uncached status together while
     * the controller gates remain held. An absent or ambiguous row is not proof
     * of either publication or rollback.
     */
    private Map<String, PersistedItemRecord> readEligibleRows(
            Set<String> requested, @Nullable Map<String, String> expectedOwners) {
        InventoryScopes scopes = InventoryScopes.requested(requested);
        Map<InventoryOwner, String> owners = expectedOwners == null ? Map.of() : readInventoryOwnerIds(scopes);
        Map<String, PersistedItemRecord> rows = readPersistedRows(requested, scopes);
        Set<String> blocks = scopes.block() ? loadedBlockKeys() : Set.of();
        Set<String> universal = scopes.universal() ? loadedUniversalKeys() : Set.of();
        rows.entrySet().removeIf(entry -> {
            var row = entry.getValue();
            if (isLoaded(row, blocks, universal)) return true;
            if (expectedOwners == null) return false;
            String expected = expectedOwners.get(entry.getKey());
            return expected == null || !expected.equals(owners.get(InventoryOwner.of(row)));
        });
        return rows;
    }

    private boolean restoreWrites(
            List<PersistedItemRecord> attempted,
            Map<String, StoredItemValue> intended,
            @Nullable Map<String, String> expectedOwners) {
        if (attempted.isEmpty()) return true;
        try {
            Map<String, PersistedItemRecord> observed = readEligibleRows(intended.keySet(), expectedOwners);
            for (int i = attempted.size() - 1; i >= 0; i--) {
                PersistedItemRecord original = attempted.get(i);
                PersistedItemRecord current = observed.get(original.identity());
                // Preserve a missing, replaced or independently changed row.
                // An unchanged row needs no write, even if its setter threw.
                if (!original.sameSlot(current)
                        || original.storedValue().sameValue(current.storedValue())
                        || !intended.get(original.identity()).sameValue(current.storedValue())) {
                    continue;
                }
                try {
                    writeValue(original, original.storedValue());
                } catch (RuntimeException | LinkageError rollbackFailure) {
                    // The adapter may restore the value and then throw. Only
                    // the final independent readback establishes restoration.
                }
            }
            Map<String, PersistedItemRecord> verified = readEligibleRows(intended.keySet(), expectedOwners);
            for (PersistedItemRecord original : attempted) {
                PersistedItemRecord current = verified.get(original.identity());
                if (!original.sameSlot(current) || !original.storedValue().sameValue(current.storedValue())) {
                    return false;
                }
            }
            return true;
        } catch (RuntimeException | LinkageError readbackFailure) {
            return false;
        }
    }

    /** Inventory identities have a fixed scope prefix. Owner and slot keys themselves can contain colons. */
    private record InventoryScopes(boolean block, boolean universal) {
        static InventoryScopes requested(Set<String> identities) {
            String blockPrefix = DataScope.BLOCK_INVENTORY.name() + ':';
            String universalPrefix = DataScope.UNIVERSAL_INVENTORY.name() + ':';
            boolean block = false;
            boolean universal = false;
            for (String identity : identities) {
                block |= identity.startsWith(blockPrefix);
                universal |= identity.startsWith(universalPrefix);
                if (block && universal) break;
            }
            return new InventoryScopes(block, universal);
        }
    }

    private Map<InventoryOwner, String> readInventoryOwnerIds(InventoryScopes scopes) {
        Map<InventoryOwner, String> owners = new HashMap<>();
        if (scopes.block()) readOwnerIds(DataScope.BLOCK_RECORD, FieldKey.LOCATION, DataScope.BLOCK_INVENTORY, owners);
        if (scopes.universal())
            readOwnerIds(DataScope.UNIVERSAL_RECORD, FieldKey.UNIVERSAL_UUID, DataScope.UNIVERSAL_INVENTORY, owners);
        return Map.copyOf(owners);
    }

    private void readOwnerIds(
            DataScope recordScope, FieldKey ownerField, DataScope inventoryScope, Map<InventoryOwner, String> owners) {
        Set<InventoryOwner> seen = new HashSet<>();
        for (RecordSet record : controller.readInventoryParents(recordScope)) {
            String ownerKey = stringValue(record, ownerField);
            if (ownerKey == null || ownerKey.isBlank()) {
                continue;
            }
            String key = inventoryScope == DataScope.UNIVERSAL_INVENTORY ? universalKey(ownerKey) : ownerKey;
            InventoryOwner owner = new InventoryOwner(inventoryScope, key);
            // Never select one of multiple parent rows, even if their IDs agree.
            if (!seen.add(owner) || !key.equals(ownerKey)) {
                owners.remove(owner);
                continue;
            }
            Object rawId = record.getValue(FieldKey.SLIMEFUN_ID);
            if (rawId instanceof String id && !id.isBlank()) {
                owners.put(owner, id);
            }
        }
    }

    // The runtime indexes universal data by parsed UUID. An alias can veto a write,
    // but it must never authorize one or become the selector for another row.
    @Nonnull
    private static String universalKey(String key) {
        if (key.indexOf('-') < 0) return key;
        try {
            return UUID.fromString(key).toString();
        } catch (IllegalArgumentException malformed) {
            // Preserve opaque legacy keys exactly. The selector checks still reject wildcards.
            return key;
        }
    }

    /** Consecutive slots usually share one UUID. Retain only the last lookup within this read. */
    private static final class UniversalKeys {
        private String last;
        private String canonical;

        String canonical(String owner) {
            if (!owner.equals(last)) {
                last = owner;
                canonical = universalKey(owner);
            }
            return canonical;
        }
    }

    private record InventoryOwner(DataScope scope, String ownerKey) {
        private static InventoryOwner of(PersistedItemRecord record) {
            return new InventoryOwner(record.scope(), record.ownerKey());
        }
    }

    private void readScopeIncludingLoaded(
            DataScope scope, FieldKey ownerField, Set<String> requested, Map<String, PersistedItemRecord> rows) {
        String prefix = scope.name() + ':';

        RecordKey key = new RecordKey(scope);
        key.addField(ownerField);
        key.addField(FieldKey.INVENTORY_SLOT);
        key.addField(FieldKey.INVENTORY_ITEM);
        UniversalKeys keys = new UniversalKeys();
        for (RecordSet record : controller.getData(key)) {
            String owner = stringValue(record, ownerField);
            String slot = stringValue(record, FieldKey.INVENTORY_SLOT);
            Object rawValue = record.getValue(FieldKey.INVENTORY_ITEM);
            if (owner == null || owner.isBlank() || slot == null || slot.isBlank()) {
                continue;
            }
            // A noncanonical owner can only invalidate the corresponding canonical slot.
            String canonical = scope == DataScope.UNIVERSAL_INVENTORY ? keys.canonical(owner) : owner;
            String id = prefix + canonical + ':' + slot;
            if (!requested.contains(id)) continue;
            if (!canonical.equals(owner) || rows.containsKey(id)) {
                rows.put(id, null);
                continue;
            }
            StoredItemValue value = StoredItemValue.copyOf(rawValue);
            rows.put(id, value == null ? null : new PersistedItemRecord(scope, owner, slot, value));
        }
    }

    private boolean isLoaded(PersistedItemRecord record, Set<String> loadedBlocks, Set<String> loadedUniversal) {
        return switch (record.scope()) {
            case BLOCK_INVENTORY -> loadedBlocks.contains(record.ownerKey());
            case UNIVERSAL_INVENTORY -> loadedUniversal.contains(record.ownerKey());
            default -> true;
        };
    }

    private void writeValue(PersistedItemRecord record, StoredItemValue value) {
        FieldKey ownerField;
        RecordSet data = new RecordSet();
        RecordKey key = new RecordKey(record.scope());
        if (record.scope() == DataScope.BLOCK_INVENTORY) {
            ownerField = FieldKey.LOCATION;
        } else if (record.scope() == DataScope.UNIVERSAL_INVENTORY) {
            ownerField = FieldKey.UNIVERSAL_UUID;
        } else {
            throw new IllegalArgumentException(
                    "Unsupported persisted item scope: " + String.valueOf((Object) record.scope()));
        }
        // A world name may contain a literal percent. Legacy conditions turn
        // that into LIKE, so a single-slot write could modify a second world.
        // Use the same literal selector for publication and restoration.
        if (ownerField == FieldKey.LOCATION && record.ownerKey().contains("%")) {
            key.addExactCondition(ownerField, record.ownerKey());
        } else {
            key.addCondition(ownerField, record.ownerKey());
        }
        key.addCondition(FieldKey.INVENTORY_SLOT, record.slotKey());
        key.addField(FieldKey.INVENTORY_ITEM);
        data.put(ownerField, record.ownerKey());
        data.put(FieldKey.INVENTORY_SLOT, record.slotKey());
        value.put(data, FieldKey.INVENTORY_ITEM);
        this.controller.setData(key, data);
    }

    private Set<String> loadedBlockKeys() {
        Set<String> loaded = new HashSet<>();
        for (SlimefunChunkData chunkData : controller.getAllLoadedChunkData()) {
            for (SlimefunBlockData blockData : chunkData.getAllBlockData()) {
                loaded.add(blockData.getKey());
            }
        }
        return loaded;
    }

    private Set<String> loadedUniversalKeys() {
        Set<String> loaded = new HashSet<>();
        for (SlimefunUniversalData data : controller.getAllLoadedUniversalData()) {
            loaded.add(data.getKey());
        }
        return loaded;
    }

    @Nullable private static String stringValue(RecordSet record, FieldKey key) {
        Object value = record.getValue(key);
        return value == null ? null : String.valueOf(value);
    }

    public record PersistedItemRecord(DataScope scope, String ownerKey, String slotKey, StoredItemValue storedValue) {
        public PersistedItemRecord {
            Objects.requireNonNull(scope, "scope");
            Objects.requireNonNull(ownerKey, "ownerKey");
            Objects.requireNonNull(slotKey, "slotKey");
            Objects.requireNonNull(storedValue, "storedValue");
            if (scope != DataScope.BLOCK_INVENTORY && scope != DataScope.UNIVERSAL_INVENTORY) {
                throw new IllegalArgumentException("Unsupported persisted item scope: " + scope);
            }
        }

        private boolean sameSlot(@Nullable PersistedItemRecord other) {
            return other != null
                    && scope == other.scope
                    && ownerKey.equals(other.ownerKey)
                    && slotKey.equals(other.slotKey);
        }

        public String identity() {
            return scope.name() + ':' + ownerKey + ':' + slotKey;
        }

        /** Deserializes a defensive copy using Slimefun's current+legacy compatibility codec. */
        public @Nullable ItemStack deserializeItem() {
            return storedValue.deserialize();
        }

        public boolean usesLegacyStorageFormat() {
            return storedValue.isLegacyStorageFormat();
        }
    }

    public static final class StoredItemValue {
        private final byte[] binary;
        private final String text;

        private StoredItemValue(@Nullable byte[] binary, @Nullable String text) {
            this.binary = binary == null ? null : binary.clone();
            this.text = text;
        }

        static @Nullable StoredItemValue copyOf(Object rawValue) {
            if (rawValue instanceof byte[] bytes) {
                return new StoredItemValue(bytes, null);
            }
            if (rawValue instanceof String string) {
                return new StoredItemValue(null, string);
            }
            return null;
        }

        public static @Nonnull StoredItemValue current(@Nonnull ItemStack item) {
            Objects.requireNonNull(item, "item");
            return new StoredItemValue(DataUtils.serializeItemStackBytesForStorage(item), null);
        }

        public boolean isBinary() {
            return binary != null;
        }

        public byte[] binaryCopy() {
            return binary == null ? new byte[0] : binary.clone();
        }

        public @Nullable String textValue() {
            return text;
        }

        public boolean isLegacyStorageFormat() {
            return text != null || (binary != null && DataUtils.isLegacyItemStack(binary));
        }

        public @Nullable ItemStack deserialize() {
            return binary != null ? DataUtils.deserializeItemStack(binary) : DataUtils.deserializeStoredItemStack(text);
        }

        boolean sameValue(StoredItemValue other) {
            if (other == null) {
                return false;
            }
            return Arrays.equals(binary, other.binary) && Objects.equals(text, other.text);
        }

        void put(RecordSet record, FieldKey field) {
            if (binary != null) {
                record.put(field, binary);
            } else if (text != null) {
                record.put(field, text);
            } else {
                throw new IllegalStateException("Stored item value has no representation");
            }
        }
    }

    public record RewriteRequest(PersistedItemRecord expected, StoredItemValue replacement) {
        public RewriteRequest {
            Objects.requireNonNull(expected, "expected");
            Objects.requireNonNull(replacement, "replacement");
        }
    }

    /** An unloaded row and its exact saved owner type, or null if it cannot be established. */
    public record OwnedItemRecord(
            PersistedItemRecord record, @Nullable String ownerSlimefunId) {
        public OwnedItemRecord {
            Objects.requireNonNull(record, "record");
        }
    }

    public record OwnedSnapshotResult(
            boolean available, List<OwnedItemRecord> records, long coldCachedRows, long coldCachedOwners) {
        public OwnedSnapshotResult {
            records = List.copyOf(records);
        }

        public OwnedSnapshotResult(boolean available, List<OwnedItemRecord> records) {
            this(available, records, 0L, 0L);
        }
    }

    public record OwnedRewriteRequest(OwnedItemRecord expected, StoredItemValue replacement) {
        public OwnedRewriteRequest {
            Objects.requireNonNull(expected, "expected");
            Objects.requireNonNull(replacement, "replacement");
            if (expected.ownerSlimefunId() == null || expected.ownerSlimefunId().isBlank()) {
                throw new IllegalArgumentException("Owner-bound rewrite requires an unambiguous saved Slimefun ID");
            }
        }
    }

    public record SnapshotResult(boolean available, List<PersistedItemRecord> records) {
        public SnapshotResult {
            records = List.copyOf(records);
        }
    }

    public record OwnedRewriteReceipt(RewriteSummary summary, Set<String> verifiedIdentities) {
        public OwnedRewriteReceipt {
            Objects.requireNonNull(summary, "summary");
            verifiedIdentities = Set.copyOf(verifiedIdentities);
            if (summary.rewritten() != verifiedIdentities.size()
                    || ((summary.busy() || summary.failures() != 0 || !summary.rollbackComplete())
                            && !verifiedIdentities.isEmpty())) {
                throw new IllegalArgumentException("Inconsistent owner-bound write receipt");
            }
        }
    }

    public record RewriteSummary(
            boolean busy, int rewritten, int stale, int loaded, int missing, int failures, boolean rollbackComplete) {
        static RewriteSummary busyResult() {
            return new RewriteSummary(true, 0, 0, 0, 0, 0, true);
        }
    }
}
