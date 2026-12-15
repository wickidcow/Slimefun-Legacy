package io.github.thebusybiscuit.slimefun4.core.config;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;
import java.util.concurrent.CompletionException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class FuelStandbyTest {
    @TempDir Path root;
    private final UUID first = UUID.randomUUID();
    private final UUID next = UUID.randomUUID();

    private Path seed() throws Exception {
        var file = root.resolve("standby");
        var catalog = FuelStandby.open(file, null);
        catalog.stage("burn", first);
        catalog.stage("pending", first);
        catalog.finish(true, first);
        return file;
    }

    @Test
    void onlyUnclaimedProofSurvivesInterruption() throws Exception {
        var file = seed();
        var server = FuelStandby.open(file, first);
        assertEquals(first, server.claim("burn", first).join());
        server.finish(false, first);
        var restart = FuelStandby.open(file, first);
        assertEquals(next, restart.claim("burn", next).join());
        assertEquals(first, restart.claim("pending", next).join());
        restart.finish(false, next);
        var again = FuelStandby.open(file, first);
        assertEquals(next, again.claim("pending", next).join());
        again.finish(true, next);
    }

    @Test
    void untouchedProofSurvivesIdleCleanSessions() throws Exception {
        var file = seed();
        var restart = FuelStandby.open(file, first);
        restart.finish(true, next);
        var again = FuelStandby.open(file, next);
        assertEquals(first, again.claim("pending", next).join());
        again.finish(true, next);
    }

    @Test
    void changedPayloadOrWrongDirectoryCannotUseProof() throws Exception {
        var file = seed();
        var restart = FuelStandby.open(file, first);
        assertEquals(next, restart.claim("burn-changed", next).join());
        restart.finish(false, first);
        var foreign = FuelStandby.open(file, next);
        assertEquals(next, foreign.claim("burn", next).join());
        foreign.finish(false, next);
    }

    @Test
    void damagedRecordAndTruncatedIndexCannotAuthorizeReplay() throws Exception {
        var file = seed();
        byte[] bytes = Files.readAllBytes(file);
        bytes[56] ^= 1;
        Files.write(file, bytes);
        var restart = FuelStandby.open(file, first);
        assertEquals(next, restart.claim("burn", next).join());
        assertEquals(first, restart.claim("pending", next).join());
        restart.finish(false, first);
        Files.write(file, new byte[19]);
        assertThrows(java.io.IOException.class, () -> FuelStandby.open(file, first));
    }

    @Test
    void lostIndexFailsClaimAndPreventsCleanPublication() throws Exception {
        var file = seed();
        var restart = FuelStandby.open(file, first);
        Files.delete(file);
        var result = restart.claim("pending", next);
        assertThrows(CompletionException.class, result::join);
        assertThrows(java.io.IOException.class, () -> restart.finish(true, next));
        assertFalse(Files.exists(file));
    }

    @Test
    void concurrentQueueDrainsWithoutReissuingConsumedProofs() throws Exception {
        var file = root.resolve("bulk");
        var catalog = FuelStandby.open(file, null);
        for (int i = 0; i < 1200; i++) catalog.stage("row-" + i, first);
        catalog.finish(true, first);
        var server = FuelStandby.open(file, first);
        var claims = java.util.stream.IntStream.range(0, 1000)
                .mapToObj(i -> server.claim("row-" + i, next)).toList();
        server.finish(false, first);
        for (var claim : claims) assertEquals(first, claim.join());
        var restarted = FuelStandby.open(file, first);
        for (int i = 0; i < 1000; i++) assertEquals(next, restarted.claim("row-" + i, next).join());
        assertEquals(first, restarted.claim("row-1199", next).join());
        restarted.finish(false, next);
    }

    @Test
    void renewedSlotSurvivesInterruptionAndOnlyAuthorizesTheNewPayload() throws Exception {
        var file = seed();
        long size = Files.size(file);
        var server = FuelStandby.open(file, first);
        assertNull(server.renew("burn", "forged", first).join());
        assertEquals(first, server.claim("burn", first).join());
        assertNull(server.renew("burn", "burn", first).join());
        assertEquals(first, server.renew("burn", "advanced", first).join());
        assertNull(server.renew("burn", "retry", first).join());
        server.finish(false, first);
        assertEquals(size, Files.size(file));
        var restart = FuelStandby.open(file, first);
        assertEquals(next, restart.claim("burn", next).join());
        assertEquals(first, restart.claim("advanced", next).join());
        assertEquals(first, restart.claim("pending", next).join());
        assertNull(restart.renew("advanced", "wrong epoch", next).join());
        restart.finish(false, next);
    }

    @Test
    void advancingAgainRequiresRevocationBeforeAnotherPayment() throws Exception {
        var file = seed();
        var server = FuelStandby.open(file, first);
        server.claim("burn", first).join();
        for (int i = 0; i < 3; i++) {
            String before = i == 0 ? "burn" : "paid" + i;
            String after = "paid" + (i + 1);
            assertEquals(first, server.renew(before, after, first).join());
            assertEquals(first, server.claim(after, first).join());
        }
        server.finish(false, first);
        var restart = FuelStandby.open(file, first);
        for (int i = 1; i <= 3; i++) assertEquals(next, restart.claim("paid" + i, next).join());
        assertEquals(first, restart.claim("pending", next).join());
        restart.finish(false, next);
    }

    @Test
    void lostSlotDuringRenewalDoesNotAuthorizeFurtherWork() throws Exception {
        var file = seed();
        var server = FuelStandby.open(file, first);
        server.claim("burn", first).join();
        Files.write(file, new byte[20]);
        assertThrows(CompletionException.class, () -> server.renew("burn", "advanced", first).join());
        assertThrows(IllegalStateException.class, () -> server.claim("advanced", first));
        assertThrows(java.io.IOException.class, () -> server.finish(true, first));
    }

    @Test
    void matchingLineageAloneDoesNotMakeAnEvictionSnapshotRenewable() throws Exception {
        var file = seed();
        var server = FuelStandby.open(file, first);
        assertEquals(first, server.claim("evicted", first).join());
        assertFalse(server.canRenew("evicted", first));
        assertFalse(server.canRenew("burn", first));
        assertEquals(first, server.claim("burn", first).join());
        assertTrue(server.canRenew("burn", first));
        assertFalse(server.canRenew("burn", next));
        assertEquals(first, server.renew("burn", "paid", first).join());
        assertFalse(server.canRenew("burn", first));
        assertFalse(server.canRenew("paid", first));
        assertEquals(first, server.claim("paid", first).join());
        assertTrue(server.canRenew("paid", first));
        server.finish(false, first);
    }
}
