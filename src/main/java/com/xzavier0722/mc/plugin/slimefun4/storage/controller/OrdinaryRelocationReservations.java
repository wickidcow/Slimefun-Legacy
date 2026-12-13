package com.xzavier0722.mc.plugin.slimefun4.storage.controller;

import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

/**
 * In-memory, exact-generation reservation index for ordinary block relocations.
 * Both endpoint entries are published together; a read never takes the update monitor.
 * This index alone does not fence controller mutations or prove durable database custody.
 */
final class OrdinaryRelocationReservations<T> {

    private volatile Map<String, Reservation<T>> endpoints = Map.of();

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
        if (current.containsKey(source) || current.containsKey(target)) {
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

    /** One immutable snapshot for bulk admission and eviction checks. */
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
