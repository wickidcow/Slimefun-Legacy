package me.mrCookieSlime.Slimefun.api.inventory;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.github.thebusybiscuit.slimefun4.api.items.virtual.VirtualItemHandler.ComparisonResult;
import io.github.thebusybiscuit.slimefun4.core.services.PhysicalStackIdentityFixture;
import me.mrCookieSlime.Slimefun.api.item_transport.ItemTransportFlow;
import org.bukkit.block.Block;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;

/** Actual menu insertion must not assimilate an output into a same-ID, metadata-distinct stack. */
class TestDirtyChestMenuPhysicalMergeIdentity {
    private PhysicalStackIdentityFixture fixture;

    @BeforeEach
    void setup() {
        fixture = new PhysicalStackIdentityFixture();
    }

    @AfterEach
    void close() {
        if (fixture != null) fixture.close();
    }

    @ParameterizedTest
    @ValueSource(strings = {"name", "lore", "owner-value", "owner-type", "model"})
    void distinctSameIdStackIsNeitherCapacityNorInsertionTarget(String difference) {
        DirtyChestMenu menu = menu();
        ItemStack existing = fixture.different(difference, 3);
        ItemStack incoming = fixture.item(5);
        menu.replaceExistingItem(0, existing.clone());
        menu.acknowledgeChanges(menu.captureChangeSequence());
        long before = menu.captureChangeSequence();
        assertFalse(existing.isSimilar(incoming));

        boolean fit = menu.fits(incoming, 0, 0);
        ItemStack remainder = menu.pushItem(incoming, 0, 0);
        assertAll(
                () -> assertFalse(fit),
                () -> assertEquals(incoming, remainder, "All five produced units remain undelivered"),
                () -> assertEquals(existing, menu.toInventory().getItem(0), "Existing three must not become eight"),
                () -> assertEquals(before, menu.captureChangeSequence()),
                () -> assertFalse(menu.isDirty()),
                () -> assertEquals(fixture.item(5), incoming));
    }

    @ParameterizedTest
    @ValueSource(strings = {"name", "lore", "owner-value", "owner-type", "model"})
    void freshOutputUsesAnotherSlotWithoutChangingDistinctMetadata(String difference) {
        DirtyChestMenu menu = menu();
        ItemStack existing = fixture.different(difference, 3);
        ItemStack incoming = fixture.item(5);
        menu.replaceExistingItem(0, existing.clone());
        menu.acknowledgeChanges(menu.captureChangeSequence());
        long before = menu.captureChangeSequence();
        assertTrue(menu.fits(incoming, 0, 1));
        assertNull(menu.pushItem(incoming, 0, 1));
        assertAll(
                () -> assertEquals(existing, menu.toInventory().getItem(0)),
                () -> assertEquals(fixture.item(5), menu.toInventory().getItem(1)),
                () -> assertEquals(before + 1, menu.captureChangeSequence()),
                () -> assertEquals(fixture.item(5), incoming));
    }

    @Test
    void matchingMetadataStillMergesThenUsesTheNextSlot() {
        DirtyChestMenu menu = menu();
        menu.replaceExistingItem(0, fixture.item(60));
        ItemStack incoming = fixture.item(6);
        assertTrue(menu.fits(incoming, 0, 1));
        assertNull(menu.pushItem(incoming, 0, 1));
        assertEquals(fixture.item(64), menu.toInventory().getItem(0));
        assertEquals(fixture.item(2), menu.toInventory().getItem(1));
        assertEquals(fixture.item(6), incoming);
    }

    @Test
    void differentRegisteredIdsSharingAMaterialRemainSeparate() {
        DirtyChestMenu menu = menu();
        menu.replaceExistingItem(0, fixture.otherId(3));
        ItemStack incoming = fixture.item(5);
        assertFalse(menu.fits(incoming, 0));
        assertEquals(incoming, menu.pushItem(incoming, 0));
        assertEquals(fixture.otherId(3), menu.toInventory().getItem(0));
    }

    @ParameterizedTest
    @EnumSource(ComparisonResult.class)
    void menuPreservesExplicitVirtualMatchDecisions(ComparisonResult comparison) {
        fixture.virtualComparison(comparison);
        DirtyChestMenu menu = menu();
        ItemStack existing =
                comparison == ComparisonResult.NO_MATCH ? fixture.item(3) : fixture.different("owner-type", 3);
        ItemStack incoming = fixture.item(5);
        menu.replaceExistingItem(0, existing.clone());
        boolean accepted = comparison == ComparisonResult.MATCH;
        assertEquals(accepted, menu.fits(incoming, 0));
        ItemStack remainder = menu.pushItem(incoming, 0);
        if (accepted) {
            assertNull(remainder);
            ItemStack expected = existing.clone();
            expected.setAmount(8);
            assertEquals(expected, menu.toInventory().getItem(0));
        } else {
            assertEquals(incoming, remainder);
            assertEquals(existing, menu.toInventory().getItem(0));
        }
    }

    private static DirtyChestMenu menu() {
        DirtyChestMenu menu = new DirtyChestMenu(new TestPreset()) {
            @Override
            public ItemStack getItemInSlot(int slot) {
                ItemStack item = super.getItemInSlot(slot);
                return item == null ? null : item.clone();
            }
        };
        menu.setSize(18);
        return menu;
    }

    private static final class TestPreset extends BlockMenuPreset {
        private TestPreset() {
            super("TEST_PHYSICAL_IDENTITY_MENU", "Physical item identity");
        }

        @Override
        public void init() {
            setSize(18);
        }

        @Override
        public boolean canOpen(Block block, Player player) {
            return true;
        }

        @Override
        public int[] getSlotsAccessedByItemTransport(ItemTransportFlow flow) {
            return new int[] {0, 1};
        }
    }
}
