package io.github.thebusybiscuit.slimefun4.core.services.stability;

import io.github.thebusybiscuit.slimefun4.api.diagnostics.LegacyItemSchemaCandidate;
import io.github.thebusybiscuit.slimefun4.api.diagnostics.LegacyItemSchemaValidation;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import javax.annotation.Nonnull;
import javax.annotation.Nullable;

/** Thread-safe progress and result counters for an item doctor run. */
public final class ItemDoctorReport {

    private static final int SAMPLE_LIMIT = 12;
    private static final long MAX_IDENTITY_INSPECTIONS = 20_000L;

    private final boolean repairMode;
    private final long startedAtNanos = System.nanoTime();
    private final AtomicBoolean complete = new AtomicBoolean();
    private final AtomicLong inventories = new AtomicLong();
    private final AtomicLong backpacks = new AtomicLong();
    private final AtomicLong scannedBlocks = new AtomicLong();
    private final AtomicLong cjkBlocks = new AtomicLong();
    private final AtomicLong repairedBlocks = new AtomicLong();
    private final AtomicLong legacyBlockIds = new AtomicLong();
    private final AtomicLong unknownBlockIds = new AtomicLong();
    private final AtomicLong scannedStacks = new AtomicLong();
    private final AtomicLong slimefunStacks = new AtomicLong();
    private final AtomicLong cjkStacks = new AtomicLong();
    private final AtomicLong repairedStacks = new AtomicLong();
    private final AtomicLong unknownIds = new AtomicLong();
    private final AtomicLong unresolvedTemplates = new AtomicLong();
    private final AtomicLong legacyMigrationCandidates = new AtomicLong();
    private final AtomicLong schemaMigrationCandidates = new AtomicLong();
    private final AtomicLong schemaValidatedCandidates = new AtomicLong();
    private final AtomicLong itemModelCandidates = new AtomicLong();
    private final AtomicLong itemModelRepairs = new AtomicLong();
    private final AtomicLong menuPlaceholders = new AtomicLong();
    private final AtomicLong itemModelConflicts = new AtomicLong();
    private final AtomicLong exactModelMatches = new AtomicLong();
    private final AtomicLong preservedNumericConflicts = new AtomicLong();
    private final AtomicLong itemModelManagedOwnerDeferrals = new AtomicLong();
    private final AtomicLong itemModelUnresolvedOwnerDeferrals = new AtomicLong();
    private final AtomicLong itemModelReadinessDeferrals = new AtomicLong();
    private final Map<String, AtomicLong> itemModelReadinessDeferralCounts = new ConcurrentHashMap<>();
    private final AtomicLong failures = new AtomicLong();
    private final AtomicLong identityObserved = new AtomicLong();
    private final AtomicLong identityTemplateMatches = new AtomicLong();
    private final AtomicLong identityPresentationCandidates = new AtomicLong();
    private final AtomicLong identityBlankLoreVariants = new AtomicLong();
    private final AtomicLong identityOtherDifferences = new AtomicLong();
    private final AtomicLong identityUnavailable = new AtomicLong();
    private final Map<String, AtomicLong> legacyMigrationCandidateCounts = new ConcurrentHashMap<>();
    private final Map<SchemaMigrationKey, AtomicLong> schemaMigrationCandidateCounts = new ConcurrentHashMap<>();
    private final Map<SchemaValidationKey, AtomicLong> schemaValidationCounts = new ConcurrentHashMap<>();
    private final Map<String, AtomicLong> itemModelCandidateCounts = new ConcurrentHashMap<>();
    private final Map<String, AtomicLong> itemModelConflictCounts = new ConcurrentHashMap<>();
    private final Set<String> legacyBlockIdSamples = Collections.synchronizedSet(new LinkedHashSet<>());
    private final Set<String> unknownBlockIdSamples = Collections.synchronizedSet(new LinkedHashSet<>());
    private final Set<String> unknownIdSamples = Collections.synchronizedSet(new LinkedHashSet<>());
    private final Set<String> unresolvedTemplateSamples = Collections.synchronizedSet(new LinkedHashSet<>());
    private final Set<String> identityPresentationCandidateIds = Collections.synchronizedSet(new LinkedHashSet<>());
    private final Set<String> identityBlankLoreVariantIds = Collections.synchronizedSet(new LinkedHashSet<>());
    private volatile LegacyItemSchemaProbeService.Session schemaProbeSession;
    private volatile long completedAtNanos;

    public ItemDoctorReport(boolean repairMode) {
        this.repairMode = repairMode;
    }

    void inventoryScanned() {
        inventories.incrementAndGet();
    }

    void backpackScanned() {
        backpacks.incrementAndGet();
    }

    void blockScanned() {
        scannedBlocks.incrementAndGet();
    }

    void cjkBlockFound() {
        cjkBlocks.incrementAndGet();
    }

    void blockRepaired() {
        repairedBlocks.incrementAndGet();
    }

    /** Records a persisted block ID that is declared legacy or currently resolves through an alias. */
    void legacyBlockIdFound(@Nonnull String itemId) {
        legacyBlockIds.incrementAndGet();
        addSample(legacyBlockIdSamples, itemId);
    }

    /** Records a persisted block ID that has neither a registered item nor a declared migration mapping. */
    void unknownBlockIdFound(@Nonnull String itemId) {
        unknownBlockIds.incrementAndGet();
        addSample(unknownBlockIdSamples, itemId);
    }

    void stackScanned() {
        scannedStacks.incrementAndGet();
    }

    void slimefunStackFound() {
        slimefunStacks.incrementAndGet();
    }

    /**
     * Bound expensive Bukkit metadata comparisons in a full server traversal.
     * Every encountered registered stack is counted, including those beyond the budget.
     */
    boolean reserveIdentityInspection() {
        return identityObserved.incrementAndGet() <= MAX_IDENTITY_INSPECTIONS;
    }

    void identityCompared(@Nonnull String itemId, @Nonnull HistoricalItemIdentityScanner.Result result) {
        switch (result) {
            case MATCH -> identityTemplateMatches.incrementAndGet();
            case PRESENTATION_ONLY_CANDIDATE -> {
                identityPresentationCandidates.incrementAndGet();
                addSample(identityPresentationCandidateIds, itemId);
            }
            case BLANK_LORE_LAYOUT_DIFFERENCE -> {
                identityBlankLoreVariants.incrementAndGet();
                addSample(identityBlankLoreVariantIds, itemId);
            }
            case OTHER_DIFFERENCE -> identityOtherDifferences.incrementAndGet();
            case TEMPLATE_UNAVAILABLE -> identityUnavailable.incrementAndGet();
        }
    }

    void cjkStackFound() {
        cjkStacks.incrementAndGet();
    }

    void stackRepaired() {
        repairedStacks.incrementAndGet();
    }

    void unknownIdFound(@Nonnull String itemId) {
        unknownIds.incrementAndGet();
        addSample(unknownIdSamples, itemId);
    }

    void unresolvedTemplateFound(@Nonnull String itemId) {
        unresolvedTemplates.incrementAndGet();
        addSample(unresolvedTemplateSamples, itemId);
    }

    void itemModelCandidateFound(@Nonnull String itemId) {
        itemModelCandidates.incrementAndGet();
        itemModelCandidateCounts
                .computeIfAbsent(itemId, ignored -> new AtomicLong())
                .incrementAndGet();
    }

    void itemModelRepaired() {
        itemModelRepairs.incrementAndGet();
    }

    void menuPlaceholderSkipped() {
        menuPlaceholders.incrementAndGet();
    }

    long menuPlaceholders() {
        return menuPlaceholders.get();
    }

    void itemModelConflictFound(@Nonnull String itemId) {
        itemModelConflicts.incrementAndGet();
        itemModelConflictCounts
                .computeIfAbsent(itemId, ignored -> new AtomicLong())
                .incrementAndGet();
    }

    /** Records an executable legacy-ID candidate encountered during the full Doctor traversal. */
    void legacyMigrationCandidateFound(@Nonnull String legacyId) {
        legacyMigrationCandidates.incrementAndGet();
        legacyMigrationCandidateCounts
                .computeIfAbsent(legacyId, ignored -> new AtomicLong())
                .incrementAndGet();
    }

    void enableSchemaProbeSession(@Nonnull LegacyItemSchemaProbeService.Session session) {
        schemaProbeSession = session;
    }

    @Nullable LegacyItemSchemaProbeService.Session getSchemaProbeSession() {
        return schemaProbeSession;
    }

    void schemaMigrationCandidateFound(
            @Nonnull String providerId,
            @Nonnull String migrationName,
            @Nonnull String slimefunId,
            @Nonnull LegacyItemSchemaCandidate candidate) {
        schemaMigrationCandidates.incrementAndGet();
        SchemaMigrationKey key = new SchemaMigrationKey(
                providerId,
                migrationName,
                slimefunId,
                candidate.getCandidateType(),
                candidate.getReadiness(),
                candidate.getDetail(),
                candidate.getValidationClaim() != null);
        schemaMigrationCandidateCounts
                .computeIfAbsent(key, ignored -> new AtomicLong())
                .incrementAndGet();
    }

    void schemaValidationFound(
            @Nonnull String providerId,
            @Nonnull String migrationName,
            @Nonnull String slimefunId,
            @Nonnull String candidateType,
            @Nonnull LegacyItemSchemaValidation validation,
            long candidateCount) {
        if (candidateCount < 1L) {
            throw new IllegalArgumentException("candidateCount must be positive");
        }
        schemaValidatedCandidates.addAndGet(candidateCount);
        SchemaValidationKey key = new SchemaValidationKey(
                providerId, migrationName, slimefunId, candidateType, validation.getStatus(), validation.getDetail());
        schemaValidationCounts.computeIfAbsent(key, ignored -> new AtomicLong()).addAndGet(candidateCount);
    }

    void failure() {
        failures.incrementAndGet();
    }

    void markComplete() {
        synchronized (complete) {
            if (complete.get()) return;
            completedAtNanos = System.nanoTime();
            complete.set(true);
        }
    }

    // Abort can close the report while an already submitted save finishes.
    // Serialize only the two counters with completion, never the save itself.
    void creditInventorySaveIfOpen(long models, long stacks) {
        synchronized (complete) {
            if (!complete.get()) recordVerifiedItemModelRepairs(models, stacks);
        }
    }

    public boolean isRepairMode() {
        return repairMode;
    }

    public @Nonnull String getModeName() {
        return repairMode ? "repair" : "scan";
    }

    public boolean isComplete() {
        return complete.get();
    }

    public long getInventories() {
        return inventories.get();
    }

    public long getBackpacks() {
        return backpacks.get();
    }

    public long getScannedBlocks() {
        return scannedBlocks.get();
    }

    public long getCjkBlocks() {
        return cjkBlocks.get();
    }

    public long getRepairedBlocks() {
        return repairedBlocks.get();
    }

    public long getLegacyBlockIds() {
        return legacyBlockIds.get();
    }

    public long getUnknownBlockIds() {
        return unknownBlockIds.get();
    }

    public long getScannedStacks() {
        return scannedStacks.get();
    }

    public long getSlimefunStacks() {
        return slimefunStacks.get();
    }

    public long getCjkStacks() {
        return cjkStacks.get();
    }

    public long getRepairedStacks() {
        return repairedStacks.get();
    }

    public long getUnknownIds() {
        return unknownIds.get();
    }

    public long getUnresolvedTemplates() {
        return unresolvedTemplates.get();
    }

    public long getItemModelCandidates() {
        return itemModelCandidates.get();
    }

    public long getItemModelRepairs() {
        return itemModelRepairs.get();
    }

    /**
     * Whether a finished traversal has model candidates to review. Counts are historical.
     * A candidate can mean either adding or removing a model. It never authorizes a cleanup.
     * The pack's database phase and deferred owners are tracked separately.
     */
    public boolean hasModelCandidatesToReview() {
        long candidates = getItemModelCandidates();
        return isComplete() && candidates > 0 && (!isRepairMode() || getItemModelRepairs() != candidates);
    }

    public long getItemModelConflicts() {
        return itemModelConflicts.get();
    }

    void itemModelOwnerDeferred(boolean managed) {
        (managed ? itemModelManagedOwnerDeferrals : itemModelUnresolvedOwnerDeferrals).incrementAndGet();
    }

    /** Counts encountered targets (live inventories or persisted rows), not items or unique machines. */
    public long getItemModelManagedOwnerDeferrals() {
        return itemModelManagedOwnerDeferrals.get();
    }

    public long getItemModelUnresolvedOwnerDeferrals() {
        return itemModelUnresolvedOwnerDeferrals.get();
    }

    /** An inventory was not safely available; no mutation was attempted. */
    long itemModelReadinessDeferred(String reason) {
        itemModelReadinessDeferralCounts
                .computeIfAbsent(reason, ignored -> new AtomicLong())
                .incrementAndGet();
        return itemModelReadinessDeferrals.incrementAndGet();
    }

    public long getItemModelReadinessDeferrals() {
        return itemModelReadinessDeferrals.get();
    }

    public @Nonnull Map<String, Long> getItemModelReadinessDeferralCounts() {
        Map<String, Long> counts = new java.util.TreeMap<>();
        itemModelReadinessDeferralCounts.forEach((reason, count) -> counts.put(reason, count.get()));
        return Collections.unmodifiableMap(counts);
    }

    public @Nonnull Map<String, Long> getItemModelCandidateCounts() {
        List<Map.Entry<String, AtomicLong>> entries = new ArrayList<>(itemModelCandidateCounts.entrySet());
        entries.sort(Map.Entry.comparingByKey());
        Map<String, Long> snapshot = new LinkedHashMap<>();
        for (Map.Entry<String, AtomicLong> entry : entries) {
            snapshot.put(entry.getKey(), entry.getValue().get());
        }
        return Collections.unmodifiableMap(snapshot);
    }

    public @Nonnull Map<String, Long> getItemModelConflictCounts() {
        List<Map.Entry<String, AtomicLong>> entries = new ArrayList<>(itemModelConflictCounts.entrySet());
        entries.sort(Map.Entry.comparingByKey());
        Map<String, Long> snapshot = new LinkedHashMap<>();
        for (Map.Entry<String, AtomicLong> entry : entries) {
            snapshot.put(entry.getKey(), entry.getValue().get());
        }
        return Collections.unmodifiableMap(snapshot);
    }

    /** Returns the exact number of stacks whose stored ID matched a declared legacy-ID mapping. */
    public long getLegacyMigrationCandidates() {
        return legacyMigrationCandidates.get();
    }

    /** Exact per-ID counts for declared legacy migration candidates encountered by this run. */
    public @Nonnull Map<String, Long> getLegacyMigrationCandidateCounts() {
        List<Map.Entry<String, AtomicLong>> entries = new ArrayList<>(legacyMigrationCandidateCounts.entrySet());
        entries.sort(Map.Entry.comparingByKey());
        Map<String, Long> snapshot = new LinkedHashMap<>();
        for (Map.Entry<String, AtomicLong> entry : entries) {
            snapshot.put(entry.getKey(), entry.getValue().get());
        }
        return Collections.unmodifiableMap(snapshot);
    }

    /** Returns the number of current-ID items whose addon reported an older metadata/schema format. */
    public long getSchemaMigrationCandidates() {
        return schemaMigrationCandidates.get();
    }

    /** Returns immutable exact aggregates for addon-owned same-ID schema migration candidates. */
    public @Nonnull List<LegacyItemSchemaCandidateSummary> getSchemaMigrationCandidateSummaries() {
        List<Map.Entry<SchemaMigrationKey, AtomicLong>> entries =
                new ArrayList<>(schemaMigrationCandidateCounts.entrySet());
        entries.sort((left, right) -> {
            int provider = left.getKey().providerId.compareToIgnoreCase(right.getKey().providerId);
            if (provider != 0) return provider;
            int item = left.getKey().slimefunId.compareToIgnoreCase(right.getKey().slimefunId);
            if (item != 0) return item;
            int type = left.getKey().candidateType.compareToIgnoreCase(right.getKey().candidateType);
            if (type != 0) return type;
            int readiness = left.getKey().readiness.compareTo(right.getKey().readiness);
            if (readiness != 0) return readiness;
            return Boolean.compare(left.getKey().itemLocalClaimPresent, right.getKey().itemLocalClaimPresent);
        });
        List<LegacyItemSchemaCandidateSummary> summaries = new ArrayList<>(entries.size());
        for (Map.Entry<SchemaMigrationKey, AtomicLong> entry : entries) {
            SchemaMigrationKey key = entry.getKey();
            summaries.add(new LegacyItemSchemaCandidateSummary(
                    key.providerId,
                    key.migrationName,
                    key.slimefunId,
                    key.candidateType,
                    key.readiness,
                    key.detail,
                    key.itemLocalClaimPresent,
                    entry.getValue().get()));
        }
        return Collections.unmodifiableList(summaries);
    }

    /** Number of candidate stacks represented by completed persistent-state validation results. */
    public long getSchemaValidatedCandidates() {
        return schemaValidatedCandidates.get();
    }

    /** Exact, non-sensitive aggregates of persistent-state validation results. */
    public @Nonnull List<LegacyItemSchemaValidationSummary> getSchemaValidationSummaries() {
        List<Map.Entry<SchemaValidationKey, AtomicLong>> entries = new ArrayList<>(schemaValidationCounts.entrySet());
        entries.sort((left, right) -> {
            int provider = left.getKey().providerId.compareToIgnoreCase(right.getKey().providerId);
            if (provider != 0) return provider;
            int item = left.getKey().slimefunId.compareToIgnoreCase(right.getKey().slimefunId);
            if (item != 0) return item;
            int type = left.getKey().candidateType.compareToIgnoreCase(right.getKey().candidateType);
            if (type != 0) return type;
            return left.getKey().status.compareTo(right.getKey().status);
        });
        List<LegacyItemSchemaValidationSummary> summaries = new ArrayList<>(entries.size());
        for (Map.Entry<SchemaValidationKey, AtomicLong> entry : entries) {
            SchemaValidationKey key = entry.getKey();
            summaries.add(new LegacyItemSchemaValidationSummary(
                    key.providerId,
                    key.migrationName,
                    key.slimefunId,
                    key.candidateType,
                    key.status,
                    key.detail,
                    entry.getValue().get()));
        }
        return Collections.unmodifiableList(summaries);
    }

    public long getFailures() {
        return failures.get();
    }

    /** Registered stacks encountered in the scan; this is not an actual-producer coverage metric. */
    public long getIdentityObserved() {
        return identityObserved.get();
    }

    public long getIdentityCompared() {
        return identityTemplateMatches.get()
                + identityPresentationCandidates.get()
                + identityBlankLoreVariants.get()
                + identityOtherDifferences.get()
                + identityUnavailable.get();
    }

    public long getIdentityDeferred() {
        return Math.max(0L, identityObserved.get() - MAX_IDENTITY_INSPECTIONS);
    }

    public long getIdentityTemplateMatches() {
        return identityTemplateMatches.get();
    }

    public long getIdentityPresentationCandidates() {
        return identityPresentationCandidates.get();
    }

    public long getIdentityBlankLoreVariants() {
        return identityBlankLoreVariants.get();
    }

    public long getIdentityOtherDifferences() {
        return identityOtherDifferences.get();
    }

    public long getIdentityUnavailable() {
        return identityUnavailable.get();
    }

    /** Bounded item IDs only, never PDC values, item payloads or player locations. */
    public @Nonnull List<String> getIdentityPresentationCandidateIds() {
        return snapshot(identityPresentationCandidateIds);
    }

    /** Bounded Slimefun item IDs only. Never log lore text, PDC or location. */
    public @Nonnull List<String> getIdentityBlankLoreVariantIds() {
        return snapshot(identityBlankLoreVariantIds);
    }

    public long getDurationMillis() {
        long end = isComplete() ? completedAtNanos : System.nanoTime();
        return Math.max(0L, (end - startedAtNanos) / 1_000_000L);
    }

    public @Nonnull List<String> getLegacyBlockIdSamples() {
        return snapshot(legacyBlockIdSamples);
    }

    public @Nonnull List<String> getUnknownBlockIdSamples() {
        return snapshot(unknownBlockIdSamples);
    }

    public @Nonnull List<String> getUnknownIdSamples() {
        return snapshot(unknownIdSamples);
    }

    public @Nonnull List<String> getUnresolvedTemplateSamples() {
        return snapshot(unresolvedTemplateSamples);
    }

    private static void addSample(Set<String> samples, String value) {
        synchronized (samples) {
            if (samples.size() < SAMPLE_LIMIT) samples.add(value);
        }
    }

    private static List<String> snapshot(Set<String> samples) {
        synchronized (samples) {
            return Collections.unmodifiableList(new ArrayList<>(samples));
        }
    }

    private record SchemaMigrationKey(
            String providerId,
            String migrationName,
            String slimefunId,
            String candidateType,
            LegacyItemSchemaCandidate.Readiness readiness,
            String detail,
            boolean itemLocalClaimPresent) {}

    private record SchemaValidationKey(
            String providerId,
            String migrationName,
            String slimefunId,
            String candidateType,
            LegacyItemSchemaValidation.Status status,
            String detail) {}

    void exactModelMatched() {
        exactModelMatches.incrementAndGet();
    }

    long exactModelMatches() {
        return exactModelMatches.get();
    }

    void numericConflictPreserved() {
        preservedNumericConflicts.incrementAndGet();
    }

    long preservedNumericConflicts() {
        return preservedNumericConflicts.get();
    }

    void recordVerifiedItemModelRepairs(long models, long stacks) {
        if (models < 0L || stacks < 0L) {
            throw new IllegalArgumentException("Negative verified repair counts");
        }
        this.itemModelRepairs.addAndGet(models);
        this.repairedStacks.addAndGet(stacks);
    }

    void mergeItemModels(ItemDoctorReport staged, boolean applied) {
        this.inventories.addAndGet(staged.getInventories());
        this.scannedStacks.addAndGet(staged.getScannedStacks());
        this.slimefunStacks.addAndGet(staged.getSlimefunStacks());
        this.itemModelCandidates.addAndGet(staged.getItemModelCandidates());
        this.menuPlaceholders.addAndGet(staged.menuPlaceholders());
        this.itemModelConflicts.addAndGet(staged.getItemModelConflicts());
        this.exactModelMatches.addAndGet(staged.exactModelMatches());
        this.preservedNumericConflicts.addAndGet(staged.preservedNumericConflicts());
        this.itemModelManagedOwnerDeferrals.addAndGet(staged.getItemModelManagedOwnerDeferrals());
        this.itemModelUnresolvedOwnerDeferrals.addAndGet(staged.getItemModelUnresolvedOwnerDeferrals());
        this.itemModelReadinessDeferrals.addAndGet(staged.getItemModelReadinessDeferrals());
        staged.getItemModelReadinessDeferralCounts()
                .forEach((reason, count) -> this.itemModelReadinessDeferralCounts
                        .computeIfAbsent(reason, ignored -> new AtomicLong())
                        .addAndGet(count));
        this.failures.addAndGet(staged.getFailures());
        staged.getItemModelCandidateCounts()
                .forEach((id, count) -> this.itemModelCandidateCounts
                        .computeIfAbsent((String) id, ignored -> new AtomicLong())
                        .addAndGet((long) count));
        staged.getItemModelConflictCounts()
                .forEach((id, count) -> this.itemModelConflictCounts
                        .computeIfAbsent((String) id, ignored -> new AtomicLong())
                        .addAndGet((long) count));
        if (applied) {
            recordVerifiedItemModelRepairs(staged.getItemModelRepairs(), staged.getRepairedStacks());
        }
    }
}
