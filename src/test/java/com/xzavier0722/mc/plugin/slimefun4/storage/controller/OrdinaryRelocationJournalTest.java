package com.xzavier0722.mc.plugin.slimefun4.storage.controller;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.xzavier0722.mc.plugin.slimefun4.storage.common.OrdinaryRelocationIntent;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class OrdinaryRelocationJournalTest {

    @TempDir
    Path directory;

    @Test
    void exactFingerprintIsOrderedAndSensitiveToEveryPayload() {
        var data = new HashMap<String, String>();
        data.put("b", "\u0000");
        data.put("a", "value");
        byte[] payload = {0, -1, 42};
        var inventory = new HashMap<Integer, byte[]>();
        inventory.put(53, payload);
        inventory.put(0, new byte[] {7});
        var intent = OrdinaryRelocationIntent.capture(UUID.randomUUID(), "a", "b", "c", "d", "ID", data, inventory);
        assertTrue(intent.matchesChildren(Map.of("a", "value", "b", "\u0000"), inventory));
        payload[2] = 43;
        assertFalse(intent.matchesChildren(data, inventory));
        payload[2] = 42;
        assertTrue(intent.matchesChildren(data, inventory));
        assertFalse(intent.matchesChildren(Map.of("a", "value", "b", ""), inventory));
        assertFalse(intent.matchesChildren(data, Map.of(0, new byte[] {7})));
        assertFalse(intent.matchesChildren(data, Map.of(52, payload, 0, new byte[] {7})));
        assertThrows(IllegalArgumentException.class, () -> intent.matchesChildren(data, Map.of(54, payload)));
    }

    @Test
    void durableIntentSurvivesReadbackAndCannotBeOverwritten() throws IOException {
        var intent = intent("a", "b");
        assertEquals(List.of(), OrdinaryRelocationJournal.pending(directory));
        var prepared = OrdinaryRelocationJournal.prepare(directory, intent);
        prepared.requireStillPresent();
        assertEquals(intent, prepared.intent());
        assertEquals(List.of(intent), OrdinaryRelocationJournal.pending(directory));
        assertThrows(IOException.class, () -> OrdinaryRelocationJournal.prepare(directory, intent));
        assertEquals(List.of(intent), OrdinaryRelocationJournal.pending(directory));
    }

    @Test
    void journalWitnessRejectsMissingOrChangedEvidenceWithoutRestaging() throws IOException {
        var intent = intent("source", "target");
        var prepared = OrdinaryRelocationJournal.prepare(directory, intent);
        var file = directory.resolve(intent.id() + ".intent");
        byte[] original = Files.readAllBytes(file);
        prepared.requireStillPresent();
        var tampered = original.clone();
        tampered[11] ^= 1;
        Files.write(file, tampered);
        assertThrows(IOException.class, prepared::requireStillPresent);
        Files.write(file, original);
        prepared.requireStillPresent();
        Files.delete(file);
        assertThrows(IOException.class, prepared::requireStillPresent);
        assertEquals(List.of(), OrdinaryRelocationJournal.pending(directory));
    }

    @Test
    void corruptedOrTruncatedEvidenceNeverReturnsPartialScan() throws IOException {
        var first = intent("a", "b");
        var second = intent("c", "d");
        OrdinaryRelocationJournal.prepare(directory, first);
        OrdinaryRelocationJournal.prepare(directory, second);
        Path file = directory.resolve(second.id() + ".intent");
        byte[] original = Files.readAllBytes(file);
        byte[] corrupted = original.clone();
        corrupted[12] ^= 1;
        Files.write(file, corrupted);
        assertThrows(IOException.class, () -> OrdinaryRelocationJournal.pending(directory));
        Files.write(file, new byte[] {1, 2, 3});
        assertThrows(IOException.class, () -> OrdinaryRelocationJournal.pending(directory));
        Files.write(file, original);
        assertEquals(2, OrdinaryRelocationJournal.pending(directory).size());
    }

    @Test
    void overlappingPersistedEndpointsAndWrongFilenameFailClosed() throws IOException {
        var first = intent("a", "b");
        var second = intent("c", "b");
        OrdinaryRelocationJournal.prepare(directory, first);
        OrdinaryRelocationJournal.prepare(directory, second);
        assertThrows(IOException.class, () -> OrdinaryRelocationJournal.pending(directory));
        Files.delete(directory.resolve(second.id() + ".intent"));
        Files.move(directory.resolve(first.id() + ".intent"), directory.resolve(UUID.randomUUID() + ".intent"));
        assertThrows(IOException.class, () -> OrdinaryRelocationJournal.pending(directory));
    }

    @Test
    void missingDirectoryAndNonRegularIntentRefuseRecovery() throws IOException {
        assertThrows(IOException.class, () -> OrdinaryRelocationJournal.pending(directory.resolve("missing")));
        Files.createDirectory(directory.resolve(UUID.randomUUID() + ".intent"));
        assertThrows(IOException.class, () -> OrdinaryRelocationJournal.pending(directory));
    }

    private static OrdinaryRelocationIntent intent(String source, String target) {
        return OrdinaryRelocationIntent.capture(
                UUID.randomUUID(),
                source,
                target,
                "oldChunk",
                "newChunk",
                "MACHINE",
                Map.of("owner", "value"),
                Map.of(4, new byte[] {0, -1, 42}));
    }
}
