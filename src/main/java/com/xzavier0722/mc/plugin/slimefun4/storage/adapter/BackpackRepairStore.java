package com.xzavier0722.mc.plugin.slimefun4.storage.adapter;

import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Optional Doctor capability. Adapters without an atomic storage contract cannot repair saved backpacks. */
public interface BackpackRepairStore {
    record Owner(String player, int number, int size) {
        public Owner {
            if (!canonical(player) || number < 0 || size < 9 || size > 54 || size % 9 != 0) {
                throw new IllegalArgumentException("Invalid backpack owner");
            }
        }
    }

    static boolean canonical(String id) {
        try {
            return id != null && UUID.fromString(id).toString().equals(id);
        } catch (IllegalArgumentException malformed) {
            return false;
        }
    }

    record Change(String id, Owner owner, int slot, byte[] before, byte[] after) {
        public Change {
            if (!canonical(id)
                    || owner == null
                    || slot < 0
                    || slot >= owner.size()
                    || before.length == 0
                    || after.length == 0) {
                throw new IllegalArgumentException("Invalid backpack repair");
            }
            before = before.clone();
            after = after.clone();
        }

        @Override
        public byte[] before() {
            return before.clone();
        }

        @Override
        public byte[] after() {
            return after.clone();
        }
    }

    Map<String, Owner> backpackOwners();

    /** False means a failed precondition before the first mutation. An exception may mean an uncertain commit. */
    boolean repairBackpacks(List<Change> changes);
}
