package com.xzavier0722.mc.plugin.slimefun4.storage.util;

import io.github.bakedlibs.dough.collections.Pair;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Set;
import javax.annotation.Nonnull;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;
import org.jetbrains.annotations.ApiStatus;

/** An owned inventory baseline; caller mutations must not acknowledge unsaved changes. */
public class InvSnapshot {
    @Nonnull
    private final List<Pair<ItemStack, Integer>> snapshot;

    public InvSnapshot(List<Pair<ItemStack, Integer>> snapshot) {
        this.snapshot = List.copyOf(copySnapshot(snapshot));
    }

    public InvSnapshot(Inventory inventory) {
        this.snapshot = InvStorageUtils.getInvSnapshot(inventory.getContents());
    }

    public InvSnapshot(ItemStack[] list) {
        this.snapshot = InvStorageUtils.getInvSnapshot(list);
    }

    /** Returns an editable detached list of pairs and items, never the saved comparison baseline. */
    @Nonnull
    public List<Pair<ItemStack, Integer>> getSnapshot() {
        return copySnapshot(snapshot);
    }

    /**
     * Owner-thread check after both rounds of cloning. A later slot can reuse a
     * mutable copy or change an earlier one after its per-slot check has passed.
     * Equal but independently owned stacks are valid.
     */
    @ApiStatus.Internal
    public boolean isIndependentDoctorBaseline(@Nonnull ItemStack[] live, @Nonnull ItemStack[] staged) {
        if (live.length != staged.length || staged.length != snapshot.size()) return false;
        var seen = new IdentityHashMap<ItemStack, Boolean>();
        for (var item : live) {
            if (item != null) seen.put(item, Boolean.TRUE);
        }
        for (var item : staged) {
            if (item != null && seen.put(item, Boolean.TRUE) != null) return false;
        }
        for (var entry : snapshot) {
            var item = entry.getFirstValue();
            if (item != null && seen.put(item, Boolean.TRUE) != null) return false;
        }
        return getChangedSlots(staged).isEmpty() && getChangedSlots(live).isEmpty();
    }

    public Set<Integer> getChangedSlots(ItemStack[] item) {
        return InvStorageUtils.getChangedSlots(snapshot, item);
    }

    public Set<Integer> getChangedSlots(Inventory inv) {
        return getChangedSlots(inv.getContents());
    }

    private static List<Pair<ItemStack, Integer>> copySnapshot(List<Pair<ItemStack, Integer>> source) {
        var copy = new ArrayList<Pair<ItemStack, Integer>>(source.size());
        for (var entry : source) {
            ItemStack item = entry.getFirstValue();
            // Preserve the independently recorded amount, including historical non-normalized pairs.
            copy.add(new Pair<>(item == null ? null : item.clone(), entry.getSecondValue()));
        }
        return copy;
    }
}
