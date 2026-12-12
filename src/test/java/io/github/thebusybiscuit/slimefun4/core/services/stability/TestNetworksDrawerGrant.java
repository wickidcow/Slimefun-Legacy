package io.github.thebusybiscuit.slimefun4.core.services.stability;

import static org.junit.jupiter.api.Assertions.*;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class TestNetworksDrawerGrant {
    @TempDir
    Path root;

    @Test
    void stableResumeAndIndependentSyncAliasAndCheckpointIdentities() throws Exception {
        var policy = NumericPackRefreshPlan.load();
        String checkpoint = UUID.randomUUID().toString();
        String refresh = NetworksDrawerGrant.receiptId(checkpoint, "refresh", policy.fingerprint());
        assertTrue(refresh.matches("[0-9a-f]{64}"));
        assertEquals(
                refresh,
                NetworksDrawerGrant.receiptId(
                        checkpoint, "refresh", NumericPackRefreshPlan.load().fingerprint()));
        assertNotEquals(
                refresh, NetworksDrawerGrant.receiptId(UUID.randomUUID().toString(), "refresh", policy.fingerprint()));
        assertNotEquals(
                refresh,
                NetworksDrawerGrant.receiptId(
                        checkpoint, "refresh", NumericPackRefreshPlan.V84_MAP_SHA256 + ":" + "0".repeat(64)));
        var a = policy.forConfiguredModels(Map.of("A", 600));
        var b = policy.forConfiguredModels(Map.of("A", 700));
        String sync = NetworksDrawerGrant.receiptId(checkpoint, "sync", a.fingerprint());
        assertNotEquals(refresh, sync);
        assertNotEquals(sync, NetworksDrawerGrant.receiptId(checkpoint, "sync", b.fingerprint()));
        for (String bad : new String[] {"install", "uninstall", "preview", "sync", "live"}) {
            assertThrows(
                    IllegalArgumentException.class,
                    () -> NetworksDrawerGrant.receiptId(checkpoint, bad, policy.fingerprint()));
        }
        assertThrows(
                IllegalArgumentException.class,
                () -> NetworksDrawerGrant.receiptId(checkpoint, "refresh", a.fingerprint()));
        assertThrows(
                IllegalArgumentException.class,
                () -> NetworksDrawerGrant.receiptId("1-2-3-4-5", "refresh", policy.fingerprint()));
    }

    @Test
    void grantsLatchLostAuthorityAndExpireAcrossNanoTimeWrap() {
        var owned = new AtomicBoolean(true);
        var now = new AtomicLong(Long.MAX_VALUE - 1234);
        var grant = new NetworksDrawerGrant("receipt", owned::get, now::get);
        assertTrue(grant.getAsBoolean());
        owned.set(false);
        assertFalse(grant.getAsBoolean());
        owned.set(true);
        assertFalse(grant.complete());
        assertFalse(grant.getAsBoolean());
        var resumed = new NetworksDrawerGrant("receipt", owned::get, now::get);
        assertEquals(resumed.authorization(), grant.authorization());
        now.addAndGet(TimeUnit.MINUTES.toNanos(2) - 1);
        assertTrue(resumed.getAsBoolean());
        now.incrementAndGet();
        assertFalse(resumed.complete());
        assertFalse(resumed.verified());
        var closed = new NetworksDrawerGrant("receipt", owned::get, now::get);
        closed.close();
        assertFalse(closed.complete());
        var failed = new NetworksDrawerGrant(
                "receipt",
                () -> {
                    throw new LinkageError();
                },
                now::get);
        assertFalse(failed.getAsBoolean());
        assertFalse(failed.complete());
    }

    @Test
    void completionIsNotRetirementAndAcknowledgementCannotReauthorizeWrites() {
        var owned = new AtomicBoolean(true);
        var grant = new NetworksDrawerGrant("receipt", owned::get, System::nanoTime);
        assertFalse(grant.isRetirementAcknowledged());
        assertThrows(IllegalStateException.class, grant::acknowledgeRetirement);
        assertTrue(grant.complete());
        assertFalse(grant.isRetirementAcknowledged());
        assertFalse(grant.getAsBoolean());
        owned.set(false);
        grant.acknowledgeRetirement();
        assertTrue(grant.isRetirementAcknowledged());
        assertFalse(grant.getAsBoolean());
        assertFalse(grant.complete());
        assertFalse(grant.reportProgress(1));
        assertThrows(IllegalStateException.class, grant::acknowledgeRetirement);

        var resumed = new NetworksDrawerGrant("receipt", () -> true, System::nanoTime);
        assertFalse(resumed.isRetirementAcknowledged());
        resumed.close();
        assertThrows(IllegalStateException.class, resumed::acknowledgeRetirement);
        assertFalse(resumed.isRetirementAcknowledged());
    }

    @Test
    void noOwnerOrLiveCheckpointCanIssueOrUseAGrant() {
        var service = new ResourcePackDoctorService(null, null);
        assertFalse(service.registerNetworksDrawerMaintenance(null, grant -> fail()));
        assertFalse(service.isNetworksMaintenancePending(null));
        assertNull(service.prepareNetworksDrawerTemplate(
                new NetworksDrawerGrant("forged", () -> true, System::nanoTime), null));
        assertNull(service.prepareNetworksDrawerTemplate(null, null));
        service.shutdown();
        assertFalse(service.registerNetworksDrawerMaintenance(null, grant -> fail()));
    }

    @Test
    void unresolvedMarkerSurvivesFailureAndRequiresTheSameVerifiedCheckpoint() throws Exception {
        var plan = NumericPackRefreshPlan.load();
        var backup = Files.createDirectory(root.resolve(UUID.randomUUID().toString()));
        var marker = root.resolve("networks-drawers.pending");
        var journal = backup.resolve("numeric-refresh.sha256");
        var first = new NetworksDrawerSession(null, plan, backup, marker, "refresh");
        assertThrows(IOException.class, first::arm);
        assertFalse(Files.exists(marker));
        Files.writeString(journal, plan.fingerprint());
        first.arm();
        String id = Files.readString(marker);
        assertEquals(NetworksDrawerGrant.receiptId(backup.getFileName().toString(), "refresh", plan.fingerprint()), id);
        first.grant = new NetworksDrawerGrant(id, () -> true, System::nanoTime);
        first.grant.close();
        assertThrows(IOException.class, first::retire);
        var other = Files.createDirectory(root.resolve(UUID.randomUUID().toString()));
        Files.writeString(other.resolve("numeric-refresh.sha256"), plan.fingerprint());
        var conflicting = new NetworksDrawerSession(null, plan, other, marker, "refresh");
        assertThrows(IOException.class, conflicting::arm);
        assertEquals(id, Files.readString(marker));

        var resume = new NetworksDrawerSession(null, plan, backup, marker, "refresh");
        resume.arm();
        resume.grant = new NetworksDrawerGrant(id, () -> true, System::nanoTime);
        assertTrue(resume.grant.complete());
        assertFalse(resume.grant.getAsBoolean());
        assertFalse(resume.grant.complete());
        resume.grant.close();
        Files.writeString(journal, "different");
        assertThrows(IOException.class, resume::retire);
        Files.writeString(journal, plan.fingerprint());
        Files.writeString(marker, "foreign");
        assertThrows(IOException.class, resume::retire);
        assertEquals("foreign", Files.readString(marker));
        Files.writeString(marker, id);
        assertFalse(resume.grant.isRetirementAcknowledged());
        resume.retire();
        assertFalse(Files.exists(marker));
        // Session marker retirement alone does not publish service-level owner release.
        assertFalse(resume.grant.isRetirementAcknowledged());
        resume.grant.acknowledgeRetirement();
        assertTrue(resume.grant.isRetirementAcknowledged());
        assertThrows(IOException.class, resume::retire);
    }

    @Test
    void verifiedOwnerCannotRetireThroughARedirectedBackup() throws Exception {
        var plan = NumericPackRefreshPlan.load();
        var backup = Files.createDirectory(root.resolve(UUID.randomUUID().toString()));
        var marker = root.resolve("networks-drawers.pending");
        Files.writeString(backup.resolve("numeric-refresh.sha256"), plan.fingerprint());
        var session = new NetworksDrawerSession(null, plan, backup, marker, "refresh");
        session.arm();
        String id = Files.readString(marker);
        session.grant = new NetworksDrawerGrant(id, () -> true, System::nanoTime);
        assertTrue(session.grant.complete());

        var moved = Files.move(backup, root.resolve("moved"));
        if (Files.readAttributes(moved, BasicFileAttributes.class).fileKey() != null) {
            Files.createDirectory(backup);
            Files.writeString(backup.resolve("numeric-refresh.sha256"), plan.fingerprint());
            assertThrows(IOException.class, session::retire);
            assertEquals(id, Files.readString(marker));
            Files.delete(backup.resolve("numeric-refresh.sha256"));
            Files.delete(backup);
        }
        try {
            Files.createSymbolicLink(backup, moved);
        } catch (UnsupportedOperationException | IOException | SecurityException failure) {
            Assumptions.abort("Test environment does not support creating symbolic links");
        }
        assertThrows(IOException.class, session::retire);
        assertEquals(id, Files.readString(marker));
    }

    @Test
    void reportsRequireFreshWorkAndValidationAndCannotReviveExpiredGrants() {
        var now = new AtomicLong(Long.MAX_VALUE - TimeUnit.SECONDS.toNanos(30));
        var grant = new NetworksDrawerGrant("receipt", () -> true, now::get);
        assertTrue(grant.reportProgress(1));
        now.addAndGet(TimeUnit.MINUTES.toNanos(1));
        assertFalse(grant.renewalDue());
        assertFalse(grant.renewAfterValidation());
        assertTrue(grant.reportProgress(2));
        assertTrue(grant.renewalDue());
        now.addAndGet(TimeUnit.MINUTES.toNanos(1));
        assertFalse(grant.renewAfterValidation());
        assertFalse(grant.reportProgress(3));
        assertFalse(grant.complete());
    }

    @Test
    void progressCannotOutliveThePassOrBeReplayed() {
        var now = new AtomicLong();
        var owned = new AtomicBoolean(true);
        var grant = new NetworksDrawerGrant("receipt", owned::get, now::get);
        now.set(TimeUnit.SECONDS.toNanos(70));
        assertTrue(grant.reportProgress(7));
        assertTrue(grant.renewAfterValidation());
        assertFalse(grant.renewalDue());
        now.set(TimeUnit.MILLISECONDS.toNanos(140750));
        assertTrue(grant.getAsBoolean());
        assertTrue(grant.reportProgress(8));
        owned.set(false);
        assertFalse(grant.renewAfterValidation());
        owned.set(true);
        assertFalse(grant.complete());
        for (long value : new long[] {-1, 0, 6, 7}) {
            var replay = new NetworksDrawerGrant("receipt", owned::get, now::get);
            now.addAndGet(TimeUnit.MINUTES.toNanos(1));
            assertTrue(replay.reportProgress(7));
            assertFalse(replay.reportProgress(value));
            assertFalse(replay.renewAfterValidation());
            assertFalse(replay.complete());
        }
    }

    @Test
    void progressHasAnAbsoluteDeadlineEvenAcrossClockWrap() {
        var now = new AtomicLong(Long.MAX_VALUE - 1);
        var grant = new NetworksDrawerGrant("receipt", () -> true, now::get);
        for (int minute = 1; minute < 10; minute++) {
            now.addAndGet(TimeUnit.MINUTES.toNanos(1));
            assertTrue(grant.reportProgress(minute));
            assertTrue(grant.renewAfterValidation());
            assertFalse(grant.renewAfterValidation());
        }
        now.addAndGet(TimeUnit.MINUTES.toNanos(1) - 1);
        assertTrue(grant.getAsBoolean());
        now.incrementAndGet();
        assertFalse(grant.reportProgress(10));
        assertFalse(grant.complete());
    }
}
