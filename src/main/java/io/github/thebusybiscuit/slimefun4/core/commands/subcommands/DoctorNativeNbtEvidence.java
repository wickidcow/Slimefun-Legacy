package io.github.thebusybiscuit.slimefun4.core.commands.subcommands;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Arrays;
import java.util.Map;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.zip.CRC32;
import java.util.zip.DataFormatException;
import java.util.zip.Inflater;
import org.bukkit.inventory.ItemStack;

/**
 * Read-only, bounded comparison of serialized native item metadata.
 *
 * <p>Only an explicit Doctor inspection uses this evidence. Sorting NBT compound
 * names does not remove or change tag types, values, or list ordering. This
 * does NOT determine Doctor repair eligibility or authorize modifying items.
 */
final class DoctorNativeNbtEvidence {
    private static final int MAX_COMPRESSED_BYTES = 256 * 1024;
    private static final int MAX_DECOMPRESSED_BYTES = 1024 * 1024;
    private static final int MAX_DEPTH = 24;
    private static final int MAX_ENTRIES = 4096;

    private DoctorNativeNbtEvidence() {}

    enum Verdict {
        EXACT_NATIVE_BYTES,
        SAME_TYPED_NBT,
        DIFFERENT_TYPED_NBT,
        UNAVAILABLE
    }

    /**
     * Compare the actual serialized source bytes without deserializing and
     * reconstructing a potentially lossy detached copy. Only the root item
     * count is normalized by the bounded NBT reader for this diagnostic.
     *
     * <p>Do not infer that identical typed NBT allows replacing an item's
     * historical custom name, owner, soulbound state, charge or other data.
     */
    static Verdict compare(ItemStack historical, ItemStack current) {
        if (historical == null || current == null) {
            return Verdict.UNAVAILABLE;
        }
        if (historical.getType() != current.getType()) {
            return Verdict.DIFFERENT_TYPED_NBT;
        }
        try {
            return compareNativeBytes(historical.serializeAsBytes(), current.serializeAsBytes());
        } catch (RuntimeException exception) {
            return Verdict.UNAVAILABLE;
        }
    }

    /** Diagnostic-only result; never infer an authorized repair operation. */
    static Verdict compareNativeBytes(byte[] historical, byte[] current) {
        if (historical == null
                || current == null
                || historical.length == 0
                || current.length == 0
                || historical.length > MAX_COMPRESSED_BYTES
                || current.length > MAX_COMPRESSED_BYTES) {
            return Verdict.UNAVAILABLE;
        }
        // Identical opaque byte strings are not proof of a valid native NBT
        // envelope. Validate even this fast path, otherwise two equally
        // truncated/corrupt snapshots are incorrectly reported as exact.
        Boolean same = equivalent(historical, current);
        if (same == null) {
            return Verdict.UNAVAILABLE;
        }
        if (Arrays.equals(historical, current)) {
            return Verdict.EXACT_NATIVE_BYTES;
        }
        return same ? Verdict.SAME_TYPED_NBT : Verdict.DIFFERENT_TYPED_NBT;
    }

    /**
     * Return only fixed, redacted native component group labels for two held items.
     * Removing Adventure name/lore happens on fresh native copies; never modify a
     * live item, expose third-party keys/values, or authorize a Doctor repair.
     *
     * <p>This helps distinguish changed custom data or other functional components
     * from an old display tooltip. A group identifies neither the altered value nor
     * which historical version should be authoritative.
     */
    static String nonPresentationGroups(ItemStack historical, ItemStack current) {
        if (historical == null || current == null) {
            return "UNAVAILABLE";
        }
        if (historical.getType() != current.getType()) {
            return "MATERIAL_ID";
        }
        try {
            ItemStack old = ItemStack.deserializeBytes(historical.serializeAsBytes());
            ItemStack fresh = ItemStack.deserializeBytes(current.serializeAsBytes());
            if (old.getItemMeta() == null || fresh.getItemMeta() == null) {
                return "UNAVAILABLE";
            }
            old.editMeta(meta -> {
                meta.displayName(null);
                meta.lore(null);
            });
            fresh.editMeta(meta -> {
                meta.displayName(null);
                meta.lore(null);
            });
            return redactedGroups(old.serializeAsBytes(), fresh.serializeAsBytes());
        } catch (RuntimeException exception) {
            return "UNAVAILABLE";
        }
    }

    /**
     * Inspect two already serialized snapshots. The only output is a bounded set
     * of fixed category names: never NBT field names, hashes, values or user data.
     * This is read-only diagnostic evidence, NOT a repair eligibility decision.
     */
    static String redactedGroups(byte[] historical, byte[] current) {
        if (historical == null
                || current == null
                || historical.length == 0
                || current.length == 0
                || historical.length > MAX_COMPRESSED_BYTES
                || current.length > MAX_COMPRESSED_BYTES) {
            return "UNAVAILABLE";
        }
        try {
            var leftRoot = rootFields(canonical(historical));
            var rightRoot = rootFields(canonical(current));
            Map<String, byte[]> left = leftRoot.fields();
            Map<String, byte[]> right = rightRoot.fields();
            var groups = new TreeSet<String>();
            if (!leftRoot.name().equals(rightRoot.name())) {
                groups.add("OTHER_ROOT_METADATA");
            }
            var keys = new TreeSet<String>();
            keys.addAll(left.keySet());
            keys.addAll(right.keySet());
            for (String key : keys) {
                if (Arrays.equals(left.get(key), right.get(key))) {
                    continue;
                }
                if ("components".equals(key)) {
                    var leftComponents = componentFields(left.get(key));
                    var rightComponents = componentFields(right.get(key));
                    // An absent compound is not identical to an explicitly empty one.
                    if (leftComponents.isEmpty() && rightComponents.isEmpty()) {
                        groups.add("OTHER_COMPONENT");
                    }
                    var componentKeys = new TreeSet<String>();
                    componentKeys.addAll(leftComponents.keySet());
                    componentKeys.addAll(rightComponents.keySet());
                    for (String component : componentKeys) {
                        if (!Arrays.equals(leftComponents.get(component), rightComponents.get(component))) {
                            groups.add(componentGroup(component));
                        }
                    }
                } else if ("tag".equals(key)) {
                    groups.add("LEGACY_TAG_DATA");
                } else if ("id".equals(key)) {
                    groups.add("MATERIAL_ID");
                } else {
                    groups.add("OTHER_ROOT_METADATA");
                }
            }
            return groups.isEmpty() ? "MATCH" : String.join(", ", groups);
        } catch (IOException | RuntimeException exception) {
            return "UNAVAILABLE";
        }
    }

    private static String componentGroup(String key) {
        return switch (key) {
            case "minecraft:custom_data" -> "CUSTOM_DATA";
            case "minecraft:item_model", "minecraft:custom_model_data" -> "MODEL_DATA";
            case "minecraft:profile" -> "PROFILE";
            case "minecraft:custom_name", "minecraft:lore" -> "DISPLAY_TEXT";
            case "minecraft:item_name" -> "ITEM_NAME";
            case "minecraft:attribute_modifiers",
                    "minecraft:enchantments",
                    "minecraft:stored_enchantments",
                    "minecraft:damage",
                    "minecraft:max_damage",
                    "minecraft:max_stack_size",
                    "minecraft:unbreakable" -> "FUNCTIONAL_COMPONENT";
            default -> "OTHER_COMPONENT";
        };
    }

    private record RootFields(String name, Map<String, byte[]> fields) {}

    private static RootFields rootFields(byte[] canonical) throws IOException {
        var in = new DataInputStream(new ByteArrayInputStream(canonical));
        if (in.readUnsignedByte() != 10) {
            throw new IOException("Expected item compound");
        }
        String name = in.readUTF();
        var fields = compoundFields(in, 1);
        if (in.available() != 0) {
            throw new IOException("Trailing native data");
        }
        return new RootFields(name, fields);
    }

    private static Map<String, byte[]> componentFields(byte[] tagged) throws IOException {
        if (tagged == null) {
            return Map.of();
        }
        if (tagged.length <= 1 || (tagged[0] & 0xff) != 10) {
            throw new IOException("Unexpected item components encoding");
        }
        var in = new DataInputStream(new ByteArrayInputStream(tagged, 1, tagged.length - 1));
        var fields = compoundFields(in, 2);
        if (in.available() != 0) {
            throw new IOException("Trailing component data");
        }
        return fields;
    }

    private static Map<String, byte[]> compoundFields(DataInputStream in, int depth) throws IOException {
        var fields = new TreeMap<String, byte[]>();
        int entries = 0;
        while (true) {
            int type = in.readUnsignedByte();
            if (type == 0) {
                return fields;
            }
            if (type < 1 || type > 12 || ++entries > MAX_ENTRIES) {
                throw new IOException("Invalid native field");
            }
            String key = in.readUTF();
            var buffer = new ByteArrayOutputStream();
            var output = new DataOutputStream(buffer);
            output.writeByte(type);
            canonicalPayload(in, output, type, depth);
            if (fields.putIfAbsent(key, buffer.toByteArray()) != null) {
                throw new IOException("Duplicate native field");
            }
        }
    }

    /** Null means malformed, unsupported or over-budget native input. */
    static Boolean equivalent(byte[] left, byte[] right) {
        try {
            return Arrays.equals(canonical(left), canonical(right));
        } catch (IOException | RuntimeException ignored) {
            return null;
        }
    }

    private static byte[] canonical(byte[] nativeBytes) throws IOException {
        if (nativeBytes == null || nativeBytes.length == 0 || nativeBytes.length > MAX_COMPRESSED_BYTES) {
            throw new IOException("Untrusted or oversized native snapshot");
        }
        byte[] data = inflateSingleMember(nativeBytes);
        var input = new DataInputStream(new ByteArrayInputStream(data));
        var buffer = new ByteArrayOutputStream();
        var output = new DataOutputStream(buffer);
        int rootTag = input.readUnsignedByte();
        if (rootTag != 10) {
            throw new IOException("Expected root NBT compound tag");
        }
        output.writeByte(rootTag);
        output.writeUTF(input.readUTF());
        canonicalPayload(input, output, rootTag, 0);
        if (input.available() != 0 || buffer.size() > MAX_DECOMPRESSED_BYTES) {
            throw new IOException("Unexpected trailing native bytes");
        }
        return buffer.toByteArray();
    }

    /** Accept only the single, plain GZIP member emitted by native item serialization. */
    private static byte[] inflateSingleMember(byte[] nativeBytes) throws IOException {
        if (nativeBytes.length < 18
                || (nativeBytes[0] & 0xff) != 0x1f
                || (nativeBytes[1] & 0xff) != 0x8b
                || nativeBytes[2] != 8
                || nativeBytes[3] != 0) {
            throw new IOException("Unsupported native GZIP header");
        }
        var inflater = new Inflater(true);
        var data = new ByteArrayOutputStream();
        var crc = new CRC32();
        try {
            // The plain header is exactly ten bytes. Leave the trailer in the input
            // so the inflater can identify the actual end of the DEFLATE stream.
            inflater.setInput(nativeBytes, 10, nativeBytes.length - 10);
            byte[] chunk = new byte[8192];
            while (!inflater.finished()) {
                int read = inflater.inflate(chunk);
                if (read == 0 && !inflater.finished()) {
                    throw new IOException("Incomplete native GZIP payload");
                }
                if (data.size() + read > MAX_DECOMPRESSED_BYTES) {
                    throw new IOException("Inflated native payload exceeds read-only budget");
                }
                data.write(chunk, 0, read);
                crc.update(chunk, 0, read);
            }
            if (inflater.getRemaining() != 8) {
                throw new IOException("Unexpected trailing native GZIP data");
            }
            var trailer =
                    ByteBuffer.wrap(nativeBytes, nativeBytes.length - 8, 8).order(ByteOrder.LITTLE_ENDIAN);
            if (Integer.toUnsignedLong(trailer.getInt()) != crc.getValue()
                    || Integer.toUnsignedLong(trailer.getInt()) != data.size()) {
                throw new IOException("Invalid native GZIP trailer");
            }
            return data.toByteArray();
        } catch (DataFormatException exception) {
            throw new IOException("Invalid native GZIP payload", exception);
        } finally {
            inflater.end();
        }
    }

    private static int boundedLength(DataInputStream in) throws IOException {
        int count = in.readInt();
        if (count < 0 || count > MAX_ENTRIES) {
            throw new IOException("NBT collection count exceeds limit");
        }
        return count;
    }

    private static void canonicalPayload(DataInputStream in, DataOutputStream out, int tag, int depth)
            throws IOException {
        if (depth > MAX_DEPTH) {
            throw new IOException("NBT nesting exceeds limit");
        }
        switch (tag) {
            case 1 -> out.writeByte(in.readByte());
            case 2 -> out.writeShort(in.readShort());
            case 3 -> out.writeInt(in.readInt());
            case 4 -> out.writeLong(in.readLong());
            // Copy raw IEEE float/double bits, including NaN payloads.
            case 5 -> out.writeInt(in.readInt());
            case 6 -> out.writeLong(in.readLong());
            case 7 -> {
                int length = in.readInt();
                if (length < 0 || length > MAX_DECOMPRESSED_BYTES) {
                    throw new IOException("Native byte array is oversized");
                }
                out.writeInt(length);
                byte[] bytes = new byte[length];
                in.readFully(bytes);
                out.write(bytes);
            }
            case 8 -> out.writeUTF(in.readUTF());
            case 9 -> {
                int element = in.readUnsignedByte();
                int count = boundedLength(in);
                if (element < 1 || element > 12) {
                    if (element != 0 || count != 0) {
                        throw new IOException("Invalid typed NBT list");
                    }
                }
                out.writeByte(element);
                out.writeInt(count);
                for (int index = 0; index < count; index++) {
                    canonicalPayload(in, out, element, depth + 1);
                }
            }
            case 10 -> {
                Map<String, byte[]> entries = new TreeMap<>();
                int count = 0;
                boolean rootQuantitySeen = false;
                while (true) {
                    int element = in.readUnsignedByte();
                    if (element == 0) {
                        break;
                    }
                    if (element < 1 || element > 12 || ++count > MAX_ENTRIES) {
                        throw new IOException("Invalid native compound tags");
                    }
                    String name = in.readUTF();
                    // A legitimate root ItemStack has one quantity field.
                    // Never discard either value if conflicting historical
                    // count/Count aliases coexist: classification is unsafe.
                    if (depth == 0 && (name.equals("count") || name.equals("Count"))) {
                        if (rootQuantitySeen) {
                            throw new IOException("Ambiguous root item quantity fields");
                        }
                        rootQuantitySeen = true;
                    }
                    var entryBytes = new ByteArrayOutputStream();
                    var entry = new DataOutputStream(entryBytes);
                    entry.writeByte(element);
                    if (depth == 0
                            && (name.equals("count") || name.equals("Count"))
                            && (element == 1 || element == 3)) {
                        // Root ItemStack quantity is intentionally ignored.
                        // Preserve its original primitive tag type, but never
                        // ignore an owner-defined nested "count" key.
                        if (element == 1) {
                            in.readByte();
                            entry.writeByte(1);
                        } else {
                            in.readInt();
                            entry.writeInt(1);
                        }
                    } else {
                        canonicalPayload(in, entry, element, depth + 1);
                    }
                    if (entries.putIfAbsent(name, entryBytes.toByteArray()) != null) {
                        throw new IOException("Duplicate native compound tag name");
                    }
                }
                for (var entry : entries.entrySet()) {
                    byte[] payload = entry.getValue();
                    out.writeByte(payload[0]);
                    out.writeUTF(entry.getKey());
                    out.write(payload, 1, payload.length - 1);
                }
                out.writeByte(0);
            }
            case 11 -> {
                int count = boundedLength(in);
                out.writeInt(count);
                for (int index = 0; index < count; index++) {
                    out.writeInt(in.readInt());
                }
            }
            case 12 -> {
                int count = boundedLength(in);
                out.writeInt(count);
                for (int index = 0; index < count; index++) {
                    out.writeLong(in.readLong());
                }
            }
            default -> throw new IOException("Unsupported native tag type");
        }
    }
}
