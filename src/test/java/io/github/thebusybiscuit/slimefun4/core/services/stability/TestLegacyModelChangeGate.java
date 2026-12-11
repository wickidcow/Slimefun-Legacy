package io.github.thebusybiscuit.slimefun4.core.services.stability;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;

class TestLegacyModelChangeGate {

    @Test
    void savedSetupOwnsTheMappingsUntilItBecomesIdle() {
        assertTrue(ResourcePackDoctorService.blocksLegacyChange(false, false, "prepared"));
        assertTrue(ResourcePackDoctorService.blocksLegacyChange(false, false, "awaiting-restart"));
        assertTrue(ResourcePackDoctorService.blocksLegacyChange(false, true, "active"));
        assertFalse(ResourcePackDoctorService.blocksLegacyChange(false, false, "active"));
        assertFalse(ResourcePackDoctorService.blocksLegacyChange(false, false, null));
    }

    @Test
    void busyTraversalBlocksChangesEvenWithoutASavedJob() {
        assertTrue(ResourcePackDoctorService.blocksLegacyChange(true, false, null));
        assertTrue(ResourcePackDoctorService.blocksLegacyChange(true, false, "active"));
    }

    @Test
    void databasePhaseStillProtectsModelsAfterLoadedInventoriesFinish() throws ReflectiveOperationException {
        var pack = new ResourcePackDoctorService(null, null);
        var field = ResourcePackDoctorService.class.getDeclaredField("activePass");
        field.setAccessible(true);
        @SuppressWarnings("unchecked")
        var active = (AtomicReference<ResourcePackPassProgress>) field.get(pack);
        var pass = new ResourcePackPassProgress("sync", true, 0L);
        active.set(pass);
        pass.loaded.markComplete();
        pass.beginDatabase(0);
        assertTrue(pack.isLegacyModelChangeBlocked());
        assertFalse(pack.isLiveUpgradeReady());
    }
}
