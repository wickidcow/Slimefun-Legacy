package com.xzavier0722.mc.plugin.slimefun4.storage.controller;

import com.xzavier0722.mc.plugin.slimefun4.storage.common.OrdinaryRelocationIntent;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * In-memory, exact-generation reservation index for ordinary block relocations.
 * Both endpoint entries are published together; a read never takes the update monitor.
 * Mutation permits and reservations share one admission monitor. Callers must hold
 * their permits through the actual mutation (including deferred writer custody).
 * No world, database or callback work is executed under this monitor.
 */
final class OrdinaryRelocationReservations<T> {

    // Entries are either an exact live Reservation or an unresolved durable intent.
    private volatile Map<String, Object> endpoints = Map.of();
    private final Map<String, Integer> activeMutations = new HashMap<>();
    private MutationPermit bulkMutation;

    /**
     * Construct the startup index from a complete successful journal scan, before admitting
     * any loader, ticker, cache publication or mutation. A failed scan must abort startup;
     * it must never fall back to an empty index. Recovery holds cannot be released by a live token.
     */
    static <T> OrdinaryRelocationReservations<T> recovering(List<OrdinaryRelocationIntent> intents) {
        var index = new OrdinaryRelocationReservations<T>();
        var next = new HashMap<String, Object>();
        var ids = new HashSet<UUID>();
        for (var intent : List.copyOf(intents)) {
            if (!ids.add(intent.id())
                    || next.putIfAbsent(intent.source(), intent) != null
                    || next.putIfAbsent(intent.target(), intent) != null) {
                throw new IllegalArgumentException("Overlapping or duplicated persisted relocation intent");
            }
        }
        index.endpoints = Map.copyOf(next);
        return index;
    }

    /**
     * Atomically admit a known set of ordinary mutation locations, or refuse without waiting.
     * Multiple ordinary mutations can coexist; this does not replace existing owner locks.
     * A caller must not mutate any endpoint outside the admitted set or release prematurely.
     */
    synchronized Optional<MutationPermit> tryEnterMutation(Set<String> locations) {
        var keys = Set.copyOf(locations);
        if (keys.isEmpty() || keys.stream().anyMatch(String::isBlank)) {
            throw new IllegalArgumentException("Mutation requires nonempty exact endpoints");
        }
        if (bulkMutation != null || keys.stream().anyMatch(endpoints::containsKey)) {
            return Optional.empty();
        }
        // Refuse rather than partially increment if the counter is exhausted.
        if (keys.stream().anyMatch(key -> activeMutations.getOrDefault(key, 0) == Integer.MAX_VALUE)) {
            throw new IllegalStateException("Mutation admission count exhausted");
        }
        var permit = new MutationPermit(keys, false);
        keys.forEach(key -> activeMutations.merge(key, 1, Integer::sum));
        return Optional.of(permit);
    }

    /**
     * Conservative admission for a mutation whose complete endpoint set is not available.
     * No relocation, recovery hold or other mutation may overlap this bulk permit.
     */
    synchronized Optional<MutationPermit> tryEnterBulkMutation() {
        if (bulkMutation != null || !endpoints.isEmpty() || !activeMutations.isEmpty()) {
            return Optional.empty();
        }
        bulkMutation = new MutationPermit(Set.of(), true);
        return Optional.of(bulkMutation);
    }

    final class MutationPermit implements AutoCloseable {
        private final Set<String> locations;
        private final boolean bulk;
        private boolean closed;

        private MutationPermit(Set<String> locations, boolean bulk) {
            this.locations = locations;
            this.bulk = bulk;
        }

        @Override
        public void close() {
            synchronized (OrdinaryRelocationReservations.this) {
                if (closed) {
                    return;
                }
                if (bulk) {
                    if (bulkMutation != this) {
                        throw new IllegalStateException("Bulk mutation permit ownership changed");
                    }
                    bulkMutation = null;
                } else {
                    locations.forEach(key -> activeMutations.compute(key, (ignored, count) -> {
                        if (count == null || count <= 0) {
                            throw new IllegalStateException("Mutation permit ownership changed");
                        }
                        return count == 1 ? null : count - 1;
                    }));
                }
                closed = true;
            }
        }
    }


    /**
     * Attempts to reserve both locations without waiting for an existing move to finish.
     * The caller must separately establish source ownership and destination vacancy under
     * the controller's mutation admission protocol. No world or database work belongs here.
     */
    synchronized Optional<Reservation<T>> tryReserve(String source, String target, T sourceOwner) {
        Objects.requireNonNull(source, "source");
        Objects.requireNonNull(target, "target");
        Objects.requireNonNull(sourceOwner, "sourceOwner");
        if (source.isBlank() || target.isBlank() || source.equals(target)) {
            throw new IllegalArgumentException("Relocation requires distinct nonempty endpoints");
        }
        var current = endpoints;
        if (bulkMutation != null
                || activeMutations.containsKey(source)
                || activeMutations.containsKey(target)
                || current.containsKey(source)
                || current.containsKey(target)) {
            return Optional.empty();
        }
        var reservation = new Reservation<>(source, target, sourceOwner);
        var next = new HashMap<>(current);
        next.put(source, reservation);
        next.put(target, reservation);
        endpoints = Map.copyOf(next);
        return Optional.of(reservation);
    }

    boolean isReserved(String location) {
        return endpoints.containsKey(location);
    }

    boolean isRecoveryHeld(String location) {
        return endpoints.get(location) instanceof OrdinaryRelocationIntent;
    }

    /** One immutable diagnostic snapshot; use a permit, not this check, for mutation admission. */
    Set<String> reservedLocations() {
        return endpoints.keySet();
    }

    boolean isHeld(Reservation<T> reservation) {
        Objects.requireNonNull(reservation, "reservation");
        var current = endpoints;
        return current.get(reservation.source()) == reservation && current.get(reservation.target()) == reservation;
    }

    /**
     * Releases only this exact reservation. The caller must establish a safe pre-execution
     * refusal or verified durable outcome and finish the associated cache/world handling
     * before calling this method. Ambiguous outcomes must keep both endpoints reserved.
     */
    synchronized boolean release(Reservation<T> reservation) {
        if (!isHeld(reservation)) {
            return false;
        }
        var next = new HashMap<>(endpoints);
        next.remove(reservation.source());
        next.remove(reservation.target());
        endpoints = Map.copyOf(next);
        return true;
    }

    static final class Reservation<T> {
        private final String source;
        private final String target;
        private final T sourceOwner;

        private Reservation(String source, String target, T sourceOwner) {
            this.source = source;
            this.target = target;
            this.sourceOwner = sourceOwner;
        }

        String source() {
            return source;
        }

        String target() {
            return target;
        }

        T sourceOwner() {
            return sourceOwner;
        }
    }
}
