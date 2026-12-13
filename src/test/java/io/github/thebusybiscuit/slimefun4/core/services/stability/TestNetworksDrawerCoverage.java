package io.github.thebusybiscuit.slimefun4.core.services.stability;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.github.thebusybiscuit.slimefun4.implementation.Slimefun;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.logging.Logger;
import org.bukkit.Bukkit;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.PluginManager;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.Mockito;

class TestNetworksDrawerCoverage {

    @TempDir
    Path root;

    @Test
    void missingOwnerRefusesBothConfirmedNumericOperationsBeforeSavingAnyAuthorization() {
        var slimefun = mock(Slimefun.class);
        var doctor = mock(ItemDoctorService.class);
        var networks = mock(Plugin.class);
        var manager = mock(PluginManager.class);
        when(slimefun.getDataFolder()).thenReturn(root.toFile());
        when(slimefun.getLogger()).thenReturn(mock(Logger.class));
        when(networks.getName()).thenReturn("Networks");
        when(manager.getPlugin("Networks")).thenReturn(networks);
        try (var bukkit = mockStatic(Bukkit.class);
                var core = mockStatic(Slimefun.class, Mockito.RETURNS_DEEP_STUBS)) {
            bukkit.when(Bukkit::getPluginManager).thenReturn(manager);
            when(Slimefun.getRegistryRuntimeService().getSnapshot().isInitialRegistrationFinalized())
                    .thenReturn(true);
            var service = new ResourcePackDoctorService(slimefun, doctor);
            service.register();
            for (String operation : List.of("sync", "refresh")) {
                var result = service.begin(operation, sweep -> {});
                assertFalse(result.accepted());
                assertTrue(result.message().contains("qualified drawer maintenance owner"));
                assertTrue(result.message().contains("private drawer stock"));
            }
            assertTrue(service.status().contains("private drawer stock"));
            assertFalse(Files.exists(root.resolve("resource-pack-doctor.yml")));
            assertFalse(Files.exists(root.resolve("backups")));
            verify(doctor, never()).startResourcePackRun(any(), any(), any());
        }
    }

    @Test
    void missingOwnerBlocksResumeAndLiveRepairForExistingValidCheckpoint() throws Exception {
        var plan = NumericPackRefreshPlan.load();
        var backup = ResourcePackDoctorBackup.create(root, "refresh").directory();
        Files.writeString(backup.resolve("numeric-refresh.sha256"), plan.fingerprint());
        var checkpoint = root.resolve("resource-pack-doctor.yml");
        Files.writeString(
                checkpoint, "schema: 1\noperation: refresh\nphase: active\nbackup: "
                        + backup.getFileName() + "\n");
        var original = Files.readAllBytes(checkpoint);
        var slimefun = mock(Slimefun.class);
        var doctor = mock(ItemDoctorService.class);
        var networks = mock(Plugin.class);
        var manager = mock(PluginManager.class);
        when(slimefun.getDataFolder()).thenReturn(root.toFile());
        when(slimefun.getLogger()).thenReturn(mock(Logger.class));
        when(networks.getName()).thenReturn("Networks");
        when(manager.getPlugin("Networks")).thenReturn(networks);
        try (var bukkit = mockStatic(Bukkit.class);
                var core = mockStatic(Slimefun.class, Mockito.RETURNS_DEEP_STUBS)) {
            bukkit.when(Bukkit::getPluginManager).thenReturn(manager);
            when(Slimefun.getRegistryRuntimeService().getSnapshot().isInitialRegistrationFinalized())
                    .thenReturn(true);
            var service = new ResourcePackDoctorService(slimefun, doctor);
            service.register();
            assertFalse(service.isLiveUpgradeReady());
            var live = service.enableLiveRefresh();
            assertFalse(live.accepted());
            assertTrue(live.message().contains("qualified drawer maintenance owner"));
            var resumed = service.resume(sweep -> {});
            assertFalse(resumed.accepted());
            assertTrue(resumed.message().contains("qualified drawer maintenance owner"));
            assertTrue(service.status().contains("private drawer stock"));
            verify(doctor, never()).startResourcePackRun(any(), any(), any());
            assertTrue(java.util.Arrays.equals(original, Files.readAllBytes(checkpoint)));
            assertTrue(Files.isDirectory(backup));
            assertFalse(Files.exists(root.resolve("networks-drawers.pending")));
        }
    }

    @Test
    void installedButDisabledNetworksStillRequiresAnOwnerForSavedPrivateStock() {
        var networks = mock(Plugin.class);
        when(networks.getName()).thenReturn("Networks");
        when(networks.isEnabled()).thenReturn(false);
        assertTrue(ResourcePackDoctorService.requiresNetworksDrawerCoverage(networks, null));
    }

    @Test
    void absentOrUnrelatedPluginDoesNotInventDrawerOwnershipRequirements() {
        var unrelated = mock(Plugin.class);
        when(unrelated.getName()).thenReturn("UnrelatedAddon");
        assertFalse(ResourcePackDoctorService.requiresNetworksDrawerCoverage(null, null));
        assertFalse(ResourcePackDoctorService.requiresNetworksDrawerCoverage(unrelated, null));
    }

    @Test
    void exactQualifiedOwnerCanEnterNumericAdmissionWithoutWeakeningEligibility() {
        var networks = mock(Plugin.class);
        var foreign = mock(Plugin.class);
        when(networks.getName()).thenReturn("Networks");
        var ownRegistration = new NetworksDrawerSession.Registration(networks, grant -> {});
        var foreignRegistration = new NetworksDrawerSession.Registration(foreign, grant -> {});
        assertTrue(ResourcePackDoctorService.requiresNetworksDrawerCoverage(networks, foreignRegistration));
        try (var eligible = mockStatic(NetworksDrawerSession.Registration.class)) {
            eligible.when(() -> NetworksDrawerSession.Registration.eligible(networks)).thenReturn(false);
            assertTrue(ResourcePackDoctorService.requiresNetworksDrawerCoverage(networks, ownRegistration));
            eligible.when(() -> NetworksDrawerSession.Registration.eligible(networks)).thenReturn(true);
            assertFalse(ResourcePackDoctorService.requiresNetworksDrawerCoverage(networks, ownRegistration));
        }
    }

    @Test
    void readOnlyPreviewStillRunsWhenNetworksHasNoMutationOwner() {
        var slimefun = mock(Slimefun.class);
        var doctor = mock(ItemDoctorService.class);
        var networks = mock(Plugin.class);
        var manager = mock(PluginManager.class);
        when(slimefun.getDataFolder()).thenReturn(root.toFile());
        when(slimefun.getLogger()).thenReturn(mock(Logger.class));
        when(networks.getName()).thenReturn("Networks");
        when(manager.getPlugin("Networks")).thenReturn(networks);
        when(doctor.startResourcePackRun(any(), any(), any())).thenReturn(true);
        try (var bukkit = mockStatic(Bukkit.class);
                var core = mockStatic(Slimefun.class, Mockito.RETURNS_DEEP_STUBS)) {
            bukkit.when(Bukkit::getPluginManager).thenReturn(manager);
            when(Slimefun.getRegistryRuntimeService().getSnapshot().isInitialRegistrationFinalized())
                    .thenReturn(true);
            var service = new ResourcePackDoctorService(slimefun, doctor);
            service.register();
            assertTrue(service.scan("refresh", sweep -> {}));
            verify(doctor).startResourcePackRun(any(), any(), any());
            assertFalse(Files.exists(root.resolve("resource-pack-doctor.yml")));
            assertFalse(Files.exists(root.resolve("backups")));
        }
    }
}
