package io.github.thebusybiscuit.slimefun4.core.services.stability;

import io.github.thebusybiscuit.slimefun4.implementation.Slimefun;
import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.Objects;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import org.bukkit.Bukkit;
import org.bukkit.plugin.Plugin;

/** One optional owner callback, captured for a numeric sweep or dedicated drawer item update. */
final class NetworksDrawerSession {
    record Registration(Plugin owner, Consumer<NetworksDrawerGrant> callback, boolean supportsItemUpdates) {
        Registration(Plugin owner, Consumer<NetworksDrawerGrant> callback) {
            this(owner, callback, false);
        }

        static boolean eligible(Plugin owner) {
            return owner != null
                    && owner.isEnabled()
                    && "io.github.sefiraat.networks.Networks"
                            .equals(owner.getClass().getName())
                    && Bukkit.isPrimaryThread()
                    && !Slimefun.getSchedulerService().isFolia()
                    && Bukkit.getPluginManager().getPlugin("Networks") == owner;
        }

        // Read-only core observation is independent of mutation eligibility. Region and async
        // threads cannot substitute for the global tick thread on Folia.
        static boolean observationEligible(Plugin owner) {
            return owner != null
                    && owner.isEnabled()
                    && "io.github.sefiraat.networks.Networks"
                            .equals(owner.getClass().getName())
                    && observationThread()
                    && Bukkit.getPluginManager().getPlugin("Networks") == owner;
        }

        static boolean observationThread() {
            return Slimefun.getSchedulerService().isFolia() ? Bukkit.isGlobalTickThread() : Bukkit.isPrimaryThread();
        }
    }

    final Registration registration;
    final NumericPackRefreshPlan plan;
    final Path directory;
    private final Path pending;
    private final String id;
    private final String markerText;
    final NetworksItemUpdate items;
    private Object directoryKey;
    volatile NetworksDrawerGrant grant;

    NetworksDrawerSession(
            Registration registration, NumericPackRefreshPlan plan, Path directory, Path pending, String operation) {
        this.registration = registration;
        this.plan = plan;
        this.directory = directory;
        this.pending = pending;
        this.id = NetworksDrawerGrant.receiptId(directory.getFileName().toString(), operation, plan.fingerprint());
        this.markerText = id;
        this.items = null;
    }

    NetworksDrawerSession(
            Registration registration,
            NumericPackRefreshPlan plan,
            Path directory,
            Path pending,
            NetworksItemUpdate items) {
        if (!registration.supportsItemUpdates()) throw new IllegalArgumentException("Numeric-only drawer owner");
        this.registration = registration;
        this.plan = plan;
        this.directory = directory;
        this.pending = pending;
        this.items = items;
        this.id = items.receipt(directory);
        this.markerText = items.marker(directory);
    }

    private static boolean matches(Path file, String expected) throws IOException {
        return Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)
                && Files.size(file) == expected.length()
                && Files.readString(file).equals(expected);
    }

    private Object checkpointKey() throws IOException {
        var attributes = Files.readAttributes(directory, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
        if (!attributes.isDirectory()
                || !(items == null
                        ? matches(directory.resolve("numeric-refresh.sha256"), plan.fingerprint())
                        : matches(directory.resolve("networks-items.sha256"), items.policy))) {
            throw new IOException("Networks drawer checkpoint changed");
        }
        // A replacement backup can have the same map. Compare directory identity when the provider exposes it.
        return attributes.fileKey();
    }

    // A recovery check must never create or replace the marker. Validate it before any resumed inventory writes.
    void requireRecovery() throws IOException {
        checkpointKey();
        if (!matches(pending, markerText)) throw new IOException("Networks drawer recovery checkpoint does not match");
    }

    // Before calling foreign code, retain the checkpoint even if the process stops after SQL commit.
    // Database receipts, exact before-images and admission remain exclusively Networks' responsibility.
    void armRecovery() throws IOException {
        directoryKey = checkpointKey();
        requireArmed();
    }

    void arm() throws IOException {
        directoryKey = checkpointKey();
        ensurePending();
    }

    // Also used after a lost retirement race. Restore only the original receipt identifier.
    // Never adopt a new backup identity, replace a competing marker or dispatch a callback.
    void ensurePending() throws IOException {
        if (Files.notExists(pending, LinkOption.NOFOLLOW_LINKS)) {
            try (var out = FileChannel.open(pending, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE)) {
                var bytes = StandardCharsets.US_ASCII.encode(markerText);
                while (bytes.hasRemaining()) out.write(bytes);
                out.force(true);
            }
        }
        if (!matches(pending, markerText))
            throw new IOException("Unresolved Networks drawer receipt for a different pass");
    }

    void dispatch(BooleanSupplier current) {
        if (grant != null || !Registration.eligible(registration.owner()) || !current.getAsBoolean()) {
            throw new IllegalStateException("Networks drawer owner unavailable");
        }
        var issued = new NetworksDrawerGrant(id, current, System::nanoTime, items != null);
        grant = issued;
        try {
            registration.callback().accept(issued);
        } catch (RuntimeException | LinkageError failure) {
            issued.close();
            throw failure;
        }
    }

    void requireArmed() throws IOException {
        if (!matches(pending, markerText) || !Objects.equals(directoryKey, checkpointKey())) {
            throw new IOException("Networks drawer checkpoint changed during maintenance");
        }
    }

    void retire() throws IOException {
        if (grant == null || !grant.verified()) throw new IOException("Networks drawer work remains unresolved");
        requireArmed();
        Files.delete(pending);
    }
}
