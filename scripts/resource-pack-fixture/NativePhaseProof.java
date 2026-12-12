package io.github.wickidcow.validation;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

/** Publish a complete fixture result exactly once, even when the supervisor polls concurrently. */
final class NativePhaseProof {
    private NativePhaseProof() {}

    static void publish(Path marker, String line) throws IOException {
        Path staged = Files.createTempFile(marker.getParent(), marker.getFileName() + ".pending-", ".tmp");
        try {
            Files.writeString(staged, line + '\n');
            // Link only the closed file. Unlike ATOMIC_MOVE, this cannot replace an existing proof.
            // A filesystem without hard links must fail the disposable probe.
            Files.createLink(marker, staged);
        } finally {
            Files.deleteIfExists(staged);
        }
    }
}
