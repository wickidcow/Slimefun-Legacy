package io.github.thebusybiscuit.slimefun4.core.services.stability;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import java.util.function.LongSupplier;

/**
 * One Networks drawer maintenance session. The digest identifies the same checkpoint across
 * explicit resumes. Only the live supplier grants authority, never a stored digest on its own.
 * The addon must also hold its exclusive database lease through commit and independent readback.
 */
public final class NetworksDrawerGrant implements BooleanSupplier, AutoCloseable {
    private enum State {
        OPEN,
        VERIFIED,
        REVOKED
    }

    private static final long LIMIT = TimeUnit.MINUTES.toNanos(2);
    private final String authorization;
    private final BooleanSupplier current;
    private final LongSupplier clock;
    private final long started;
    private State state = State.OPEN;

    NetworksDrawerGrant(String authorization, BooleanSupplier current, LongSupplier clock) {
        this.authorization = authorization;
        this.current = current;
        this.clock = clock;
        this.started = clock.getAsLong();
    }

    static String receiptId(String checkpoint, String operation, String fingerprint) {
        if (!UUID.fromString(checkpoint).toString().equals(checkpoint)
                || !NumericPackRefreshPlan.referencesCurrentMap(operation, fingerprint)) {
            throw new IllegalArgumentException("Invalid Networks drawer checkpoint");
        }
        String context = "slimefun:networks:drawers:v1\n" + checkpoint + "\n" + operation + "\n" + fingerprint;
        try {
            byte[] bytes = context.getBytes(StandardCharsets.UTF_8);
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException failure) {
            throw new IllegalStateException("SHA-256 unavailable", failure);
        }
    }

    public String authorization() {
        return authorization;
    }

    /** May be checked on a database worker. No filesystem, registry or Bukkit reads. */
    @Override
    public synchronized boolean getAsBoolean() {
        if (state != State.OPEN) return false;
        try {
            if (clock.getAsLong() - started < LIMIT && current.getAsBoolean()) return true;
        } catch (RuntimeException | LinkageError ignored) {
            // A failed ownership check is terminal, including on subsequent calls.
        }
        state = State.REVOKED;
        return false;
    }

    /** Signal success only after all transactions and receipt recovery have been independently verified. */
    public synchronized boolean complete() {
        if (!getAsBoolean()) return false;
        state = State.VERIFIED;
        return true;
    }

    @Override
    public synchronized void close() {
        if (state == State.OPEN) state = State.REVOKED;
    }

    synchronized boolean verified() {
        return state == State.VERIFIED;
    }
}
