package com.xzavier0722.mc.plugin.slimefun4.storage.adapter;

import java.util.Collections;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;

/** A single immutable save of one IE2 unit. A null slot value means delete. */
public interface Ie2StorageStore {
    void saveIe2Storage(Snapshot snapshot);

    Set<String> UNITS = Set.of(
            "IE_STORAGE_UNIT_1",
            "IE_STORAGE_UNIT_2",
            "IE_STORAGE_UNIT_3",
            "IE_STORAGE_UNIT_4",
            "IE_STORAGE_UNIT_5",
            "IE_STORAGE_UNIT_6");

    record Snapshot(String location, String chunk, String id, Map<String, String> fields, Map<Integer, byte[]> slots) {
        public Snapshot {
            if (location.isBlank()
                    || chunk.isBlank()
                    || !UNITS.contains(id)
                    || (!fields.isEmpty() && !fields.keySet().equals(Set.of("stored_amount", "void_excess"))))
                throw new IllegalArgumentException("Invalid IE2 owner or ledger");
            fields = Map.copyOf(fields);
            slots = copy(slots);
        }

        private static Map<Integer, byte[]> copy(Map<Integer, byte[]> source) {
            Map<Integer, byte[]> out = new HashMap<>();
            source.forEach((slot, bytes) -> {
                if (slot < 0 || slot >= 54 || (bytes != null && bytes.length == 0))
                    throw new IllegalArgumentException("Invalid IE2 slot");
                out.put(slot, bytes == null ? null : bytes.clone());
            });
            return Collections.unmodifiableMap(out);
        }

        @Override
        public Map<Integer, byte[]> slots() {
            return copy(slots);
        }
    }
}
