package com.xzavier0722.mc.plugin.slimefun4.storage.adapter;

import com.xzavier0722.mc.plugin.slimefun4.storage.common.DataScope;
import java.util.List;

/** Optional adapter contract for Doctor. Never create a parent row or replace its children. */
public interface BlockIdentityStore {
    /** Apply all exact old-ID comparisons and updates in one transaction, or throw on any uncertainty. */
    void rewriteBlockIds(List<Change> changes);

    record Change(DataScope scope, String key, String expectedId, String replacementId) {
        public Change {
            if (scope != DataScope.BLOCK_RECORD && scope != DataScope.UNIVERSAL_RECORD) {
                throw new IllegalArgumentException("Not a block identity scope");
            }
            for (String value : List.of(key, expectedId, replacementId)) {
                if (value.isBlank() || value.indexOf('\0') >= 0) {
                    throw new IllegalArgumentException("Invalid block identity");
                }
            }
            if (expectedId.equals(replacementId)) throw new IllegalArgumentException("Unchanged block identity");
        }
    }
}
