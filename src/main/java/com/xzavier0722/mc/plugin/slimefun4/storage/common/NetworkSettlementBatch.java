package com.xzavier0722.mc.plugin.slimefun4.storage.common;

import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/**
 * An immutable, bounded proposed settlement across one already-qualified fuel
 * checkpoint and provisioned energy-account owners. Every value is an exact
 * persisted SQL representation, not an inferred live energy payment.
 *
 * <p>No caller may use this as an admission fence or as evidence that an
 * EnergyNet tick was paid. A future owner coordinator must exclusively quiesce
 * all participants, validate actual generated/unused energy and block mutations,
 * then retain their ownership through independent SQL readback.
 */
public final class NetworkSettlementBatch {
    public static final String ACCOUNT_GENERATION = "energy-settlement-generation";
    public static final int MAX_ACCOUNTS = 64;

    /**
     * Reserved network account namespace. Unknown or inexact fields must
     * quarantine a charge-only account rather than silently accepting a
     * future schema under an older per-fuel network transaction.
     */
    public static boolean isTrackingKey(String key) {
        return key != null && key.strip().toLowerCase(Locale.ROOT).startsWith("energy-settlement-");
    }

    /** Exact durable result, not permission to release live energy-network custody. */
    public enum CommitResult {
        COMMITTED,
        ALREADY_COMMITTED
    }

    /** Independent consistent readback of every expected endpoint. */
    public enum StoredState {
        BEFORE,
        AFTER
    }

    /** A separately provisioned ordinary block with a durable generation UUID. */
    public record ChargeChange(
            String location,
            String chunk,
            String slimefunId,
            UUID generationId,
            boolean base64Values,
            String beforeCharge,
            String afterCharge) {
        public ChargeChange {
            location = nonBlank(location);
            chunk = nonBlank(chunk);
            slimefunId = nonBlank(slimefunId);
            generationId = Objects.requireNonNull(generationId, "generationId");
            beforeCharge = nonBlank(beforeCharge);
            afterCharge = nonBlank(afterCharge);
            long before = charge(beforeCharge, base64Values);
            long after = charge(afterCharge, base64Values);
            if (before == after || beforeCharge.equals(afterCharge)) {
                throw new IllegalArgumentException("A network participant must have a real charge transition");
            }
        }

        public String storedGeneration() {
            String uuid = generationId.toString();
            return base64Values
                    ? Base64.getEncoder().encodeToString(uuid.getBytes(StandardCharsets.UTF_8))
                    : uuid;
        }

        public long beforeJoules() {
            return charge(beforeCharge, base64Values);
        }

        public long afterJoules() {
            return charge(afterCharge, base64Values);
        }
    }

    private final FuelCheckpointBatch fuel;
    private final List<ChargeChange> accounts;
    private final boolean sourceChargeBase64;
    private final long actuallyProduced;
    private final long unallocated;

    /**
     * Verify exact aggregate conservation before any database write is admitted.
     * Unallocated energy cannot exceed actual generation: persisted preexisting
     * charge is never silently discarded by this initial subset.
     */
    public NetworkSettlementBatch(
            FuelCheckpointBatch fuel,
            boolean sourceChargeBase64,
            long actuallyProduced,
            long unallocated,
            List<ChargeChange> accounts) {
        this.fuel = Objects.requireNonNull(fuel, "fuel");
        Objects.requireNonNull(accounts, "accounts");
        if (fuel.after().isRestoreClaimed()) {
            throw new IllegalArgumentException("Acquiring a restore claim cannot settle energy");
        }
        if (!fuel.before().isProvisioned() || !fuel.after().isProvisioned()) {
            throw new IllegalArgumentException("Network settlement requires an already-provisioned fuel owner");
        }
        if (actuallyProduced < 0L || unallocated < 0L || unallocated > actuallyProduced
                || accounts.isEmpty() || accounts.size() > MAX_ACCOUNTS) {
            throw new IllegalArgumentException("Invalid or unbounded network energy settlement");
        }
        Set<String> locations = new HashSet<>();
        locations.add(fuel.location());
        Set<UUID> generations = new HashSet<>();
        generations.add(generation(fuel.before().data().get(FuelCheckpointBatch.GENERATION), sourceChargeBase64));
        List<ChargeChange> copy = new ArrayList<>(accounts.size());
        BigInteger actualDelta = BigInteger.valueOf(charge(
                        fuel.after().data().get(FuelCheckpointBatch.CHARGE), sourceChargeBase64))
                .subtract(BigInteger.valueOf(charge(
                        fuel.before().data().get(FuelCheckpointBatch.CHARGE), sourceChargeBase64)));
        for (ChargeChange account : accounts) {
            Objects.requireNonNull(account, "account");
            if (!locations.add(account.location())) {
                throw new IllegalArgumentException("Repeated or source-overlapping network owner");
            }
            if (!generations.add(account.generationId())) {
                throw new IllegalArgumentException("Repeated network owner generation");
            }
            copy.add(account);
            actualDelta = actualDelta.add(BigInteger.valueOf(account.afterJoules()))
                    .subtract(BigInteger.valueOf(account.beforeJoules()));
        }
        if (!actualDelta.equals(BigInteger.valueOf(actuallyProduced).subtract(BigInteger.valueOf(unallocated)))) {
            throw new IllegalArgumentException("Staged charges do not conserve actual produced network energy");
        }
        this.accounts = List.copyOf(copy);
        this.sourceChargeBase64 = sourceChargeBase64;
        this.actuallyProduced = actuallyProduced;
        this.unallocated = unallocated;
    }

    public FuelCheckpointBatch fuel() {
        return fuel;
    }

    public boolean sourceChargeBase64() {
        return sourceChargeBase64;
    }

    public List<ChargeChange> accounts() {
        return accounts;
    }

    public long actuallyProduced() {
        return actuallyProduced;
    }

    public long unallocated() {
        return unallocated;
    }

    private static UUID generation(String persisted, boolean base64) {
        String raw = nonBlank(persisted);
        String decoded = base64 ? new String(Base64.getDecoder().decode(raw), StandardCharsets.UTF_8) : raw;
        UUID generation = UUID.fromString(decoded);
        if (!generation.toString().equals(decoded)) {
            throw new IllegalArgumentException("Malformed network owner generation");
        }
        return generation;
    }

    private static long charge(String persisted, boolean base64) {
        String raw = nonBlank(persisted);
        String decoded;
        try {
            decoded = base64
                    ? new String(Base64.getDecoder().decode(raw), StandardCharsets.UTF_8)
                    : raw;
        } catch (IllegalArgumentException invalid) {
            throw new IllegalArgumentException("Unrecognized persisted network charge representation", invalid);
        }
        if (!decoded.matches("[0-9]+")) {
            throw new IllegalArgumentException("Malformed network energy charge");
        }
        return Long.parseLong(decoded);
    }

    private static String nonBlank(String value) {
        if (Objects.requireNonNull(value, "value").isBlank()) {
            throw new IllegalArgumentException("Missing durable network settlement value");
        }
        return value;
    }
}
