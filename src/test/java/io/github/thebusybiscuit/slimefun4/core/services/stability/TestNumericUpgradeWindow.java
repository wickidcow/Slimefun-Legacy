package io.github.thebusybiscuit.slimefun4.core.services.stability;

import static org.junit.jupiter.api.Assertions.*;

import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;

class TestNumericUpgradeWindow {
    @Test
    void savedAuthorizationOnlyResumesThePendingUpgrade() {
        assertTrue(ResourcePackDoctorService.resumeOnStartup("refresh", "prepared"));
        assertTrue(ResourcePackDoctorService.resumeOnStartup("refresh", "awaiting-restart"));
        assertFalse(ResourcePackDoctorService.resumeOnStartup("refresh", "active"));
        assertFalse(ResourcePackDoctorService.resumeOnStartup("refresh", "unknown"));
        assertFalse(ResourcePackDoctorService.resumeOnStartup("unknown", "active"));
        assertFalse(ResourcePackDoctorService.resumeOnStartup("sync", "prepared"));
        assertFalse(ResourcePackDoctorService.resumeOnStartup("sync", "awaiting-restart"));
        assertFalse(ResourcePackDoctorService.resumeOnStartup("sync", "active"));
        assertTrue(ResourcePackDoctorService.resumeOnStartup("install", "active"));
        assertTrue(ResourcePackDoctorService.resumeOnStartup("uninstall", "active"));
    }

    @Test
    void syncBindsTheExactEnabledAssignmentsAndNeverInheritsRefreshConsent() throws IOException {
        var bundled = new NumericPackRefreshPlan(Map.of("A", 8, "B", 10), Map.of("A", 7), "policy");
        var settings = new LinkedHashMap<String, Integer>();
        settings.put("B", 42);
        settings.put("A", 41);
        settings.put("DISABLED", 0);
        settings.put("NEGATIVE", -1);
        settings.put("ROUNDED", 16777217);
        var sync = bundled.forConfiguredModels(settings);
        assertEquals(Map.of("A", 41, "B", 42), sync.targets());
        assertTrue(sync.matchesJournal(
                bundled.forConfiguredModels(Map.of("A", 41, "B", 42)).fingerprint()));
        assertFalse(sync.matchesJournal(bundled.fingerprint()));
        assertFalse(bundled.matchesJournal(sync.fingerprint()));
        settings.put("A", 0);
        assertFalse(sync.matchesJournal(bundled.forConfiguredModels(settings).fingerprint()));
        settings.put("A", 42);
        assertFalse(sync.matchesJournal(bundled.forConfiguredModels(settings).fingerprint()));
        assertTrue(sync.allowsConfig("A", 41, true));
        assertFalse(sync.allowsConfig("A", 7, false));
        assertFalse(sync.allowsConfig("A", 0, false));
        assertThrows(IOException.class, () -> bundled.forConfiguredModels(Map.of("A", 0)));
    }

    @Test
    void storedZerosAreEligibleButNeverRoundOtherValuesIntoAuthorizedSources() throws IOException {
        var bundled = new NumericPackRefreshPlan(Map.of("A", 8), Map.of("A", 7), "policy");
        var sync = bundled.forConfiguredModels(Map.of("A", 41));
        assertTrue(bundled.replaceable("A", 0F));
        assertTrue(sync.replaceable("A", -0F));
        assertTrue(sync.replaceable("A", 7F));
        assertTrue(sync.replaceable("A", 8F));
        assertFalse(sync.replaceable("B", 0F));
        assertFalse(sync.replaceable("A", 0.25F));
        assertFalse(sync.replaceable("A", Math.nextUp(7F)));
        assertFalse(sync.replaceable("A", Float.NaN));
        assertFalse(sync.replaceable("A", Float.POSITIVE_INFINITY));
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
