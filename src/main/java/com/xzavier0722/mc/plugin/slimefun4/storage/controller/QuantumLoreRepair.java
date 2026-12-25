package com.xzavier0722.mc.plugin.slimefun4.storage.controller;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.zip.GZIPInputStream;
import java.util.zip.GZIPOutputStream;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.TextComponent;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import org.bukkit.inventory.ItemStack;

/** Prove the exact pre-1.0.72 lore conversion using the untouched output stack as a witness. */
final class QuantumLoreRepair {
    private QuantumLoreRepair() {}

    private static final int MAX_BYTES = 256 * 1024;
    private static final byte[] NATIVE = {'S', 'F', '2', 0};
    private static final byte[] VERSION = {10, 0, 0, 3, 0, 11, 'D', 'a', 't', 'a', 'V', 'e', 'r', 's', 'i', 'o', 'n'};

    // A patch upgrade changes the native root DataVersion on re-serialization. Admit only
    // that one integer difference. Keep the exact saved bytes for SQL comparison and readback.
    static boolean sameSavedItem(byte[] stored, byte[] current) {
        if (!nativeItem(stored) || !nativeItem(current)) return false;
        if (Arrays.equals(stored, current)) return true;
        try {
            int off = VERSION.length;
            int header = off + Integer.BYTES;
            byte[] a = inflate(stored, header);
            byte[] b = inflate(current, MAX_BYTES + 1);
            if (a.length != header
                    || b.length <= header
                    || b.length > MAX_BYTES
                    || !Arrays.equals(a, 0, off, VERSION, 0, off)
                    || !Arrays.equals(b, 0, off, VERSION, 0, off)) return false;
            int previous = ByteBuffer.wrap(a).getInt(off);
            var buffer = ByteBuffer.wrap(b);
            if (previous <= 0 || previous >= buffer.getInt(off)) return false;
            buffer.putInt(off, previous);
            var expected = new ByteArrayOutputStream();
            expected.write(NATIVE);
            try (var stream = new GZIPOutputStream(expected)) {
                stream.write(b);
            }
            return Arrays.equals(stored, expected.toByteArray());
        } catch (IOException malformed) {
            return false;
        }
    }

    private static boolean nativeItem(byte[] data) {
        return data != null
                && data.length > NATIVE.length
                && data.length <= MAX_BYTES
                && Arrays.equals(data, 0, NATIVE.length, NATIVE, 0, NATIVE.length);
    }

    private static byte[] inflate(byte[] bytes, int limit) throws IOException {
        try (var stream =
                new GZIPInputStream(new ByteArrayInputStream(bytes, NATIVE.length, bytes.length - NATIVE.length))) {
            return stream.readNBytes(limit);
        }
    }

    static boolean matches(ItemStack original, ItemStack proposed, ItemStack output) {
        if (original == null
                || proposed == null
                || output == null
                || original.getAmount() != 1
                || proposed.getAmount() != 1
                || output.getAmount() < 1
                || output.getMaxStackSize() < 2
                || output.getAmount() > output.getMaxStackSize()
                || original.getType() != output.getType()
                || proposed.getType() != output.getType()) return false;

        var template = output.clone();
        template.setAmount(1);
        var lines = template.getItemMeta().lore();
        var display = proposed.getItemMeta().lore();
        if (lines == null || display == null || !hasOriginalPrefix(lines, display)) return false;

        // Both displays must be the physical output plus exactly the same status suffix.
        var expected = template.clone();
        if (!expected.editMeta(meta -> meta.lore(display)) || !exact(expected, proposed)) return false;
        var old = new ArrayList<Component>(display);
        for (int i = 0; i < lines.size(); i++) {
            var historical = historicalLine(lines.get(i));
            if (historical == null) return false;
            old.set(i, historical);
        }
        return !old.equals(display)
                && expected.editMeta(meta -> meta.lore(old))
                && exact(expected, original)
                && !original.isSimilar(proposed);
    }

    static boolean hasOriginalPrefix(List<? extends Component> lines, List<? extends Component> display) {
        int suffix = display.size() - lines.size();
        return !lines.isEmpty()
                && lines.size() <= 64
                && (suffix == 3 || suffix == 4)
                && display.subList(0, lines.size()).equals(lines);
    }

    // Only the observed flat Adventure lines with explicit non-italic text are recognized.
    // CraftBukkit represented a legacy color as a child with all decorations explicitly reset.
    static Component historicalLine(Component line) {
        if (!(line instanceof TextComponent text)) return null;
        if (line.equals(Component.empty().decoration(TextDecoration.ITALIC, false))) return Component.empty();
        if (!(line.color() instanceof NamedTextColor color)
                || text.content().isEmpty()
                || !line.equals(Component.text(text.content(), color).decoration(TextDecoration.ITALIC, false)))
            return null;
        var child = Component.text(text.content(), color);
        for (var decoration : TextDecoration.values()) child = child.decoration(decoration, false);
        return Component.empty().append(child);
    }

    private static boolean exact(ItemStack first, ItemStack second) {
        return first.isSimilar(second)
                && second.isSimilar(first)
                && Arrays.equals(first.serializeAsBytes(), second.serializeAsBytes());
    }
}
