package io.github.thebusybiscuit.slimefun4.implementation.guide.enhanced;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.github.thebusybiscuit.slimefun4.api.items.virtual.VirtualItemHandler.ComparisonResult;
import io.github.thebusybiscuit.slimefun4.core.services.PhysicalStackIdentityFixture;
import java.util.List;
import org.bukkit.inventory.ItemStack;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;

/** Input fill can select same-ID ingredients without erasing differences while physically combining them. */
class TestLegacyMachineInputPhysicalIdentity {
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
    void fillCannotAssimilateDistinctPlayerItemsIntoExistingInput(String difference) {
        ItemStack incoming = fixture.item(5);
        ItemStack existing = fixture.different(difference, 3);
        ItemStack[] player = {incoming.clone()};
        ItemStack[] machine = {existing.clone()};
        assertTrue(
                LegacyMachineInputFillManager.matchesRecipeInput(existing, fixture.item(8)),
                "Recipe eligibility deliberately stays ID-based");

        var plan = plan(player, machine);

        assertFalse(plan.success(), "A plan must not convert five new items into the existing metadata");
        assertArrayEquals(new ItemStack[] {incoming}, player);
        assertArrayEquals(new ItemStack[] {existing}, machine);
    }

    @Test
    void matchingInputsStillFillTheExactRecipeAmountWithoutChangingOriginals() {
        ItemStack[] player = {fixture.item(7)};
        ItemStack[] machine = {fixture.item(3)};
        var plan = plan(player, machine);
        assertTrue(plan.success());
        assertEquals(fixture.item(8), plan.machineContents()[0]);
        assertEquals(fixture.item(2), plan.playerContents()[0]);
        assertEquals(5, plan.movedItems());
        assertEquals(fixture.item(7), player[0]);
        assertEquals(fixture.item(3), machine[0]);
    }

    @ParameterizedTest
    @EnumSource(ComparisonResult.class)
    void fillRetainsExplicitVirtualStackingSemantics(ComparisonResult comparison) {
        fixture.virtualComparison(comparison);
        ItemStack existing = comparison == ComparisonResult.NO_MATCH ? fixture.item(3) : fixture.different("name", 3);
        ItemStack incoming = fixture.item(5);
        assertEquals(
                comparison == ComparisonResult.MATCH,
                LegacyMachineInputFillManager.canStackTogether(existing, incoming));
        assertTrue(LegacyMachineInputFillManager.matchesRecipeInput(existing, incoming));
    }

    private LegacyMachineInputFillManager.FillPlan plan(ItemStack[] player, ItemStack[] machine) {
        return LegacyMachineInputFillManager.plan(
                player,
                machine,
                List.of(fixture.item(8)),
                1,
                LegacyMachineInputFillManager::matchesRecipeInput,
                LegacyMachineInputFillManager::canStackTogether,
                item -> 64,
                item -> true);
    }
}
