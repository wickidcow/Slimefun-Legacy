package io.github.thebusybiscuit.slimefun4.api.items;

import java.util.AbstractList;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.RandomAccess;
import java.util.Set;

/**
 * Registration repeatedly appends after checking membership. Large groups previously
 * scanned every earlier item on each append. SlimefunItem equality and hashing are
 * final and use the immutable ID. Keep the ordered, mutable list authoritative.
 */
final class GroupItemList extends AbstractList<SlimefunItem> implements RandomAccess {
    private static final int INDEX_THRESHOLD = 64;
    private final ArrayList<SlimefunItem> entries = new ArrayList<>();
    private Set<SlimefunItem> membership;

    @Override
    public SlimefunItem get(int index) {
        return entries.get(index);
    }

    @Override
    public int size() {
        return entries.size();
    }

    @Override
    public boolean contains(Object item) {
        return membership != null && item instanceof SlimefunItem ? membership.contains(item) : entries.contains(item);
    }

    @Override
    public void add(int index, SlimefunItem item) {
        entries.add(index, item);
        modCount++;
        if (membership != null) membership.add(item);
        else if (size() >= INDEX_THRESHOLD) membership = new HashSet<>(entries);
    }

    // Addons can edit getItems() through iterators and sublists, even introducing
    // duplicates. Discard the index on replacement/removal and rebuild on the next add.
    @Override
    public SlimefunItem set(int index, SlimefunItem item) {
        membership = null;
        return entries.set(index, item);
    }

    @Override
    public SlimefunItem remove(int index) {
        var removed = entries.remove(index);
        membership = null;
        modCount++;
        return removed;
    }

    @Override
    protected void removeRange(int from, int to) {
        entries.subList(from, to).clear();
        membership = null;
        modCount++;
    }
}
