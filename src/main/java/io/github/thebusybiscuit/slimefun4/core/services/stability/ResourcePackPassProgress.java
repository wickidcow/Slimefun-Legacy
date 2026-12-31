package io.github.thebusybiscuit.slimefun4.core.services.stability;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Progress of a single preview or repair. A saved authorization can belong to a different operation.
 * Read counters on demand without walking any live inventory, work queue or database.
 */
final class ResourcePackPassProgress {
    private final String label;
    private final boolean numeric;
    final boolean stackCheck;
    private final long started;
    final ItemDoctorReport loaded;
    final AtomicInteger pending = new AtomicInteger();

    // One dispatcher consumes the initial chunk and universal entries. They can discover
    // any number of inventories, and a physical inventory can need multiple visits.
    volatile int sourcesRemaining = -1;
    volatile int backpackIdsRemaining = -1;
    volatile boolean inventoriesDone;
    volatile boolean backpacksDone;
    private volatile Database database;
    NetworksDrawerSession drawers;
    volatile String drawerStatus;

    ResourcePackPassProgress(String operation, boolean repair, long now) {
        label = operation + (repair ? " repair" : " preview");
        stackCheck = operation.equals("stack");
        numeric = stackCheck || operation.equals("sync") || operation.equals("refresh") || operation.equals("update");
        loaded = new ItemDoctorReport(repair);
        started = now;
    }

    static final class Database {
        final ItemDoctorReport report;
        final int attempt;
        volatile long total = -1;
        volatile long visited;
        volatile boolean saving;
        volatile boolean retrying;

        Database(boolean repair, int attempt) {
            this.report = new ItemDoctorReport(repair);
            this.attempt = attempt;
        }

        String phase() {
            if (retrying) return "Storage busy, retry pending";
            if (saving) return "Saving and verifying database rows";
            return total < 0 ? "Reading database snapshot" : "Checking database rows";
        }
    }

    Database beginDatabase(int attempt) {
        var next = new Database(loaded.isRepairMode(), attempt);
        database = next;
        return next;
    }

    List<String> running(long now) {
        if (label.equals("networks repair")) return List.of(header("Running", "Private drawers", now), drawerStatus);
        Database db = database;
        String phase = db != null
                ? db.phase()
                : inventoriesDone && backpacksDone
                        ? "Waiting for saves"
                        : inventoriesDone
                                ? "Backpacks"
                                : backpacksDone ? "Live inventories" : "Inventories and backpacks";
        var lines = new ArrayList<String>();
        lines.add(header("Running", phase, now));
        addLive(lines);
        if (db == null) {
            lines.add("Waiting for dispatch | chunks and universal entries " + remaining(sourcesRemaining)
                    + " | backpack IDs left " + remaining(backpackIdsRemaining)
                    + " | tasks and saves in flight " + pending.get());
        } else {
            long total = db.total;
            long visited = db.visited;
            lines.add("Database attempt " + (db.attempt + 1)
                    + (total < 0
                            ? ""
                            : " | rows visited " + visited + " of " + total + " | remaining " + (total - visited))
                    + " | candidates " + db.report.getItemModelCandidates());
        }
        if (drawerStatus != null) lines.add(drawerStatus);
        addIssues(lines, db == null ? null : db.report);
        return List.copyOf(lines);
    }

    // Retain only the rendered counters. No inventory, report or executor survives in the history.
    List<String> finished(ResourcePackDoctorService.SweepResult result, long now) {
        var saved = result.persisted();
        String outcome = result.storageBusy()
                ? "Incomplete, storage busy"
                : loaded.getFailures() + saved.getFailures() > 0 ? "Finished with failures" : "Complete";
        var lines = new ArrayList<String>();
        lines.add(header("Last pass", outcome, now));
        if (label.equals("networks repair")) return List.of(lines.get(0), drawerStatus);
        addLive(lines);
        lines.add("Database rows | visited " + result.persistedRows() + " | saved " + result.rewrittenRows()
                + " | deferred " + result.deferredRows() + " | protected in cache " + result.coldCachedRows());
        lines.add((label.startsWith("update ") ? "Database items | candidates " : "Database models | candidates ")
                + saved.getItemModelCandidates()
                + (loaded.isRepairMode() && numeric ? " | verified repairs " + saved.getItemModelRepairs() : ""));
        if (drawerStatus != null) lines.add(drawerStatus);
        addIssues(lines, saved);
        return List.copyOf(lines);
    }

    List<String> interrupted(long now) {
        return List.of(header("Last pass", "Interrupted", now), "Check the server log before retrying.");
    }

    private void addLive(List<String> lines) {
        lines.addAll(loaded.storageSummary());
        lines.add("Live and backpack storage | inventories " + loaded.getInventories() + " | backpacks "
                + loaded.getBackpacks() + " | stacks " + loaded.getScannedStacks());
        lines.add((label.startsWith("update ") ? "Live items | candidates " : "Live models | candidates ")
                + loaded.getItemModelCandidates() + " | repairs " + loaded.getItemModelRepairs());
    }

    private void addIssues(List<String> lines, ItemDoctorReport saved) {
        long conflicts = loaded.getItemModelConflicts() + (saved == null ? 0 : saved.getItemModelConflicts());
        long failures = loaded.getFailures() + (saved == null ? 0 : saved.getFailures());
        long managed = loaded.getItemModelManagedOwnerDeferrals()
                + (saved == null ? 0 : saved.getItemModelManagedOwnerDeferrals());
        long unresolved = loaded.getItemModelUnresolvedOwnerDeferrals()
                + (saved == null ? 0 : saved.getItemModelUnresolvedOwnerDeferrals());
        long readiness =
                loaded.getItemModelReadinessDeferrals() + (saved == null ? 0 : saved.getItemModelReadinessDeferrals());
        if (label.startsWith("update ")) {
            lines.add("Protected items " + conflicts + " | menu placeholders skipped "
                    + (loaded.menuPlaceholders() + (saved == null ? 0 : saved.menuPlaceholders())) + " | failures "
                    + failures);
        } else {
            lines.add("Preserved conflicts " + conflicts + " | failures " + failures);
        }
        if (managed != 0 || unresolved != 0 || readiness != 0) {
            lines.add("Deferrals (encounters) | unready " + readiness + " | managed " + managed + " | unresolved "
                    + unresolved);
        }
    }

    private String header(String kind, String phase, long now) {
        long seconds = TimeUnit.NANOSECONDS.toSeconds(now - started);
        return kind + " | " + label + " | " + phase + " | " + seconds / 60 + "m " + seconds % 60 + "s elapsed";
    }

    private static String remaining(int value) {
        return value < 0 ? "counting" : Integer.toString(value);
    }
}
