package io.github.thebusybiscuit.slimefun4.core.services.stability;

import static org.junit.jupiter.api.Assertions.*;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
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
        resume.retire();
        assertFalse(Files.exists(marker));
        assertThrows(IOException.class, resume::retire);
    }
}
