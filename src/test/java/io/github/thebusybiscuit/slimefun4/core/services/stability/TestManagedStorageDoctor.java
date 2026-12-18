package io.github.thebusybiscuit.slimefun4.core.services.stability;

import static org.junit.jupiter.api.Assertions.*;

import com.xzavier0722.mc.plugin.slimefun4.storage.controller.SlimefunBlockData;
import java.io.IOException;
import java.nio.file.Path;
import me.mrCookieSlime.Slimefun.api.inventory.BlockMenu;
import me.mrCookieSlime.Slimefun.api.inventory.BlockMenuPreset;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.Mockito;

class TestManagedStorageDoctor {
    @TempDir
    Path directory;

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {"-1", "+1", "01", "1.0", " 24", "24 ", "51", "9223372036854775808"})
    void neverNormalizesUnknownOrOutOfRangeBalances(String balance) {
        assertThrows(RuntimeException.class, () -> ManagedStorageDoctor.count(balance, 50));
    }

    @Test
    void retainsLongBalancesAndSeparatesOwners() {
        assertEquals(Long.MAX_VALUE, ManagedStorageDoctor.count(Long.toString(Long.MAX_VALUE), Long.MAX_VALUE));
        assertEquals(0, ManagedStorageDoctor.count("0", 80));
        assertEquals(
                StorageInspection.Kind.BARREL,
                ManagedStorageDoctor.kind("io.ncbpfluffybear.fluffymachines.items.MiniBarrel"));
        assertEquals(
                StorageInspection.Kind.DRAWER,
                ManagedStorageDoctor.kind("me.mmmjjkx.betterChests.items.chests.SimpleDrawer"));
        assertEquals(
                StorageInspection.Kind.IE,
                ManagedStorageDoctor.kind("me.mmmjjkx.betterChests.items.chests.ie.IEStorageUnit"));
        assertNull(ManagedStorageDoctor.kind("example.MiniBarrel"));
        assertNull(ManagedStorageDoctor.kind("example.BC_DRAWER_1"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"block", "menu", "inventory"})
    void identicalStockCannotTransferApprovalToAReplacementOwner(String replaced) throws IOException {
        var plan = new ServerItemUpdate(directory);
        var block = Mockito.mock(SlimefunBlockData.class);
        var menu = Mockito.mock(BlockMenu.class);
        var inventory = Mockito.mock(Inventory.class);
        assertTrue(plan.acceptStorage("A", "stock", block, menu, inventory, false));
        assertTrue(plan.observe("a".repeat(64), "YESSTEEL_INGOT model"));
        assertTrue(plan.authorize(plan.publish()));

        var currentBlock = replaced.equals("block") ? Mockito.mock(SlimefunBlockData.class) : block;
        var currentMenu = replaced.equals("menu") ? Mockito.mock(BlockMenu.class) : menu;
        var currentInventory = replaced.equals("inventory") ? Mockito.mock(Inventory.class) : inventory;
        assertFalse(plan.acceptStorage("A", "stock", currentBlock, currentMenu, currentInventory, true));
        assertFalse(plan.acceptStorage("A", "stock", block, menu, inventory, true));
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void savingCannotHideAnInterveningWithdrawalAndRefill(boolean transferred) throws IOException {
        var plan = new ServerItemUpdate(directory);
        var block = Mockito.mock(SlimefunBlockData.class);
        var inventory = Mockito.mock(Inventory.class);
        Mockito.when(inventory.getSize()).thenReturn(36);
        var preset = Mockito.mock(BlockMenuPreset.class);
        Mockito.when(preset.getTitle()).thenReturn("Barrel");
        var menu = new BlockMenu(preset, null, inventory);
        var original = Mockito.mock(ItemStack.class);
        menu.replaceExistingItem(24, original, false);
        assertTrue(plan.acceptStorage("A", "stock", block, menu, inventory, false));
        assertTrue(plan.observe("a".repeat(64), "YESSTEEL_INGOT model"));
        String token = plan.publish();

        if (transferred) {
            menu.replaceExistingItem(24, null, false);
            menu.replaceExistingItem(24, original, false);
        }
        menu.acknowledgeChanges(menu.captureChangeSequence());
        assertFalse(menu.isDirty());
        assertTrue(plan.authorize(token));
        assertEquals(!transferred, plan.acceptStorage("A", "stock", block, menu, inventory, true));
        assertFalse(plan.acceptStorage("A", "stock", block, menu, inventory, true));
    }

    @Test
    void previewCannotAdmitUnseenOrChangedStockOrReuseAuthorization() throws IOException {
        var plan = new ServerItemUpdate(directory);
        var block = Mockito.mock(SlimefunBlockData.class);
        var menu = Mockito.mock(BlockMenu.class);
        var inventory = Mockito.mock(Inventory.class);
        assertTrue(plan.acceptStorage("A", "balance1", block, menu, inventory, false));
        assertTrue(plan.acceptStorage("B", "balance1", block, menu, inventory, false));
        assertFalse(plan.acceptStorage("B", "balance1", block, menu, inventory, false));
        assertFalse(plan.acceptStorage("A", "balance1", block, menu, inventory, true));
        assertTrue(plan.observe("a".repeat(64), "YESSTEEL_INGOT model"));
        var token = plan.publish();
        assertFalse(plan.acceptStorage("C", "balance1", block, menu, inventory, false));
        assertTrue(plan.authorize(token));
        assertFalse(plan.acceptStorage("C", "balance1", block, menu, inventory, true));
        assertFalse(plan.acceptStorage("B", "balance2", block, menu, inventory, true));
        assertFalse(plan.acceptStorage("B", "balance1", block, menu, inventory, true));
        assertTrue(plan.acceptStorage("A", "balance1", block, menu, inventory, true));
        assertFalse(plan.acceptStorage("A", "balance1", block, menu, inventory, true));
    }

    @Test
    void storageReviewLimitDoesNotEvictEarlierOwners() throws IOException {
        var plan = new ServerItemUpdate(directory);
        var block = Mockito.mock(SlimefunBlockData.class);
        var menu = Mockito.mock(BlockMenu.class);
        var inventory = Mockito.mock(Inventory.class);
        for (int i = 0; i < 4096; i++) {
            assertTrue(plan.acceptStorage("site" + i, "stock", block, menu, inventory, false));
        }
        assertFalse(plan.acceptStorage("extra", "stock", block, menu, inventory, false));
        assertTrue(plan.observe("a".repeat(64), "YESSTEEL_INGOT model"));
        assertTrue(plan.authorize(plan.publish()));
        assertFalse(plan.acceptStorage("extra", "stock", block, menu, inventory, true));
        assertTrue(plan.acceptStorage("site0", "stock", block, menu, inventory, true));
    }

    @Test
    void samplesAreBoundedPerOwnerAndNeverReportInspectionAsSave() {
        var coverage = new StorageInspection();
        for (int i = 0; i < 12; i++)
            coverage.inspect(StorageInspection.Kind.DRAWER, "here" + i, "STEEL_INGOT", 5000000000L, true, true);
        coverage.defer(StorageInspection.Kind.IE, "elsewhere", "busy");
        var result = coverage.summary();
        assertEquals(7, result.size());
        assertTrue(coverage.hasCandidates());
        assertTrue(result.get(0).contains("templates 12"));
        assertTrue(result.get(0).contains("saved 0"));
        assertTrue(result.get(1).contains("x5000000000"));
        assertTrue(result.get(5).contains("deferred 1"));
        assertTrue(result.get(5).contains("read-only"));
        coverage.saved(StorageInspection.Kind.DRAWER);
        assertTrue(coverage.summary().getFirst().contains("saved 1"));
    }
}
