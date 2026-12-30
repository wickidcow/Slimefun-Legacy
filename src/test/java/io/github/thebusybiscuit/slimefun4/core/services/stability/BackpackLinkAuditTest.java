package io.github.thebusybiscuit.slimefun4.core.services.stability;

import static org.junit.jupiter.api.Assertions.*;

import com.xzavier0722.mc.plugin.slimefun4.storage.adapter.StorageRecoveryReader.SlotKind;
import java.util.List;
import java.util.UUID;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.BundleMeta;
import org.bukkit.persistence.PersistentDataType;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockbukkit.mockbukkit.MockBukkit;

class BackpackLinkAuditTest {
    private static final String OWNER = UUID.randomUUID().toString();
    private final BackpackLinkAudit audit = new BackpackLinkAudit();

    @Test
    void ambiguousPhysicalRowsStillCheckIdentityWithoutInventingCopies() {
        audit.inspectSlot(bag(2), "unit", 7, SlotKind.BUFFER, -1, "first");
        audit.inspectSlot(bag(2), "unit", 7, SlotKind.BUFFER, -1, "second");
        audit.inspectSlot(bag(9), "unit", 10, SlotKind.BUFFER, -1, "missing");
        audit.inspectSlot(bag(2), "unit", 16, SlotKind.BUFFER, 0, "uncontested");
        var result = audit.finish();
        assertEquals(4, result.references());
        var examples = result.report().examples();
        assertEquals(
                3,
                examples.stream()
                        .filter(row -> row.contains("ambiguous storage buffer"))
                        .count());
        assertTrue(examples.stream().anyMatch(row -> row.contains("missing profile")));
        assertFalse(examples.stream().anyMatch(row -> row.contains("repeated link")));
    }

    @Test
    void ambiguousBackpackRowsCheckIdentityButCannotCreateStockOrNesting() {
        var stack = bag(2);
        stack.setAmount(2);
        var original = stack.clone();
        audit.inspectSlot(stack, id(1), 3, SlotKind.BACKPACK, -1, "duplicate");
        audit.inspectSlot(bag(9), id(1), 9, SlotKind.BACKPACK, -1, "out of range");
        audit.inspectSlot(bag(2), id(7), 0, SlotKind.BACKPACK, 0, "orphan");
        audit.inspectSlot(bag(2), "unit", 7, SlotKind.BUFFER, 0, "verified");
        var result = audit.finish();
        assertEquals(4, result.references());
        assertEquals(1, result.layers());
        var examples = result.report().examples();
        assertEquals(
                2,
                examples.stream()
                        .filter(row -> row.contains("unverified backpack slot"))
                        .count());
        assertTrue(examples.stream().anyMatch(row -> row.contains("missing profile")));
        assertTrue(examples.stream().anyMatch(row -> row.contains("orphaned backpack slot")));
        assertFalse(
                examples.stream().anyMatch(row -> row.contains("repeated link") || row.contains("multiple copies")));
        assertEquals(original, stack);
    }

    @BeforeEach
    void start() {
        MockBukkit.mock();
        for (int i = 1; i <= 5; i++) audit.profile(id(i), OWNER, i);
    }

    @AfterEach
    void stop() {
        MockBukkit.unmock();
    }

    private String id(int number) {
        return new UUID(0, number).toString();
    }

    private ItemStack bag(int number) {
        var item = new ItemStack(Material.PLAYER_HEAD);
        var meta = item.getItemMeta();
        meta.getPersistentDataContainer()
                .set(new NamespacedKey("slimefun", "b_uuid"), PersistentDataType.STRING, id(number));
        meta.getPersistentDataContainer()
                .set(new NamespacedKey("slimefun", "owner_uuid"), PersistentDataType.STRING, OWNER);
        assertTrue(item.setItemMeta(meta));
        return item;
    }

    @Test
    void fourSavedLayersAndEmptyStorageDisplaysAreNotDuplicates() {
        audit.inspect(bag(3), id(2), "inner", 1);
        audit.inspect(bag(2), id(1), "outer", 1);
        audit.inspect(bag(4), id(3), "deep", 1);
        audit.inspect(bag(1), null, "IE2 input", 1);
        audit.inspect(bag(1), null, "IE2 display", 0);
        audit.inspect(bag(1), null, "Quantum unknown reserve", -1);
        var result = audit.finish();
        assertEquals(4, result.layers());
        assertEquals(6, result.references());
        assertEquals(0, result.report().flagged());
    }

    @Test
    void damagedTargetDoesNotEstablishCopiesOrDepthAndStillConflictsWithLegacyNumbers() {
        var damaged = bag(6);
        var original = damaged.clone();
        var old = new ItemStack(Material.CHEST);
        var meta = old.getItemMeta();
        meta.lore(List.of(net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer.legacySection()
                .deserialize("§7ID: " + OWNER + "#2")));
        assertTrue(old.setItemMeta(meta));

        audit.unverifiedProfile(id(6), OWNER, 2);
        audit.inspectSlot(damaged, id(1), 0, SlotKind.BACKPACK, 0, "nested");
        audit.inspectSlot(damaged, "quantum", 4, SlotKind.DISPLAY, 9, "reserve");
        audit.inspectSlot(old, "ie", 16, SlotKind.BUFFER, 0, "legacy");
        var result = audit.finish();
        assertEquals(3, result.references());
        assertEquals(1, result.layers());
        assertEquals(4, result.report().flagged());
        var examples = result.report().examples();
        assertTrue(examples.stream().anyMatch(x -> x.contains("unresolved legacy")));
        assertEquals(
                2, examples.stream().filter(x -> x.contains("missing profile")).count());
        assertEquals(original, damaged);
    }

    @Test
    void onlyUnverifiedProfilesCannotEstablishEvenTheFirstLayer() {
        var damaged = new BackpackLinkAudit();
        damaged.unverifiedProfile(id(1), OWNER, 1);
        damaged.profile(id(1), OWNER, 1);
        assertEquals(0, damaged.finish().layers());
    }

    @Test
    void secondParentCannotConcealCycle() {
        audit.inspect(bag(2), id(1), "first", 1);
        audit.inspect(bag(3), id(2), "second", 1);
        audit.inspect(bag(2), id(3), "last", 1);
        var examples = audit.finish().report().examples();
        assertTrue(examples.stream().anyMatch(x -> x.contains("cycle")));
        assertTrue(examples.stream().anyMatch(x -> x.contains("repeated")));
    }

    @Test
    void fifthLayerAndDuplicateReservesAreReportedWithoutChangingItems() {
        for (int i = 1; i <= 4; i++) audit.inspect(bag(i + 1), id(i), "link", 1);
        var root = bag(1);
        var before = root.clone();
        audit.inspect(root, null, "quantum", Long.MAX_VALUE);
        audit.inspect(root, null, "output", 1);
        var result = audit.finish();
        assertEquals(4, result.layers());
        assertEquals(3, result.report().flagged());
        assertTrue(result.report().examples().stream().anyMatch(x -> x.contains("exceeds four")));
        assertEquals(before, root);
    }

    @Test
    void missingProfileInsideFourBundlesAndMalformedSlotsAreIsolated() {
        ItemStack nested = bag(6);
        for (int i = 0; i < 4; i++) {
            var bundle = new ItemStack(Material.BUNDLE);
            var meta = (BundleMeta) bundle.getItemMeta();
            meta.setItems(List.of(nested));
            assertTrue(bundle.setItemMeta(meta));
            nested = bundle;
        }
        var original = nested.clone();
        audit.slot("quantum", 7, SlotKind.BUFFER, 0, new byte[] {1, 2, 3});
        audit.slot("ie", 10, SlotKind.BUFFER, 0, null);
        audit.inspect(nested, id(1), "bag slot 7", 1);
        var result = audit.finish();
        assertEquals(3, result.report().flagged());
        assertEquals(1, result.references());
        assertTrue(result.report().examples().stream().anyMatch(x -> x.contains(id(6)) && x.contains("7/0/0/0/0")));
        assertEquals(original, nested);
    }

    @Test
    void legacyOwnerAndNumberMustResolveUniquely() {
        var item = new ItemStack(Material.CHEST);
        var meta = item.getItemMeta();
        meta.lore(List.of(net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer.legacySection()
                .deserialize("§7ID: " + OWNER + "#1")));
        item.setItemMeta(meta);
        var before = item.clone();
        audit.inspect(item, id(2), "old", 1);
        audit.profile(id(6), OWNER, 1);
        audit.inspect(item, id(3), "ambiguous", 1);
        var result = audit.finish();
        assertEquals(2, result.references());
        assertEquals(2, result.report().flagged());
        assertEquals(before, item);
    }

    @Test
    void wrongOwnerTypedIdentityAndInvalidUuidDoNotCreateEdges() {
        var item = bag(3);
        var meta = item.getItemMeta();
        var owner = new NamespacedKey("slimefun", "owner_uuid");
        for (String value : List.of(id(1), "1-1-1-1-1")) {
            meta.getPersistentDataContainer().set(owner, PersistentDataType.STRING, value);
            item.setItemMeta(meta);
            audit.inspect(item, id(2), "slot", 1);
        }
        meta.getPersistentDataContainer().set(owner, PersistentDataType.BYTE, (byte) 1);
        item.setItemMeta(meta);
        audit.inspect(item, id(2), "slot", 1);
        var result = audit.finish();
        assertEquals(1, result.layers());
        assertEquals(3, result.report().flagged());
    }

    @Test
    void privateDisplaysOutsideIe2DoNotCreatePhysicalCopies() {
        var display = bag(2);
        var meta = display.getItemMeta();
        meta.getPersistentDataContainer()
                .set(new NamespacedKey("infinityexpansion2", "display_item"), PersistentDataType.BYTE, (byte) -17);
        assertTrue(display.setItemMeta(meta));
        var original = display.clone();
        audit.inspectSlot(display, "ie", 13, SlotKind.DISPLAY, 1, "valid");
        for (int slot : new int[] {1, 7, 10, 16}) {
            audit.inspectSlot(display, "unit", slot, SlotKind.BUFFER, 0, "buffer " + slot);
        }
        audit.inspectSlot(display, "q", 4, SlotKind.DISPLAY, 32, "quantum");
        audit.inspectSlot(display, id(1), 0, SlotKind.BACKPACK, 0, "bag");
        var result = audit.finish();
        assertEquals(7, result.references());
        assertEquals(1, result.layers());
        var issues = result.report().examples();
        assertEquals(6, issues.size(), issues.toString());
        assertTrue(issues.stream().allMatch(row -> row.contains("private IE2 display")), issues.toString());
        assertEquals(original, display);
    }

    @Test
    void misplacedMarkerWithTheWrongTypeDoesNotHideChildrenOrAffectSiblings() {
        var marker = new NamespacedKey("infinityexpansion2", "display_item");
        var wrong = bag(9);
        var badMeta = wrong.getItemMeta();
        badMeta.getPersistentDataContainer().set(marker, PersistentDataType.STRING, "unknown");
        assertTrue(wrong.setItemMeta(badMeta));
        var nested = new ItemStack(Material.BUNDLE);
        var inner = (BundleMeta) nested.getItemMeta();
        inner.setItems(List.of(bag(3), wrong));
        inner.getPersistentDataContainer().set(marker, PersistentDataType.BYTE, (byte) 0);
        assertTrue(nested.setItemMeta(inner));
        var outer = new ItemStack(Material.BUNDLE);
        var meta = (BundleMeta) outer.getItemMeta();
        meta.setItems(List.of(nested, bag(2)));
        assertTrue(outer.setItemMeta(meta));
        var original = outer.clone();
        audit.inspectSlot(outer, id(1), 0, SlotKind.BACKPACK, 0, "outer");
        audit.inspectSlot(bag(3), "unit", 7, SlotKind.BUFFER, 0, "real");
        var result = audit.finish();
        assertEquals(4, result.references());
        assertEquals(2, result.layers());
        var issues = result.report().examples();
        assertEquals(3, issues.size(), issues.toString());
        assertEquals(
                2,
                issues.stream()
                        .filter(row -> row.contains("private IE2 display"))
                        .count());
        assertTrue(issues.stream().anyMatch(row -> row.contains("missing profile")));
        assertEquals(original, outer);
    }

    @Test
    void markedIe2BarrierCannotBackAPositiveReserveButIsExpectedWhenEmpty() {
        var placeholder = new ItemStack(Material.BARRIER);
        var meta = placeholder.getItemMeta();
        meta.getPersistentDataContainer()
                .set(new NamespacedKey("infinityexpansion2", "display_item"), PersistentDataType.BYTE, (byte) -7);
        assertTrue(placeholder.setItemMeta(meta));
        var copy = placeholder.clone();
        audit.inspectSlot(placeholder, "ie", 13, SlotKind.DISPLAY, 0, "empty");
        audit.inspectSlot(placeholder, "ie", 13, SlotKind.DISPLAY, 32, "positive");
        var summary = audit.finish();
        assertEquals(
                List.of("unverified storage display at positive"),
                summary.report().examples());
        assertEquals(0, summary.references());
        assertEquals(copy, placeholder);
    }

    @Test
    void physicalBuffersCountStacksWhileDisplaysUseOnlyVerifiedReserves() {
        var quantum = bag(1);
        quantum.setAmount(64);
        var copy = quantum.clone();
        audit.inspectSlot(quantum, "q", 4, SlotKind.DISPLAY, 1, "quantum");
        audit.inspectSlot(quantum, "q", 7, SlotKind.BUFFER, 0, "quantum buffer");
        var ie = bag(2);
        audit.inspectSlot(ie, "ie", 13, SlotKind.DISPLAY, 3, "bad IE2");
        var meta = ie.getItemMeta();
        meta.getPersistentDataContainer()
                .set(new NamespacedKey("infinityexpansion2", "display_item"), PersistentDataType.BYTE, (byte) 1);
        ie.setItemMeta(meta);
        audit.inspectSlot(ie, "ie", 13, SlotKind.DISPLAY, 2, "valid IE2");
        audit.inspectSlot(ie, "ie", 13, SlotKind.DISPLAY, 0, "empty IE2");
        var summary = audit.finish();
        var issues = summary.report().examples();
        assertEquals(5, summary.references());
        assertEquals(4, summary.report().flagged(), issues.toString());
        assertTrue(issues.get(0).contains("multiple copies") && issues.get(0).endsWith("quantum buffer"));
        assertTrue(issues.get(1).contains("repeated link"));
        assertTrue(issues.get(2).contains("unverified storage display"));
        assertTrue(issues.get(3).contains("multiple copies") && issues.get(3).endsWith("valid IE2"));
        assertEquals(copy, quantum);
    }

    @Test
    void duplicateProfilesAndOrphansNeverSupplyAnOwnerOrHideAnIndependentFourLayerPath() {
        audit.profile(id(5), id(6), 6);
        audit.inspectSlot(bag(5), "q", 4, SlotKind.DISPLAY, 1, "ambiguous");
        audit.inspectSlot(bag(1), id(7), 1, SlotKind.BACKPACK, 0, "orphan");
        for (int i = 1; i < 4; i++) audit.inspectSlot(bag(i + 1), id(i), 2, SlotKind.BACKPACK, 0, "layer " + i);
        audit.inspectSlot(bag(1), "q", 4, SlotKind.DISPLAY, -1, "invalid ledger");
        var summary = audit.finish();
        assertEquals(4, summary.layers());
        assertEquals(4, summary.report().flagged(), summary.toString());
        assertTrue(summary.report().examples().stream().anyMatch(message -> message.contains("orphaned")));
    }

    @Test
    void unverifiedDisplaysPreserveFourLevelsAndRevealMissingProfilesWithoutInventingStock() {
        for (int i = 1; i < 4; i++) {
            audit.inspectSlot(bag(i + 1), id(i), i, SlotKind.BACKPACK, 0, "layer " + i);
        }
        var root = bag(1);
        var original = root.clone();
        audit.inspectSlot(root, "net", 4, SlotKind.DISPLAY, -1, "ambiguous quantum");
        audit.inspectSlot(root, "ie", 13, SlotKind.DISPLAY, -1, "ambiguous IE2");
        audit.inspectSlot(root, "net", 7, SlotKind.BUFFER, 0, "physical output");
        audit.inspectSlot(bag(9), "ie", 13, SlotKind.DISPLAY, -1, "missing bag");
        var summary = audit.finish();
        assertEquals(4, summary.layers());
        assertEquals(7, summary.references());
        assertEquals(4, summary.report().flagged());
        assertTrue(summary.report().examples().stream().anyMatch(x -> x.contains("missing profile")));
        assertTrue(summary.report().examples().stream().noneMatch(x -> x.contains("repeated link")));
        assertEquals(original, root);
    }

    @Test
    void partialProfileConflictsAndMismatchedOwnerNeverCreateEdges() {
        var item = new ItemStack(Material.CHEST);
        var meta = item.getItemMeta();
        meta.lore(List.of(net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer.legacySection()
                .deserialize("§7ID: " + OWNER + "#1")));
        var key = new NamespacedKey("slimefun", "owner_uuid");
        meta.getPersistentDataContainer().set(key, PersistentDataType.STRING, id(9));
        assertTrue(item.setItemMeta(meta));
        audit.inspect(item, id(2), "wrong owner", 1);
        meta.getPersistentDataContainer().set(key, PersistentDataType.INTEGER, 1);
        assertTrue(item.setItemMeta(meta));
        audit.inspect(item, id(2), "wrong type", 1);
        meta.getPersistentDataContainer().remove(key);
        assertTrue(item.setItemMeta(meta));
        audit.profile(null, OWNER, 1);
        audit.inspect(item, id(2), "conflicting number", 1);
        audit.profile(id(3), OWNER, -1);
        audit.inspect(bag(3), id(2), "conflicting id", 1);
        var result = audit.finish();
        assertEquals(1, result.layers());
        assertEquals(4, result.references());
        assertEquals(6, result.report().flagged(), result.toString());
    }
}
