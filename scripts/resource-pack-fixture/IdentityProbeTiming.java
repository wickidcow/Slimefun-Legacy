package io.github.wickidcow.validation;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Consumer;
import java.util.function.LongSupplier;

/** Owner-confined timing evidence. No item bytes or private inventory contents enter diagnostics. */
final class IdentityProbeTiming {
    @FunctionalInterface
    interface CheckedSupplier<T> {
        T get() throws Exception;
    }

    @FunctionalInterface
    interface CheckedRunnable {
        void run() throws Exception;
    }

    private final String action;
    private final String runId;
    private final LongSupplier clock;
    private final Consumer<String> diagnostic;
    private final List<Map<String, Object>> slices = new ArrayList<>();
    private final List<Map<String, Object>> units = new ArrayList<>();
    private final List<Map<String, Object>> operations = new ArrayList<>();
    private long slice;
    private String stage = "";
    private String itemId = "";
    private boolean unitActive;

    IdentityProbeTiming(String action, String runId, LongSupplier clock, Consumer<String> diagnostic) {
        this.action = Objects.requireNonNull(action);
        this.runId = Objects.requireNonNull(runId);
        this.clock = Objects.requireNonNull(clock);
        this.diagnostic = Objects.requireNonNull(diagnostic);
    }

    long now() {
        return clock.getAsLong();
    }

    void sliceBegin(long sequence, long queued, long entry, String nextStage, String nextItem) {
        slice = sequence;
        diagnostic.accept("IDENTITY_PROBE_SLICE_BEGIN run=" + runId + " action=" + action
                + " slice=" + sequence + " queued=" + queued + " entry=" + entry
                + " stage=" + clean(nextStage) + " item=" + clean(nextItem));
    }

    void sliceEnd(
            long sequence,
            long queued,
            long entry,
            int startUnit,
            String startStage,
            String endStage,
            boolean successful) {
        diagnostic.accept("IDENTITY_PROBE_SLICE_END run=" + runId + " action=" + action
                + " slice=" + sequence + " units=" + (units.size() - startUnit)
                + " before_log_elapsed=" + (now() - entry) + " successful=" + successful);
        long end = now();
        var row = new LinkedHashMap<String, Object>();
        row.put("sequence", sequence);
        row.put("enqueued_nanos", queued);
        row.put("start_nanos", entry);
        row.put("end_nanos", end);
        row.put("elapsed_nanos", end - entry);
        row.put("queue_delay_nanos", entry - queued);
        row.put("start_unit", startUnit);
        row.put("end_unit", units.size());
        row.put("units", units.size() - startUnit);
        row.put("stage_start", clean(startStage));
        row.put("stage_end", clean(endStage));
        row.put("successful", successful);
        slices.add(row);
    }

    int unitCount() {
        return units.size();
    }

    long unitBegin(String nextStage, String nextItem) {
        if (unitActive) throw new IllegalStateException("Nested identity unit");
        stage = clean(nextStage);
        itemId = clean(nextItem);
        unitActive = true;
        return now();
    }

    void unitEnd(long start, boolean successful) {
        long end = now();
        var row = new LinkedHashMap<String, Object>();
        row.put("sequence", units.size());
        row.put("slice", slice);
        row.put("stage", stage);
        row.put("item_id", itemId);
        row.put("start_nanos", start);
        row.put("end_nanos", end);
        row.put("elapsed_nanos", end - start);
        row.put("successful", successful);
        units.add(row);
        unitActive = false;
    }

    <T> T measure(String operation, CheckedSupplier<T> body) throws Exception {
        if (!unitActive) throw new IllegalStateException("Operation outside identity unit");
        long announced = now();
        // A start breadcrumb survives a stalled/crashed operation. Only public IDs and operation names are logged.
        diagnostic.accept("IDENTITY_PROBE_OPERATION_BEGIN run=" + runId + " action=" + action
                + " slice=" + slice + " unit=" + units.size() + " stage=" + stage + " item=" + itemId
                + " operation=" + clean(operation) + " announced=" + announced);
        long start = now();
        boolean successful = false;
        try {
            T result = body.get();
            successful = true;
            return result;
        } finally {
            long end = now();
            var row = new LinkedHashMap<String, Object>();
            row.put("sequence", operations.size());
            row.put("unit", units.size());
            row.put("slice", slice);
            row.put("stage", stage);
            row.put("item_id", itemId);
            row.put("name", clean(operation));
            row.put("start_nanos", start);
            row.put("end_nanos", end);
            row.put("elapsed_nanos", end - start);
            row.put("logging_nanos", start - announced);
            row.put("successful", successful);
            operations.add(row);
            if (!successful || end - start >= 50_000_000L) {
                diagnostic.accept("IDENTITY_PROBE_OPERATION_END run=" + runId + " unit=" + units.size()
                        + " operation=" + clean(operation) + " elapsed=" + (end - start)
                        + " successful=" + successful);
            }
        }
    }

    void measureVoid(String operation, CheckedRunnable body) throws Exception {
        measure(operation, () -> {
            body.run();
            return null;
        });
    }

    void finalizationBegin(long queued, long entry) {
        diagnostic.accept("IDENTITY_PROBE_FINALIZATION_BEGIN run=" + runId + " action=" + action + " queued=" + queued
                + " entry=" + entry);
    }

    void finalizationEnd(long entry, boolean successful) {
        diagnostic.accept("IDENTITY_PROBE_FINALIZATION_END run=" + runId + " action=" + action + " elapsed="
                + (now() - entry) + " successful=" + successful);
    }

    void writeCompleted(Path target) throws IOException {
        if (unitActive) throw new IllegalStateException("Identity timing written during a unit");
        var root = new LinkedHashMap<String, Object>();
        root.put("schema", 1);
        root.put("action", action);
        root.put("run_id", runId);
        root.put("status", "COMPLETE");
        root.put(
                "scope",
                "All assertion work and work-callback evidence complete; acceptance also requires the atomic PASS marker. Final publication duration is in FINALIZATION diagnostics.");
        root.put("slice_count", slices.size());
        root.put("unit_count", units.size());
        root.put("operation_count", operations.size());
        root.put("max_slice_nanos", maximum(slices));
        root.put("max_unit_nanos", maximum(units));
        root.put("max_operation_nanos", maximum(operations));
        root.put("slices", slices);
        root.put("units", units);
        root.put("operations", operations);
        Files.writeString(target, json(root) + '\n', StandardCharsets.UTF_8, StandardOpenOption.CREATE_NEW);
    }

    private static long maximum(List<Map<String, Object>> rows) {
        return rows.stream()
                .mapToLong(row -> ((Number) row.get("elapsed_nanos")).longValue())
                .max()
                .orElse(0L);
    }

    private static String clean(String value) {
        return value == null ? "" : value.replace('\n', '_').replace('\r', '_');
    }

    private static String json(Object value) {
        if (value instanceof Map<?, ?> map) {
            return map.entrySet().stream()
                    .map(entry -> json(entry.getKey().toString()) + ":" + json(entry.getValue()))
                    .collect(java.util.stream.Collectors.joining(",", "{", "}"));
        }
        if (value instanceof List<?> list) {
            return list.stream()
                    .map(IdentityProbeTiming::json)
                    .collect(java.util.stream.Collectors.joining(",", "[", "]"));
        }
        if (value instanceof Number || value instanceof Boolean) return value.toString();
        String text = Objects.toString(value, "");
        var escaped = new StringBuilder("\"");
        for (int i = 0; i < text.length(); i++) {
            char ch = text.charAt(i);
            if (ch == '\\' || ch == '"') escaped.append('\\').append(ch);
            else if (ch < 32) escaped.append(String.format("\\u%04x", (int) ch));
            else escaped.append(ch);
        }
        return escaped.append('"').toString();
    }
}
