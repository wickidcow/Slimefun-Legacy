package io.github.thebusybiscuit.slimefun4.core.services.stability;

import io.github.thebusybiscuit.slimefun4.core.networks.cargo.CargoNet;
import io.github.thebusybiscuit.slimefun4.implementation.Slimefun;
import java.io.IOException;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Supplier;
import java.util.logging.Level;
import javax.annotation.Nullable;
import org.bukkit.Location;
import org.bukkit.block.Container;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Item;
import org.bukkit.entity.ItemFrame;
import org.bukkit.entity.Player;
import org.bukkit.inventory.DoubleChestInventory;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.BlockStateMeta;
import org.bukkit.inventory.meta.BundleMeta;
import org.bukkit.inventory.meta.ItemMeta;

/** Stages changes on clones and journals the original stack before publishing metadata. */
final class ResourcePackModelExecutor extends ItemDoctorTraversalExecutor {
    private final boolean repair;
    private final PortableQuantumUpdate quantum;
    private final ItemDoctorTraversalExecutor models;
    private final BeforeChange backup;
    private final ResourcePackDoctorBackup physicalBackup;

    ResourcePackModelExecutor(ResourcePackDoctorBackup journal, ItemModelEnableExecutor models) {
        this(journal, models, null);
    }

    ResourcePackModelExecutor(
            ResourcePackDoctorBackup journal, ItemModelEnableExecutor models, PortableQuantumUpdate quantum) {
        this(true, journal::item, models, journal, quantum);
    }

    PortableQuantumUpdate quantum() {
        return quantum;
    }

    boolean hasPortableBridge() {
        return quantum != null && quantum.active();
    }

    ResourcePackDoctorBackup physicalBackup() {
        return physicalBackup;
    }

    NumericPhysicalJournal beginPhysicalJournal() {
        return physicalBackup == null ? null : new NumericPhysicalJournal(physicalBackup);
    }

    ResourcePackModelExecutor(boolean repair, BeforeChange backup) {
        this(repair, backup, new ItemModelRepairExecutor(repair, !repair, true));
    }

    ResourcePackModelExecutor(boolean repair, BeforeChange backup, ItemDoctorTraversalExecutor models) {
        this(repair, backup, models, null, null);
    }

    private ResourcePackModelExecutor(
            boolean repair,
            BeforeChange backup,
            ItemDoctorTraversalExecutor models,
            ResourcePackDoctorBackup journal,
            PortableQuantumUpdate quantum) {
        this.quantum = quantum;
        this.physicalBackup = journal;
        this.repair = repair;
        this.backup = backup;
        this.models = models;
    }

    boolean isNumericRefresh() {
        return models instanceof ItemModelEnableExecutor enable && enable.isNumericRefresh();
    }

    @Override
    boolean inspectInventory(Inventory inventory, ItemDoctorReport report) {
        return this.inspectInventory(inventory, report, this.inventoryIdentity(inventory));
    }

    boolean inspectInventory(Inventory inventory, ItemDoctorReport report, String identity) {
        return inspectInventory(inventory, report, identity, () -> true);
    }

    boolean inspectInventory(
            Inventory inventory, ItemDoctorReport report, String identity, BooleanSupplier authorized) {
        if (!authorized.getAsBoolean()) return false;
        if (isNumericRefresh()) {
            var cargo = NumericRefreshInventoryOwners.findCargoFilterOwner(inventory, identity);
            if (cargo != null) return inspectCargoFilter(inventory, report, cargo, authorized);
            if (!authorized.getAsBoolean()
                    || !NumericRefreshInventoryOwners.allowsInventory(inventory, identity, report)) return false;
            return inspectNumericInventory(inventory, report, identity, authorized);
        }
        // Removing a model during install/uninstall can also invalidate a
        // saved trade. Use the same live backing and shop checks as refresh.
        if (inventory instanceof DoubleChestInventory) {
            report.itemModelOwnerDeferred(false);
            return false;
        }
        // A saved menu can point to stock in a different region. Check its location before
        // resolving a tile holder, even if the holder disappeared after collection.
        if (NumericRefreshInventoryOwners.isStoredInventory(identity) && inventory.getLocation() != null) {
            var owner = inventoryOwner(inventory, report, identity, authorized);
            return inspectOwnedInventory(inventory, report, identity, owner);
        }
        if (inventory.getHolder(false) instanceof Container) {
            var owner = physicalOwner(inventory, inventory.getLocation(), report, authorized);
            return inspectOwnedInventory(inventory, report, identity, owner);
        }
        // A backup callback can replace or empty the slot without changing the old
        // ItemStack reference. Keep cleanup detached until the live slot is verified.
        return inspectOwnedInventory(inventory, report, identity, latchOwner(authorized));
    }

    /**
     * Numeric refresh publishes detached candidates only after a durable before-image,
     * owner revalidation and exact slot comparison. A rejected slot write is not a repair.
     */
    private boolean inspectNumericInventory(
            Inventory inventory, ItemDoctorReport report, String identity, BooleanSupplier authorized) {
        return inspectOwnedInventory(
                inventory, report, identity, inventoryOwner(inventory, report, identity, authorized));
    }

    private static BooleanSupplier inventoryOwner(
            Inventory inventory, ItemDoctorReport report, String identity, BooleanSupplier authorized) {
        return latchOwner(() -> authorized.getAsBoolean()
                && NumericRefreshInventoryOwners.allowsInventory(inventory, identity, report));
    }

    // A later positive check must never resume a retired inventory visit.
    static BooleanSupplier latchOwner(BooleanSupplier authorized) {
        return new BooleanSupplier() {
            private boolean active = true;

            @Override
            public boolean getAsBoolean() {
                if (!active) return false;
                // An owner check can throw inside a slot visit that catches provider failures.
                // Keep the visit retired unless this check returns successfully.
                active = false;
                active = authorized.getAsBoolean();
                return active;
            }
        };
    }

    // The standalone item-models commands do not create an rp journal. They still need the same
    // detached slot, owner and readback checks. A stored menu can also wrap a physical shop chest.
    static boolean inspectStandaloneInventory(
            ItemDoctorTraversalExecutor models,
            Inventory inventory,
            ItemDoctorReport report,
            @Nullable Location physical,
            @Nullable String storedIdentity) {
        if (inventory instanceof DoubleChestInventory) {
            report.itemModelOwnerDeferred(false);
            return false;
        }
        // A stored owner rechecks its own physical backing in allowsInventory. Avoid both
        // resolving its holder before the region check and probing the shop twice per slot.
        boolean tile = physical != null || (storedIdentity == null && inventory.getHolder(false) instanceof Container);
        if (!tile && storedIdentity == null) {
            // Preserve the standalone commands' existing player, entity and backpack traversal.
            report.inventoryScanned();
            boolean changed = false;
            for (int slot = 0; slot < inventory.getSize(); slot++) {
                ItemStack item = inventory.getItem(slot);
                if (models.inspectItem(item, report)) {
                    inventory.setItem(slot, item);
                    changed = true;
                }
            }
            return changed;
        }
        BooleanSupplier authorized =
                storedIdentity == null ? () -> true : inventoryOwner(inventory, report, storedIdentity, () -> true);
        BooleanSupplier owner = tile
                ? physicalOwner(inventory, physical == null ? inventory.getLocation() : physical, report, authorized)
                : authorized;
        return inspectOwnedInventory(
                inventory, report, "item-models", owner, (stack, staged, key) -> models.inspectItem(stack, staged));
    }

    @FunctionalInterface
    private interface OwnedVisit {
        boolean inspect(ItemStack stack, ItemDoctorReport report, String identity);
    }

    private boolean inspectOwnedInventory(
            Inventory inventory, ItemDoctorReport report, String identity, BooleanSupplier owner) {
        return inspectOwnedInventory(inventory, report, identity, owner, this::inspectItem);
    }

    private static boolean inspectOwnedInventory(
            Inventory inventory, ItemDoctorReport report, String identity, BooleanSupplier owner, OwnedVisit visit) {
        if (!owner.getAsBoolean()) return false;
        report.inventoryScanned();
        int size = inventory.getSize();
        boolean changed = false;
        for (int slot = 0; slot < size && owner.getAsBoolean(); slot++) {
            int index = slot;
            changed |= inspectOwnedStack(
                    owner,
                    () -> inventory.getItem(index),
                    item -> inventory.setItem(index, item),
                    report,
                    identity + ":" + index,
                    visit,
                    false);
        }
        // A save snapshots the whole inventory. An earlier change cannot authorize that
        // read after a later slot loses the owner, even if ownership appears to return.
        return changed && owner.getAsBoolean();
    }

    // Only ordinary physical containers and player slots are split. A menu or backpack requiring
    // a grouped save must never use this path. No ItemStack survives a yield.
    int inspectPhysicalSlice(
            Inventory inventory,
            Location location,
            ItemDoctorReport report,
            int first,
            BooleanSupplier authorized,
            java.util.function.LongSupplier clock) {
        return inspectPhysicalSlice(inventory, location, report, first, authorized, clock, null);
    }

    private static BooleanSupplier physicalOwner(
            Inventory inventory, Location location, ItemDoctorReport report, BooleanSupplier authorized) {
        return latchOwner(() -> authorized.getAsBoolean()
                && NumericRefreshInventoryOwners.allowsPhysicalSlice(inventory, location, report));
    }

    private static String physicalPrefix(Location location) {
        return "block:" + location.getWorld().getUID() + ":" + location.getBlockX() + ":" + location.getBlockY() + ":"
                + location.getBlockZ() + ":";
    }

    int inspectPhysicalSlice(
            Inventory inventory,
            Location location,
            ItemDoctorReport report,
            int first,
            BooleanSupplier authorized,
            java.util.function.LongSupplier clock,
            @Nullable NumericPhysicalJournal journal) {
        if (!isNumericRefresh() || !authorized.getAsBoolean()) return -1;
        long started = clock.getAsLong();
        BooleanSupplier owner = physicalOwner(inventory, location, report, authorized);
        if (!owner.getAsBoolean()) return -1;
        return inspectSlotSlice(
                new NumericSlots.Storage(inventory, physicalPrefix(location)),
                report,
                first,
                owner,
                clock,
                started,
                journal);
    }

    int inspectSlotSlice(
            NumericSlots slots,
            ItemDoctorReport report,
            int first,
            BooleanSupplier owner,
            java.util.function.LongSupplier clock,
            long started,
            @Nullable NumericPhysicalJournal journal) {
        if (!isNumericRefresh() || !owner.getAsBoolean()) return -1;
        if (first == 0 && slots instanceof NumericSlots.Storage) report.inventoryScanned();
        int size = slots.size();
        int occupied = 0;
        for (int index = first; index < size; index++) {
            if (!owner.getAsBoolean()) {
                if (journal != null) journal.discard();
                return -1;
            }
            ItemStack live = slots.read(index);
            if (!isEmptyNumericSlot(live)) {
                int slot = index;
                if (journal == null) {
                    inspectOwnedNumericStack(
                            owner,
                            () -> slots.read(slot),
                            item -> slots.write(slot, item),
                            report,
                            slots.identity(slot));
                } else {
                    // Keep all Bukkit cloning, model decisions and lossless serialization on this owner.
                    ItemDoctorReport staged = new ItemDoctorReport(true);
                    ItemStack original = live.clone();
                    boolean portable = quantum != null
                            && slots instanceof NumericSlots.Storage
                            && PortableQuantumUpdate.matches(live);
                    // Yield after one private codec operation, including a failed copy check.
                    if (portable) occupied = 4;
                    ItemStack candidate = original == null ? null : original.clone();
                    boolean changed = false;
                    if (!exactCopies(live, original, candidate, portable)) {
                        if (portable) staged.itemModelReadinessDeferred("portable Quantum Storage clone changed");
                        else staged.failure();
                    } else {
                        changed = portable ? quantum.inspect(candidate, staged) : models.inspectItem(candidate, staged);
                    }
                    if (changed && staged.getFailures() == 0) {
                        try {
                            journal.stage(slot, slots.identity(slot), original, portable);
                        } catch (IOException | RuntimeException | LinkageError failure) {
                            report.failure();
                            Slimefun.logger()
                                    .log(Level.WARNING, "Could not prepare an inventory item backup.", failure);
                        }
                    }
                    // Count traversal once. Only a verified owner callback can credit a repair.
                    report.mergeItemModels(staged, false);
                }
                if (!owner.getAsBoolean()) {
                    if (journal != null) journal.discard();
                    return -1;
                }
                occupied++;
            }
            if (index + 1 < size
                    && (occupied >= 4
                            || (journal != null && journal.full())
                            || clock.getAsLong() - started >= 2_000_000L)) {
                return index + 1;
            }
        }
        return -1;
    }

    boolean publishPhysical(
            Inventory inventory,
            Location location,
            ItemDoctorReport report,
            BooleanSupplier authorized,
            NumericPhysicalJournal.Receipt receipt) {
        var entries = receipt.claim(physicalBackup);
        if (entries == null) {
            report.failure();
            return false;
        }
        if (physicalBackup == null || !isNumericRefresh() || !authorized.getAsBoolean()) return false;
        BooleanSupplier owner = physicalOwner(inventory, location, report, authorized);
        if (!owner.getAsBoolean()) return false;
        return publishSlots(new NumericSlots.Storage(inventory, physicalPrefix(location)), report, owner, entries);
    }

    boolean publishSlots(
            NumericSlots slots,
            ItemDoctorReport report,
            BooleanSupplier owner,
            NumericPhysicalJournal.Receipt receipt) {
        var entries = receipt.claim(physicalBackup);
        if (entries == null) {
            report.failure();
            return false;
        }
        return publishSlots(slots, report, owner, entries);
    }

    private boolean publishSlots(
            NumericSlots slots,
            ItemDoctorReport report,
            BooleanSupplier authorized,
            List<NumericPhysicalJournal.Entry> entries) {
        if (physicalBackup == null || !isNumericRefresh()) return false;
        // Other workers can discover damaged evidence after this receipt was claimed.
        // Include the volatile veto in the final slot comparison and readback, without disk I/O.
        BooleanSupplier owner = latchOwner(() -> !physicalBackup.itemJournalFailed()
                && authorized.getAsBoolean()
                && !physicalBackup.itemJournalFailed());
        for (var entry : entries) {
            if (!owner.getAsBoolean()) {
                if (physicalBackup.itemJournalFailed()) report.failure();
                return false;
            }
            int slot = entry.slot();
            ItemDoctorReport checked = new ItemDoctorReport(true);
            // Recompute from the live stack. The receipt checks both identity and exact before-image
            // before the existing publication path rechecks the slot, writes and verifies readback.
            boolean applied;
            if (entry.portable()) {
                if (quantum == null || !(slots instanceof NumericSlots.Storage)) return false;
                applied = inspectOwnedStack(
                        () -> owner.getAsBoolean() && quantum.active(),
                        () -> slots.read(slot),
                        item -> slots.write(slot, item),
                        checked,
                        slots.identity(slot),
                        (item, staged, key) -> {
                            try {
                                entry.verify(key, item);
                            } catch (NumericPhysicalJournal.SlotChanged moved) {
                                return false;
                            } catch (IOException failed) {
                                staged.failure();
                                return false;
                            }
                            return quantum.inspect(item, staged);
                        },
                        true);
            } else {
                var verified = new ResourcePackModelExecutor(true, entry::verify, models);
                applied = verified.inspectOwnedNumericStack(
                        owner, () -> slots.read(slot), item -> slots.write(slot, item), checked, slots.identity(slot));
            }
            if (physicalBackup.itemJournalFailed()) {
                report.failure();
                return false;
            }
            if (applied) {
                report.recordVerifiedItemModelRepairs(checked.getItemModelRepairs(), checked.getRepairedStacks());
            } else if (checked.getFailures() != 0) {
                report.failure();
            } else {
                report.itemModelReadinessDeferred("inventory item changed while its backup was pending");
            }
        }
        return owner.getAsBoolean();
    }

    // Reject shared or lossy copies before a model decision can use them or a journal can retain them.
    private static boolean exactCopies(ItemStack live, ItemStack original, ItemStack candidate, boolean portable) {
        return live != original
                && live != candidate
                && original != candidate
                && matchesSlot(portable, live, original)
                && matchesSlot(portable, portable ? original : live, candidate);
    }

    // A late clone can still alias a retained stack, lose metadata or change the count.
    // Check the exact object handed to a journal or setter before it can escape.
    private static ItemStack verifiedCopy(ItemStack source, ItemStack live, ItemStack retained) throws IOException {
        return verifiedCopy(source, live, retained, false);
    }

    private static ItemStack verifiedCopy(ItemStack source, ItemStack live, ItemStack retained, boolean portable)
            throws IOException {
        ItemStack copy = source.clone();
        if (copy == source || copy == live || copy == retained || !matchesSlot(portable, source, copy)) {
            throw new IOException("Resource-pack item copy was shared or changed");
        }
        return copy;
    }

    // Keep the native equality check and explicitly compare all model lanes;
    // a legacy or incomplete ItemMeta implementation must not report a false success.
    static boolean sameNumericSlot(ItemStack expected, @Nullable ItemStack actual) {
        return sameNumericSlot(expected, actual, 0);
    }

    private static boolean sameNumericSlot(ItemStack expected, @Nullable ItemStack actual, int depth) {
        return actual != null
                && expected.equals(actual)
                && sameNumericMeta(expected.getItemMeta(), actual.getItemMeta(), depth);
    }

    static boolean sameNumericMeta(@Nullable ItemMeta first, @Nullable ItemMeta second, int depth) {
        if (!Objects.equals(first, second)) return false;
        if (first == null) return true;
        var firstModel = first.getCustomModelDataComponent();
        var secondModel = second.getCustomModelDataComponent();
        if (!firstModel.getFloats().equals(secondModel.getFloats())
                || !firstModel.getFlags().equals(secondModel.getFlags())
                || !firstModel.getStrings().equals(secondModel.getStrings())
                || !firstModel.getColors().equals(secondModel.getColors())) return false;
        // Native equality above still applies beyond the supported traversal
        // depth; never recursively inspect an unbounded nested payload.
        if (depth >= ItemModelEnableExecutor.MAX_CONTAINER_DEPTH) return true;
        if (first instanceof BundleMeta bundle) {
            return second instanceof BundleMeta other
                    && sameNumericContents(bundle.getItems(), other.getItems(), depth + 1);
        }
        if (first instanceof BlockStateMeta block
                && block.hasBlockState()
                && block.getBlockState() instanceof Container container) {
            if (!(second instanceof BlockStateMeta other)
                    || !other.hasBlockState()
                    || !(other.getBlockState() instanceof Container otherContainer)) return false;
            boolean firstLoot = DoctorPhysicalInventoryAccess.hasAttachedLootTable(container);
            boolean secondLoot = DoctorPhysicalInventoryAccess.hasAttachedLootTable(otherContainer);
            if (firstLoot || secondLoot) return firstLoot == secondLoot;
            return sameNumericContents(
                    Arrays.asList(container.getSnapshotInventory().getContents()),
                    Arrays.asList(otherContainer.getSnapshotInventory().getContents()),
                    depth + 1);
        }
        return true;
    }

    static boolean sameNumericContents(List<ItemStack> expected, List<ItemStack> actual, int depth) {
        if (expected.size() != actual.size()) return false;
        for (int slot = 0; slot < expected.size(); slot++) {
            ItemStack first = expected.get(slot);
            ItemStack second = actual.get(slot);
            if (isEmptyNumericSlot(first) && isEmptyNumericSlot(second)) continue;
            if (isEmptyNumericSlot(first) || isEmptyNumericSlot(second) || !sameNumericSlot(first, second, depth))
                return false;
        }
        return true;
    }

    private static boolean isEmptyNumericSlot(@Nullable ItemStack item) {
        return item == null || item.getType().isAir() || item.getAmount() <= 0;
    }

    // The two built-in filtered nodes share this fixed layout. Never touch
    // channel, configuration, decoration or addon-defined slots.
    private static final int[] CARGO_FILTER_SLOTS = {19, 20, 21, 28, 29, 30, 37, 38, 39};

    private boolean inspectCargoFilter(
            Inventory inventory,
            ItemDoctorReport report,
            NumericRefreshInventoryOwners.CargoFilterOwner owner,
            BooleanSupplier authorized) {
        String identity = "BLOCK_INVENTORY:" + owner.data().getKey();
        report.inventoryScanned();
        boolean changed = false;
        class FilterVisit implements BooleanSupplier {
            private boolean lost;
            private boolean invalidated;

            @Override
            public boolean getAsBoolean() {
                if (lost) return false;
                if (!authorized.getAsBoolean()) {
                    lost = true;
                } else if (!owner.stillOwns(inventory, identity)) {
                    report.itemModelOwnerDeferred(false);
                    lost = true;
                }
                return !lost;
            }

            void publish(int slot, ItemStack item) {
                if (!invalidated) {
                    // Evict all snapshots once, before the first owner-thread write.
                    CargoNet.invalidateNumericFilterSnapshots(owner.data().getLocation());
                    invalidated = true;
                }
                if (!getAsBoolean()) throw new IllegalStateException("Cargo filter owner retired");
                owner.menu().replaceExistingItem(slot, item, false);
            }
        }
        var visit = new FilterVisit();
        for (int slot : CARGO_FILTER_SLOTS) {
            if (!visit.getAsBoolean()) break;
            changed |= inspectOwnedNumericStack(
                    visit,
                    () -> inventory.getItem(slot),
                    item -> visit.publish(slot, item),
                    report,
                    identity + ":" + slot);
        }
        // A persisted menu save snapshots more than the filter slots. A retired filter
        // cannot authorize that snapshot even after an earlier verified replacement.
        return changed && visit.getAsBoolean();
    }

    @Override
    boolean inspectItem(@Nullable ItemStack item, ItemDoctorReport report) {
        return this.inspectItem(item, report, "detached-item");
    }

    boolean inspectItem(@Nullable ItemStack item, ItemDoctorReport report, String identity) {
        if (item == null || item.getType().isAir() || item.getAmount() <= 0) {
            return false;
        }
        ItemStack original = item.clone();
        ItemStack staged = item.clone();
        if (!exactCopies(item, original, staged, false)) {
            report.failure();
            return false;
        }
        ItemDoctorReport stagedReport = new ItemDoctorReport(this.repair);
        boolean changed = this.models.inspectItem(staged, stagedReport);
        boolean applied = false;
        boolean writing = false;
        try {
            if (this.repair && changed && stagedReport.getFailures() == 0L) {
                this.backup.save(identity, verifiedCopy(original, item, staged));
                var prepared = staged.getItemMeta();
                if (!sameNumericSlot(original, item)) {
                    throw new IOException("Item changed during resource-pack backup");
                }
                writing = true;
                if (!item.setItemMeta(prepared)) {
                    throw new IOException("The server rejected repaired item metadata");
                }
                writing = false;
                if (!sameNumericSlot(staged, item)) {
                    throw new IOException("Prepared item metadata could not be verified");
                }
                applied = true;
            }
        } catch (NumericPhysicalJournal.SlotChanged changedDuringBackup) {
            // No write was attempted. publishPhysical counts one deferral without logging each moving stack.
            return false;
        } catch (IOException | LinkageError | RuntimeException failure) {
            // A rejected or interrupted setter may have installed our change or a different plugin's update.
            // Only compensate an exact match while this write is still unresolved.
            if (writing) {
                try {
                    var restore = original.getItemMeta();
                    if (sameNumericSlot(staged, item)
                            && (!item.setItemMeta(restore) || !sameNumericSlot(original, item))) {
                        throw new IOException("Item metadata restoration could not be verified");
                    }
                } catch (IOException | RuntimeException | LinkageError rollbackFailure) {
                    if (failure != rollbackFailure) failure.addSuppressed(rollbackFailure);
                }
            }
            report.failure();
            Slimefun.logger()
                    .log(Level.WARNING, "Resource-pack Doctor could not verify an item backup or repair.", failure);
        }
        report.mergeItemModels(stagedReport, applied);
        return applied;
    }

    /** Owner-scoped numeric cursor repair, including preview and deferred callbacks. */
    void inspectNumericCursor(Player player, ItemDoctorReport report, BooleanSupplier authorized) {
        inspectOwnedNumericStack(
                () -> authorized.getAsBoolean()
                        && DoctorPhysicalInventoryAccess.canInspectEntity(
                                player, Slimefun.getSchedulerService()::isOwnedByCurrentRegion)
                        && player.isOnline(),
                player::getItemOnCursor,
                player::setItemOnCursor,
                report,
                "player:" + player.getUniqueId() + ":cursor");
    }

    /** Never mutate an entity after its ownership or validity has been lost. */
    void inspectNumericDropped(Item item, ItemDoctorReport report, BooleanSupplier authorized) {
        inspectOwnedNumericStack(
                () -> authorized.getAsBoolean()
                        && DoctorPhysicalInventoryAccess.canInspectEntity(
                                item, Slimefun.getSchedulerService()::isOwnedByCurrentRegion),
                item::getItemStack,
                item::setItemStack,
                report,
                "entity:" + item.getUniqueId());
    }

    boolean inspectOwnedNumericStack(
            BooleanSupplier owner,
            Supplier<ItemStack> read,
            Consumer<ItemStack> write,
            ItemDoctorReport report,
            String identity) {
        return isNumericRefresh() && inspectOwnedStack(owner, read, write, report, identity);
    }

    /**
     * Detached preparation, durable journal, exact owner/slot revalidation and
     * readback for all frame operations and numeric inventory slots. Never compensate
     * an unattempted write or overwrite a foreign replacement during recovery.
     */
    private boolean inspectOwnedStack(
            BooleanSupplier owner,
            Supplier<ItemStack> read,
            Consumer<ItemStack> write,
            ItemDoctorReport report,
            String identity) {
        return inspectOwnedStack(owner, read, write, report, identity, this::inspectItem, false);
    }

    private static boolean matchesSlot(boolean portable, ItemStack expected, ItemStack actual) {
        return portable ? PortableQuantumUpdate.exact(expected, actual) : sameNumericSlot(expected, actual);
    }

    private static boolean inspectOwnedStack(
            BooleanSupplier owner,
            Supplier<ItemStack> read,
            Consumer<ItemStack> write,
            ItemDoctorReport report,
            String identity,
            OwnedVisit visit,
            boolean portable) {
        ItemDoctorReport staged = null;
        ItemStack live = null;
        ItemStack original = null;
        ItemStack candidate = null;
        boolean writing = false;
        boolean applied = false;
        try {
            if (!owner.getAsBoolean()) return false;
            live = read.get();
            if (!owner.getAsBoolean() || live == null || live.getType().isAir() || live.getAmount() <= 0) return false;
            staged = new ItemDoctorReport(report.isRepairMode());
            original = live.clone();
            candidate = original == null ? null : original.clone();
            if (!exactCopies(live, original, candidate, portable)) {
                throw new IOException("Owned item could not be detached");
            }
            if (!visit.inspect(candidate, staged, identity)) return false;
            ItemStack replacement = verifiedCopy(candidate, live, original, portable);
            if (original.getType() != candidate.getType()
                    || original.getAmount() != candidate.getAmount()
                    || sameNumericSlot(original, candidate)
                    || !owner.getAsBoolean()
                    || !matchesSlot(portable, original, read.get())
                    || !owner.getAsBoolean()) {
                throw new IOException("Owned item changed before metadata publication");
            }
            writing = true;
            write.accept(replacement);
            writing = false;
            if (!owner.getAsBoolean() || !matchesSlot(portable, candidate, read.get()) || !owner.getAsBoolean()) {
                throw new IOException("Owned item rejected the prepared metadata");
            }
            applied = true;
        } catch (IOException | RuntimeException | LinkageError failure) {
            try {
                // Only an interrupted setter can need compensation. After it returns, lost ownership
                // or a failed readback ends this visit. A later matching stack may belong to someone else.
                if (writing
                        && owner.getAsBoolean()
                        && matchesSlot(portable, candidate, read.get())
                        && owner.getAsBoolean()) {
                    ItemStack restore = verifiedCopy(original, live, candidate, portable);
                    // An addon clone can itself trigger a transfer. Check again after preparing the copy.
                    if (!owner.getAsBoolean()
                            || !matchesSlot(portable, candidate, read.get())
                            || !owner.getAsBoolean()) {
                        throw new IOException("Owned item changed before restoration");
                    }
                    write.accept(restore);
                    if (!owner.getAsBoolean()
                            || !matchesSlot(portable, original, read.get())
                            || !owner.getAsBoolean()) {
                        throw new IOException("Owned item restoration could not be verified");
                    }
                }
            } catch (IOException | RuntimeException | LinkageError rollbackFailure) {
                if (failure != rollbackFailure) failure.addSuppressed(rollbackFailure);
            }
            report.failure();
            Slimefun.logger().log(Level.WARNING, "Resource-pack Doctor deferred an owned item.", failure);
        } finally {
            if (staged != null) report.mergeItemModels(staged, applied);
        }
        return applied;
    }

    /**
     * Explicit resource-pack maintenance only, on the frame's owning entity thread.
     * GlowItemFrame extends ItemFrame. Do not touch the frame's rotation, flags,
     * attachment, PDC or drop chance. The same journal guards the contained stack.
     */
    void inspectFrame(ItemFrame frame, ItemDoctorReport report, BooleanSupplier authorized) {
        BooleanSupplier owner = new BooleanSupplier() {
            private boolean lost;

            @Override
            public boolean getAsBoolean() {
                if (!lost && (!authorized.getAsBoolean() || !frame.isValid())) {
                    lost = true;
                    report.itemModelOwnerDeferred(false);
                }
                return !lost;
            }
        };
        if (!owner.getAsBoolean()) return;
        inspectOwnedStack(
                owner, frame::getItem, item -> frame.setItem(item, false), report, "frame:" + frame.getUniqueId());
    }

    String inventoryIdentity(Inventory inventory) {
        InventoryHolder holder = inventory.getHolder();
        if (holder instanceof Player) {
            Player player = (Player) holder;
            return "player:" + String.valueOf(player.getUniqueId()) + ":" + String.valueOf(inventory.getType());
        }
        if (holder instanceof Entity) {
            Entity entity = (Entity) holder;
            return "entity:" + String.valueOf(entity.getUniqueId()) + ":" + String.valueOf(inventory.getType());
        }
        Location location = inventory.getLocation();
        if (location != null && location.getWorld() != null) {
            return "block:" + String.valueOf(location.getWorld().getUID()) + ":" + location.getBlockX() + ":"
                    + location.getBlockY() + ":" + location.getBlockZ();
        }
        return "inventory:" + String.valueOf(inventory.getType()) + ":" + System.identityHashCode(inventory);
    }

    @FunctionalInterface
    static interface BeforeChange {
        public void save(String var1, ItemStack var2) throws IOException;
    }
}
