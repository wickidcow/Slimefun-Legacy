package io.github.thebusybiscuit.slimefun4.core.services.stability;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.Test;

class TestNumericUpgradeWindow {
    @Test
    void savedAuthorizationOnlyResumesThePendingUpgrade() {
        assertTrue(ResourcePackDoctorService.resumeOnStartup("refresh", "prepared"));
        assertTrue(ResourcePackDoctorService.resumeOnStartup("refresh", "awaiting-restart"));
        assertFalse(ResourcePackDoctorService.resumeOnStartup("refresh", "active"));
        assertFalse(ResourcePackDoctorService.resumeOnStartup("refresh", "unknown"));
        assertFalse(ResourcePackDoctorService.resumeOnStartup("unknown", "active"));
        assertTrue(ResourcePackDoctorService.resumeOnStartup("install", "active"));
        assertTrue(ResourcePackDoctorService.resumeOnStartup("uninstall", "active"));
    }

    @Test
    void cleanStartHasNoRepairAndOffDoesNotCreateAJob() {
        var doctor = new ResourcePackDoctorService(null, null);
        assertNull(doctor.deferredExecutor());
        assertFalse(doctor.isNumericStorageRefreshActive());
        assertFalse(doctor.isSweepActive());
        assertNull(doctor.backupPath());
        assertTrue(doctor.status().contains("repair OFF"));
        assertTrue(doctor.disableLiveRefresh().accepted());
        assertTrue(doctor.disableLiveRefresh().accepted());
        assertNull(doctor.backupPath());
        assertNull(doctor.deferredExecutor());
    }
}
