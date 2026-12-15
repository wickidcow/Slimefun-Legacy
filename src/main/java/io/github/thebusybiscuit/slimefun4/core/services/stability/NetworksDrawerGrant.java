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

    private static final long WINDOW = TimeUnit.MINUTES.toNanos(2);
    private static final long MAX_LIFETIME = TimeUnit.MINUTES.toNanos(10);
    private long checkedAt;
    private long lastRenewal;
    private long batches;
    private boolean progress;
    private final String authorization;
    private final boolean itemUpdate;
    private final BooleanSupplier current;
    private final LongSupplier clock;
    private final long started;
    private State state = State.OPEN;
    private boolean retirementAcknowledged;

    NetworksDrawerGrant(String authorization, BooleanSupplier current, LongSupplier clock) {
        this(authorization, current, clock, false);
    }

    NetworksDrawerGrant(String authorization, BooleanSupplier current, LongSupplier clock, boolean itemUpdate) {
        this.itemUpdate = itemUpdate;
        this.authorization = authorization;
        this.current = current;
        this.clock = clock;
        this.started = clock.getAsLong();
        this.lastRenewal = started;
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

    /** Only an explicit paired item-update pass may authorize presentation changes. */
    public boolean isItemUpdate() {
        return itemUpdate;
    }

    public String authorization() {
        return authorization;
    }

    /** May be checked on a database worker. No filesystem, registry or Bukkit reads. */
    @Override
    public synchronized boolean getAsBoolean() {
        if (state != State.OPEN) return false;
        try {
            checkedAt = clock.getAsLong();
            if (checkedAt - lastRenewal < WINDOW && checkedAt - started < MAX_LIFETIME && current.getAsBoolean()) {
                return true;
            }
        } catch (RuntimeException | LinkageError ignored) {
            // A failed ownership check is terminal, including on subsequent calls.
        }
        state = State.REVOKED;
        return false;
    }

    /**
     * Report the increasing count of completed, owner-checked batches in this pass.
     * A report never extends the grant itself. It cannot replace a live check at a transaction boundary.
     * A false result requires the caller to stop. Replayed counts revoke the grant.
     */
    public synchronized boolean reportProgress(long completedBatches) {
        if (!getAsBoolean()) return false;
        if (completedBatches <= batches) {
            state = State.REVOKED;
            return false;
        }
        batches = completedBatches;
        // Demand fresh progress in the second minute. Work at startup cannot buy time for an idle owner.
        if (checkedAt - lastRenewal >= WINDOW / 2) progress = true;
        return true;
    }

    synchronized boolean renewalDue() {
        return progress && getAsBoolean();
    }

    // Only core can extend a live grant, after checking the checkpoint, policy, owner and registry again.
    synchronized boolean renewAfterValidation() {
        if (!renewalDue()) return false;
        lastRenewal = checkedAt;
        progress = false;
        return true;
    }

    /** Signal success only after all transactions and receipt recovery have been independently verified. */
    public synchronized boolean complete() {
        if (!getAsBoolean()) return false;
        state = State.VERIFIED;
        return true;
    }

    /**
     * Read-only, process-local acknowledgement that core retired this grant's pending marker and owner.
     * Completion alone is not retirement. Keep the exclusive owner lease until acknowledgement, and
     * independently check addon lifecycle and receipt state before admitting gameplay. Never use this
     * flag as write authority, or persist it as proof for another startup.
     */
    public synchronized boolean isRetirementAcknowledged() {
        return retirementAcknowledged;
    }

    // Called only after core has retired the marker and released its registration.
    synchronized void acknowledgeRetirement() {
        if (state != State.VERIFIED || retirementAcknowledged) {
            throw new IllegalStateException("Networks drawer grant is not awaiting retirement");
        }
        retirementAcknowledged = true;
    }

    @Override
    public synchronized void close() {
        if (state == State.OPEN) state = State.REVOKED;
    }

    synchronized boolean verified() {
        return state == State.VERIFIED;
    }
}
