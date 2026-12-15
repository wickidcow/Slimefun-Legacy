package io.github.thebusybiscuit.slimefun4.core.config;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;

/** Clean restarts may span any number of sessions without loading the same chunks.
 * An interrupted session must permanently invalidate even *unvisited* checkpoints.
 */
final class FuelLineage {
    private FuelLineage() {}

    static UUID begin(Path file, boolean clean) throws IOException {
        if (clean && Files.exists(file) && Files.size(file) == 36) {
            String previous = Files.readString(file);
            try {
                UUID id = UUID.fromString(previous);
                if (id.toString().equals(previous)) return id;
            } catch (IllegalArgumentException ignored) {
                // Never adopt malformed lineage state.
            }
        }
        UUID fresh = UUID.randomUUID();
        Files.writeString(file, fresh.toString());
        if (!fresh.toString().equals(Files.readString(file))) {
            throw new IOException("Could not verify fuel lineage");
        }
        return fresh;
    }
}
