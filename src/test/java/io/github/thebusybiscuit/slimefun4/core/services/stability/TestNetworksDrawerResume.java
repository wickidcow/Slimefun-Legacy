package io.github.thebusybiscuit.slimefun4.core.services.stability;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import io.github.thebusybiscuit.slimefun4.core.services.scheduling.SlimefunScheduler;
import io.github.thebusybiscuit.slimefun4.core.services.scheduling.TaskHandle;
import io.github.thebusybiscuit.slimefun4.implementation.Slimefun;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import java.util.logging.Logger;
import org.bukkit.Bukkit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

class TestNetworksDrawerResume {
    @Test
    void readOnlyObservationRequiresTheCorrectGlobalThread() {
        var scheduler = mock(SlimefunScheduler.class);
        try (var bukkit = mockStatic(Bukkit.class);
                var core = mockStatic(Slimefun.class)) {
            core.when(Slimefun::getSchedulerService).thenReturn(scheduler);
            for (boolean folia : new boolean[] {false, true}) {
                when(scheduler.isFolia()).thenReturn(folia);
                for (boolean primary : new boolean[] {false, true}) {
                    bukkit.when(Bukkit::isPrimaryThread).thenReturn(primary);
                    for (boolean global : new boolean[] {false, true}) {
                        bukkit.when(Bukkit::isGlobalTickThread).thenReturn(global);
                        assertEquals(folia ? global : primary, NetworksDrawerSession.Registration.observationThread());
                    }
                }
            }
        }
    }

    @Test
    void readOnlyObservationDoesNotAuthorizeMutation(@TempDir Path root) {
        var plugin = mock(Slimefun.class);
        var doctor = mock(ItemDoctorService.class);
        when(plugin.getDataFolder()).thenReturn(root.toFile());
        when(plugin.getLogger()).thenReturn(mock(Logger.class));
        try (var bukkit = mockStatic(Bukkit.class, RETURNS_DEEP_STUBS);
                var owner = mockStatic(NetworksDrawerSession.Registration.class)) {
            owner.when(() -> NetworksDrawerSession.Registration.observationEligible(plugin))
                    .thenReturn(true);
            var service = new ResourcePackDoctorService(plugin, doctor);
            service.register();
            assertEquals(NetworksMaintenanceStatus.NO_PENDING_CHECKPOINT, service.getNetworksMaintenanceStatus(plugin));
            assertFalse(service.isNetworksMaintenancePending(plugin));
            assertFalse(service.registerNetworksDrawerMaintenance(plugin, grant -> fail()));
            owner.when(() -> NetworksDrawerSession.Registration.observationEligible(plugin))
                    .thenReturn(true, false);
            assertEquals(NetworksMaintenanceStatus.UNAVAILABLE, service.getNetworksMaintenanceStatus(plugin));
        }
    }

    @Test
    void startupObservationDistinguishesAbsentPendingAndUnavailable(@TempDir Path root) throws Exception {
        var plugin = mock(Slimefun.class);
        var doctor = mock(ItemDoctorService.class);
        var marker = root.resolve("networks-drawers.pending");
        when(plugin.getDataFolder()).thenReturn(root.toFile());
        when(plugin.getLogger()).thenReturn(mock(Logger.class));
        try (var bukkit = mockStatic(Bukkit.class, RETURNS_DEEP_STUBS);
                var owner = mockStatic(NetworksDrawerSession.Registration.class)) {
            owner.when(() -> NetworksDrawerSession.Registration.eligible(plugin))
                    .thenReturn(true);
            owner.when(() -> NetworksDrawerSession.Registration.observationEligible(plugin))
                    .thenReturn(true);
            var service = new ResourcePackDoctorService(plugin, doctor);
            assertEquals(NetworksMaintenanceStatus.UNAVAILABLE, service.getNetworksMaintenanceStatus(plugin));
            service.register();
            assertEquals(NetworksMaintenanceStatus.NO_PENDING_CHECKPOINT, service.getNetworksMaintenanceStatus(plugin));
            when(doctor.isServerRunActive()).thenReturn(true);
            assertEquals(NetworksMaintenanceStatus.UNAVAILABLE, service.getNetworksMaintenanceStatus(plugin));
            when(doctor.isServerRunActive()).thenReturn(false);
            Files.writeString(marker, "unresolved");
            assertEquals(NetworksMaintenanceStatus.PENDING, service.getNetworksMaintenanceStatus(plugin));
            owner.when(() -> NetworksDrawerSession.Registration.eligible(plugin))
                    .thenReturn(false);
            assertFalse(service.isNetworksMaintenancePending(plugin));
            assertEquals(NetworksMaintenanceStatus.PENDING, service.getNetworksMaintenanceStatus(plugin));
            owner.when(() -> NetworksDrawerSession.Registration.observationEligible(plugin))
                    .thenReturn(false);
            assertEquals(NetworksMaintenanceStatus.UNAVAILABLE, service.getNetworksMaintenanceStatus(plugin));
            owner.when(() -> NetworksDrawerSession.Registration.eligible(plugin))
                    .thenReturn(true);
            owner.when(() -> NetworksDrawerSession.Registration.observationEligible(plugin))
                    .thenReturn(true);
            service.shutdown();
            assertEquals(NetworksMaintenanceStatus.UNAVAILABLE, service.getNetworksMaintenanceStatus(plugin));
            assertEquals("unresolved", Files.readString(marker));
        }
    }

    @Test
    void historicalIdleSyncAllowsObservationButNeverRepair(@TempDir Path root) throws Exception {
        var plugin = mock(Slimefun.class);
        var doctor = mock(ItemDoctorService.class);
        when(plugin.getDataFolder()).thenReturn(root.toFile());
        when(plugin.getLogger()).thenReturn(mock(Logger.class));
        var backup = ResourcePackDoctorBackup.create(root, "sync").directory();
        var state = root.resolve("resource-pack-doctor.yml");
        String checkpoint = "schema: 1\noperation: sync\nownership: external\nphase: active\nbackup: "
                + backup.getFileName() + "\n";
        Files.writeString(state, checkpoint);
        var marker = root.resolve("networks-drawers.pending");
        var journal = backup.resolve("numeric-refresh.sha256");
        var plan = NumericPackRefreshPlan.load().forConfiguredModels(Map.of("IE_INFINITY_SWORD", 2302210));
        try (var bukkit = mockStatic(Bukkit.class, RETURNS_DEEP_STUBS);
                var owner = mockStatic(NetworksDrawerSession.Registration.class)) {
            owner.when(() -> NetworksDrawerSession.Registration.observationEligible(plugin))
                    .thenReturn(true);
            for (var map : java.util.List.of(
                    "5e02f116aa7b01fa1bf71a69297d42c8d5f0153975b8653e80e6119c9ac362cf",
                    "78648fa6e35e4aa02e93d2eaf90179c2649975b08f13324abade4510a54bb30f",
                    "cf392988d127240cb9dd8a2c72ec87f8c7f8a04523b44ce189f8ba2d1a164805",
                    "f1d7d96e4e8fb60247a956b2114c2444dee4fe8f9e5c241ad008ac868f91485c")) {
                String old = plan.fingerprint().replace(NumericPackRefreshPlan.V84_MAP_SHA256, map);
                Files.writeString(journal, old);
                var service = new ResourcePackDoctorService(plugin, doctor);
                service.register();
                assertFalse(plan.matchesJournal(old));
                assertFalse(service.isLiveUpgradeReady());
                assertFalse(service.enableLiveRefresh().accepted());
                assertFalse(service.resume(result -> fail()).accepted());
                assertEquals(
                        NetworksMaintenanceStatus.NO_PENDING_CHECKPOINT, service.getNetworksMaintenanceStatus(plugin));
                when(doctor.isServerRunActive()).thenReturn(true);
                assertEquals(NetworksMaintenanceStatus.UNAVAILABLE, service.getNetworksMaintenanceStatus(plugin));
                when(doctor.isServerRunActive()).thenReturn(false);
                Files.writeString(marker, "pending");
                assertEquals(NetworksMaintenanceStatus.PENDING, service.getNetworksMaintenanceStatus(plugin));
                assertEquals("pending", Files.readString(marker));
                Files.delete(marker);
                assertEquals(checkpoint, Files.readString(state));
                assertEquals(old, Files.readString(journal));
                Files.delete(journal);
                assertEquals(NetworksMaintenanceStatus.UNAVAILABLE, service.getNetworksMaintenanceStatus(plugin));
            }
            verify(doctor, never()).startResourcePackRun(any(), any(), any());
        }
    }

    @Test
    void damagedOrNonIdleJournalCannotUnblockNetworks(@TempDir Path root) throws Exception {
        var plugin = mock(Slimefun.class);
        var doctor = mock(ItemDoctorService.class);
        when(plugin.getDataFolder()).thenReturn(root.toFile());
        when(plugin.getLogger()).thenReturn(mock(Logger.class));
        var backup = ResourcePackDoctorBackup.create(root, "sync").directory();
        var state = root.resolve("resource-pack-doctor.yml");
        var journal = backup.resolve("numeric-refresh.sha256");
        var oldMap = "f1d7d96e4e8fb60247a956b2114c2444dee4fe8f9e5c241ad008ac868f91485c";
        var refresh =
                NumericPackRefreshPlan.load().fingerprint().replace(NumericPackRefreshPlan.V84_MAP_SHA256, oldMap);
        var sync = "sync-v1:" + refresh + ":" + "b".repeat(64);
        try (var bukkit = mockStatic(Bukkit.class, RETURNS_DEEP_STUBS);
                var owner = mockStatic(NetworksDrawerSession.Registration.class)) {
            owner.when(() -> NetworksDrawerSession.Registration.observationEligible(plugin))
                    .thenReturn(true);
            for (var operation : java.util.List.of("refresh", "sync")) {
                for (var phase : java.util.List.of("active", "prepared", "awaiting-restart")) {
                    Files.writeString(
                            state,
                            "schema: 1\noperation: " + operation + "\nphase: " + phase + "\nbackup: "
                                    + backup.getFileName() + "\n");
                    for (var content : java.util.List.of(
                            "",
                            "garbage",
                            sync + "\n",
                            sync.substring(1),
                            sync.replace(oldMap, "c".repeat(64)),
                            sync.replace(refresh, oldMap + ":" + "d".repeat(64)),
                            sync.substring(0, sync.length() - 1) + "x",
                            sync + "a".repeat(257),
                            refresh,
                            sync)) {
                        if (operation.equals("sync") && phase.equals("active") && content.equals(sync)) continue;
                        if (content.isEmpty()) Files.deleteIfExists(journal);
                        else Files.writeString(journal, content);
                        var service = new ResourcePackDoctorService(plugin, doctor);
                        service.register();
                        assertEquals(
                                NetworksMaintenanceStatus.UNAVAILABLE, service.getNetworksMaintenanceStatus(plugin));
                    }
                }
            }
            verify(doctor, never()).startResourcePackRun(any(), any(), any());
        }
    }

    @Test
    void startupObservationDoesNotTreatMalformedCheckpointAsAbsent(@TempDir Path root) throws Exception {
        var plugin = mock(Slimefun.class);
        var doctor = mock(ItemDoctorService.class);
        when(plugin.getDataFolder()).thenReturn(root.toFile());
        when(plugin.getLogger()).thenReturn(mock(Logger.class));
        var state = root.resolve("resource-pack-doctor.yml");
        Files.writeString(state, "schema: 99\n");
        try (var bukkit = mockStatic(Bukkit.class, RETURNS_DEEP_STUBS);
                var owner = mockStatic(NetworksDrawerSession.Registration.class)) {
            owner.when(() -> NetworksDrawerSession.Registration.eligible(plugin))
                    .thenReturn(true);
            owner.when(() -> NetworksDrawerSession.Registration.observationEligible(plugin))
                    .thenReturn(true);
            var service = new ResourcePackDoctorService(plugin, doctor);
            service.register();
            assertEquals(NetworksMaintenanceStatus.UNAVAILABLE, service.getNetworksMaintenanceStatus(plugin));
            assertTrue(service.status().contains("could not read resource-pack-doctor.yml"));
            assertTrue(service.isLegacyModelChangeBlocked());
            assertFalse(service.isLiveUpgradeReady());
            assertFalse(service.enableLiveRefresh().accepted());
            assertFalse(service.resume(result -> fail()).accepted());
            for (String operation : java.util.List.of("sync", "refresh", "install", "uninstall")) {
                var refusal = service.begin(operation, result -> fail());
                assertFalse(refusal.accepted());
                assertTrue(refusal.message().contains("could not read resource-pack-doctor.yml"));
            }
            verify(doctor, never()).startResourcePackRun(any(), any(), any());
            assertFalse(Files.exists(root.resolve("backups")));
            assertEquals("schema: 99\n", Files.readString(state));
        }
    }

    @Test
    void incompleteOrCoercedCheckpointNeverSchedulesCleanup(@TempDir Path root) throws Exception {
        var backup = ResourcePackDoctorBackup.create(root, "install").directory();
        var valid = "schema: 1\noperation: install\nownership: external\nphase: prepared\nbackup: "
                + backup.getFileName() + "\n";
        for (String malformed : java.util.List.of(
                valid.replace("schema: 1", "schema: 1.5"),
                valid.replace("schema: 1", "schema: 4294967297"),
                valid.replace("operation: install\n", ""),
                valid.replace("phase: prepared\n", ""),
                valid.replace("phase: prepared", "phase: unknown"),
                valid.replace("ownership: external", "ownership: unknown"),
                valid.replace("backup: " + backup.getFileName(), "backup: 1"),
                valid.substring(0, valid.indexOf("backup: ")),
                valid.replace("backup: ", "backup: ./"))) {
            assertRejectedCheckpoint(root, malformed);
        }
    }

    @Test
    void linkedBackupDirectoryCannotAuthorizeCleanup(@TempDir Path root) throws Exception {
        var backup = ResourcePackDoctorBackup.create(root, "uninstall").directory();
        var link = backup.resolveSibling("linked");
        try {
            Files.createSymbolicLink(link, backup);
        } catch (UnsupportedOperationException | java.io.IOException denied) {
            org.junit.jupiter.api.Assumptions.abort("Symlinks unavailable in this test environment");
        }
        assertRejectedCheckpoint(root, "schema: 1\noperation: uninstall\nphase: active\nbackup: linked\n");
        assertEquals(backup, Files.readSymbolicLink(link));
    }

    private static void assertRejectedCheckpoint(Path root, String checkpoint) throws Exception {
        var state = root.resolve("resource-pack-doctor.yml");
        Files.writeString(state, checkpoint);
        var plugin = mock(Slimefun.class);
        when(plugin.getDataFolder()).thenReturn(root.toFile());
        when(plugin.getLogger()).thenReturn(mock(Logger.class));
        try (var bukkit = mockStatic(Bukkit.class, RETURNS_DEEP_STUBS);
                var core = mockStatic(Slimefun.class, RETURNS_DEEP_STUBS)) {
            var service = new ResourcePackDoctorService(plugin, mock(ItemDoctorService.class));
            service.register();
            core.verify(Slimefun::getSchedulerService, never());
            assertTrue(service.status().contains("could not read resource-pack-doctor.yml"), checkpoint);
            assertTrue(service.isLegacyModelChangeBlocked());
            assertFalse(service.isLiveUpgradeReady());
            assertFalse(service.enableLiveRefresh().accepted());
            assertNull(service.backupPath());
            assertFalse(service.resume(result -> fail()).accepted());
            assertFalse(service.begin("sync", result -> fail()).accepted());
            assertEquals(checkpoint, Files.readString(state));
        }
    }

    @Test
    void danglingCheckpointCannotBeMistakenForAnEmptyInstall(@TempDir Path root) throws Exception {
        var state = root.resolve("resource-pack-doctor.yml");
        var missing = root.resolve("not-present");
        try {
            Files.createSymbolicLink(state, missing);
        } catch (UnsupportedOperationException | java.io.IOException denied) {
            org.junit.jupiter.api.Assumptions.abort("Symlinks unavailable in this test environment");
        }
        var plugin = mock(Slimefun.class);
        when(plugin.getDataFolder()).thenReturn(root.toFile());
        when(plugin.getLogger()).thenReturn(mock(Logger.class));
        try (var bukkit = mockStatic(Bukkit.class, RETURNS_DEEP_STUBS)) {
            var service = new ResourcePackDoctorService(plugin, mock(ItemDoctorService.class));
            service.register();
            assertFalse(service.begin("sync", result -> fail()).accepted());
            assertTrue(service.isLegacyModelChangeBlocked());
            assertTrue(Files.isSymbolicLink(state));
            assertEquals(missing, Files.readSymbolicLink(state));
            assertFalse(Files.exists(missing));
        }
    }

    @Test
    void freshDrawerMarkerBlocksOperatorChangesWithoutStartingRepair(@TempDir Path root) throws Exception {
        var plan = NumericPackRefreshPlan.load();
        var backup = ResourcePackDoctorBackup.create(root, "refresh").directory();
        Files.writeString(backup.resolve("numeric-refresh.sha256"), plan.fingerprint());
        Files.writeString(
                root.resolve("resource-pack-doctor.yml"),
                "schema: 1\noperation: refresh\nphase: active\nbackup: " + backup.getFileName() + "\n");
        var marker = root.resolve("networks-drawers.pending");
        var plugin = mock(Slimefun.class);
        var doctor = mock(ItemDoctorService.class);
        when(plugin.getDataFolder()).thenReturn(root.toFile());
        when(plugin.getLogger()).thenReturn(mock(Logger.class));
        try (var bukkit = mockStatic(Bukkit.class, RETURNS_DEEP_STUBS);
                var core = mockStatic(Slimefun.class, RETURNS_DEEP_STUBS);
                var owner = mockStatic(NetworksDrawerSession.Registration.class)) {
            when(Slimefun.getRegistryRuntimeService().getSnapshot().isInitialRegistrationFinalized())
                    .thenReturn(true);
            owner.when(() -> NetworksDrawerSession.Registration.eligible(plugin))
                    .thenReturn(true);
            owner.when(() -> NetworksDrawerSession.Registration.observationEligible(plugin))
                    .thenReturn(true);
            var service = new ResourcePackDoctorService(plugin, doctor);
            service.register();
            assertTrue(service.isLiveUpgradeReady());
            assertFalse(service.isLegacyModelChangeBlocked());

            Files.writeString(marker, "unresolved");
            assertTrue(service.isNetworksMaintenancePending(plugin));
            assertTrue(service.isLegacyModelChangeBlocked());
            assertFalse(service.isLiveUpgradeReady());
            assertFalse(service.enableLiveRefresh().accepted());
            assertFalse(service.isNumericStorageRefreshActive());
            assertTrue(service.status().contains("Networks drawer verification pending"));
            assertEquals("unresolved", Files.readString(marker));
            verify(doctor, never()).startResourcePackRun(any(), any(), any());

            // Recovery observation alone does not latch a new in-memory recovery operation.
            // Only the actual resume path claims the original marker.
            Files.delete(marker);
            assertFalse(service.isNetworksMaintenancePending(plugin));
            assertTrue(service.isLiveUpgradeReady());
            assertFalse(service.isLegacyModelChangeBlocked());
            assertEquals(NetworksMaintenanceStatus.NO_PENDING_CHECKPOINT, service.getNetworksMaintenanceStatus(plugin));
            assertTrue(service.enableLiveRefresh().accepted());
            assertEquals(NetworksMaintenanceStatus.UNAVAILABLE, service.getNetworksMaintenanceStatus(plugin));
            assertTrue(service.disableLiveRefresh().accepted());
            assertEquals(NetworksMaintenanceStatus.NO_PENDING_CHECKPOINT, service.getNetworksMaintenanceStatus(plugin));
        }
    }

    @Test
    void markerMustBeProvenAbsent(@TempDir Path root) throws Exception {
        var marker = root.resolve("networks-drawers.pending");
        assertFalse(ResourcePackDoctorService.drawerMarkerNotProvenAbsent(marker));
        Files.writeString(marker, "unresolved");
        assertTrue(ResourcePackDoctorService.drawerMarkerNotProvenAbsent(marker));
        Files.delete(marker);
        Files.createDirectory(marker);
        assertTrue(ResourcePackDoctorService.drawerMarkerNotProvenAbsent(marker));
    }

    @Test
    void recoveryRequiresAnIsolatedOwnerAndTheOriginalMarkerBeforeLoadingInventories(@TempDir Path root)
            throws Exception {
        var plan = NumericPackRefreshPlan.load();
        var backup = ResourcePackDoctorBackup.create(root, "refresh").directory();
        Files.writeString(backup.resolve("numeric-refresh.sha256"), plan.fingerprint());
        Files.writeString(
                root.resolve("resource-pack-doctor.yml"),
                "schema: 1\noperation: refresh\nphase: active\nbackup: " + backup.getFileName() + "\n");
        var marker = root.resolve("networks-drawers.pending");
        var plugin = mock(Slimefun.class);
        var doctor = mock(ItemDoctorService.class);
        when(plugin.getDataFolder()).thenReturn(root.toFile());
        when(plugin.getLogger()).thenReturn(mock(Logger.class));
        try (var bukkit = mockStatic(Bukkit.class, RETURNS_DEEP_STUBS);
                var core = mockStatic(Slimefun.class, RETURNS_DEEP_STUBS);
                var owner = mockStatic(NetworksDrawerSession.Registration.class)) {
            when(Slimefun.getRegistryRuntimeService().getSnapshot().isInitialRegistrationFinalized())
                    .thenReturn(true);
            owner.when(() -> NetworksDrawerSession.Registration.eligible(plugin))
                    .thenReturn(true);
            var service = new ResourcePackDoctorService(plugin, doctor);
            service.register();
            assertTrue(service.enableLiveRefresh().accepted());
            assertTrue(service.registerNetworksDrawerMaintenance(plugin, grant -> fail()));
            assertFalse(service.resume(result -> fail()).accepted());
            assertTrue(service.isNumericStorageRefreshActive());
            assertTrue(service.disableLiveRefresh().accepted());

            service.unregisterNetworksDrawerMaintenance(plugin);
            var session = new NetworksDrawerSession(null, plan, backup, marker, "refresh");
            session.arm();
            String id = Files.readString(marker);
            assertFalse(service.resume(result -> fail()).accepted());
            assertTrue(service.registerNetworksDrawerMaintenance(plugin, grant -> fail()));
            Files.writeString(marker, "another-checkpoint");
            assertFalse(service.resume(result -> fail()).accepted());
            assertEquals("another-checkpoint", Files.readString(marker));
            Files.delete(marker);
            assertFalse(service.resume(result -> fail()).accepted());
            assertFalse(Files.exists(marker));
            verify(doctor, never()).startResourcePackRun(any(), any(), any());

            Files.writeString(marker, id);
            service.resume(result -> fail());
            verify(doctor).startResourcePackRun(any(), any(), any());
            assertEquals(id, Files.readString(marker));
        }
    }

    enum Outcome {
        VERIFIED,
        EXPIRED,
        OWNER_LOST,
        POLICY_CHANGED,
        REGISTRY_UNAVAILABLE,
        MARKER_CHANGED,
        CHANGED_AFTER_COMPLETION,
        UNREGISTER_AFTER_DELETE,
        SHUTDOWN_AFTER_DELETE,
        FOREIGN_MARKER_AFTER_DELETE
    }

    @ParameterizedTest
    @EnumSource(Outcome.class)
    void scheduledReviewRechecksAuthorityBeforeRenewalAndRetirement(Outcome outcome, @TempDir Path root)
            throws Exception {
        var models = Map.of("CUSTOM", 700);
        var plan = NumericPackRefreshPlan.load().forConfiguredModels(models);
        var backup = ResourcePackDoctorBackup.create(root, "sync").directory();
        Files.writeString(backup.resolve("numeric-refresh.sha256"), plan.fingerprint());
        Files.writeString(
                root.resolve("resource-pack-doctor.yml"),
                "schema: 1\noperation: sync\nphase: active\nbackup: " + backup.getFileName() + "\n");
        var marker = root.resolve("networks-drawers.pending");
        var plugin = mock(Slimefun.class);
        var doctor = mock(ItemDoctorService.class);
        var scheduler = mock(SlimefunScheduler.class);
        var queue = new ArrayDeque<Runnable>();
        var handle = mock(TaskHandle.class);
        var captured = new AtomicReference<ResourcePackPassProgress>();
        var completed = new AtomicReference<ResourcePackDoctorService.SweepResult>();
        when(plugin.getDataFolder()).thenReturn(root.toFile());
        when(plugin.getLogger()).thenReturn(mock(Logger.class));
        when(doctor.startResourcePackRun(any(), any(), any())).thenAnswer(call -> {
            captured.set(call.getArgument(1));
            return true;
        });
        org.mockito.stubbing.Answer<TaskHandle> enqueue = call -> {
            queue.add(call.getArgument(0));
            return handle;
        };
        when(scheduler.run(any())).thenAnswer(enqueue);
        when(scheduler.runAsync(any())).thenAnswer(enqueue);
        when(scheduler.runLater(any(), eq(5L))).thenAnswer(enqueue);
        try (var bukkit = mockStatic(Bukkit.class, RETURNS_DEEP_STUBS);
                var core = mockStatic(Slimefun.class, RETURNS_DEEP_STUBS);
                var owner = mockStatic(NetworksDrawerSession.Registration.class)) {
            core.when(Slimefun::getSchedulerService).thenReturn(scheduler);
            var registry = Slimefun.getRegistryRuntimeService().getSnapshot();
            var textures = Slimefun.getItemTextureService();
            when(registry.isInitialRegistrationFinalized()).thenReturn(true);
            when(textures.snapshotConfiguredModels()).thenReturn(models);
            owner.when(() -> NetworksDrawerSession.Registration.eligible(plugin))
                    .thenReturn(true);
            var service = new ResourcePackDoctorService(plugin, doctor);
            service.register();
            assertTrue(service.registerNetworksDrawerMaintenance(plugin, grant -> fail("Duplicate dispatch")));
            assertTrue(service.resume(completed::set).accepted());
            var pass = captured.get();
            var session = spy(pass.drawers);
            pass.drawers = session;
            boolean lostDuringRetirement = outcome == Outcome.UNREGISTER_AFTER_DELETE
                    || outcome == Outcome.SHUTDOWN_AFTER_DELETE
                    || outcome == Outcome.FOREIGN_MARKER_AFTER_DELETE;
            if (lostDuringRetirement) {
                doAnswer(call -> {
                            call.callRealMethod();
                            assertFalse(Files.exists(marker));
                            if (outcome == Outcome.SHUTDOWN_AFTER_DELETE) {
                                service.shutdown();
                            } else {
                                service.unregisterNetworksDrawerMaintenance(plugin);
                            }
                            if (outcome == Outcome.FOREIGN_MARKER_AFTER_DELETE) {
                                Files.writeString(marker, "another-owner");
                            }
                            return null;
                        })
                        .when(session)
                        .retire();
            }
            session.arm();
            var now = new AtomicLong();
            var grant = new NetworksDrawerGrant(Files.readString(marker), () -> true, now::get);
            session.grant = grant;
            now.set(TimeUnit.SECONDS.toNanos(70));
            assertTrue(grant.reportProgress(1));
            var result =
                    new ResourcePackDoctorService.SweepResult(pass.loaded, new ItemDoctorReport(true), 0, 0, 0, false);
            var await = ResourcePackDoctorService.class.getDeclaredMethod(
                    "awaitDrawers",
                    ResourcePackPassProgress.class,
                    ResourcePackDoctorService.SweepResult.class,
                    Consumer.class);
            await.setAccessible(true);
            await.invoke(service, pass, result, (Consumer<ResourcePackDoctorService.SweepResult>) completed::set);
            assertEquals(1, queue.size());
            if (outcome == Outcome.MARKER_CHANGED) Files.writeString(marker, "another-owner");
            queue.remove().run(); // Journal check on the worker.
            switch (outcome) {
                case EXPIRED -> now.set(TimeUnit.MINUTES.toNanos(2));
                case REGISTRY_UNAVAILABLE ->
                    when(registry.isInitialRegistrationFinalized()).thenReturn(false);
                case OWNER_LOST -> service.unregisterNetworksDrawerMaintenance(plugin);
                case POLICY_CHANGED -> when(textures.snapshotConfiguredModels()).thenReturn(Map.of("CUSTOM", 701));
                default -> {}
            }
            queue.remove().run(); // Primary thread validation or completion of a failed journal check.
            if (outcome == Outcome.VERIFIED || outcome == Outcome.CHANGED_AFTER_COMPLETION || lostDuringRetirement) {
                now.set(TimeUnit.SECONDS.toNanos(141));
                assertTrue(grant.complete());
                assertTrue(Files.exists(marker));
                if (outcome == Outcome.CHANGED_AFTER_COMPLETION) {
                    when(textures.snapshotConfiguredModels()).thenReturn(Map.of("CUSTOM", 702));
                }
            }
            for (int i = 0; i < 8 && !queue.isEmpty(); i++) queue.remove().run();
            assertTrue(queue.isEmpty());
            assertSame(result, completed.get());
            assertEquals(outcome == Outcome.VERIFIED ? 0 : 1, result.persisted().getFailures());
            assertEquals(outcome != Outcome.VERIFIED, Files.exists(marker));
            assertFalse(grant.getAsBoolean());
            assertEquals(outcome == Outcome.VERIFIED, grant.isRetirementAcknowledged());
            if (outcome == Outcome.VERIFIED) {
                // Keep Networks installed after the one-use registration has retired.
                when(plugin.getName()).thenReturn("Networks");
                when(Bukkit.getPluginManager().getPlugin("Networks")).thenReturn(plugin);
                String status = service.status();
                assertTrue(status.contains("Networks owner reported verified drawer maintenance."));
                assertTrue(status.contains("final Networks verification"));
                assertTrue(status.contains("Numeric repair is OFF"));
                assertFalse(status.contains("private drawer stock has not been verified"));
                assertFalse(status.contains("/sf doctor rp live confirm"));
                for (String operation : java.util.List.of("sync", "refresh")) {
                    var availability = service.numericUpgradeAvailability(operation);
                    assertFalse(availability.available());
                    assertTrue(availability.reason().contains("unavailable for further work"));
                    assertEquals(
                            availability.reason(),
                            service.begin(operation, completed::set).message());
                }
                assertFalse(service.isLiveUpgradeReady());
                assertFalse(service.enableLiveRefresh().accepted());
                assertFalse(service.resume(completed::set).accepted());
                assertFalse(Files.exists(marker));
            }
            if (lostDuringRetirement) {
                var restarted = new ResourcePackDoctorService(plugin, doctor);
                restarted.register();
                assertTrue(restarted.isNetworksMaintenancePending(plugin));
                if (outcome == Outcome.FOREIGN_MARKER_AFTER_DELETE) {
                    assertEquals("another-owner", Files.readString(marker));
                    assertThrows(java.io.IOException.class, session::requireRecovery);
                } else {
                    assertEquals(grant.authorization(), Files.readString(marker));
                    session.requireRecovery();
                }
            }
        }
    }
}
