package com.xzavier0722.mc.plugin.slimefun4.storage.common;

import java.util.Arrays;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;

/**
 * Immutable compare-and-commit plan for a previously provisioned normal block.
 * Values are exact SQL representations, not decoded Bukkit objects. The caller
 * must quiesce all other writers and validate the checkpoint before staging.
 */
public final class FuelCheckpointBatch {
    public static final String GENERATION = "native-fuel-generation";
    public static final String REVISION = "native-fuel-revision";
    public static final String OPERATION = "native-fuel-operation";
    public static final String CHECKPOINT = "native-fuel-checkpoint";
    public static final String CHARGE = "energy-charge";
    public static final Set<String> KEYS = Set.of(GENERATION, REVISION, OPERATION, CHECKPOINT, CHARGE);

    private final String location;
    private final String chunk;
    private final String slimefunId;
    private final State before;
    private final State after;

    public FuelCheckpointBatch(String location, String chunk, String slimefunId, State before, State after) {
        this.location = nonBlank(location);
        this.chunk = nonBlank(chunk);
        this.slimefunId = nonBlank(slimefunId);
        this.before = Objects.requireNonNull(before);
        this.after = Objects.requireNonNull(after);
        if (!before.data.get(GENERATION).equals(after.data.get(GENERATION))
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

        public State(Map<String, String> data, Map<Integer, byte[]> inventory) {
            this.data = Map.copyOf(data);
            if (!KEYS.containsAll(this.data.keySet())
                    || !this.data.keySet().containsAll(Set.of(GENERATION, REVISION, CHARGE))
                    || this.data.containsKey(OPERATION) != this.data.containsKey(CHECKPOINT)) {
                throw new IllegalArgumentException("Incomplete or unexpected fuel checkpoint state");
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
