package com.xzavier0722.mc.plugin.slimefun4.storage.controller;

import static org.junit.jupiter.api.Assertions.*;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.util.List;
import java.util.zip.GZIPOutputStream;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.event.ClickEvent;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import org.junit.jupiter.api.Test;

class QuantumLoreRepairTest {
    private static final Component LINE =
            Component.text("This item can be used in a", NamedTextColor.WHITE).decoration(TextDecoration.ITALIC, false);

    private static byte[] payload(String tag, int version, int count) throws IOException {
        var bytes = new ByteArrayOutputStream();
        bytes.write(new byte[] {'S', 'F', '2', 0});
        try (var out = new DataOutputStream(new GZIPOutputStream(bytes))) {
            out.writeByte(10);
            out.writeUTF("");
            out.writeByte(3);
            out.writeUTF(tag);
            out.writeInt(version);
            out.writeByte(3);
            out.writeUTF("count");
            out.writeInt(count);
            out.writeByte(0);
        }
        return bytes.toByteArray();
    }

    @Test
    void onlyAnOlderNativeRootVersionMayDiffer() throws IOException {
        byte[] old = payload("DataVersion", 5023, 64);
        byte[] now = payload("DataVersion", 5141, 64);
        assertTrue(QuantumLoreRepair.sameSavedItem(old, now));
        assertTrue(QuantumLoreRepair.sameSavedItem(now.clone(), now));
        assertFalse(QuantumLoreRepair.sameSavedItem(now, old));
        assertFalse(QuantumLoreRepair.sameSavedItem(payload("DataVersion", 5023, 63), now));
        assertFalse(QuantumLoreRepair.sameSavedItem(payload("FakeVersion", 5023, 64), now));
        assertFalse(QuantumLoreRepair.sameSavedItem(payload("DataVersion", 0, 64), now));
        assertFalse(QuantumLoreRepair.sameSavedItem(java.util.Arrays.copyOf(old, old.length + 1), now));
        assertFalse(QuantumLoreRepair.sameSavedItem(java.util.Arrays.copyOf(old, old.length - 1), now));
        assertFalse(QuantumLoreRepair.sameSavedItem(new byte[] {'S', 'F', '2', 0, 1}, now));
        assertFalse(QuantumLoreRepair.sameSavedItem(new byte[] {1}, now));
        assertFalse(QuantumLoreRepair.sameSavedItem(null, now));
    }

    @Test
    void reproducesTheSavedSyntheticDiamondComponents() {
        var child = Component.text("This item can be used in a", NamedTextColor.WHITE)
                .decoration(TextDecoration.OBFUSCATED, false)
                .decoration(TextDecoration.BOLD, false)
                .decoration(TextDecoration.STRIKETHROUGH, false)
                .decoration(TextDecoration.UNDERLINED, false)
                .decoration(TextDecoration.ITALIC, false);
        assertEquals(Component.empty().append(child), QuantumLoreRepair.historicalLine(LINE));
        assertEquals(
                Component.empty(),
                QuantumLoreRepair.historicalLine(Component.empty().decoration(TextDecoration.ITALIC, false)));
        assertNull(QuantumLoreRepair.historicalLine(Component.empty().append(child)));
    }

    @Test
    void rejectsRichOrAmbiguousLinesInsteadOfFlatteningThem() {
        for (var rich : List.of(
                Component.translatable("item.minecraft.diamond"),
                LINE.insertion("insert"),
                LINE.clickEvent(ClickEvent.suggestCommand("example")),
                LINE.hoverEvent(Component.text("more")),
                LINE.decorate(TextDecoration.BOLD),
                LINE.append(Component.text("extra")),
                Component.text("unformatted"))) {
            assertNull(QuantumLoreRepair.historicalLine(rich));
        }
    }

    @Test
    void demandsTheWholePrefixAndKnownStatusLength() {
        var empty = Component.empty();
        assertTrue(QuantumLoreRepair.hasOriginalPrefix(List.of(LINE), List.of(LINE, empty, empty, empty)));
        assertTrue(QuantumLoreRepair.hasOriginalPrefix(List.of(LINE), List.of(LINE, empty, empty, empty, empty)));
        assertFalse(QuantumLoreRepair.hasOriginalPrefix(List.of(LINE), List.of(LINE, empty, empty)));
        assertFalse(QuantumLoreRepair.hasOriginalPrefix(List.of(LINE), List.of(empty, empty, empty, empty)));
        assertFalse(QuantumLoreRepair.hasOriginalPrefix(List.of(), List.of(empty, empty, empty)));
        assertFalse(
                QuantumLoreRepair.hasOriginalPrefix(List.of(LINE), List.of(LINE, empty, empty, empty, empty, empty)));
    }
}
