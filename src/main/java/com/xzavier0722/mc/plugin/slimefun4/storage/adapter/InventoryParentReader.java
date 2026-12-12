package com.xzavier0722.mc.plugin.slimefun4.storage.adapter;

import com.xzavier0722.mc.plugin.slimefun4.storage.common.DataScope;
import com.xzavier0722.mc.plugin.slimefun4.storage.common.RecordSet;
import java.util.List;

/** Optional read projection for maintenance of persisted machine inventories. */
public interface InventoryParentReader {
    /**
     * Return the key and Slimefun ID of every parent with saved slots in the matching inventory.
     * Preserve duplicate parent records for ambiguity checks. Multiple slots must not multiply a parent.
     * The caller reads inventory rows separately so a missing parent never hides saved items.
     */
    List<RecordSet> readInventoryParents(DataScope recordScope);
}
