package io.github.thebusybiscuit.slimefun4.api.player;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockbukkit.mockbukkit.MockBukkit;

class BackpackNumberTest {
    @AfterEach
    void stop() {
        MockBukkit.unmock();
    }

    @ParameterizedTest
    @ValueSource(ints = {-1, Integer.MIN_VALUE, Integer.MAX_VALUE})
    void invalidOrExhaustedCounterCannotAllocateOrQueueASave(int counter) {
        var player = MockBukkit.mock().addPlayer();
        var profile = new PlayerProfile(player, counter);
        // No database is installed. The counter must be checked before invoking persistence.
        assertTrue(profile.tryNextBackpackNum().isEmpty());
        assertEquals(counter, profile.getBackpackCount());
        assertThrows(IllegalStateException.class, profile::nextBackpackNum);
        assertEquals(counter, profile.getBackpackCount());
    }
}
