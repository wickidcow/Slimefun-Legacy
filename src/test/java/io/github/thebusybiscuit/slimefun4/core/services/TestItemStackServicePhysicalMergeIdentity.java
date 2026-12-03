package io.github.thebusybiscuit.slimefun4.core.services;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.github.thebusybiscuit.slimefun4.api.items.virtual.VirtualItemHandler.ComparisonResult;
import io.github.thebusybiscuit.slimefun4.api.items.virtual.VirtualItemHandler.InventoryContext;
import io.github.thebusybiscuit.slimefun4.api.items.virtual.VirtualItemHandler.MatchContext;
import io.github.thebusybiscuit.slimefun4.utils.SlimefunUtils;
import io.github.thebusybiscuit.slimefun4.utils.itemstack.ItemStackWrapper;
import org.bukkit.Material;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;

/** Recipe eligibility must not authorize collapsing distinct physical item metadata. */
class TestItemStackServicePhysicalMergeIdentity {
    private PhysicalStackIdentityFixture fixture;
    private final ItemStackService service = new ItemStackService();

    @BeforeEach
    void setup() {
        fixture = new PhysicalStackIdentityFixture();
    }

    @AfterEach
    void close() {
        if (fixture != null) fixture.close();
    }

    @ParameterizedTest
    @CsvSource({
        "name,true",
        "name,false",
        "lore,true",
        "lore,false",
        "owner-value,true",
        "owner-value,false",
        "owner-type,true",
        "owner-type,false",
        "model,true",
        "model,false"
    })
    void physicalCapacityAndInsertionPreserveDifferentMetadata(String difference, boolean explicitSlots) {
        ItemStack incoming = fixture.item(5);
        ItemStack beforeIncoming = incoming.clone();
        ItemStack existing = fixture.different(difference, 3);
        assertFalse(existing.isSimilar(incoming));
        assertTrue(
                SlimefunUtils.isItemSimilarWithoutVirtualItems(existing, incoming, true, false),
                "The unchanged recipe-style fallback accepts these same-ID fixtures");
        Inventory inventory = fixture.fullInventory(existing);
        ItemStack[] before = PhysicalStackIdentityFixture.snapshot(inventory);
        int[] slots = explicitSlots ? new int[] {0} : new int[0];

        boolean fit = service.fits(inventory, incoming, InventoryContext.MACHINE_OUTPUT, slots);
        boolean fitAll = service.fitAll(inventory, new ItemStack[] {incoming}, InventoryContext.MACHINE_OUTPUT, slots);
        assertArrayEquals(before, inventory.getContents(), "Capacity checks must not mutate the inventory");
        ItemStack remainder = service.addItem(inventory, incoming, InventoryContext.MACHINE_OUTPUT, slots);

        assertAll(
                () -> assertFalse(fit, "Distinct metadata is not free capacity"),
                () -> assertFalse(fitAll, "Multi-output preflight must use the same physical identity"),
                () -> assertEquals(beforeIncoming, remainder, "Reject the complete output without metadata loss"),
                () -> assertArrayEquals(before, inventory.getContents(), "An existing three must remain three"),
                () -> assertEquals(beforeIncoming, incoming));
    }

    @Test
    void physicalContextRetainsRecipeAndGenericEligibility() {
        ItemStack changed = fixture.different("owner-type", 3);
        ItemStack canonical = fixture.item(5);
        assertTrue(service.isSimilar(changed, canonical, MatchContext.RECIPE_INPUT, true, false));
        assertTrue(service.isSimilar(changed, canonical, MatchContext.GENERIC, true, false));
        assertFalse(service.isSimilar(changed, canonical, MatchContext.STACK_MERGE, true, false));
        assertFalse(
                service.isSimilar(changed, canonical, MatchContext.STACK_MERGE, false, false),
                "Ignoring lore for recipe matching must not weaken physical identity");
        assertFalse(
                service.isSimilar(fixture.different("lore", 3), canonical, MatchContext.STACK_MERGE, false, false),
                "Physical insertion always compares the full lore");
    }

    @Test
    void matchingPhysicalStacksRetainAmountAndNullContracts() {
        ItemStack three = fixture.item(3);
        ItemStack five = fixture.item(5);
        assertTrue(service.isSimilar(three, five, MatchContext.STACK_MERGE, true, false));
        assertFalse(service.isSimilar(three, five, MatchContext.STACK_MERGE, true, true));
        assertTrue(service.isSimilar(five, three, MatchContext.STACK_MERGE, true, true));
        assertTrue(service.isSimilar(null, null, MatchContext.STACK_MERGE, true, false));
        assertFalse(service.isSimilar(null, five, MatchContext.STACK_MERGE, true, false));
        assertFalse(service.isSimilar(five, null, MatchContext.STACK_MERGE, true, false));
    }

    @ParameterizedTest
    @ValueSource(strings = {"same", "name", "lore", "owner-value", "owner-type", "model"})
    void immutableComparisonWrappersPreserveTheirCompleteMetadataInBothDirections(String difference) {
        ItemStack source = difference.equals("same") ? fixture.item(3) : fixture.different(difference, 3);
        ItemStack sourceBefore = source.clone();
        ItemStack canonical = fixture.item(5);
        ItemStack canonicalBefore = canonical.clone();
        ItemStackWrapper wrapper = ItemStackWrapper.wrap(source);
        var metadataBefore = wrapper.getItemMeta().clone();
        boolean expected = difference.equals("same");

        assertEquals(expected, service.isSimilar(wrapper, canonical, MatchContext.STACK_MERGE, false, false));
        assertEquals(expected, service.isSimilar(canonical, wrapper, MatchContext.STACK_MERGE, false, false));
        assertEquals(
                expected,
                service.isSimilar(wrapper, ItemStackWrapper.wrap(canonical), MatchContext.STACK_MERGE, false, false));
        assertEquals(metadataBefore, wrapper.getItemMeta(), "Comparison must not mutate the cached metadata");
        assertEquals(sourceBefore, source);
        assertEquals(canonicalBefore, canonical);
    }

    @Test
    void ordinaryComparisonWrappersRetainAmountChecks() {
        ItemStack three = new ItemStack(Material.DIAMOND, 3);
        ItemStack five = new ItemStack(Material.DIAMOND, 5);
        ItemStackWrapper wrapper = ItemStackWrapper.wrap(three);
        var metadataBefore = wrapper.getItemMeta();
        assertTrue(service.isSimilar(wrapper, five, MatchContext.STACK_MERGE, true, false));
        assertTrue(service.isSimilar(five, wrapper, MatchContext.STACK_MERGE, true, false));
        assertFalse(service.isSimilar(wrapper, five, MatchContext.STACK_MERGE, true, true));
        assertTrue(service.isSimilar(five, wrapper, MatchContext.STACK_MERGE, true, true));
        assertEquals(metadataBefore, wrapper.getItemMeta());
        assertEquals(3, wrapper.getAmount());
    }

    @Test
    void comparisonWrappersWithNullMetadataRemainComparable() {
        ItemStack empty = new ItemStack(Material.AIR);
        ItemStackWrapper wrapper = ItemStackWrapper.wrap(empty);
        assertNull(wrapper.getItemMeta());
        assertTrue(service.isSimilar(wrapper, empty, MatchContext.STACK_MERGE, true, false));
        assertTrue(service.isSimilar(empty, wrapper, MatchContext.STACK_MERGE, true, false));
        assertNull(wrapper.getItemMeta());
    }

    @Test
    void splitCapacityAndRemaindersStillCountEachPhysicalSlotOnce() {
        Inventory inventory = fixture.fullInventory(fixture.item(63));
        inventory.setItem(1, fixture.item(62));
        ItemStack incoming = fixture.item(4);
        assertFalse(service.fits(inventory, incoming, InventoryContext.MACHINE_OUTPUT, 0, 0, 1));
        ItemStack remainder = service.addItem(inventory, incoming, InventoryContext.MACHINE_OUTPUT, 0, 0, 1);
        assertNotNull(remainder);
        assertEquals(fixture.item(1), remainder);
        assertEquals(fixture.item(64), inventory.getItem(0));
        assertEquals(fixture.item(64), inventory.getItem(1));
        assertEquals(fixture.item(4), incoming);
    }

    @Test
    void differentIdsDoNotMergeEvenWhenEverythingElseMatches() {
        Inventory inventory = fixture.fullInventory(fixture.otherId(3));
        ItemStack[] before = PhysicalStackIdentityFixture.snapshot(inventory);
        ItemStack incoming = fixture.item(5);
        assertFalse(service.fits(inventory, incoming, InventoryContext.MACHINE_OUTPUT, 0));
        assertEquals(incoming, service.addItem(inventory, incoming, InventoryContext.MACHINE_OUTPUT, 0));
        assertArrayEquals(before, inventory.getContents());
    }

    @ParameterizedTest
    @EnumSource(ComparisonResult.class)
    void explicitVirtualComparisonKeepsItsSeparateSemantics(ComparisonResult comparison) {
        fixture.virtualComparison(comparison);
        ItemStack existing = fixture.different("name", 3);
        ItemStack incoming = fixture.item(5);
        Inventory inventory = fixture.fullInventory(existing);
        boolean accepted = comparison == ComparisonResult.MATCH;
        assertEquals(accepted, service.isSimilar(existing, incoming, MatchContext.STACK_MERGE, true, false));
        assertEquals(
                accepted,
                service.isSimilar(existing, incoming, MatchContext.STACK_MERGE, true, true),
                "An explicit virtual decision retains precedence over the fallback amount check");
        assertEquals(accepted, service.fits(inventory, incoming, InventoryContext.MACHINE_OUTPUT, 0));
        ItemStack remainder = service.addItem(inventory, incoming, InventoryContext.MACHINE_OUTPUT, 0);
        if (accepted) {
            assertNull(remainder);
            ItemStack expected = existing.clone();
            expected.setAmount(8);
            assertEquals(expected, inventory.getItem(0));
        } else {
            assertEquals(incoming, remainder);
            assertEquals(existing, inventory.getItem(0));
        }
    }

    @Test
    void virtualNoMatchStillRejectsNativeIdenticalStacks() {
        fixture.virtualComparison(ComparisonResult.NO_MATCH);
        ItemStack incoming = fixture.item(5);
        Inventory inventory = fixture.fullInventory(fixture.item(3));
        assertFalse(service.fits(inventory, incoming, InventoryContext.MACHINE_OUTPUT, 0));
        assertEquals(incoming, service.addItem(inventory, incoming, InventoryContext.MACHINE_OUTPUT, 0));
        assertEquals(fixture.item(3), inventory.getItem(0));
    }
}
