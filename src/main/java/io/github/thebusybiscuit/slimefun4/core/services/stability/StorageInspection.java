package io.github.thebusybiscuit.slimefun4.core.services.stability;

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;

/** One template per loaded owner. A virtual cargo offer is never an additional balance. */
final class StorageInspection {
    enum Kind {
        BARREL("Fluffy barrels"),
        DRAWER("BetterChests drawers"),
        IE("BetterChests IE units");

        final String label;

        Kind(String label) {
            this.label = label;
        }
    }

    private static final class Counts {
        long inspected, empty, different, candidates, updated, deferred;
        final List<String> samples = new ArrayList<>();
    }

    private final EnumMap<Kind, Counts> counts = new EnumMap<>(Kind.class);

    private Counts forKind(Kind kind) {
        return counts.computeIfAbsent(kind, ignored -> new Counts());
    }

    synchronized void empty(Kind kind) {
        forKind(kind).empty++;
    }

    synchronized void inspect(Kind kind, String where, String id, long quantity, boolean different, boolean candidate) {
        var c = forKind(kind);
        c.inspected++;
        if (candidate) c.candidates++;
        if (different) {
            c.different++;
            if (c.samples.size() < 4)
                c.samples.add(where + " " + id + " x" + quantity + (candidate ? " (review)" : " (protected)"));
        }
    }

    synchronized void defer(Kind kind, String where, String reason) {
        var c = forKind(kind);
        c.deferred++;
        if (c.samples.size() < 4) c.samples.add(where + " deferred (" + reason + ")");
    }

    synchronized void saved(Kind kind) {
        forKind(kind).updated++;
    }

    synchronized boolean hasCandidates() {
        return counts.values().stream().anyMatch(c -> c.candidates != 0);
    }

    synchronized List<String> summary() {
        List<String> lines = new ArrayList<>();
        counts.forEach((kind, c) -> {
            lines.add(kind.label + " (loaded) | templates " + c.inspected + " | empty " + c.empty
                    + " | different " + c.different + " | eligible " + c.candidates + " | saved " + c.updated
                    + " | deferred " + c.deferred + (kind == Kind.IE ? " | read-only" : ""));
            for (String sample : c.samples) lines.add(kind.label + " | " + sample);
        });
        return List.copyOf(lines);
    }
}
