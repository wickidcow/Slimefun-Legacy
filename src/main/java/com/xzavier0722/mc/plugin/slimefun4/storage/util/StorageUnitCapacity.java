package com.xzavier0722.mc.plugin.slimefun4.storage.util;

import com.xzavier0722.mc.plugin.slimefun4.storage.adapter.StorageUnitStore;
import javax.annotation.Nullable;
import org.jetbrains.annotations.ApiStatus;

/** Doctor only. Never clamp or rewrite a ledger to make it fit a known machine. */
@ApiStatus.Internal
public final class StorageUnitCapacity {
    private static final long[] IE2_LIMITS = {1024, 6400, 25600, 102400, 409600, 1_600_000_000};
    // Index by the persisted ID. Networks registers IDs 9 and 10 between IDs 0 and 1.
    private static final long[] QUANTUM_LIMITS = {
        64,
        4096,
        32768,
        262144,
        2097152,
        16777216,
        134217728,
        1073741824,
        Integer.MAX_VALUE,
        256,
        1024,
        Integer.MAX_VALUE * 16L,
        Integer.MAX_VALUE * 256L,
        Integer.MAX_VALUE * 4096L,
        Integer.MAX_VALUE * 65536L
    };

    private StorageUnitCapacity() {}

    public static long maximum(String id, @Nullable String limit) {
        boolean quantum = StorageUnitStore.QUANTUM.contains(id);
        if (!quantum && !StorageUnitStore.UNITS.contains(id)) return -1;
        int tier = Integer.parseInt(id.substring(id.lastIndexOf('_') + 1));
        if (!quantum) return IE2_LIMITS[tier - 1];
        long maximum = QUANTUM_LIMITS[tier];
        if (limit == null) return maximum;
        try {
            long custom = Long.parseLong(limit);
            return custom > 0 && custom <= maximum && Long.toString(custom).equals(limit) ? custom : -1;
        } catch (NumberFormatException invalid) {
            return -1;
        }
    }
}
