package io.github.thebusybiscuit.slimefun4.core.services.stability;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import javax.annotation.Nullable;
import org.bukkit.Material;
import org.bukkit.block.Container;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.BlockStateMeta;
import org.bukkit.inventory.meta.BundleMeta;
import org.bukkit.inventory.meta.ItemMeta;

/** Never edit child mirrors belonging to the original stack while preparing a model change. */
final class NestedModelItems {
    private NestedModelItems() {}

    // A stacked container has one shared component for every physical copy. Do not
    // apply a child edit to all copies, even if a custom maximum makes the stack legal.
    static boolean deferSharedContents(ItemStack item, @Nullable ItemMeta meta, ItemDoctorReport report) {
        if (item.getAmount() == 1) return false;
        if (meta instanceof BundleMeta bundle && bundle.hasItems()
                || meta instanceof BlockStateMeta block
                        && block.hasBlockState()
                        && block.getBlockState() instanceof Container) {
            report.itemModelReadinessDeferred("stacked container requires individual inspection");
            return true;
        }
        return false;
    }

    static boolean canContainItems(@Nullable ItemMeta meta) {
        return meta instanceof BundleMeta || meta instanceof BlockStateMeta;
    }

    @FunctionalInterface
    interface ChildInspector {
        boolean inspect(@Nullable ItemStack child, ItemDoctorReport report, int depth);
    }

    /**
     * Work exclusively on detached snapshots. A failed child or rejected outer
     * setter makes the enclosing stack ineligible for the journaled publication.
     */
    static boolean inspect(ItemStack item, ItemDoctorReport report, int depth, ChildInspector inspector) {
        ItemMeta meta = item.getItemMeta();
        long failuresBefore = report.getFailures();
        if (meta instanceof BundleMeta bundle && bundle.hasItems()) {
            List<ItemStack> contents = new ArrayList<>();
            boolean changed = false;
            for (ItemStack child : bundle.getItems()) {
                ItemStack copy = copyChild(child, depth);
                changed |= inspector.inspect(copy, report, depth);
                contents.add(copy);
            }
            if (!changed || report.getFailures() != failuresBefore) return false;
            bundle.setItems(contents.stream().map(ItemStack::clone).toList());
            if (!ResourcePackModelExecutor.sameNumericContents(contents, bundle.getItems(), depth)) {
                throw new IllegalStateException("Bundle preparation changed its expected contents");
            }
            publish(item, bundle, depth - 1);
            return true;
        }
        if (meta instanceof BlockStateMeta blockMeta
                && blockMeta.hasBlockState()
                && blockMeta.getBlockState() instanceof Container container) {
            if (DoctorPhysicalInventoryAccess.hasAttachedLootTable(container)) {
                report.itemModelReadinessDeferred("nested container has unresolved loot table");
                return false;
            }
            Inventory inventory = container.getSnapshotInventory();
            List<ItemStack> contents = new ArrayList<>();
            List<Integer> changedSlots = new ArrayList<>();
            report.inventoryScanned();
            for (int slot = 0; slot < inventory.getSize(); slot++) {
                ItemStack copy = copyChild(inventory.getItem(slot), depth);
                if (inspector.inspect(copy, report, depth)) changedSlots.add(slot);
                contents.add(copy);
            }
            if (changedSlots.isEmpty() || report.getFailures() != failuresBefore) return false;
            for (int slot : changedSlots) {
                inventory.setItem(slot, contents.get(slot).clone());
            }
            if (!ResourcePackModelExecutor.sameNumericContents(
                    contents, Arrays.asList(inventory.getContents()), depth)) {
                throw new IllegalStateException("Container preparation changed its expected slots");
            }
            blockMeta.setBlockState(container);
            if (!(blockMeta.getBlockState() instanceof Container prepared)
                    || DoctorPhysicalInventoryAccess.hasAttachedLootTable(prepared)
                    || !ResourcePackModelExecutor.sameNumericContents(
                            contents,
                            Arrays.asList(prepared.getSnapshotInventory().getContents()),
                            depth)) {
                throw new IllegalStateException("Container state rejected the prepared slots");
            }
            publish(item, blockMeta, depth - 1);
            return true;
        }
        return false;
    }

    private static ItemStack copyChild(@Nullable ItemStack child, int depth) {
        if (child == null) return null;
        ItemStack copy = child.clone();
        if (child == copy || !ResourcePackModelExecutor.sameNumericSlot(child, copy, depth)) {
            throw new IllegalStateException("Nested item could not be copied exactly");
        }
        return copy;
    }

    static void publish(ItemStack item, ItemMeta expected) {
        publish(item, expected, 0);
    }

    private static void publish(ItemStack item, ItemMeta expected, int ownerDepth) {
        Material type = item.getType();
        int amount = item.getAmount();
        if (!item.setItemMeta(expected.clone())
                || item.getType() != type
                || item.getAmount() != amount
                || !ResourcePackModelExecutor.sameNumericMeta(expected, item.getItemMeta(), ownerDepth)) {
            throw new IllegalStateException("Nested model metadata publication could not be verified");
        }
    }
}
