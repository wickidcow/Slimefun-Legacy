package io.github.thebusybiscuit.slimefun4.core.services.stability;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class TestNumericPackRefreshPlanReleasePin {

    @Test
    void startupRejectsStaleOrUnreadableCheckpointsWithoutChangingBackups(@TempDir Path backup) throws IOException {
        var plan = NumericPackRefreshPlan.load();
        var sync = plan.forConfiguredModels(Map.of("IE_INFINITY_SWORD", 2302210));
        Path journal = backup.resolve("numeric-refresh.sha256");
        assertFalse(ResourcePackDoctorService.checkpointReferencesCurrentMap(backup, "sync"));
        for (var operation : java.util.List.of("sync", "refresh")) {
            String fingerprint = operation.equals("sync") ? sync.fingerprint() : plan.fingerprint();
            Files.writeString(journal, fingerprint);
            assertTrue(ResourcePackDoctorService.checkpointReferencesCurrentMap(backup, operation));
            String other = operation.equals("sync") ? "refresh" : "sync";
            assertFalse(ResourcePackDoctorService.checkpointReferencesCurrentMap(backup, other));
            String old = fingerprint.replace(
                    NumericPackRefreshPlan.V84_MAP_SHA256,
                    "5e02f116aa7b01fa1bf71a69297d42c8d5f0153975b8653e80e6119c9ac362cf");
            Files.writeString(journal, old);
            assertFalse(ResourcePackDoctorService.checkpointReferencesCurrentMap(backup, operation));
            assertEquals(old, Files.readString(journal));
        }
        Files.writeString(journal, "x".repeat(257));
        assertFalse(ResourcePackDoctorService.checkpointReferencesCurrentMap(backup, "refresh"));
    }

    @Test
    void newPackCommentFingerprintRefusesUnfinishedOlderRefreshAndSyncJournals() throws IOException {
        var plan = NumericPackRefreshPlan.load();
        assertTrue(plan.fingerprint().startsWith(NumericPackRefreshPlan.V84_MAP_SHA256 + ":"));
        String prior = "f1d7d96e4e8fb60247a956b2114c2444dee4fe8f9e5c241ad008ac868f91485c";
        String oldRefresh = plan.fingerprint().replace(NumericPackRefreshPlan.V84_MAP_SHA256, prior);
        assertFalse(plan.matchesJournal(oldRefresh));
        assertFalse(NumericPackRefreshPlan.referencesCurrentMap("refresh", oldRefresh));

        var sync = plan.forConfiguredModels(Map.of("IE_INFINITY_SWORD", 2302210));
        String oldSync = sync.fingerprint().replace(NumericPackRefreshPlan.V84_MAP_SHA256, prior);
        assertFalse(sync.matchesJournal(oldSync));
        assertFalse(NumericPackRefreshPlan.referencesCurrentMap("sync", oldSync));
        assertTrue(NumericPackRefreshPlan.referencesCurrentMap("refresh", plan.fingerprint()));
        assertTrue(NumericPackRefreshPlan.referencesCurrentMap("sync", sync.fingerprint()));
    }

    @Test
    void pairedMapLoadsAndOldRefreshJournalDoesNotInheritAuthorization() throws IOException {
        var plan = NumericPackRefreshPlan.load();
        assertEquals(2596, plan.targets().size());
        assertEquals(106, plan.previous().size());
        assertTrue(plan.fingerprint().startsWith(NumericPackRefreshPlan.V84_MAP_SHA256 + ":"));
        assertTrue(plan.matchesJournal(plan.fingerprint()));
        String prior = plan.fingerprint()
                .replace(
                        NumericPackRefreshPlan.V84_MAP_SHA256,
                        "5e02f116aa7b01fa1bf71a69297d42c8d5f0153975b8653e80e6119c9ac362cf");
        assertFalse(plan.matchesJournal(prior));
    }

    @Test
    void newSyncFingerprintDoesNotAuthorizePriorMapJournal() throws IOException {
        var plan = NumericPackRefreshPlan.load();
        var sync = plan.forConfiguredModels(Map.of("IE_INFINITY_SWORD", 2302210));
        assertTrue(sync.matchesJournal(sync.fingerprint()));
        assertFalse(sync.matchesJournal(sync.fingerprint()
                .replace(
                        NumericPackRefreshPlan.V84_MAP_SHA256,
                        "5e02f116aa7b01fa1bf71a69297d42c8d5f0153975b8653e80e6119c9ac362cf")));
        assertFalse(sync.matchesJournal(plan.fingerprint()));
    }
}
