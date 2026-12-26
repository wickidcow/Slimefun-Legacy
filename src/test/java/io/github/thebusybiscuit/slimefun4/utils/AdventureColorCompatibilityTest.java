package io.github.thebusybiscuit.slimefun4.utils;

import static org.junit.jupiter.api.Assertions.assertEquals;

import io.github.thebusybiscuit.slimefun4.core.services.profiler.PerformanceRating;
import java.util.List;
import org.junit.jupiter.api.Test;

class AdventureColorCompatibilityTest {
    @Test
    void legacyColorResultsStillMatchEveryBoundaryAndRating() {
        var expected = List.of("DARK_RED", "RED", "GOLD", "YELLOW", "DARK_GREEN", "GREEN");
        for (int i = 0; i < expected.size(); i++) {
            float boundary = i * 16f;
            var legacy = NumberUtils.getColorFromPercentage(boundary);
            assertEquals(expected.get(i), legacy.name());
            assertEquals(
                    expected.get(Math.max(0, i - 1)),
                    NumberUtils.getColorFromPercentage(Math.nextDown(boundary)).name());
            for (String label : List.of("Short", "01234567890123456789")) {
                assertEquals(ChatUtils.crop(legacy.toString(), label), ChatUtils.crop(legacy, label));
            }
        }
        assertEquals(
                List.of("WHITE", "DARK_GREEN", "DARK_GREEN", "GREEN", "YELLOW", "RED", "DARK_RED", "DARK_RED"),
                java.util.Arrays.stream(PerformanceRating.values())
                        .map(r -> r.getColor().name())
                        .toList());
    }
}
