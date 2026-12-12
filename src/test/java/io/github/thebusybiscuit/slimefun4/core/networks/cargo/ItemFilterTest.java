package io.github.thebusybiscuit.slimefun4.core.networks.cargo;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.xzavier0722.mc.plugin.slimefun4.storage.callback.IAsyncReadCallback;
import com.xzavier0722.mc.plugin.slimefun4.storage.controller.ASlimefunDataContainer;
import com.xzavier0722.mc.plugin.slimefun4.storage.controller.BlockDataController;
import com.xzavier0722.mc.plugin.slimefun4.storage.controller.InventoryReadTestPlugin;
import com.xzavier0722.mc.plugin.slimefun4.storage.controller.SlimefunBlockData;
import com.xzavier0722.mc.plugin.slimefun4.storage.util.StorageCacheUtils;
import io.github.thebusybiscuit.slimefun4.api.items.SlimefunItem;
import io.github.thebusybiscuit.slimefun4.core.config.SlimefunDatabaseManager;
import io.github.thebusybiscuit.slimefun4.core.services.scheduling.SlimefunScheduler;
import io.github.thebusybiscuit.slimefun4.implementation.Slimefun;
import io.github.thebusybiscuit.slimefun4.implementation.items.cargo.CargoNode;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.IntConsumer;
import me.mrCookieSlime.Slimefun.api.inventory.BlockMenu;
import net.kyori.adventure.text.Component;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.block.Block;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockbukkit.mockbukkit.MockBukkit;
import org.mockbukkit.mockbukkit.ServerMock;
import org.mockito.MockedStatic;

/** Exercises the actual snapshot update and predicate with controlled owner/storage/menu boundaries. */
class ItemFilterTest {
    private ServerMock server;
    private InventoryReadTestPlugin fixture;

    @BeforeEach
    void setUp() {
        server = MockBukkit.mock();
        server.addSimpleWorld("cargo");
        fixture = new InventoryReadTestPlugin(server);
    }

    @AfterEach
    void tearDown() {
        try {
            if (fixture != null) fixture.close();
        } finally {
            MockBukkit.unmock();
        }
    }

    @Test
    void busyNoMatchFilterReadsSubjectMaterialOnceWithoutReadingMetadata() {
        var filter = filter(
                false,
                false,
                List.of(
                        new ItemStack(Material.STONE),
                        new ItemStack(Material.COAL),
                        new ItemStack(Material.IRON_INGOT),
                        new ItemStack(Material.GOLD_INGOT),
                        new ItemStack(Material.COPPER_INGOT),
                        new ItemStack(Material.REDSTONE),
                        new ItemStack(Material.LAPIS_LAZULI),
                        new ItemStack(Material.EMERALD),
                        new ItemStack(Material.AMETHYST_SHARD)));
        var subject = new CountingItem(Material.DIAMOND);

        // Operation counts are deterministic; elapsed-time thresholds would depend on the CI host.
        for (int i = 0; i < 100_000; i++) {
            assertFalse(filter.test(subject));
        }
        assertEquals(100_000, subject.typeReads);
        assertEquals(0, subject.metaReads);
    }

    @Test
    void duplicateMaterialsKeepTheLaterMetadataMatchAndReadSubjectMetaOnce() {
        var first = named(Material.DIAMOND, "first", "first lore");
        var later = named(Material.DIAMOND, "wanted", "wanted lore");
        var filter = filter(false, true, List.of(first, first, first, first, first, first, first, first, later));
        var subject = new CountingItem(Material.DIAMOND);
        subject.setItemMeta(later.getItemMeta());
        subject.reset();

        assertTrue(filter.test(subject));
        assertEquals(1, subject.metaReads);
        assertEquals(later.getItemMeta(), subject.getItemMeta());
    }

    @Test
    void whitelistBlacklistLoreAndDirtyStateKeepTheirExistingResults() {
        var template = named(Material.DIAMOND, "same", "original lore");
        var changedLore = named(Material.DIAMOND, "same", "different lore");
        assertTrue(filter(false, false, List.of(template)).test(changedLore));
        assertFalse(filter(false, true, List.of(template)).test(changedLore));
        assertFalse(filter(true, false, List.of(template)).test(changedLore));
        assertTrue(filter(true, true, List.of(template)).test(changedLore));
        assertFalse(filter(false, false, List.of()).test(template));
        assertTrue(filter(true, false, List.of()).test(template));
        var dirty = filter(true, false, List.of(template));
        dirty.markDirty();
        assertFalse(dirty.test(new ItemStack(Material.COAL)));
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void partialCaptureNeverPublishesEitherFilterModeAndLogsOncePerGeneration(boolean blacklist) {
        var failure = new IllegalStateException("controlled filter slot failure");
        try (var state = new UpdateFixture(
                blacklist, false, List.of(new ItemStack(Material.STONE), new ItemStack(Material.DIAMOND)))) {
            state.onSlotRead.set(slot -> {
                if (slot == state.slots[1]) throw failure;
            });
            var filter = new ItemFilter(state.block);

            for (int attempt = 0; attempt < 20; attempt++) {
                filter.update(state.block);
                assertTrue(filter.isDirty());
                assertFalse(filter.test(new ItemStack(Material.STONE)));
                assertFalse(filter.test(new ItemStack(Material.DIAMOND)));
                assertFalse(filter.test(new ItemStack(Material.COAL)));
            }
            verify(state.item, times(1)).error(anyString(), same(failure));

            state.onSlotRead.set(slot -> {});
            filter.update(state.block);
            assertFalse(filter.isDirty());
            assertEquals(!blacklist, filter.test(new ItemStack(Material.STONE)));
            assertEquals(!blacklist, filter.test(new ItemStack(Material.DIAMOND)));
            assertEquals(blacklist, filter.test(new ItemStack(Material.COAL)));

            filter.markDirty();
            state.onSlotRead.set(slot -> {
                throw failure;
            });
            filter.update(state.block);
            assertTrue(filter.isDirty());
            assertFalse(filter.test(new ItemStack(Material.COAL)));
            verify(state.item, times(2)).error(anyString(), same(failure));
        }
    }

    @Test
    void insufficientMenuStaysDirtyWithoutRepeatingItsWarningOnEveryTick() {
        try (var state = new UpdateFixture(true, false, List.of())) {
            state.inventorySize.set(state.slots[state.slots.length - 1]);
            var filter = new ItemFilter(state.block);
            for (int attempt = 0; attempt < 20; attempt++) {
                filter.update(state.block);
                assertTrue(filter.isDirty());
                assertFalse(filter.test(new ItemStack(Material.DIAMOND)));
            }
            verify(state.item, times(1)).warn(anyString());
            verify(state.menu, never()).getItemInSlot(anyInt());

            state.inventorySize.set(54);
            filter.update(state.block);
            assertFalse(filter.isDirty());
            assertTrue(filter.test(new ItemStack(Material.DIAMOND)));

            filter.markDirty();
            state.inventorySize.set(state.slots[state.slots.length - 1]);
            filter.update(state.block);
            verify(state.item, times(2)).warn(anyString());
        }
    }

    @Test
    void invalidationDuringMenuCaptureCannotRestoreTheOldGeneration() {
        try (var state = new UpdateFixture(true, false, List.of(new ItemStack(Material.DIAMOND)))) {
            state.owned.set(false);
            var filter = new ItemFilter(state.block);
            state.owned.set(true);
            var invalidated = new AtomicBoolean();
            state.onSlotRead.set(slot -> {
                if (invalidated.compareAndSet(false, true)) filter.markDirty();
            });

            filter.update(state.block);
            assertTrue(invalidated.get());
            assertTrue(filter.isDirty());
            assertFalse(filter.test(new ItemStack(Material.COAL)));

            state.onSlotRead.set(slot -> {});
            filter.update(state.block);
            assertFalse(filter.isDirty());
            assertTrue(filter.test(new ItemStack(Material.COAL)));
        }
    }

    @Test
    void invalidationDuringMatchingRejectsAnOtherwisePositiveResult() {
        var filter = filter(true, false, List.of(new ItemStack(Material.STONE)));
        var armed = new AtomicBoolean();
        var matchingReads = new AtomicInteger();
        var subject = new ItemStack(Material.COAL) {
            @Override
            public Material getType() {
                if (armed.get()) {
                    matchingReads.incrementAndGet();
                    filter.markDirty();
                }
                return super.getType();
            }
        };

        assertFalse(filter.isDirty());
        armed.set(true);
        assertFalse(filter.test(subject));
        assertEquals(1, matchingReads.get());
        assertTrue(filter.isDirty());
    }

    @ParameterizedTest
    @ValueSource(strings = {"region", "menu", "owner", "incomplete", "removal"})
    void ownershipOrReadinessChangeDuringCapturePreventsPublication(String change) {
        try (var state = new UpdateFixture(true, false, List.of(new ItemStack(Material.DIAMOND)))) {
            state.owned.set(false);
            var filter = new ItemFilter(state.block);
            state.owned.set(true);
            state.onSlotRead.set(slot -> {
                if (slot != state.slots[state.slots.length - 1]) return;
                switch (change) {
                    case "region" -> state.owned.set(false);
                    case "menu" -> state.currentMenu.set(mock(BlockMenu.class));
                    case "owner" -> state.currentOwner.set(state.newOwner());
                    case "incomplete" -> state.blocked.set(true);
                    case "removal" -> state.pendingRemoval.set(true);
                    default -> fail(change);
                }
            });

            filter.update(state.block);
            assertTrue(filter.isDirty(), change);
            assertFalse(filter.test(new ItemStack(Material.COAL)), change);
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void incompleteHydrationOrPendingRemovalNeverReadsTheMenu(boolean pendingRemoval) {
        try (var state = new UpdateFixture(true, false, List.of())) {
            state.pendingRemoval.set(pendingRemoval);
            state.blocked.set(!pendingRemoval);
            var filter = new ItemFilter(state.block);

            assertTrue(filter.isDirty());
            assertFalse(filter.test(new ItemStack(Material.DIAMOND)));
            verifyNoInteractions(state.menu);
        }
    }

    @Test
    void captureOwnsItsItemMetadataAndDoesNotFollowLaterMenuMutations() {
        var item = named(Material.DIAMOND, "before", "old lore");
        var original = item.clone();
        try (var state = new UpdateFixture(false, true, List.of(item))) {
            var filter = new ItemFilter(state.block);
            var changed = item.getItemMeta();
            changed.displayName(Component.text("after"));
            changed.lore(List.of(Component.text("new lore")));
            item.setItemMeta(changed);
            state.contents[state.slots[0]] = new ItemStack(Material.COAL);

            assertTrue(filter.test(original));
            assertFalse(filter.test(item));
            assertFalse(filter.test(new ItemStack(Material.COAL)));
        }
    }

    @Test
    void databaseCallbackOnlySignalsReadinessAndNextOwnerTickCapturesTheMenu() {
        try (var state = new UpdateFixture(true, false, List.of())) {
            state.loaded.set(false);
            var filter = new ItemFilter(state.block);
            for (int tick = 0; tick < 5; tick++) filter.update(state.block);
            assertEquals(1, state.loadRequests.get());
            assertTrue(filter.isDirty());
            verifyNoInteractions(state.menu);

            // Legacy loaded=true alone is not a completed inventory hydration receipt.
            state.loaded.set(true);
            state.blocked.set(true);
            filter.update(state.block);
            verifyNoInteractions(state.menu);
            assertTrue(filter.isDirty());

            state.owned.set(false);
            state.blocked.set(false);
            state.callbacks.get(0).onResult(state.data);
            verifyNoInteractions(state.menu);
            assertTrue(filter.isDirty());
            filter.update(state.block);
            verifyNoInteractions(state.menu);

            state.owned.set(true);
            filter.update(state.block);
            assertFalse(filter.isDirty());
            assertTrue(filter.test(new ItemStack(Material.DIAMOND)));
        }
    }

    @Test
    void staleCallbackCannotReleaseAReplacementOwnersPendingRequest() {
        try (var state = new UpdateFixture(true, false, List.of())) {
            state.loaded.set(false);
            var filter = new ItemFilter(state.block);
            var oldCallback = state.callbacks.get(0);
            var replacement = state.newOwner();
            state.currentOwner.set(replacement);
            filter.update(state.block);
            assertEquals(2, state.loadRequests.get());

            oldCallback.onResult(state.data);
            filter.update(state.block);
            assertEquals(2, state.loadRequests.get(), "The replacement request must remain reserved");
            verifyNoInteractions(state.menu);

            state.loaded.set(true);
            state.callbacks.get(1).onResult(replacement);
            assertTrue(filter.isDirty(), "A callback must not publish from its execution context");
            filter.update(state.block);
            assertFalse(filter.isDirty());

            filter.markDirty();
            state.loaded.set(false);
            filter.update(state.block);
            assertEquals(3, state.loadRequests.get());
            oldCallback.onResultNotFound();
            filter.update(state.block);
            assertEquals(3, state.loadRequests.get(), "Even a duplicate obsolete callback cannot clear a new token");
        }
    }

    @Test
    void rejectedReadSubmissionCanRetryWithoutLeavingTheRequestLatched() {
        try (var state = new UpdateFixture(true, false, List.of())) {
            state.loaded.set(false);
            state.owned.set(false);
            var filter = new ItemFilter(state.block);
            state.owned.set(true);
            var rejected = new RejectedExecutionException("controlled rejection");
            state.submissionFailure.set(rejected);

            assertSame(rejected, assertThrows(RejectedExecutionException.class, () -> filter.update(state.block)));
            assertTrue(filter.isDirty());
            assertFalse(filter.test(new ItemStack(Material.DIAMOND)));
            filter.update(state.block);
            assertEquals(2, state.loadRequests.get());
            assertEquals(1, state.callbacks.size());

            state.loaded.set(true);
            state.callbacks.get(0).onResult(state.data);
            filter.update(state.block);
            assertFalse(filter.isDirty());
        }
    }

    @Test
    void missingReadResultMayRetryButNeverPublishesAFilter() {
        try (var state = new UpdateFixture(true, false, List.of())) {
            state.loaded.set(false);
            var filter = new ItemFilter(state.block);
            state.callbacks.get(0).onResultNotFound();
            assertTrue(filter.isDirty());
            assertFalse(filter.test(new ItemStack(Material.DIAMOND)));
            filter.update(state.block);
            assertEquals(2, state.loadRequests.get());
            verifyNoInteractions(state.menu);
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"storage", "menu", "item"})
    void unavailableOwnerStateRemainsDirtyAndDeniesRouting(String missing) {
        try (var state = new UpdateFixture(true, false, List.of())) {
            switch (missing) {
                case "storage" -> state.currentOwner.set(null);
                case "menu" -> state.currentMenu.set(null);
                case "item" -> Slimefun.getRegistry().getSlimefunItemIds().remove(UpdateFixture.ID);
                default -> fail(missing);
            }
            var filter = new ItemFilter(state.block);
            assertTrue(filter.isDirty());
            assertFalse(filter.test(new ItemStack(Material.DIAMOND)));
            verify(state.menu, never()).getItemInSlot(anyInt());
        }
    }

    @Test
    void nonFilteringCargoNodeRetainsItsAllowAllBehaviorWithoutReadingSlots() {
        try (var state = new UpdateFixture(false, true, List.of(new ItemStack(Material.STONE)))) {
            when(((CargoNode) state.item).hasItemFilter()).thenReturn(false);
            var filter = new ItemFilter(state.block);
            assertFalse(filter.isDirty());
            assertTrue(filter.test(new ItemStack(Material.STONE)));
            assertTrue(filter.test(new ItemStack(Material.DIAMOND)));
            verify(state.menu, never()).getItemInSlot(anyInt());
        }
    }

    private ItemFilter filter(boolean rejectOnMatch, boolean checkLore, List<ItemStack> items) {
        try (var state = new UpdateFixture(rejectOnMatch, checkLore, items)) {
            var filter = new ItemFilter(state.block);
            assertFalse(filter.isDirty(), "The real update must produce the predicate snapshot");
            return filter;
        }
    }

    private static ItemStack named(Material type, String name, String lore) {
        var item = new ItemStack(type);
        var meta = item.getItemMeta();
        meta.displayName(Component.text(name));
        meta.lore(List.of(Component.text(lore)));
        item.setItemMeta(meta);
        return item;
    }

    private final class UpdateFixture implements AutoCloseable {
        private static final String ID = "CARGO_FILTER_UPDATE_TEST";
        private final Block block = server.getWorld("cargo").getBlockAt(0, 64, 0);
        private final Location location = block.getLocation();
        private final int[] slots = CargoUtils.getFilteringSlots();
        private final ItemStack[] contents = new ItemStack[54];
        private final AtomicBoolean owned = new AtomicBoolean(true);
        private final AtomicBoolean loaded = new AtomicBoolean(true);
        private final AtomicBoolean blocked = new AtomicBoolean();
        private final AtomicBoolean pendingRemoval = new AtomicBoolean();
        private final AtomicReference<String> filterType = new AtomicReference<>();
        private final AtomicReference<String> filterLore = new AtomicReference<>();
        private final AtomicInteger inventorySize = new AtomicInteger(54);
        private final AtomicInteger loadRequests = new AtomicInteger();
        private final AtomicReference<RuntimeException> submissionFailure = new AtomicReference<>();
        private final AtomicReference<IntConsumer> onSlotRead = new AtomicReference<>(slot -> {});
        private final List<IAsyncReadCallback<ASlimefunDataContainer>> callbacks = new ArrayList<>();
        private final Inventory inventory = mock(Inventory.class);
        private final BlockMenu menu = mock(BlockMenu.class);
        private final AtomicReference<BlockMenu> currentMenu = new AtomicReference<>(menu);
        private final SlimefunBlockData data = newOwner();
        private final AtomicReference<ASlimefunDataContainer> currentOwner = new AtomicReference<>(data);
        private final SlimefunItem item =
                mock(SlimefunItem.class, withSettings().extraInterfaces(CargoNode.class));
        private final BlockDataController controller = mock(BlockDataController.class);
        private final SlimefunDatabaseManager database = mock(SlimefunDatabaseManager.class);
        private final SlimefunScheduler scheduler = mock(SlimefunScheduler.class);
        private final MockedStatic<StorageCacheUtils> storage;
        private final MockedStatic<Slimefun> slimefun;

        private UpdateFixture(boolean rejectOnMatch, boolean checkLore, List<ItemStack> items) {
            assertTrue(items.size() <= slots.length);
            for (int i = 0; i < items.size(); i++) contents[slots[i]] = items.get(i);
            filterType.set(rejectOnMatch ? "blacklist" : "whitelist");
            filterLore.set(checkLore ? "true" : "false");
            when(item.getId()).thenReturn(ID);
            when(((CargoNode) item).hasItemFilter()).thenReturn(true);
            Slimefun.getRegistry().getSlimefunItemIds().put(ID, item);
            when(inventory.getSize()).thenAnswer(call -> inventorySize.get());
            when(menu.toInventory()).thenReturn(inventory);
            when(menu.getItemInSlot(anyInt())).thenAnswer(call -> {
                int slot = call.getArgument(0);
                onSlotRead.get().accept(slot);
                return contents[slot];
            });
            when(database.getBlockDataController()).thenReturn(controller);
            when(controller.isInventoryMutationBlocked(location)).thenAnswer(call -> blocked.get());
            when(scheduler.isOwnedByCurrentRegion(location)).thenAnswer(call -> owned.get());
            doAnswer(call -> {
                        loadRequests.incrementAndGet();
                        var failure = submissionFailure.getAndSet(null);
                        if (failure != null) throw failure;
                        callbacks.add(call.getArgument(1));
                        return null;
                    })
                    .when(controller)
                    .loadDataAsync(any(ASlimefunDataContainer.class), any());
            storage = mockStatic(StorageCacheUtils.class);
            storage.when(() -> StorageCacheUtils.getDataContainer(location)).thenAnswer(call -> currentOwner.get());
            slimefun = mockStatic(Slimefun.class, CALLS_REAL_METHODS);
            slimefun.when(Slimefun::getSchedulerService).thenReturn(scheduler);
            slimefun.when(Slimefun::getDatabaseManager).thenReturn(database);
        }

        private SlimefunBlockData newOwner() {
            var owner = mock(SlimefunBlockData.class);
            when(owner.getSfId()).thenReturn(ID);
            when(owner.isDataLoaded()).thenAnswer(call -> loaded.get());
            when(owner.isPendingRemove()).thenAnswer(call -> pendingRemoval.get());
            when(owner.getBlockMenu()).thenAnswer(call -> currentMenu.get());
            when(owner.getData("filter-type")).thenAnswer(call -> filterType.get());
            when(owner.getData("filter-lore")).thenAnswer(call -> filterLore.get());
            return owner;
        }

        @Override
        public void close() {
            try {
                Slimefun.getRegistry().getSlimefunItemIds().remove(ID, item);
                slimefun.close();
            } finally {
                storage.close();
            }
        }
    }

    private static final class CountingItem extends ItemStack {
        private int typeReads;
        private int metaReads;

        private CountingItem(Material type) {
            super(type);
            reset();
        }

        private void reset() {
            typeReads = 0;
            metaReads = 0;
        }

        @Override
        public Material getType() {
            typeReads++;
            return super.getType();
        }

        @Override
        public ItemMeta getItemMeta() {
            metaReads++;
            return super.getItemMeta();
        }
    }
}
