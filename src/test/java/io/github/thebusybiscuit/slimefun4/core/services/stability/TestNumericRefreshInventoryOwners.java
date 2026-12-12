package io.github.thebusybiscuit.slimefun4.core.services.stability;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class TestNumericRefreshInventoryOwners {

    @Test
    void privateStoragePolicyUsesReviewedImplementationsNotBroadItemNameMatches() {
        assertTrue(NumericRefreshInventoryOwners.isManagedClassName(
                "net.guizhanss.infinityexpansion2.implementation.items.storage.StorageUnit"));
        assertTrue(NumericRefreshInventoryOwners.isManagedClassName(
                "io.ncbpfluffybear.fluffymachines.items.Barrel"));
        assertTrue(NumericRefreshInventoryOwners.isManagedClassName(
                "io.github.sefiraat.networks.slimefun.network.NetworkQuantumStorage"));
        assertTrue(NumericRefreshInventoryOwners.isManagedClassName(
                "com.ytdd9527.networksexpansion.implementation.machines.unit.NetworksDrawer"));
        assertFalse(NumericRefreshInventoryOwners.isManagedClassName(
                "net.guizhanss.infinityexpansion2.implementation.items.mobsim.MobSimulationChamber"));
        assertFalse(NumericRefreshInventoryOwners.isManagedClassName(
                "io.ncbpfluffybear.fluffymachines.items.BarrelOther"));
        assertFalse(NumericRefreshInventoryOwners.isManagedClassName(
                "io.github.sefiraat.networksOther.Example"));
        assertTrue(NumericRefreshInventoryOwners.isManagedClassName(
                "me.mmmjjkx.betterChests.items.chests.SimpleDrawer"));
        assertTrue(NumericRefreshInventoryOwners.isManagedClassName(
                "me.mmmjjkx.betterChests.items.chests.ie.IEStorageUnit"));
        assertFalse(NumericRefreshInventoryOwners.isManagedClassName(
                "me.mmmjjkx.betterChests.items.chests.SimpleDrawerOther"));
        assertFalse(NumericRefreshInventoryOwners.isManagedClassName(
                "me.mmmjjkx.betterChests.items.chests.OrdinaryChest"));
    }

    @Test
    void missingOwnerDeferralDoesNotPretendToHaveInspectedOrRepairedItems() {
        var report = new ItemDoctorReport(false);
        assertFalse(NumericRefreshInventoryOwners.allowsOwner(null, report));
        assertFalse(NumericRefreshInventoryOwners.allowsOwner(" ", report));
        assertEquals(2L, report.getItemModelUnresolvedOwnerDeferrals());
        assertEquals(0L, report.getItemModelManagedOwnerDeferrals());
        assertEquals(0L, report.getScannedStacks());
        assertEquals(0L, report.getItemModelRepairs());
        assertEquals(0L, report.getFailures());
    }
}
