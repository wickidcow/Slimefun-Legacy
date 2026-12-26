package io.github.thebusybiscuit.slimefun4.core.services.stability;

import com.xzavier0722.mc.plugin.slimefun4.storage.controller.BlockIdStorageMaintenance;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.UUID;
import javax.annotation.Nonnull;
import javax.annotation.Nullable;

/** Short-lived authorization for exact persisted Slimefun identity replacements. */
public final class PersistedBlockIdMigrationPlan {

    private static final int SHORT_FINGERPRINT_LENGTH = 12;
    // In-memory plans expire with the plugin, even when the clock and scan counter repeat.
    private static final String SESSION = UUID.randomUUID().toString();

    private final long generation;
    private final long createdAtMillis;
    private final long expiresAtMillis;
    private final List<Entry> entries;
    private final long scannedRecords;
    private final long canonicalRecords;
    private final long unknownRecords;
    private final long missingTargetRecords;
    private final String fingerprint;

    PersistedBlockIdMigrationPlan(
            long generation,
            long createdAtMillis,
            long ttlMillis,
            @Nonnull List<Entry> entries,
            long scannedRecords,
            long canonicalRecords,
            long unknownRecords,
            long missingTargetRecords) {
        if (generation < 1L) throw new IllegalArgumentException("generation must be positive");
        if (ttlMillis < 1L) throw new IllegalArgumentException("ttlMillis must be positive");
        this.generation = generation;
        this.createdAtMillis = createdAtMillis;
        this.expiresAtMillis = Math.addExact(createdAtMillis, ttlMillis);
        List<Entry> copy = new ArrayList<>(Objects.requireNonNull(entries, "entries"));
        copy.sort(Comparator.comparing(Entry::storageScope)
                .thenComparing(Entry::recordKey)
                .thenComparing(Entry::legacyId)
                .thenComparing(Entry::canonicalId));
        this.entries = List.copyOf(copy);
        this.scannedRecords = scannedRecords;
        this.canonicalRecords = canonicalRecords;
        this.unknownRecords = unknownRecords;
        this.missingTargetRecords = missingTargetRecords;
        this.fingerprint = calculateFingerprint();
    }

    public long getGeneration() {
        return generation;
    }

    public long getCreatedAtMillis() {
        return createdAtMillis;
    }

    public long getExpiresAtMillis() {
        return expiresAtMillis;
    }

    public long getScannedRecords() {
        return scannedRecords;
    }

    public long getCanonicalRecords() {
        return canonicalRecords;
    }

    public long getUnknownRecords() {
        return unknownRecords;
    }

    public long getMissingTargetRecords() {
        return missingTargetRecords;
    }

    public int getRewriteCount() {
        return entries.size();
    }

    public @Nonnull List<Entry> entries() {
        return entries;
    }

    public @Nonnull String getFingerprint() {
        return fingerprint;
    }

    public @Nonnull String getShortFingerprint() {
        return fingerprint.substring(0, Math.min(SHORT_FINGERPRINT_LENGTH, fingerprint.length()));
    }

    public boolean isExpired(long nowMillis) {
        return nowMillis >= expiresAtMillis;
    }

    public boolean matchesFingerprint(@Nullable String supplied) {
        if (supplied == null) return false;
        String normalized = supplied.trim().toLowerCase(Locale.ROOT);
        return normalized.equals(fingerprint) || normalized.equals(getShortFingerprint());
    }

    private String calculateFingerprint() {
        MessageDigest digest = sha256();
        update(digest, "session", SESSION);
        update(digest, "created", Long.toString(createdAtMillis));
        update(digest, "expires", Long.toString(expiresAtMillis));
        update(digest, "generation", Long.toString(generation));
        update(digest, "scanned", Long.toString(scannedRecords));
        for (Entry entry : entries) {
            update(digest, "scope", entry.storageScope());
            update(digest, "record", entry.recordKey());
            update(digest, "legacy", entry.legacyId());
            update(digest, "canonical", entry.canonicalId());
        }
        return toHex(digest.digest());
    }

    private static MessageDigest sha256() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException("SHA-256 is unavailable", impossible);
        }
    }

    private static void update(MessageDigest digest, String key, String value) {
        digest.update(key.getBytes(StandardCharsets.UTF_8));
        digest.update((byte) '=');
        byte[] bytes = value.getBytes(StandardCharsets.UTF_8);
        // Frame each field independently even when an imported value contains a delimiter.
        digest.update((byte) (bytes.length >>> 24));
        digest.update((byte) (bytes.length >>> 16));
        digest.update((byte) (bytes.length >>> 8));
        digest.update((byte) bytes.length);
        digest.update(bytes);
        digest.update((byte) '\n');
    }

    private static String toHex(byte[] bytes) {
        StringBuilder builder = new StringBuilder(bytes.length * 2);
        for (byte value : bytes) {
            builder.append(Character.forDigit((value >>> 4) & 0xF, 16));
            builder.append(Character.forDigit(value & 0xF, 16));
        }
        return builder.toString();
    }

    public record Entry(String storageScope, String recordKey, String legacyId, String canonicalId) {
        public Entry {
            storageScope = requireText(storageScope, "storageScope");
            recordKey = requireText(recordKey, "recordKey");
            legacyId = requireText(legacyId, "legacyId");
            canonicalId = requireText(canonicalId, "canonicalId");
            if (!storageScope.equals(BlockIdStorageMaintenance.BLOCK_SCOPE)
                    && !storageScope.equals(BlockIdStorageMaintenance.UNIVERSAL_SCOPE)) {
                throw new IllegalArgumentException("unsupported storageScope: " + storageScope);
            }
            if (legacyId.equals(canonicalId)) {
                throw new IllegalArgumentException("legacyId and canonicalId must differ");
            }
        }

        public Entry(String locationKey, String legacyId, String canonicalId) {
            this(BlockIdStorageMaintenance.BLOCK_SCOPE, locationKey, legacyId, canonicalId);
        }

        /** Backwards-compatible name for normal BLOCK_RECORD plans. */
        public String locationKey() {
            return recordKey;
        }
    }

    private static String requireText(String value, String name) {
        // These values become exact storage comparisons. Trimming a world name can select another row.
        String text = Objects.requireNonNull(value, name);
        if (text.trim().isEmpty()) throw new IllegalArgumentException(name + " cannot be blank");
        return text;
    }
}
