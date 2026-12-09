package io.github.thebusybiscuit.slimefun4.core.networks.cargo;

import com.xzavier0722.mc.plugin.slimefun4.storage.callback.IAsyncReadCallback;
import com.xzavier0722.mc.plugin.slimefun4.storage.controller.ASlimefunDataContainer;
import com.xzavier0722.mc.plugin.slimefun4.storage.controller.SlimefunBlockData;
import com.xzavier0722.mc.plugin.slimefun4.storage.controller.SlimefunUniversalData;
import com.xzavier0722.mc.plugin.slimefun4.storage.util.StorageCacheUtils;
import io.github.thebusybiscuit.slimefun4.api.items.SlimefunItem;
import io.github.thebusybiscuit.slimefun4.core.debug.Debug;
import io.github.thebusybiscuit.slimefun4.core.debug.TestCase;
import io.github.thebusybiscuit.slimefun4.implementation.Slimefun;
import io.github.thebusybiscuit.slimefun4.implementation.items.cargo.CargoNode;
import io.github.thebusybiscuit.slimefun4.utils.SlimefunUtils;
import io.github.thebusybiscuit.slimefun4.utils.itemstack.ItemStackWrapper;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Predicate;
import javax.annotation.Nonnull;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.block.Block;
import org.bukkit.inventory.ItemStack;

/**
 * The {@link ItemFilter} is a performance-optimization for our {@link CargoNet}.
 * It is a snapshot of a cargo node's configuration.
 *
 * @author TheBusyBiscuit
 * @see CargoNet
 * @see CargoNetworkTask
 *
 */
class ItemFilter implements Predicate<ItemStack> {

    private record Snapshot(List<ItemStackWrapper> items, boolean rejectOnMatch, boolean checkLore) {
        private Snapshot {
            items = List.copyOf(items);
        }
    }

    private record LoadRequest(ASlimefunDataContainer owner) {}

    private final CargoFilterPublication<Snapshot> publication = new CargoFilterPublication<>();
    private final AtomicReference<LoadRequest> loading = new AtomicReference<>();
    private final AtomicReference<CargoFilterPublication.State<Snapshot>> reportedFailure = new AtomicReference<>();

    /**
     * This creates a new {@link ItemFilter} for the given {@link Block}.
     * This will copy all settings from that {@link Block} to this filter.
     *
     * @param b The {@link Block}
     */
    public ItemFilter(@Nonnull Block b) {
        update(b);
    }

    /**
     * This updates or refreshes the {@link ItemFilter} to copy the settings
     * from the given {@link Block}. It takes a new snapshot.
     *
     * @param b The {@link Block}
     */
    public void update(@Nonnull Block b) {
        var generation = publication.current();
        Location location = b.getLocation();
        if (generation.snapshot() != null || !Slimefun.getSchedulerService().isOwnedByCurrentRegion(location)) {
            return;
        }

        var data = StorageCacheUtils.getDataContainer(location);
        if (data == null || data.isPendingRemove()) {
            return;
        }
        if (data.isDataLoaded()) {
            if (!Slimefun.getDatabaseManager().getBlockDataController().isInventoryMutationBlocked(location)) {
                update(location, data, generation);
            }
        } else {
            var previous = loading.get();
            if (previous != null && previous.owner() == data) {
                return;
            }
            var request = new LoadRequest(data);
            if (!loading.compareAndSet(previous, request)) {
                return;
            }
            try {
                Slimefun.getDatabaseManager().getBlockDataController().loadDataAsync(data, new IAsyncReadCallback<>() {
                    @Override
                    public void onResult(ASlimefunDataContainer result) {
                        // Database callbacks only signal readiness. Read the menu on a later owner tick.
                        loading.compareAndSet(request, null);
                    }

                    @Override
                    public void onResultNotFound() {
                        loading.compareAndSet(request, null);
                    }
                });
            } catch (RuntimeException | LinkageError failure) {
                loading.compareAndSet(request, null);
                throw failure;
            }
        }
    }

    private void update(
            Location location, ASlimefunDataContainer data, CargoFilterPublication.State<Snapshot> generation) {
        SlimefunItem item = SlimefunItem.getById(data.getSfId());
        var menu =
                data instanceof SlimefunBlockData sbd ? sbd.getBlockMenu() : ((SlimefunUniversalData) data).getMenu();

        // An incomplete or retired owner is not an empty, permissive filter.
        if (!(item instanceof CargoNode node) || menu == null) {
            return;
        }

        try {
            Snapshot prepared;
            if (!node.hasItemFilter()) {
                prepared = new Snapshot(List.of(), true, false);
            } else {
                int[] slots = CargoUtils.getFilteringSlots();
                int inventorySize = menu.toInventory().getSize();
                if (inventorySize <= slots[slots.length - 1]) {
                    if (shouldReportFailure(generation)) {
                        item.warn("Cargo Node was marked as a 'filtering' node but has an insufficient inventory size"
                                + " ("
                                + inventorySize
                                + ")");
                    }
                    return;
                }

                List<ItemStackWrapper> items = new ArrayList<>(slots.length);
                boolean checkLore = Objects.equals(data.getData("filter-lore"), "true");
                boolean rejectOnMatch = !Objects.equals(data.getData("filter-type"), "whitelist");
                for (int slot : slots) {
                    ItemStack stack = menu.getItemInSlot(slot);
                    if (stack != null && stack.getType() != Material.AIR) {
                        items.add(ItemStackWrapper.wrap(stack));
                    }
                }
                prepared = new Snapshot(items, rejectOnMatch, checkLore);
            }

            // Never publish a partial snapshot or one captured from a replaced menu.
            if (!Slimefun.getSchedulerService().isOwnedByCurrentRegion(location)
                    || StorageCacheUtils.getDataContainer(location) != data
                    || !data.isDataLoaded()
                    || data.isPendingRemove()
                    || Slimefun.getDatabaseManager().getBlockDataController().isInventoryMutationBlocked(location)) {
                return;
            }
            var currentMenu = data instanceof SlimefunBlockData sbd
                    ? sbd.getBlockMenu()
                    : ((SlimefunUniversalData) data).getMenu();
            if (menu == currentMenu) {
                publication.publish(generation, prepared);
            }
        } catch (Exception | LinkageError failure) {
            // Keep the generation dirty: no partial blacklist may allow items through.
            if (shouldReportFailure(generation)) {
                item.error("Something went wrong while updating the ItemFilter for this cargo node.", failure);
            }
        }
    }

    private boolean shouldReportFailure(CargoFilterPublication.State<Snapshot> generation) {
        return publication.isCurrent(generation) && reportedFailure.getAndSet(generation) != generation;
    }

    /**
     * Whether this {@link ItemFilter} is outdated and needs to be refreshed.
     *
     * @return Whether the filter is outdated.
     */
    public boolean isDirty() {
        return publication.current().snapshot() == null;
    }

    /**
     * This marks this {@link ItemFilter} as dirty / outdated.
     */
    public void markDirty() {
        publication.invalidate();
    }

    @Override
    public boolean test(@Nonnull ItemStack item) {
        var generation = publication.current();
        Snapshot snapshot = generation.snapshot();
        return snapshot != null && matches(snapshot, item) && publication.isCurrent(generation);
    }

    private boolean matches(Snapshot snapshot, ItemStack item) {
        List<ItemStackWrapper> items = snapshot.items();
        boolean rejectOnMatch = snapshot.rejectOnMatch();
        boolean checkLore = snapshot.checkLore();
        Debug.log(TestCase.CARGO_INPUT_TESTING, "ItemFilter#test({})", item);
        /*
         * An empty Filter does not need to be iterated over.
         * We can just return our default value in this scenario.
         */
        if (items.isEmpty()) {
            return rejectOnMatch;
        }

        // The amount of potential matches with that item.
        int potentialMatches = 0;
        Material subjectType = item.getType();

        /*
         * This is a first check for materials to see if we might even have any match.
         * If there is no potential match then we won't need to perform the quite
         * intense operation .getItemMeta()
         */
        for (ItemStackWrapper stack : items) {
            if (stack.getType() == subjectType) {
                // We found a potential match based on the Material
                potentialMatches++;
                // Only zero, one, or multiple matches matter for wrapper selection.
                // Keep the later comparison pass intact for addon virtual-item handlers.
                if (potentialMatches == 2) {
                    break;
                }
            }
        }

        if (potentialMatches == 0) {
            // If there is no match, we can safely assume the default value
            return rejectOnMatch;
        } else {
            /*
             * If there is more than one potential match, create a wrapper to save
             * performance on the ItemMeta otherwise just use the item directly.
             */
            ItemStack subject = potentialMatches == 1 ? item : ItemStackWrapper.wrap(item);

            /*
             * If there is only one match, we won't need to create a Wrapper
             * and thus only perform .getItemMeta() once
             */
            for (ItemStackWrapper stack : items) {
                if (SlimefunUtils.isItemSimilar(subject, stack, checkLore, false)) {
                    /*
                     * The filter has found a match, we can return the opposite
                     * of our default value. If we exclude items, this is where we
                     * would return false. Otherwise, we return true.
                     */
                    return !rejectOnMatch;
                }
            }

            // If no particular item was matched, we fallback to our default value.
            return rejectOnMatch;
        }
    }
}
