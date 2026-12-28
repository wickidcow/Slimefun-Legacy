package com.xzavier0722.mc.plugin.slimefun4.storage.adapter;

import com.xzavier0722.mc.plugin.slimefun4.storage.common.DataType;
import java.util.List;

/** Structural diagnostics on the read executor. Never interpret a finding as proof of lost stock. */
public interface StorageRecoveryReader {
    record Report(long checked, long flagged, List<String> examples) {
        public Report {
            examples = List.copyOf(examples);
        }
    }

    /** Rows are streamed sequentially. Profiles precede backpack slots, then the block controller supplies units. */
    interface LinkVisitor {
        void profile(String id, String owner, int number);

        /** Keep both possible identifiers for conflict checks. A negative number cannot establish a link. */
        default void unverifiedProfile(String id, String owner, int number) {
            profile(id, owner, -1);
        }

        /** Negative reserve denotes unverified stock, including ambiguous backpack slots and physical buffer rows. */
        void slot(String parent, int slot, SlotKind kind, long reserve, byte[] bytes);
    }

    enum SlotKind {
        BACKPACK,
        BUFFER,
        DISPLAY
    }

    default void readLinks(DataType scope, boolean encoded, LinkVisitor visitor) {
        throw new UnsupportedOperationException("Storage link scan is unavailable");
    }

    Report inspectRecovery(DataType scope, boolean encoded);
}
