package com.xzavier0722.mc.plugin.slimefun4.storage.controller;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.xzavier0722.mc.plugin.slimefun4.storage.common.OrdinaryRelocationIntent;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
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

    @Test
    void overlappingMutationPermitsRetainOwnershipUntilTheLastRelease() {
        var reservations = new OrdinaryRelocationReservations<Object>();
        var first = reservations.tryEnterMutation(Set.of("source", "target")).orElseThrow();
        var second = reservations.tryEnterMutation(Set.of("source")).orElseThrow();
        assertTrue(reservations.tryEnterMutation(Set.of("unrelated")).isPresent());
        assertTrue(reservations.tryReserve("source", "elsewhere", new Object()).isEmpty());
        assertTrue(reservations.tryReserve("elsewhere", "target", new Object()).isEmpty());
        assertTrue(reservations.tryEnterBulkMutation().isEmpty());
        first.close();
        assertTrue(reservations.tryReserve("source", "elsewhere", new Object()).isEmpty());
        second.close();
        second.close();
        assertTrue(reservations.tryReserve("source", "target", new Object()).isPresent());
    }

    @Test
    void exclusiveBulkPermitRefusesUnknownScopeMutationUntilClosed() {
        var reservations = new OrdinaryRelocationReservations<Object>();
        var reserved = reservations.tryReserve("one", "two", new Object()).orElseThrow();
        assertTrue(reservations.tryEnterBulkMutation().isEmpty());
        assertTrue(reservations.release(reserved));
        var bulk = reservations.tryEnterBulkMutation().orElseThrow();
        assertTrue(reservations.tryEnterBulkMutation().isEmpty());
        assertTrue(reservations.tryEnterMutation(Set.of("disjoint")).isEmpty());
        assertTrue(reservations.tryReserve("elsewhere", "another", new Object()).isEmpty());
        bulk.close();
        bulk.close();
        var permitted = reservations.tryEnterMutation(Set.of("disjoint")).orElseThrow();
        assertTrue(reservations.tryEnterBulkMutation().isEmpty());
        permitted.close();
        assertTrue(reservations.tryEnterBulkMutation().isPresent());
    }

    @Test
    void restartRecoveryHoldsCannotBeReleasedByUnrelatedLivePermits() {
        var first = intent(UUID.randomUUID(), "source", "target");
        var second = intent(UUID.randomUUID(), "other", "destination");
        var recovering = OrdinaryRelocationReservations.<Object>recovering(List.of(first, second));
        assertEquals(Set.of("source", "target", "other", "destination"), recovering.reservedLocations());
        assertTrue(recovering.isRecoveryHeld("source"));
        assertTrue(recovering.isRecoveryHeld("target"));
        assertTrue(recovering.tryReserve("source", "new", new Object()).isEmpty());
        assertTrue(recovering.tryEnterMutation(Set.of("new", "target")).isEmpty());
        assertTrue(recovering.tryEnterBulkMutation().isEmpty());
        var unrelated = recovering.tryReserve("spare", "free", new Object()).orElseThrow();
        assertTrue(recovering.release(unrelated));
        assertEquals(Set.of("source", "target", "other", "destination"), recovering.reservedLocations());
        assertTrue(recovering.isRecoveryHeld("source"));
        assertTrue(recovering.isRecoveryHeld("destination"));
    }

    @Test
    void recoveryRejectsDuplicatedIdsAndOverlappingEndpointsAllOrNone() {
        var id = UUID.randomUUID();
        var first = intent(id, "source", "target");
        assertThrows(
                IllegalArgumentException.class,
                () -> OrdinaryRelocationReservations.recovering(List.of(first, intent(id, "a", "b"))));
        assertThrows(
                IllegalArgumentException.class,
                () -> OrdinaryRelocationReservations.recovering(
                        List.of(first, intent(UUID.randomUUID(), "other", "source"))));
        assertThrows(
                IllegalArgumentException.class,
                () -> OrdinaryRelocationReservations.recovering(
                        List.of(first, intent(UUID.randomUUID(), "target", "other"))));
        assertThrows(NullPointerException.class, () -> OrdinaryRelocationReservations.recovering(null));
        var independent = OrdinaryRelocationReservations.<Object>recovering(List.of(first));
        assertEquals(Set.of("source", "target"), independent.reservedLocations());
        assertTrue(independent.isRecoveryHeld("source"));
    }

    @Test
    void competingMutationAndRelocationAdmissionsNeverBothWin() throws Exception {
        try (var executor = Executors.newFixedThreadPool(2)) {
            for (int round = 0; round < 80; round++) {
                var reservations = new OrdinaryRelocationReservations<Object>();
                var start = new CountDownLatch(1);
                var attempted = new CountDownLatch(2);
                var release = new CountDownLatch(1);
                Future<Boolean> mutation = executor.submit(() -> {
                    if (!start.await(5, TimeUnit.SECONDS)) {
                        throw new IllegalStateException("Mutation admission timed out");
                    }
                    var permit = reservations.tryEnterMutation(Set.of("shared")).orElse(null);
                    attempted.countDown();
                    if (permit == null) return false;
                    try {
                        if (!release.await(5, TimeUnit.SECONDS)) {
                            throw new IllegalStateException("Mutation release timed out");
                        }
                        return true;
                    } finally {
                        permit.close();
                    }
                });
                Future<Boolean> relocation = executor.submit(() -> {
                    if (!start.await(5, TimeUnit.SECONDS)) {
                        throw new IllegalStateException("Relocation admission timed out");
                    }
                    var held = reservations
                            .tryReserve("shared", "destination", new Object())
                            .orElse(null);
                    attempted.countDown();
                    if (held == null) return false;
                    try {
                        if (!release.await(5, TimeUnit.SECONDS)) {
                            throw new IllegalStateException("Relocation release timed out");
                        }
                        return true;
                    } finally {
                        reservations.release(held);
                    }
                });
                start.countDown();
                assertTrue(attempted.await(5, TimeUnit.SECONDS));
                release.countDown();
                assertTrue(mutation.get(5, TimeUnit.SECONDS) ^ relocation.get(5, TimeUnit.SECONDS));
                assertTrue(reservations.reservedLocations().isEmpty());
            }
        }
    }

    private static OrdinaryRelocationIntent intent(UUID id, String source, String target) {
        return new OrdinaryRelocationIntent(
                id, source, target, "source-chunk", "target-chunk", "MACHINE", "0".repeat(64));
    }
}
