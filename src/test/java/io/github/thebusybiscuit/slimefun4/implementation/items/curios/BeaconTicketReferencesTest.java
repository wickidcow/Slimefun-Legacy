package io.github.thebusybiscuit.slimefun4.implementation.items.curios;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

class BeaconTicketReferencesTest {
    private final BeaconTicketReferences<String, Integer> tickets = new BeaconTicketReferences<>();
    private final Set<Integer> world = new HashSet<>();

    @Test
    void suspensionAndRemovalReleaseOnlyTheLocationsOwnReferences() {
        assertTrue(tickets.acquire("west", Set.of(1, 2), world::add, world::remove));
        assertTrue(tickets.acquire("east", Set.of(2, 3), world::add, world::remove));
        assertTrue(tickets.acquire("east", Set.of(2, 3), world::add, world::remove));
        for (int i = 0; i < 3; i++) {
            tickets.release("west", Set.of(1, 2), world::remove);
            assertEquals(Set.of(2, 3), world);
        }
        tickets.release("skipped", Set.of(2), world::remove);
        assertEquals(2, tickets.size());
        tickets.release("east", Set.of(2, 3), world::remove);
        assertTrue(world.isEmpty());
        assertTrue(tickets.hasNoOwners());
    }

    @Test
    void failedResumeRollsBackPartialAddsAndLeavesUnrelatedPluginTicketsAlone() {
        world.add(4);
        assertTrue(tickets.acquire("other", Set.of(2), world::add, world::remove));
        Set<Integer> area = new LinkedHashSet<>(List.of(1, 2, 3, 4));
        assertFalse(tickets.acquire("beacon", area, world::add, world::remove));
        assertEquals(Set.of(2, 4), world);
        assertEquals(1, tickets.size());
        tickets.release("other", Set.of(2), world::remove);
        assertEquals(Set.of(4), world);

        world.remove(4);
        assertTrue(tickets.acquire("beacon", area, world::add, world::remove));
        assertEquals(area, world);
        tickets.clear(world::remove);
        assertTrue(world.isEmpty());
    }

    @Test
    void aFailedRemovalIsRetriedBeforeReacquiringOrClearing() {
        assertTrue(tickets.acquire("beacon", Set.of(1), world::add, world::remove));
        tickets.release("beacon", Set.of(1), key -> false);
        assertTrue(tickets.hasNoOwners());
        assertTrue(tickets.contains(1));
        assertFalse(tickets.acquire("next", Set.of(1), world::add, key -> false));
        assertTrue(tickets.acquire("next", Set.of(1), world::add, world::remove));
        tickets.clear(key -> false);
        assertTrue(tickets.contains(1));
        tickets.clear(world::remove);
        assertTrue(world.isEmpty());
        assertEquals(0, tickets.size());
    }
}
