package com.xzavier0722.mc.plugin.slimefun4.storage.controller;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;

class OrdinaryRelocationReservationsTest {

    @Test
    void reservesBothDirectionsWithoutPartialAdmission() {
        var reservations = new OrdinaryRelocationReservations<Object>();
        var owner = new Object();
        var first = reservations.tryReserve("a", "b", owner).orElseThrow();
        assertSame(owner, first.sourceOwner());
        assertEquals("a", first.source());
        assertEquals("b", first.target());
        assertTrue(reservations.isHeld(first));
        assertTrue(reservations.isReserved("a"));
        assertTrue(reservations.isReserved("b"));
        for (String occupied : Set.of("a", "b")) {
            assertTrue(reservations.tryReserve(occupied, "c", new Object()).isEmpty());
            assertTrue(reservations.tryReserve("c", occupied, new Object()).isEmpty());
        }
        assertTrue(reservations.tryReserve("b", "a", owner).isEmpty());
        assertFalse(reservations.isReserved("c"));
        var independent = reservations.tryReserve("c", "d", new Object()).orElseThrow();
        assertEquals(Set.of("a", "b", "c", "d"), reservations.reservedLocations());
        assertTrue(reservations.release(first));
        assertTrue(reservations.isHeld(independent));
        assertEquals(Set.of("c", "d"), reservations.reservedLocations());
        assertTrue(reservations.release(independent));
        assertTrue(reservations.reservedLocations().isEmpty());
    }

    @Test
    void staleOrForeignReservationCannotReleaseReplacement() {
        var reservations = new OrdinaryRelocationReservations<Object>();
        var foreign = new OrdinaryRelocationReservations<Object>();
        var owner = new Object();
        var old = reservations.tryReserve("a", "b", owner).orElseThrow();
        var other = foreign.tryReserve("a", "b", owner).orElseThrow();
        assertFalse(reservations.release(other));
        assertTrue(reservations.isHeld(old));
        assertTrue(reservations.release(old));
        var replacement = reservations.tryReserve("a", "b", owner).orElseThrow();
        assertFalse(reservations.isHeld(old));
        assertFalse(reservations.release(old));
        assertTrue(reservations.isHeld(replacement));
        assertTrue(foreign.isHeld(other));
        assertEquals(Set.of("a", "b"), reservations.reservedLocations());
    }

    @Test
    void snapshotsAreImmutableAndRemainCoherentAcrossUpdates() {
        var reservations = new OrdinaryRelocationReservations<Object>();
        var empty = reservations.reservedLocations();
        var first = reservations.tryReserve("a", "b", new Object()).orElseThrow();
        var held = reservations.reservedLocations();
        assertThrows(UnsupportedOperationException.class, () -> held.remove("a"));
        assertTrue(empty.isEmpty());
        assertTrue(reservations.release(first));
        assertEquals(Set.of("a", "b"), held);
        assertTrue(reservations.reservedLocations().isEmpty());
    }

    @Test
    void invalidRequestsLeaveExistingReservationsIntact() {
        var reservations = new OrdinaryRelocationReservations<Object>();
        var first = reservations.tryReserve("a", "b", new Object()).orElseThrow();
        assertThrows(IllegalArgumentException.class, () -> reservations.tryReserve("c", "c", new Object()));
        assertThrows(IllegalArgumentException.class, () -> reservations.tryReserve("", "c", new Object()));
        assertThrows(IllegalArgumentException.class, () -> reservations.tryReserve("c", " ", new Object()));
        assertThrows(NullPointerException.class, () -> reservations.tryReserve(null, "c", new Object()));
        assertThrows(NullPointerException.class, () -> reservations.tryReserve("c", null, new Object()));
        assertThrows(NullPointerException.class, () -> reservations.tryReserve("c", "d", null));
        assertEquals(Set.of("a", "b"), reservations.reservedLocations());
        assertTrue(reservations.isHeld(first));
    }

    @Test
    void concurrentOverlappingMovesHaveOneWinnerAndNoPartialSnapshot() throws Exception {
        var reservations = new OrdinaryRelocationReservations<Object>();
        var start = new CountDownLatch(1);
        var futures = new ArrayList<Future<Boolean>>();
        try (var executor = Executors.newFixedThreadPool(8)) {
            for (int i = 0; i < 32; i++) {
                String unique = "target-" + i;
                boolean reverse = i % 2 == 0;
                futures.add(executor.submit(() -> {
                    if (!start.await(5, TimeUnit.SECONDS)) {
                        throw new IllegalStateException("Timed out waiting for start");
                    }
                    return reservations
                            .tryReserve(reverse ? unique : "shared", reverse ? "shared" : unique, new Object())
                            .isPresent();
                }));
            }
            start.countDown();
            int winners = 0;
            for (var future : futures) {
                if (future.get(5, TimeUnit.SECONDS)) {
                    winners++;
                }
                var snapshot = reservations.reservedLocations();
                assertEquals(2, snapshot.size());
                assertTrue(snapshot.contains("shared"));
            }
            assertEquals(1, winners);
        }
    }
}
