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
}
