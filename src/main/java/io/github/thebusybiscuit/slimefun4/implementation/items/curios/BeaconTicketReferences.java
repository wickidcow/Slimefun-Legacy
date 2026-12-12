package io.github.thebusybiscuit.slimefun4.implementation.items.curios;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;

/** Owned by the synchronized Beacon manager. A location can contribute at most one reference to each chunk. */
final class BeaconTicketReferences<L, C> {
    private final Map<C, Set<L>> owners = new HashMap<>();

    int size() {
        return owners.size();
    }

    boolean hasNoOwners() {
        return owners.values().stream().allMatch(Set::isEmpty);
    }

    boolean contains(C chunk) {
        return owners.containsKey(chunk);
    }

    boolean acquire(L location, Set<C> chunks, Predicate<C> add, Predicate<C> remove) {
        Set<C> added = new HashSet<>();
        for (C chunk : chunks) {
            Set<L> references = owners.get(chunk);
            if (references != null && references.isEmpty()) {
                // The previous removal threw. Resolve that ticket before acquiring it again.
                if (!remove.test(chunk)) {
                    release(location, added, remove);
                    return false;
                }
                owners.remove(chunk);
                references = null;
            }
            if (references == null) {
                if (!add.test(chunk)) {
                    // Undo only this attempt, including any references to shared tickets.
                    release(location, added, remove);
                    return false;
                }
                references = new HashSet<>();
                owners.put(chunk, references);
            }
            if (references.add(location)) {
                added.add(chunk);
            }
        }
        return true;
    }

    void release(L location, Set<C> chunks, Predicate<C> remove) {
        for (C chunk : chunks) {
            Set<L> references = owners.get(chunk);
            if (references != null && references.remove(location) && references.isEmpty() && remove.test(chunk)) {
                owners.remove(chunk);
            }
        }
    }

    void clear(Predicate<C> remove) {
        for (C chunk : Set.copyOf(owners.keySet())) {
            owners.get(chunk).clear();
            if (remove.test(chunk)) {
                owners.remove(chunk);
            }
        }
    }
}
