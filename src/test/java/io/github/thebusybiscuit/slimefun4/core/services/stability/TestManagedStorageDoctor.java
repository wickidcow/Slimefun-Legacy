package io.github.thebusybiscuit.slimefun4.core.services.stability;

import static org.junit.jupiter.api.Assertions.*;

import java.io.IOException;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;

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

    @Test
    void previewCannotAdmitUnseenOrChangedStockOrReuseAuthorization() throws IOException {
        var plan = new ServerItemUpdate(directory);
        assertTrue(plan.acceptStorage("A", "balance1", false));
        assertTrue(plan.acceptStorage("B", "balance1", false));
        assertFalse(plan.acceptStorage("B", "balance1", false));
        assertFalse(plan.acceptStorage("A", "balance1", true));
        assertTrue(plan.observe("a".repeat(64), "YESSTEEL_INGOT model"));
        var token = plan.publish();
        assertFalse(plan.acceptStorage("C", "balance1", false));
        assertTrue(plan.authorize(token));
        assertFalse(plan.acceptStorage("C", "balance1", true));
        assertFalse(plan.acceptStorage("B", "balance2", true));
        assertFalse(plan.acceptStorage("B", "balance1", true));
        assertTrue(plan.acceptStorage("A", "balance1", true));
        assertFalse(plan.acceptStorage("A", "balance1", true));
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
