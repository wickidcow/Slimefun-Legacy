package com.xzavier0722.mc.plugin.slimefun4.storage.adapter;

import java.util.Collections;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

/** An ordinary storage-unit checkpoint. Doctor's display-only comparison uses QuantumDisplayStore instead. */
public interface StorageUnitStore extends Ie2StorageStore {
    Set<String> QUANTUM = IntStream.rangeClosed(0, 14)
            .mapToObj(tier -> "NTW_QUANTUM_STORAGE_" + tier)
            .collect(Collectors.toUnmodifiableSet());

    void saveStorageUnit(Save save);

    /** Keep the original IE2 adapter entry point for callers compiled against it. */
    @Override
    default void saveIe2Storage(Snapshot snapshot) {
        saveStorageUnit(
                new Save(snapshot.location(), snapshot.chunk(), snapshot.id(), snapshot.fields(), snapshot.slots()));
    }

    /**
     * Fields are already encoded. An empty map preserves the ledger. A null slot removes just that
     * slot. A null custom limit is an explicit removal, distinct from a unit with no known limit.
     */
    record Save(String location, String chunk, String id, Map<String, String> fields, Map<Integer, byte[]> slots) {
        public Save {
            boolean quantum = QUANTUM.contains(id);
            if (location.isBlank() || chunk.isBlank() || !(quantum || UNITS.contains(id)))
                throw new IllegalArgumentException("Invalid storage unit owner");
            if (!fields.isEmpty()) {
                boolean hasLimit = quantum && fields.containsKey("custom_max_amount");
                if (fields.size() != (hasLimit ? 3 : 2)
                        || fields.get("stored_amount") == null
                        || fields.get("void_excess") == null)
                    throw new IllegalArgumentException("Invalid storage unit ledger");
            }
            fields = Collections.unmodifiableMap(new HashMap<>(fields));
            slots = copySlots(slots);
        }

        private static Map<Integer, byte[]> copySlots(Map<Integer, byte[]> source) {
            Map<Integer, byte[]> out = new HashMap<>();
            source.forEach((slot, bytes) -> {
                if (slot < 0 || slot >= 54 || (bytes != null && bytes.length == 0))
                    throw new IllegalArgumentException("Invalid storage unit slot");
                out.put(slot, bytes == null ? null : bytes.clone());
            });
            return Collections.unmodifiableMap(out);
        }

        @Override
        public Map<Integer, byte[]> slots() {
            return copySlots(slots);
        }
    }
}
