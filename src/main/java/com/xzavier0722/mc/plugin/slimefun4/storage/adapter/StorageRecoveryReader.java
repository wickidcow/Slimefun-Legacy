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

    Report inspectRecovery(DataType scope, boolean encoded);
}
