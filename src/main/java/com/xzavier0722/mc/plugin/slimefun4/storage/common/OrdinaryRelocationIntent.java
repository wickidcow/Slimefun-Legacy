package com.xzavier0722.mc.plugin.slimefun4.storage.common;

import java.io.DataOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.security.DigestOutputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;
import java.util.UUID;

/** A staged database identity, not authorization to mutate or publish either endpoint. */
public record OrdinaryRelocationIntent(
        UUID id,
        String source,
        String target,
        String sourceChunk,
        String targetChunk,
        String slimefunId,
        String childrenSha256) {

    public OrdinaryRelocationIntent {
        Objects.requireNonNull(id, "id");
        requireText(source);
        requireText(target);
        requireText(sourceChunk);
        requireText(targetChunk);
        requireText(slimefunId);
        if (source.equals(target) || childrenSha256 == null || !childrenSha256.matches("[0-9a-f]{64}")) {
            throw new IllegalArgumentException("Invalid relocation endpoints or child fingerprint");
        }
    }

    /** The inputs must be complete persisted rows captured after the owning writer scopes have drained. */
    public static OrdinaryRelocationIntent capture(
            UUID id,
            String source,
            String target,
            String sourceChunk,
            String targetChunk,
            String slimefunId,
            Map<String, String> data,
            Map<Integer, byte[]> inventory) {
        return new OrdinaryRelocationIntent(
                id, source, target, sourceChunk, targetChunk, slimefunId, fingerprint(data, inventory));
    }

    public boolean matchesChildren(Map<String, String> data, Map<Integer, byte[]> inventory) {
        return childrenSha256.equals(fingerprint(data, inventory));
    }

    private static String fingerprint(Map<String, String> data, Map<Integer, byte[]> inventory) {
        try {
            var digest = MessageDigest.getInstance("SHA-256");
            try (var out = new DataOutputStream(new DigestOutputStream(OutputStream.nullOutputStream(), digest))) {
                out.writeInt(1); // fingerprint format, independent of journal version
                var orderedData = new TreeMap<>(data);
                out.writeInt(orderedData.size());
                for (var entry : orderedData.entrySet()) {
                    writeText(out, entry.getKey());
                    writeText(out, entry.getValue());
                }
                var orderedInventory = new TreeMap<>(inventory);
                out.writeInt(orderedInventory.size());
                for (var entry : orderedInventory.entrySet()) {
                    int slot = entry.getKey();
                    if (slot < 0 || slot >= 54) throw new IllegalArgumentException("Invalid persisted slot");
                    byte[] payload = Objects.requireNonNull(entry.getValue(), "inventory payload");
                    out.writeInt(slot);
                    out.writeInt(payload.length);
                    out.write(payload);
                }
            }
            return HexFormat.of().formatHex(digest.digest());
        } catch (IOException | NoSuchAlgorithmException impossible) {
            throw new IllegalStateException("Could not fingerprint relocation children", impossible);
        }
    }

    private static void writeText(DataOutputStream out, String text) throws IOException {
        // Encode the exact Java string, including any unusual UTF-16 code units. No lossy charset conversion.
        out.writeInt(text.length());
        out.writeChars(text);
    }

    private static void requireText(String value) {
        if (value == null || value.isBlank() || value.length() > 1024) {
            throw new IllegalArgumentException("Invalid relocation identity field");
        }
    }
}
