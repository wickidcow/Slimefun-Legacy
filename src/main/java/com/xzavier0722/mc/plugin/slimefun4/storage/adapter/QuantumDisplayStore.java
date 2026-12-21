package com.xzavier0722.mc.plugin.slimefun4.storage.adapter;

import java.util.Arrays;
import javax.annotation.Nullable;

/** Optional storage capability for Networks Doctor. The balance and both buffers are predicates only. */
public interface QuantumDisplayStore {
    /** Read the display and original output together with the expected encoded ledger. */
    default byte[][] readQuantumLore(Owner expected) {
        throw new IllegalStateException("Storage cannot verify the saved Quantum owner");
    }

    record Owner(
            String location,
            String chunk,
            String id,
            String amount,
            String voidExcess,
            @Nullable String capacity) {}

    void verifyAndSaveQuantumDisplay(Change change);

    /** All values are in their persisted encoding. No Bukkit access on the database worker. */
    record Change(
            String location,
            String chunk,
            String id,
            String amount,
            String voidExcess,
            @Nullable String capacity,
            byte[] before,
            byte[] after,
            @Nullable byte[] output) {
        public Change {
            if (location.isBlank()
                    || chunk.isBlank()
                    || !id.matches("NTW_QUANTUM_STORAGE_([0-9]|1[0-4])")
                    || amount.isBlank()
                    || voidExcess.isBlank()
                    || before.length == 0
                    || after.length == 0
                    || (output != null && output.length == 0)) {
                throw new IllegalArgumentException("Invalid Quantum display comparison");
            }
            before = before.clone();
            after = after.clone();
            output = output == null ? null : output.clone();
        }

        @Override
        public byte[] before() {
            return before.clone();
        }

        @Override
        public byte[] after() {
            return after.clone();
        }

        @Override
        @Nullable public byte[] output() {
            return output == null ? null : output.clone();
        }

        public boolean unchanged() {
            return Arrays.equals(before, after);
        }

        public Owner owner() {
            return new Owner(location, chunk, id, amount, voidExcess, capacity);
        }
    }
}
