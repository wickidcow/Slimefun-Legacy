package io.github.wickidcow.validation;

import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

/** Exercise the real polling boundary and no-overwrite contract without a server. */
public final class NativePhaseProofTest {
    public static void main(String[] args) throws Exception {
        Path folder = Path.of(args[0]);
        String line = "RESOURCE_PACK_DOCTOR_PROBE_PASS sync-repeated | " + "x".repeat(262144);
        try (var executor = Executors.newSingleThreadExecutor()) {
            for (int i = 0; i < 16; i++) {
                Path marker = folder.resolve("sync-repeated.pass");
                var ready = new CountDownLatch(1);
                var reader = executor.submit(() -> {
                    long start = System.nanoTime();
                    ready.countDown();
                    while (!Files.isRegularFile(marker)) {
                        if (System.nanoTime() - start > TimeUnit.SECONDS.toNanos(5)) {
                            throw new AssertionError("Timed out waiting for native proof");
                        }
                        Thread.onSpinWait();
                    }
                    return Files.readString(marker);
                });
                ready.await();
                NativePhaseProof.publish(marker, line);
                if (!reader.get().equals(line + '\n')) throw new AssertionError("Partial proof visible");
                try {
                    NativePhaseProof.publish(marker, "second writer");
                    throw new AssertionError("Duplicate result accepted");
                } catch (FileAlreadyExistsException expected) {
                    if (!Files.readString(marker).equals(line + '\n')) throw new AssertionError("Proof overwritten");
                }
                Files.delete(marker);
            }
        }
        try (var files = Files.list(folder)) {
            if (files.findAny().isPresent()) throw new AssertionError("Temporary marker left behind");
        }
    }
}
