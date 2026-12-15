package com.xzavier0722.mc.plugin.slimefun4.storage.common;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Base64;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;

/**
 * Immutable compare-and-commit plan for a quiesced normal block.
 * Values are exact SQL representations, not decoded Bukkit objects. The caller
 * must quiesce all other writers and validate the checkpoint before staging.
 */
public final class FuelCheckpointBatch {
    public static final String GENERATION = "native-fuel-generation";
    public static final String REVISION = "native-fuel-revision";
    public static final String OPERATION = "native-fuel-operation";
    public static final String CHECKPOINT = "native-fuel-checkpoint";
    public static final String CHARGE = "energy-charge";
    public static final String RESTORE_CLAIM = "native-fuel-restore-claim";
    public static final Set<String> KEYS = Set.of(GENERATION, REVISION, OPERATION, CHECKPOINT, CHARGE, RESTORE_CLAIM);

    private enum Transition {
        PROVISION,
        ORDINARY,
        CLAIM,
        SETTLE
    }

    /**
     * The reserved native-fuel namespace is not ordinary addon metadata. Unknown
     * versions/fields and case or whitespace aliases require lifecycle recovery
     * rather than ordinary hydration. Legacy energy-charge alone is not tracking.
     */
    public static boolean isTrackingKey(String key) {
        return key != null && key.strip().toLowerCase(Locale.ROOT).startsWith("native-fuel-");
    }

    /** Durable acknowledgement of the exact immutable plan, not permission to resume a live machine. */
    public enum CommitResult {
        COMMITTED,
        ALREADY_COMMITTED
    }

    private final String location;
    private final String chunk;
    private final String slimefunId;
    private final State before;
    private final State after;

    public FuelCheckpointBatch(String location, String chunk, String slimefunId, State before, State after) {
        this(location, chunk, slimefunId, before, after, Transition.ORDINARY);
    }

    /**
     * Provision a previously untracked, confirmed-idle normal block. The caller must own
     * its exact live generation, exclude all old writers, and hold that fence until commit
     * and owner-side acknowledgement. Missing operation metadata alone is NOT proof of idle.
     *
     * <p>Only generation, revision, and an absent explicit zero charge may be added.
     * The exact raw existing charge and every inventory row remain unchanged. Partial
     * tracking metadata, inconsistent charge, or an already provisioned block is rejected.
     * The same immutable batch must be retained across an uncertain commit.
     */
    public static FuelCheckpointBatch provisionIdle(
            String location,
            String chunk,
            String slimefunId,
            Map<String, String> observedReservedData,
            Map<Integer, byte[]> persistedInventory,
            long quiescedCharge,
            boolean base64Values,
            UUID generation,
            UUID revision) {
        Objects.requireNonNull(generation, "generation");
        Objects.requireNonNull(revision, "revision");
        if (generation.equals(revision) || quiescedCharge < 0L) {
            throw new IllegalArgumentException("Invalid generation, revision or charge");
        }
        var before = new State(observedReservedData, persistedInventory, false);
        String rawCharge = before.data.get(CHARGE);
        if (rawCharge == null) {
            if (quiescedCharge != 0L) {
                throw new IllegalArgumentException("Absent stored charge differs from the quiesced charge");
            }
            rawCharge = encode("0", base64Values);
        } else if (decodeCharge(rawCharge, base64Values) != quiescedCharge) {
            throw new IllegalArgumentException("Stored charge differs from the quiesced charge");
        }
        var afterData = new HashMap<>(before.data);
        afterData.put(CHARGE, rawCharge);
        afterData.put(GENERATION, encode(generation.toString(), base64Values));
        afterData.put(REVISION, encode(revision.toString(), base64Values));
        var after = new State(afterData, before.inventory);
        return new FuelCheckpointBatch(location, chunk, slimefunId, before, after, Transition.PROVISION);
    }

    /**
     * Reserve an independently validated active operation. The marker contains
     * the previous raw revision. Each contender proposes its own new revision.
     * Only a fresh commit followed by exact readback may win admission.
     */
    public static FuelCheckpointBatch claimRestore(
            String location, String chunk, String slimefunId, State active, boolean base64Values) {
        if (!active.isProvisioned() || active.isRestoreClaimed() || !active.data.containsKey(OPERATION)) {
            throw new IllegalArgumentException("Restore requires an unclaimed active burn");
        }
        var data = new HashMap<>(active.data);
        data.put(RESTORE_CLAIM, active.data.get(REVISION));
        String revision = encode(UUID.randomUUID().toString(), base64Values);
        if (revision.equals(data.get(GENERATION)) || revision.equals(data.get(OPERATION))) {
            throw new IllegalArgumentException("Restore revision collides with fuel identity");
        }
        data.put(REVISION, revision);
        return new FuelCheckpointBatch(location, chunk, slimefunId, active,
                new State(data, active.inventory), Transition.CLAIM);
    }

    /**
     * Bind the next independently qualified progress or completion transaction to
     * this claim. Never clear a marker separately from the next durable boundary.
     * An obsolete claimant's expected SQL state cannot match a different winner.
     */
    public FuelCheckpointBatch settleRestore(FuelCheckpointBatch next) {
        if (!after.isRestoreClaimed() || next.before.isRestoreClaimed() || next.after.isRestoreClaimed()
                || !location.equals(next.location) || !chunk.equals(next.chunk) || !slimefunId.equals(next.slimefunId)
                || !before.matches(next.before.data, next.before.inventory)) {
            throw new IllegalArgumentException("Fuel settlement does not match the original restore claim");
        }
        return new FuelCheckpointBatch(location, chunk, slimefunId, after, next.after, Transition.SETTLE);
    }

    /**
     * Suspend a recovered operation which has not progressed. Keep every
     * original checkpoint, charge and item byte and rotate only the revision.
     */
    public FuelCheckpointBatch suspendRestore(UUID revision, boolean base64Values) {
        if (!after.isRestoreClaimed() || before.isRestoreClaimed()) {
            throw new IllegalStateException("Expected the original restore claim");
        }
        var fields = new HashMap<>(before.data());
        String next = encode(Objects.requireNonNull(revision).toString(), base64Values);
        if (fields.containsValue(next) || next.equals(after.data().get(REVISION))) {
            throw new IllegalStateException("Restore suspension requires a fresh revision");
        }
        fields.put(REVISION, next);
        var suspended = new State(fields, before.inventory());
        return settleRestore(new FuelCheckpointBatch(location, chunk, slimefunId, before, suspended));
    }

    private static long decodeCharge(String rawCharge, boolean base64Values) {
        String decoded = base64Values
                ? new String(Base64.getDecoder().decode(rawCharge), StandardCharsets.UTF_8)
                : rawCharge;
        if (!decoded.matches("[0-9]+")) {
            throw new IllegalArgumentException("Invalid stored idle fuel charge");
        }
        return Long.parseLong(decoded);
    }

    private static String encode(String value, boolean base64Values) {
        return base64Values
                ? Base64.getEncoder().encodeToString(value.getBytes(StandardCharsets.UTF_8))
                : value;
    }

    private FuelCheckpointBatch(
            String location, String chunk, String slimefunId, State before, State after, Transition transition) {
        this.location = nonBlank(location);
        this.chunk = nonBlank(chunk);
        this.slimefunId = nonBlank(slimefunId);
        this.before = Objects.requireNonNull(before);
        this.after = Objects.requireNonNull(after);
        if (before.isRestoreClaimed() != (transition == Transition.SETTLE)
                || after.isRestoreClaimed() != (transition == Transition.CLAIM)) {
            throw new IllegalArgumentException("Restore markers require an explicit claim or settlement");
        }
        if (transition == Transition.PROVISION) {
            if (before.provisioned || !after.provisioned || after.data.containsKey(OPERATION)
                    || !after.matches(after.data, before.inventory)
                    || (before.data.containsKey(CHARGE)
                            && !before.data.get(CHARGE).equals(after.data.get(CHARGE)))) {
                throw new IllegalArgumentException("Provisioning cannot alter existing charge or inventory");
            }
        } else if (!before.provisioned || !after.provisioned
                || !before.data.get(GENERATION).equals(after.data.get(GENERATION))
                || before.data.get(REVISION).equals(after.data.get(REVISION))) {
            throw new IllegalArgumentException("Fuel checkpoint requires the same generation and a new revision");
        }
        String oldOperation = before.data.get(OPERATION);
        String newOperation = after.data.get(OPERATION);
        if (oldOperation != null && newOperation != null && !oldOperation.equals(newOperation)) {
            throw new IllegalArgumentException("Cannot replace an active fuel operation with another operation");
        }
        // Existing unchanged slots can contain opaque historical representations.
        // Only a changed/new slot must use the current native inventory envelope.
        after.inventory.forEach((slot, bytes) -> {
            if (!Arrays.equals(before.inventory.get(slot), bytes)
                    && (bytes.length <= 4 || bytes[0] != 'S' || bytes[1] != 'F' || bytes[2] != '2' || bytes[3] != 0)) {
                throw new IllegalArgumentException("Changed inventory slot requires a staged native item");
            }
        });
    }

    public String location() {
        return location;
    }

    public String chunk() {
        return chunk;
    }

    public String slimefunId() {
        return slimefunId;
    }

    public State before() {
        return before;
    }

    public State after() {
        return after;
    }

    private static String nonBlank(String value) {
        if (Objects.requireNonNull(value).isBlank()) {
            throw new IllegalArgumentException("Missing fuel checkpoint identity or value");
        }
        return value;
    }

    /** Complete reserved metadata and persisted inventory for one durable boundary. */
    public static final class State {
        private final Map<String, String> data;
        private final Map<Integer, byte[]> inventory;
        private final boolean provisioned;

        public State(Map<String, String> data, Map<Integer, byte[]> inventory) {
            this(data, inventory, true);
        }

        /**
         * Classify a consistent SQL snapshot. Missing tracking metadata does not prove that
         * the live machine is idle. Partial tracking metadata fails closed.
         */
        public static State fromStored(Map<String, String> data, Map<Integer, byte[]> inventory) {
            Objects.requireNonNull(data, "data");
            return new State(data, inventory, data.keySet().stream().anyMatch(key -> !CHARGE.equals(key)));
        }

        public boolean isProvisioned() {
            return provisioned;
        }

        public boolean isRestoreClaimed() {
            return data.containsKey(RESTORE_CLAIM);
        }

        private State(Map<String, String> data, Map<Integer, byte[]> inventory, boolean provisioned) {
            this.data = Map.copyOf(data);
            this.provisioned = provisioned;
            if (provisioned) {
                if (!KEYS.containsAll(this.data.keySet())
                        || !this.data.keySet().containsAll(Set.of(GENERATION, REVISION, CHARGE))
                        || this.data.containsKey(OPERATION) != this.data.containsKey(CHECKPOINT)) {
                    throw new IllegalArgumentException("Incomplete or unexpected fuel checkpoint state");
                }
            } else if (!Set.of(CHARGE).containsAll(this.data.keySet())) {
                throw new IllegalArgumentException("Cannot provision partially or already tracked fuel state");
            }
            if (isRestoreClaimed()) {
                String previous = this.data.get(RESTORE_CLAIM);
                if (!this.data.containsKey(OPERATION) || previous.equals(this.data.get(REVISION))
                        || previous.equals(this.data.get(GENERATION)) || previous.equals(this.data.get(OPERATION))) {
                    throw new IllegalArgumentException("Invalid fuel restore claim");
                }
            }
            this.data.values().forEach(FuelCheckpointBatch::nonBlank);
            this.inventory = copyInventory(inventory);
        }

        public Map<String, String> data() {
            return data;
        }

        public Map<Integer, byte[]> inventory() {
            return copyInventory(inventory);
        }

        public boolean matches(Map<String, String> storedData, Map<Integer, byte[]> storedInventory) {
            if (!data.equals(storedData) || !inventory.keySet().equals(storedInventory.keySet())) {
                return false;
            }
            for (var entry : inventory.entrySet()) {
                if (!Arrays.equals(entry.getValue(), storedInventory.get(entry.getKey()))) {
                    return false;
                }
            }
            return true;
        }

        private static Map<Integer, byte[]> copyInventory(Map<Integer, byte[]> inventory) {
            Map<Integer, byte[]> copy = new TreeMap<>();
            inventory.forEach((slot, bytes) -> {
                if (slot == null || slot < 0 || slot >= 54 || bytes == null) {
                    throw new IllegalArgumentException("Invalid persisted inventory slot");
                }
                copy.put(slot, bytes.clone());
            });
            return copy;
        }
    }
}
