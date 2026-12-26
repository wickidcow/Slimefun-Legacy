package com.xzavier0722.mc.plugin.slimefun4.storage.controller;

import com.xzavier0722.mc.plugin.slimefun4.storage.adapter.BackpackRepairStore;
import com.xzavier0722.mc.plugin.slimefun4.storage.adapter.BackpackRepairStore.Change;
import com.xzavier0722.mc.plugin.slimefun4.storage.adapter.BackpackRepairStore.Owner;
import com.xzavier0722.mc.plugin.slimefun4.storage.common.DataScope;
import com.xzavier0722.mc.plugin.slimefun4.storage.common.FieldKey;
import com.xzavier0722.mc.plugin.slimefun4.storage.common.RecordKey;
import com.xzavier0722.mc.plugin.slimefun4.storage.common.RecordSet;
import com.xzavier0722.mc.plugin.slimefun4.storage.controller.PersistedItemStorageMaintenance.StoredItemValue;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import javax.annotation.Nonnull;
import javax.annotation.Nullable;
import org.bukkit.inventory.ItemStack;

/**
 * Narrow administrative access to persisted backpack inventory items.
 *
 * <p>Normal backpack saves are snapshot based and asynchronous, which is intentionally not used here. Doctor needs
 * an exact persisted-value gate: a candidate is rewritten only when its stored bytes still match the scan and every
 * owning backpack remains absent from the gameplay/maintenance cache. Profile read/write submissions are gated for
 * the entire critical section, and the backpack cache monitor is held across the complete mutation/rollback batch.</p>
 */
public final class PersistedBackpackItemStorageMaintenance {

    private final ProfileDataController controller;

    public PersistedBackpackItemStorageMaintenance(@Nonnull ProfileDataController controller) {
        this.controller = Objects.requireNonNull(controller, "controller");
    }

    /** Takes a read-only snapshot of persisted backpack rows whose backpack UUID is not currently cached. */
    public @Nonnull SnapshotResult snapshot() {
        if (!BackpackCache.hasActiveControllerCache()) {
            return SnapshotResult.busyResult();
        }

        AtomicReference<SnapshotResult> snapshot = new AtomicReference<>();
        AtomicBoolean readGateAcquired = new AtomicBoolean();
        boolean writeGateAcquired =
                controller.runIfAllWriteWorkIdle(() -> readGateAcquired.set(controller.runIfReadExecutorIdle(() -> {
                    if (BackpackCache.hasActiveControllerCache()) {
                        snapshot.set(readUncachedItems());
                    }
                })));
        if (!writeGateAcquired || !readGateAcquired.get()) {
            return SnapshotResult.busyResult();
        }
        SnapshotResult result = snapshot.get();
        return result == null ? SnapshotResult.busyResult() : result;
    }

    /**
     * Rewrites exact previously-snapshotted rows while profile reads/writes and backpack cache ownership are gated.
     * All stale/missing checks complete before mutation. The active cache then guards the entire approved batch, so
     * no backpack may become gameplay-owned between the first write and the last write or rollback.
     */
    public @Nonnull RewriteSummary rewrite(@Nonnull List<RewriteRequest> requests) {
        var approved = List.copyOf(requests);
        if (approved.isEmpty()) {
            return new RewriteSummary(false, 0, 0, 0, 0, 0, true);
        }
        if (!BackpackCache.hasActiveControllerCache()) {
            return RewriteSummary.busyResult();
        }

        AtomicReference<RewriteSummary> result = new AtomicReference<>();
        AtomicBoolean readGateAcquired = new AtomicBoolean();
        boolean writeGateAcquired =
                controller.runIfAllWriteWorkIdle(() -> readGateAcquired.set(controller.runIfReadExecutorIdle(() -> {
                    if (BackpackCache.hasActiveControllerCache()) {
                        result.set(rewriteWhileGated(approved));
                    }
                })));
        if (!writeGateAcquired || !readGateAcquired.get()) {
            return RewriteSummary.busyResult();
        }
        RewriteSummary summary = result.get();
        return summary == null ? RewriteSummary.busyResult() : summary;
    }

    private SnapshotResult readUncachedItems() {
        var owners = controller.backpackOwners();
        int cached = 0;
        RecordKey key = new RecordKey(DataScope.BACKPACK_INVENTORY);
        key.addField(FieldKey.BACKPACK_ID);
        key.addField(FieldKey.INVENTORY_SLOT);
        key.addField(FieldKey.INVENTORY_ITEM);

        List<BackpackItemRecord> records = new ArrayList<>();
        int unreadable = 0;
        for (RecordSet record : controller.getData(key)) {
            String backpackId = stringValue(record, FieldKey.BACKPACK_ID);
            String slot = stringValue(record, FieldKey.INVENTORY_SLOT);
            Owner owner = backpackId == null ? null : owners.get(backpackId);
            if (slotNumber(owner, slot) < 0) {
                unreadable++;
                continue;
            }
            if (BackpackCache.isCachedInActiveController(backpackId)) {
                cached++;
                continue;
            }
            Object rawValue = record.getValue(FieldKey.INVENTORY_ITEM);
            StoredItemValue value = StoredItemValue.copyOf(rawValue);
            if (value == null) {
                unreadable++;
                continue;
            }
            records.add(new BackpackItemRecord(backpackId, slot, value, owner));
        }
        records.sort((left, right) -> left.identity().compareTo(right.identity()));
        return new SnapshotResult(true, records, cached, unreadable);
    }

    private static int slotNumber(Owner owner, String key) {
        if (owner == null || key == null) return -1;
        try {
            int slot = Integer.parseInt(key);
            return slot >= 0 && slot < owner.size() && Integer.toString(slot).equals(key) ? slot : -1;
        } catch (NumberFormatException malformed) {
            return -1;
        }
    }

    private RewriteSummary rewriteWhileGated(List<RewriteRequest> requests) {
        Set<String> backpackIds = new HashSet<>();
        Set<String> slots = new HashSet<>();
        var changes = new ArrayList<Change>(requests.size());
        for (RewriteRequest request : requests) {
            BackpackItemRecord row = request.expected();
            int slot = slotNumber(row.owner(), row.slotKey());
            if (slot < 0
                    || !BackpackRepairStore.canonical(row.backpackId())
                    || !slots.add(row.identity())
                    || !row.storedValue().isBinary()
                    || !request.replacement().isBinary()) {
                return staleResult();
            }
            backpackIds.add(row.backpackId());
            changes.add(new Change(
                    row.backpackId(),
                    row.owner(),
                    slot,
                    row.storedValue().binaryCopy(),
                    request.replacement().binaryCopy()));
        }

        AtomicReference<RewriteSummary> batch = new AtomicReference<>();
        boolean ran = BackpackCache.runIfAllUncachedInActiveController(backpackIds, () -> {
            try {
                batch.set(
                        controller.repairBackpacks(changes)
                                ? new RewriteSummary(false, changes.size(), 0, 0, 0, 0, true)
                                : staleResult());
            } catch (RuntimeException | LinkageError failure) {
                // A commit acknowledgement can be lost. Never overwrite an unconfirmed transaction.
                batch.set(new RewriteSummary(false, 0, 0, 0, 0, 1, false));
            }
        });
        return ran ? batch.get() : new RewriteSummary(false, 0, 0, 1, 0, 0, true);
    }

    private static RewriteSummary staleResult() {
        return new RewriteSummary(false, 0, 1, 0, 0, 0, true);
    }

    @Nullable private static String stringValue(RecordSet record, FieldKey key) {
        Object value = record.getValue(key);
        return value == null ? null : String.valueOf(value);
    }

    public record BackpackItemRecord(
            String backpackId,
            String slotKey,
            StoredItemValue storedValue,
            @Nullable Owner owner) {
        public BackpackItemRecord(String backpackId, String slotKey, StoredItemValue storedValue) {
            this(backpackId, slotKey, storedValue, null);
        }

        public BackpackItemRecord {
            backpackId = requireText(backpackId, "backpackId");
            slotKey = requireText(slotKey, "slotKey");
            Objects.requireNonNull(storedValue, "storedValue");
        }

        public String identity() {
            return backpackId + ':' + slotKey;
        }

        public @Nullable ItemStack deserializeItem() {
            return storedValue.deserialize();
        }
    }

    public record RewriteRequest(BackpackItemRecord expected, StoredItemValue replacement) {
        public RewriteRequest {
            Objects.requireNonNull(expected, "expected");
            Objects.requireNonNull(replacement, "replacement");
        }
    }

    public record SnapshotResult(
            boolean available, List<BackpackItemRecord> records, int cachedRecords, int unreadableRecords) {
        public SnapshotResult {
            records = List.copyOf(records);
        }

        static SnapshotResult busyResult() {
            return new SnapshotResult(false, List.of(), 0, 0);
        }
    }

    public record RewriteSummary(
            boolean busy, int rewritten, int stale, int cached, int missing, int failures, boolean rollbackComplete) {
        static RewriteSummary busyResult() {
            return new RewriteSummary(true, 0, 0, 0, 0, 0, true);
        }
    }

    private static String requireText(String value, String name) {
        String text = Objects.requireNonNull(value, name);
        if (text.isBlank()) throw new IllegalArgumentException(name + " cannot be blank");
        return text;
    }
}
