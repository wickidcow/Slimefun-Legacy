package io.github.thebusybiscuit.slimefun4.core.networks.cargo;

import static org.junit.jupiter.api.Assertions.*;

import java.util.List;
import org.junit.jupiter.api.Test;

class TestCargoFilterPublication {

    @Test
    void publishesOnlyCompleteCurrentGeneration() {
        var publication = new CargoFilterPublication<List<String>>();
        var initial = publication.current();
        assertNull(initial.snapshot());
        assertThrows(NullPointerException.class, () -> publication.publish(initial, null));
        assertTrue(publication.isCurrent(initial));
        assertTrue(publication.publish(initial, List.of("first", "second")));
        var ready = publication.current();
        assertEquals(List.of("first", "second"), ready.snapshot());
        assertFalse(publication.publish(initial, List.of("stale")));
        assertFalse(publication.publish(ready, List.of("not dirty")));
    }

    @Test
    void repeatedInvalidationCannotRestoreStaleGeneration() {
        var publication = new CargoFilterPublication<List<String>>();
        assertTrue(publication.publish(publication.current(), List.of("old")));
        var ready = publication.current();
        publication.invalidate();
        var dirty = publication.current();
        assertFalse(publication.isCurrent(ready));
        publication.invalidate();
        assertFalse(publication.publish(dirty, List.of("stale")));
        assertNull(publication.current().snapshot());
        assertTrue(publication.publish(publication.current(), List.of()));
        assertEquals(List.of(), publication.current().snapshot());
    }
}
