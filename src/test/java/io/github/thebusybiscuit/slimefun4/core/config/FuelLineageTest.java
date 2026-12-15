package io.github.thebusybiscuit.slimefun4.core.config;

import static org.junit.jupiter.api.Assertions.*;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class FuelLineageTest {
    @TempDir Path root;

    @Test
    void cleanIdleSessionsRetainTheSameLineage() throws IOException {
        var file = root.resolve("fuel");
        var first = FuelLineage.begin(file, false);
        assertEquals(first, FuelLineage.begin(file, true));
        assertEquals(first, FuelLineage.begin(file, true));
    }

    @Test
    void interruptedSessionCannotBeBlessedByALaterCleanStop() throws IOException {
        var file = root.resolve("fuel");
        var first = FuelLineage.begin(file, true);
        var reset = FuelLineage.begin(file, false);
        assertNotEquals(first, reset);
        assertEquals(reset, FuelLineage.begin(file, true));
    }

    @Test
    void missingAndDamagedFilesNeverRestoreOldClaims() throws IOException {
        var file = root.resolve("fuel");
        var first = FuelLineage.begin(file, true);
        Files.writeString(file, "z".repeat(36));
        var second = FuelLineage.begin(file, true);
        assertNotEquals(first, second);
        Files.delete(file);
        assertNotEquals(second, FuelLineage.begin(file, true));
        assertThrows(IOException.class, () -> FuelLineage.begin(root, false));
    }
}
