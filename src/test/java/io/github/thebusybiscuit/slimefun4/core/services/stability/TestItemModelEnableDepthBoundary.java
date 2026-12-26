package io.github.thebusybiscuit.slimefun4.core.services.stability;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

import com.xzavier0722.mc.plugin.slimefun4.storage.controller.InventoryReadTestPlugin;
import java.lang.reflect.Method;
import java.util.List;
import java.util.Map;
import org.bukkit.Material;
import org.bukkit.block.ShulkerBox;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.BlockStateMeta;
import org.bukkit.inventory.meta.BundleMeta;
import org.bukkit.loot.LootTable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockbukkit.mockbukkit.MockBukkit;

class TestItemModelEnableDepthBoundary {
    private InventoryReadTestPlugin fixture;

    @BeforeEach
    void setUp() {
        fixture = new InventoryReadTestPlugin(MockBukkit.mock());
    }

    @AfterEach
    void tearDown() {
        try {
            fixture.close();
        } finally {
            MockBukkit.unmock();
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void knownEmptyContainerAtBoundaryDoesNotPreventReadiness(boolean repair) throws Exception {
        Boundary boundary = containerBoundary();
        when(boundary.snapshot().isEmpty()).thenReturn(true);

        assertBoundary(boundary.item(), repair, 0L);

        verify(boundary.snapshot()).isEmpty();
        verifyNoMoreInteractions(boundary.snapshot());
        assertNoPublication(boundary);
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void nonemptyContainerRemainsDeferredWithoutInspectingItsChildren(boolean repair) throws Exception {
        Boundary boundary = containerBoundary();
        when(boundary.snapshot().isEmpty()).thenReturn(false);

        assertBoundary(boundary.item(), repair, 1L);

        assertNoPublication(boundary);
        verify(boundary.snapshot(), never()).getContents();
        verify(boundary.snapshot(), never()).getItem(org.mockito.ArgumentMatchers.anyInt());
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void unresolvedLootRemainsDeferredBeforeAnyInventoryAccess(boolean repair) throws Exception {
        Boundary boundary = containerBoundary();
        when(boundary.container().getLootTable()).thenReturn(mock(LootTable.class));

        assertBoundary(boundary.item(), repair, 1L);

        verify(boundary.container(), never()).getSnapshotInventory();
        verifyNoInteractions(boundary.snapshot());
        assertNoPublication(boundary);
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void unavailableSnapshotRemainsDeferred(boolean repair) throws Exception {
        for (int failure = 0; failure < 3; failure++) {
            Boundary boundary = containerBoundary();
            if (failure == 0) {
                when(boundary.container().getSnapshotInventory()).thenReturn(null);
            } else if (failure == 1) {
                when(boundary.container().getSnapshotInventory())
                        .thenThrow(new IllegalStateException("Snapshot unavailable"));
            } else {
                when(boundary.snapshot().isEmpty()).thenThrow(new LinkageError("Snapshot API unavailable"));
            }

            assertBoundary(boundary.item(), repair, 1L);

            assertNoPublication(boundary);
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void ordinaryLeafAndEmptyBundleAtBoundaryAreAlreadyFullyInspected(boolean repair) throws Exception {
        for (ItemStack item : List.of(new ItemStack(Material.STONE, 17), new ItemStack(Material.BUNDLE))) {
            ItemStack before = item.clone();
            assertBoundary(item, repair, 0L);
            assertEquals(before, item);
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void nestedTraversalKeepsTheSameDepthAndNeverChangesContents(boolean repair) {
        for (boolean beyondLimit : new boolean[] {false, true}) {
            ItemStack item = new ItemStack(Material.STONE, 17);
            int containers = ItemModelEnableExecutor.MAX_CONTAINER_DEPTH + (beyondLimit ? 1 : 0);
            for (int depth = 0; depth < containers; depth++) {
                item = bundle(item);
            }
            ItemStack before = item.clone();
            ItemDoctorReport report = new ItemDoctorReport(repair);

            assertFalse(executor(repair).inspectItem(item, report));

            assertEquals(ItemModelEnableExecutor.MAX_CONTAINER_DEPTH + 1L, report.getScannedStacks());
            assertEquals(beyondLimit ? 1L : 0L, report.getItemModelReadinessDeferrals());
            assertEquals(0L, report.getFailures());
            assertEquals(0L, report.getItemModelRepairs());
            assertEquals(before, item);
        }
    }

    private static ItemModelEnableExecutor executor(boolean repair) {
        return new ItemModelEnableExecutor(repair, new NumericPackRefreshPlan(Map.of(), Map.of(), "test"));
    }

    private static void assertBoundary(ItemStack item, boolean repair, long expectedDeferrals) throws Exception {
        Method inspect = ItemModelEnableExecutor.class.getDeclaredMethod(
                "inspectItem", ItemStack.class, ItemDoctorReport.class, int.class);
        inspect.setAccessible(true);
        ItemDoctorReport report = new ItemDoctorReport(repair);

        assertFalse(
                (boolean) inspect.invoke(executor(repair), item, report, ItemModelEnableExecutor.MAX_CONTAINER_DEPTH));

        assertEquals(1L, report.getScannedStacks());
        assertEquals(expectedDeferrals, report.getItemModelReadinessDeferrals());
        assertEquals(
                expectedDeferrals == 0L ? Map.of() : Map.of(ItemModelEnableExecutor.NESTED_DEPTH_DEFERRED, 1L),
                report.getItemModelReadinessDeferralCounts());
        assertEquals(0L, report.getFailures());
        assertEquals(0L, report.getItemModelRepairs());
        assertEquals(0L, report.getItemModelCandidates());
    }

    private static Boundary containerBoundary() {
        ItemStack item = mock(ItemStack.class);
        BlockStateMeta meta = mock(BlockStateMeta.class);
        ShulkerBox container = mock(ShulkerBox.class);
        Inventory snapshot = mock(Inventory.class);
        when(item.getType()).thenReturn(Material.SHULKER_BOX);
        when(item.getAmount()).thenReturn(1);
        when(item.hasItemMeta()).thenReturn(true);
        when(item.getItemMeta()).thenReturn(meta);
        // Paper exposes the same persistent data through the stack view and its metadata.
        var data = new ItemStack(Material.STONE).getItemMeta().getPersistentDataContainer();
        when(item.getPersistentDataContainer()).thenReturn(data);
        when(meta.getPersistentDataContainer()).thenReturn(data);
        when(meta.hasBlockState()).thenReturn(true);
        when(meta.getBlockState()).thenReturn(container);
        when(container.getSnapshotInventory()).thenReturn(snapshot);
        return new Boundary(item, meta, container, snapshot);
    }

    private static void assertNoPublication(Boundary boundary) {
        verify(boundary.item(), never()).setItemMeta(any());
        verify(boundary.meta(), never()).setBlockState(any());
        verify(boundary.container(), never()).getInventory();
    }

    private static ItemStack bundle(ItemStack child) {
        ItemStack bundle = new ItemStack(Material.BUNDLE);
        BundleMeta meta = (BundleMeta) bundle.getItemMeta();
        meta.setItems(List.of(child));
        bundle.setItemMeta(meta);
        return bundle;
    }

    private record Boundary(ItemStack item, BlockStateMeta meta, ShulkerBox container, Inventory snapshot) {}
}
