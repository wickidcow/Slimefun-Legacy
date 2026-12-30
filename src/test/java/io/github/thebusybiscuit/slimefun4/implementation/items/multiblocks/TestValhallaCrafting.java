package io.github.thebusybiscuit.slimefun4.implementation.items.multiblocks;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.CALLS_REAL_METHODS;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.when;

import io.github.thebusybiscuit.slimefun4.api.items.virtual.VirtualItemHandler.ComparisonResult;
import io.github.thebusybiscuit.slimefun4.api.items.virtual.VirtualItemHandler.ConsumeContext;
import io.github.thebusybiscuit.slimefun4.api.items.virtual.VirtualItemHandler.ItemResult;
import io.github.thebusybiscuit.slimefun4.api.items.virtual.VirtualItemHandler.MatchContext;
import io.github.thebusybiscuit.slimefun4.core.services.CustomItemDataService;
import io.github.thebusybiscuit.slimefun4.core.services.ItemStackService;
import io.github.thebusybiscuit.slimefun4.implementation.Slimefun;
import io.github.thebusybiscuit.slimefun4.utils.SlimefunUtils;
import io.github.thebusybiscuit.slimefun4.utils.compatibility.VersionedItemFlag;
import io.github.thebusybiscuit.slimefun4.utils.itemstack.ItemStackWrapper;
import java.util.List;
import net.kyori.adventure.text.Component;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.Damageable;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.inventory.meta.PotionMeta;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;
import org.bukkit.potion.PotionType;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockbukkit.mockbukkit.MockBukkit;
import org.mockito.MockedStatic;

class TestValhallaCrafting {
    private MockedStatic<Slimefun> slimefun;
    private ItemStackService stacks;

    @BeforeEach
    void setUp() {
        MockBukkit.mock();
        slimefun = mockStatic(Slimefun.class);
        stacks = mock(ItemStackService.class);
        slimefun.when(Slimefun::getItemStackService).thenReturn(stacks);
        var itemData = mock(CustomItemDataService.class);
        slimefun.when(Slimefun::getItemDataService).thenReturn(itemData);
        when(stacks.matches(any(), any(), eq(MatchContext.GENERIC))).thenReturn(ComparisonResult.NOT_HANDLED);
    }

    @AfterEach
    void tearDown() {
        slimefun.close();
        MockBukkit.unmock();
    }

    @Test
    void onlyAcceptsFreshEquipmentAndRespectsQuantities() {
        ItemStack pick = pickaxe();
        ItemStack before = pick.clone();
        ItemStack target = new ItemStack(Material.DIAMOND_PICKAXE);
        assertTrue(matches(pick, target));
        assertEquals(before, pick);
        assertFalse(matches(pick, new ItemStack(Material.IRON_PICKAXE)));
        assertFalse(matches(target, pick));
        assertFalse(matches(pick, new ItemStack(Material.DIAMOND_PICKAXE, 2)));
        assertFalse(pick.isSimilar(target));
        pick.editMeta(Damageable.class, meta -> meta.setDamage(1));
        assertFalse(matches(pick, target));
    }

    @Test
    void preservesIdentityAndRejectsDamageTreatmentsAndMalformedTags() {
        ItemStack target = new ItemStack(Material.DIAMOND_PICKAXE);
        ItemStack pick = pickaxe();
        pick.editMeta(
                meta -> meta.getPersistentDataContainer().set(key("durability"), PersistentDataType.INTEGER, 311));
        assertFalse(matches(pick, target));
        pick = pickaxe();
        pick.editMeta(meta -> meta.getPersistentDataContainer().remove(key("max_durability")));
        assertFalse(matches(pick, target));
        pick = pickaxe();
        pick.editMeta(meta -> text(meta, "quality_smithing", "0"));
        assertFalse(matches(pick, target));
        pick = pickaxe();
        pick.editMeta(meta -> text(meta, "smithing_treatments", "upgrade"));
        assertFalse(matches(pick, target));
        pick = pickaxe();
        pick.editMeta(meta -> meta.getPersistentDataContainer()
                .set(new NamespacedKey("slimefun", "slimefun_item"), PersistentDataType.STRING, "PICK"));
        assertFalse(matches(pick, target));
        pick = pickaxe();
        pick.editMeta(meta -> meta.displayName(Component.text("Personal pickaxe")));
        assertFalse(matches(pick, target));
        pick = pickaxe();
        pick.addUnsafeEnchantment(Enchantment.EFFICIENCY, 1);
        assertFalse(matches(pick, target));
    }

    @Test
    void matchesOnlyTheBasicDrinkableWeaknessRecipeWithoutChangingEitherStack() {
        ItemStack bottle = weakness(1200);
        ItemStack before = bottle.clone();
        ItemStack target = potion(PotionType.WEAKNESS);
        assertTrue(matches(bottle, target));
        assertTrue(matches(weakness(1440), target));
        assertEquals(before, bottle);
        assertEquals(potion(PotionType.WEAKNESS), target);
        assertFalse(bottle.isSimilar(target));
        assertFalse(matches(bottle, potion(PotionType.LONG_WEAKNESS)));
        assertFalse(matches(bottle, potion(PotionType.WATER)));
        assertFalse(matches(bottle, potion(PotionType.STRENGTH)));
        assertFalse(matches(bottle, new ItemStack(Material.SPLASH_POTION)));
        assertFalse(matches(bottle, new ItemStack(Material.LINGERING_POTION)));
        target.editMeta(meta -> meta.displayName(Component.text("Special ingredient")));
        assertFalse(matches(bottle, target));
    }

    @Test
    void rejectsDifferentMixedExtendedAndContradictoryEffects() {
        ItemStack target = potion(PotionType.WEAKNESS);
        assertFalse(matches(weakness(4800), target));
        ItemStack bottle = weakness(1200);
        bottle.editMeta(meta -> text(meta, "stored_effects", "WEAKNESS:0.0:1600"));
        assertFalse(matches(bottle, target));
        bottle = weakness(1200);
        bottle.editMeta(meta -> text(meta, "default_stored_effects", "INCREASE_DAMAGE:0.01:900"));
        assertFalse(matches(bottle, target));
        bottle = weakness(1200);
        bottle.editMeta(PotionMeta.class, meta -> {
            meta.clearCustomEffects();
            meta.addCustomEffect(new PotionEffect(PotionEffectType.WEAKNESS, 1200, 1), true);
        });
        assertFalse(matches(bottle, target));
        bottle = weakness(1200);
        bottle.editMeta(
                PotionMeta.class,
                meta -> meta.addCustomEffect(new PotionEffect(PotionEffectType.POISON, 1200, 0), true));
        assertFalse(matches(bottle, target));
        bottle = weakness(1200);
        bottle.editMeta(meta -> text(meta, "alchemy_treatments", "extended"));
        assertFalse(matches(bottle, target));
    }

    @Test
    void decoratedVanillaBaseMustStillMatchExactly() {
        ItemStack decorated = potion(PotionType.LONG_WEAKNESS);
        decorated.editMeta(meta -> {
            meta.getPersistentDataContainer().set(key("quality_alchemy"), PersistentDataType.INTEGER, 25);
            meta.lore(List.of(Component.text("Quality")));
        });
        assertTrue(matches(decorated, potion(PotionType.LONG_WEAKNESS)));
        assertFalse(matches(decorated, potion(PotionType.WEAKNESS)));
        decorated.editMeta(meta -> text(meta, "stored_effects", "invalid"));
        ItemStack treated = potion(PotionType.WEAKNESS);
        treated.editMeta(meta -> text(meta, "alchemy_treatments", "4"));
        assertFalse(matches(treated, potion(PotionType.WEAKNESS)));
        assertFalse(matches(decorated, potion(PotionType.LONG_WEAKNESS)));
    }

    @Test
    void keepsStackingSeparateAndRespectsVirtualItemDecisions() {
        ItemStack pick = pickaxe();
        ItemStack target = new ItemStack(Material.DIAMOND_PICKAXE);
        assertTrue(matches(pick, target));
        assertFalse(SlimefunUtils.isItemSimilar(pick, target, true));
        when(stacks.matches(pick, target, MatchContext.GENERIC)).thenReturn(ComparisonResult.NO_MATCH);
        assertFalse(matches(pick, target));
    }

    private static ItemStack stamp(ItemStack tool) {
        tool.editMeta(meta -> {
            var data = meta.getPersistentDataContainer();
            data.set(new NamespacedKey("toolstats", "origin"), PersistentDataType.INTEGER, 0);
            data.set(new NamespacedKey("toolstats", "time-created"), PersistentDataType.LONG, 1798588955634L);
            data.set(new NamespacedKey("toolstats", "owner"), PersistentDataType.BYTE_ARRAY, new byte[16]);
            var lore = new java.util.ArrayList<Component>();
            if (meta.hasLore()) lore.addAll(meta.lore());
            lore.add(Component.text("Crafted on: ").append(Component.text("12/29/2026")));
            lore.add(Component.text("Crafted by: ").append(Component.text("Player_1")));
            meta.lore(lore);
        });
        return tool;
    }

    @Test
    void toolStatsIsCraftingOnlyAndLeavesTheOriginalUntouched() {
        for (Material type : List.of(Material.IRON_PICKAXE, Material.BOW)) {
            var target = new ItemStack(type);
            for (var input : List.of(stamp(target.clone()), stamp(pickaxe(type)))) {
                var before = input.clone();
                assertTrue(matches(input, target));
                assertEquals(before, input);
                assertFalse(input.isSimilar(target));
                assertFalse(SlimefunUtils.isItemSimilar(input, target, true));
                assertFalse(matches(input, new ItemStack(type, 2)));
                assertFalse(matches(input, new ItemStack(Material.STONE)));
            }
        }
    }

    @Test
    void rejectsIncompleteOrEditedToolStatsEquipment() {
        var target = new ItemStack(Material.IRON_PICKAXE);
        for (String key : List.of("owner", "origin", "time-created")) {
            var pick = stamp(target.clone());
            pick.editMeta(meta -> meta.getPersistentDataContainer().remove(new NamespacedKey("toolstats", key)));
            assertFalse(matches(pick, target), key);
        }
        var malformed = stamp(target.clone());
        malformed.editMeta(meta -> meta.getPersistentDataContainer()
                .set(new NamespacedKey("toolstats", "owner"), PersistentDataType.BYTE_ARRAY, new byte[15]));
        assertFalse(matches(malformed, target));
        var extra = stamp(target.clone());
        extra.editMeta(meta -> meta.getPersistentDataContainer()
                .set(new NamespacedKey("toolstats", "blocks-mined"), PersistentDataType.INTEGER, 1));
        assertFalse(matches(extra, target));
        var foreign = stamp(target.clone());
        foreign.editMeta(meta -> meta.getPersistentDataContainer()
                .set(new NamespacedKey("other", "id"), PersistentDataType.STRING, "custom"));
        assertFalse(matches(foreign, target));
        var worn = stamp(target.clone());
        worn.editMeta(Damageable.class, meta -> meta.setDamage(1));
        assertFalse(matches(worn, target));
        var named = stamp(target.clone());
        named.editMeta(meta -> meta.displayName(Component.text("Keep")));
        assertFalse(matches(named, target));
        var enchanted = stamp(target.clone());
        enchanted.addEnchantment(Enchantment.EFFICIENCY, 1);
        assertFalse(matches(enchanted, target));
        var changed = stamp(target.clone());
        changed.editMeta(meta -> meta.lore(List.of(Component.text("Keep"), Component.text("Crafted by: Player_1"))));
        assertFalse(matches(changed, target));
    }

    // MockBukkit attaches a default meta object even to a bare bow or pickaxe.
    // Use the same no-meta ingredient view that Paper exposes for these recipes.
    private static ItemStack plainIngredient(Material material) {
        var item = mock(ItemStack.class);
        when(item.getType()).thenReturn(material);
        when(item.getAmount()).thenReturn(1);
        when(item.hasItemMeta()).thenReturn(false);
        return item;
    }

    @Test
    void manualCraftAcceptsAnEnchantedCustomPickOnlyForPlainEquipment() {
        var iron = new ItemStack(Material.IRON_PICKAXE);
        var pick = stamp(pickaxe(Material.IRON_PICKAXE));
        pick.addEnchantment(Enchantment.EFFICIENCY, 1);
        pick.editMeta(Damageable.class, meta -> {
            meta.setDamage(5);
            meta.displayName(Component.text("Custom pickaxe"));
            meta.getPersistentDataContainer()
                    .set(new NamespacedKey("slimefun", "slimefun_item"), PersistentDataType.STRING, "EXAMPLE_PICK");
        });
        var grid = Bukkit.createInventory(null, 9);
        grid.setItem(4, pick.clone());
        var basic = new ItemStack[9];
        basic[4] = plainIngredient(Material.IRON_PICKAXE);
        var special = basic.clone();
        special[4] = pick.clone();

        assertFalse(matches(pick, iron));
        assertFalse(pick.isSimilar(iron));
        assertArrayEquals(
                basic,
                AbstractCraftingTable.findManualRecipe(
                        grid, List.<ItemStack[]>of(basic), (inventory, recipe) -> false));
        assertArrayEquals(
                special,
                AbstractCraftingTable.findManualRecipe(
                        grid, List.of(basic, special), (inventory, recipe) -> recipe == special));
        assertEquals(pick, grid.getItem(4));
        grid.setItem(4, iron);
        assertNull(AbstractCraftingTable.findManualRecipe(
                grid, List.<ItemStack[]>of(special), (inventory, recipe) -> false));
        grid.setItem(4, pick);
        when(stacks.matches(any(), any(), eq(MatchContext.GENERIC))).thenReturn(ComparisonResult.NO_MATCH);
        assertNull(AbstractCraftingTable.findManualRecipe(
                grid, List.<ItemStack[]>of(basic), (inventory, recipe) -> false));
    }

    @Test
    void materialFallbackStillRequiresTheWholeGridAndCorrectAmounts() {
        var grid = Bukkit.createInventory(null, 9);
        var bow = new ItemStack(Material.BOW);
        bow.addEnchantment(Enchantment.POWER, 1);
        grid.setItem(4, bow);
        var recipe = new ItemStack[9];
        recipe[4] = plainIngredient(Material.BOW);
        var choices = List.<ItemStack[]>of(recipe);
        assertArrayEquals(recipe, AbstractCraftingTable.findManualRecipe(grid, choices, (inv, input) -> false));
        recipe[4] = new ItemStack(Material.CROSSBOW);
        assertNull(AbstractCraftingTable.findManualRecipe(grid, choices, (inv, input) -> false));
        recipe[4] = new ItemStack(Material.BOW, 2);
        assertNull(AbstractCraftingTable.findManualRecipe(grid, choices, (inv, input) -> false));
        recipe[4] = plainIngredient(Material.BOW);
        recipe[1] = new ItemStack(Material.SMOOTH_STONE);
        assertNull(AbstractCraftingTable.findManualRecipe(grid, choices, (inv, input) -> false));
        grid.setItem(1, new ItemStack(Material.STONE));
        assertNull(AbstractCraftingTable.findManualRecipe(grid, choices, (inv, input) -> false));
        grid.setItem(1, new ItemStack(Material.SMOOTH_STONE));
        assertArrayEquals(recipe, AbstractCraftingTable.findManualRecipe(grid, choices, (inv, input) -> false));
    }

    @Test
    void smgCobblestoneGeneratorAcceptsFreshIronAndReturnsExactlyTwoBuckets() {
        verifyCobblestoneCraft(pickaxe(Material.IRON_PICKAXE));
        verifyCobblestoneCraft(stamp(new ItemStack(Material.IRON_PICKAXE)));
        verifyCobblestoneCraft(stamp(pickaxe(Material.IRON_PICKAXE)));
    }

    private void verifyCobblestoneCraft(ItemStack pick) {
        var stone = new ItemStack(Material.SMOOTH_STONE);
        var lava = new ItemStack(Material.LAVA_BUCKET);
        var water = new ItemStack(Material.WATER_BUCKET);
        var iron = new ItemStack(Material.IRON_PICKAXE);
        ItemStack[] recipe = {stone, stone, stone, lava, iron, water, stone, stone, stone};
        var grid = Bukkit.createInventory(null, 9);
        for (int slot = 0; slot < recipe.length; slot++) {
            grid.setItem(slot, recipe[slot].clone());
        }
        grid.setItem(4, pick.clone());
        for (int slot = 0; slot < recipe.length; slot++) {
            assertTrue(SlimefunUtils.isCraftingIngredient(grid.getItem(slot), recipe[slot], true, false, false));
        }
        when(stacks.consume(any(), eq(1), eq(true), eq(ConsumeContext.VIRTUAL_CRAFTING)))
                .thenReturn(ItemResult.notHandled());
        var table = mock(EnhancedCraftingTable.class, CALLS_REAL_METHODS);
        var preview = table.createVirtualInventory(grid, recipe);
        assertEquals(pick, grid.getItem(4));
        assertEquals(lava, grid.getItem(3));
        assertEquals(water, grid.getItem(5));
        table.consumeInputs(grid, recipe);
        assertArrayEquals(preview.getContents(), grid.getContents());
        var leftovers = new ItemStack[9];
        leftovers[3] = new ItemStack(Material.BUCKET);
        leftovers[5] = new ItemStack(Material.BUCKET);
        assertArrayEquals(leftovers, grid.getContents());
    }

    @Test
    void workbenchReturnsOneCleanBottleAndPreviewDoesNotConsumeTheInput() {
        ItemStack bottle = weakness(1200);
        ItemStack[] recipe = new ItemStack[9];
        recipe[4] = potion(PotionType.WEAKNESS);
        var grid = Bukkit.createInventory(null, 9);
        grid.setItem(4, bottle.clone());
        var bench = mock(MagicWorkbench.class, CALLS_REAL_METHODS);
        when(stacks.consume(any(), eq(1), eq(true), eq(ConsumeContext.VIRTUAL_CRAFTING)))
                .thenReturn(ItemResult.notHandled());
        var preview = bench.createVirtualInventory(grid, recipe);
        assertEquals(bottle, grid.getItem(4));
        assertEquals(new ItemStack(Material.GLASS_BOTTLE), preview.getItem(4));
        bench.consumeInputs(grid, recipe);
        assertEquals(preview.getItem(4), grid.getItem(4));
        bottle.setAmount(2);
        assertFalse(matches(bottle, recipe[4]));
    }

    @Test
    void acceptsAnAwkwardBrewOnlyForAnAwkwardInput() {
        ItemStack bottle = potion(PotionType.AWKWARD);
        bottle.editMeta(meta -> {
            text(meta, "item_flags", "DISPLAY_ATTRIBUTES");
            meta.addItemFlags(VersionedItemFlag.HIDE_ADDITIONAL_TOOLTIP);
        });
        assertTrue(matches(bottle, potion(PotionType.AWKWARD)));
        assertFalse(matches(bottle, potion(PotionType.WATER)));
        bottle.editMeta(meta -> text(meta, "alchemy_treatments", "4"));
        assertFalse(matches(bottle, potion(PotionType.AWKWARD)));
    }

    @Test
    void acceptsDurabilityOnlyToolsWithoutDiscardingTheirIdentity() {
        for (Material type : List.of(Material.ELYTRA, Material.FLINT_AND_STEEL, Material.SHEARS, Material.SHIELD)) {
            ItemStack fresh = new ItemStack(type);
            fresh.editMeta(meta -> {
                var data = meta.getPersistentDataContainer();
                data.set(key("quality_smithing"), PersistentDataType.INTEGER, 0);
                data.set(key("neutral_quality"), PersistentDataType.INTEGER, 140);
                data.set(key("max_durability"), PersistentDataType.INTEGER, 13);
                data.set(key("durability"), PersistentDataType.INTEGER, 13);
                if (type != Material.ELYTRA) {
                    text(meta, "item_flags", "DISPLAY_ATTRIBUTES");
                }
                meta.lore(List.of(Component.text("Terrible")));
            });
            ItemStack plain = new ItemStack(type);
            ItemStack snapshot = ItemStackWrapper.wrap(fresh);
            assertTrue(matches(fresh, plain), type.name());
            assertTrue(matches(snapshot, plain), type.name());
            assertEquals(fresh.getItemMeta(), snapshot.getItemMeta());
            fresh.editMeta(
                    meta -> meta.getPersistentDataContainer().set(key("durability"), PersistentDataType.INTEGER, 12));
            assertFalse(matches(fresh, plain));
            fresh.editMeta(meta -> meta.getPersistentDataContainer().remove(key("max_durability")));
            assertFalse(matches(fresh, plain));
        }
    }

    @Test
    void acceptsSingleRegisteredEffectsInAltarSnapshotsWithoutChangingThem() {
        ItemStack base = weakness(1200);
        base.editMeta(PotionMeta.class, meta -> {
            text(meta, "default_stored_effects", "SPEED:0.01:1200");
            text(meta, "stored_effects", "SPEED:0.0:2400");
            meta.clearCustomEffects();
            meta.addCustomEffect(new PotionEffect(PotionEffectType.SPEED, 2400, 0), true);
        });
        ItemStack cached = ItemStackWrapper.wrap(base);
        assertTrue(matches(cached, potion(PotionType.SWIFTNESS)));
        assertFalse(matches(cached, potion(PotionType.LONG_SWIFTNESS)));
        assertFalse(matches(cached, potion(PotionType.STRONG_SWIFTNESS)));
        assertFalse(matches(cached, potion(PotionType.WEAKNESS)));
        assertEquals(base.getItemMeta(), cached.getItemMeta());
        base.editMeta(meta -> text(meta, "alchemy_treatments", "2"));
        assertFalse(matches(base, potion(PotionType.SWIFTNESS)));
    }

    @Test
    void requiresAnEmpoweredBrewForStrongHealing() {
        ItemStack base = weakness(1200);
        base.editMeta(PotionMeta.class, meta -> {
            text(meta, "default_stored_effects", "HEAL:0.01:0");
            text(meta, "stored_effects", "HEAL:1.0:0");
            meta.clearCustomEffects();
            meta.addCustomEffect(new PotionEffect(PotionEffectType.INSTANT_HEALTH, 0, 1), true);
        });
        assertFalse(matches(base, potion(PotionType.STRONG_HEALING)));
        base.editMeta(meta -> text(meta, "alchemy_treatments", "4"));
        assertTrue(matches(base, potion(PotionType.STRONG_HEALING)));
        assertFalse(matches(base, potion(PotionType.HEALING)));
        assertFalse(matches(base, potion(PotionType.STRONG_STRENGTH)));
        base.editMeta(meta -> text(meta, "alchemy_treatments", "4;2"));
        assertFalse(matches(base, potion(PotionType.STRONG_HEALING)));
    }

    @Test
    void acceptsOnlyStockEmpoweredSlownessForStrongSlowness() {
        ItemStack target = potion(PotionType.STRONG_SLOWNESS);
        for (int ticks : new int[] {599, 600, 1200, 1800, 1801}) {
            ItemStack brew = empoweredSlowness(ticks);
            ItemStack before = brew.clone();
            assertEquals(ticks >= 600 && ticks <= 1800, matches(brew, target));
            assertEquals(before, brew);
            assertFalse(matches(brew, potion(PotionType.SLOWNESS)));
            assertFalse(matches(brew, potion(PotionType.LONG_SLOWNESS)));
            assertFalse(matches(brew, potion(PotionType.STRONG_STRENGTH)));
        }
        ItemStack base = empoweredSlowness(600);
        assertTrue(matches(ItemStackWrapper.wrap(base), target));
        assertFalse(base.isSimilar(target));
        assertTrue(matches(potion(PotionType.STRONG_SLOWNESS), target));
        assertFalse(matches(potion(PotionType.SLOWNESS), target));
        for (String invalid : new String[] {"", "2", "4;2", "4;4"}) {
            ItemStack modified = base.clone();
            modified.editMeta(meta -> text(meta, "alchemy_treatments", invalid));
            assertFalse(matches(modified, target));
        }
        ItemStack missing = base.clone();
        missing.editMeta(meta -> meta.getPersistentDataContainer().remove(key("alchemy_treatments")));
        assertFalse(matches(missing, target));
        ItemStack mismatch = base.clone();
        mismatch.editMeta(meta -> text(meta, "stored_effects", "SLOW:1.0:601"));
        assertFalse(matches(mismatch, target));
        ItemStack foreign = base.clone();
        foreign.editMeta(meta -> text(meta, "other", "tag"));
        assertFalse(matches(foreign, target));
        ItemStack extra = base.clone();
        extra.editMeta(
                PotionMeta.class, meta -> meta.addCustomEffect(new PotionEffect(PotionEffectType.SPEED, 600, 0), true));
        assertFalse(matches(extra, target));
    }

    private static ItemStack empoweredSlowness(int duration) {
        ItemStack brew = weakness(duration);
        brew.editMeta(PotionMeta.class, meta -> {
            text(meta, "default_stored_effects", "SLOW:0.1:600");
            text(meta, "stored_effects", "SLOW:1.0:" + duration);
            text(meta, "alchemy_treatments", "4");
            meta.clearCustomEffects();
            meta.addCustomEffect(new PotionEffect(PotionEffectType.SLOWNESS, duration, 1), true);
            meta.displayName(Component.text("Potion of Slowness"));
        });
        return brew;
    }

    private static boolean matches(ItemStack actual, ItemStack expected) {
        return SlimefunUtils.isCraftingIngredient(actual, expected, true, true, true);
    }

    private static ItemStack pickaxe() {
        return pickaxe(Material.DIAMOND_PICKAXE);
    }

    private static ItemStack pickaxe(Material type) {
        ItemStack pick = new ItemStack(type);
        pick.editMeta(meta -> {
            var data = meta.getPersistentDataContainer();
            data.set(key("quality_smithing"), PersistentDataType.INTEGER, 0);
            data.set(key("neutral_quality"), PersistentDataType.INTEGER, 140);
            data.set(key("max_durability"), PersistentDataType.INTEGER, 312);
            data.set(key("durability"), PersistentDataType.INTEGER, 312);
            text(meta, "item_flags", "DISPLAY_ATTRIBUTES");
            text(meta, "default_stats", "MINING_SPEED:8.0:ADD_NUMBER:true");
            text(meta, "actual_stats", "MINING_SPEED:8.0:ADD_NUMBER:true");
            meta.lore(List.of(Component.text("Terrible")));
        });
        return pick;
    }

    private static ItemStack weakness(int duration) {
        ItemStack stack = new ItemStack(Material.POTION);
        stack.editMeta(PotionMeta.class, meta -> {
            meta.getPersistentDataContainer().set(key("quality_alchemy"), PersistentDataType.INTEGER, 0);
            text(meta, "default_stored_effects", "WEAKNESS:0.01:1200");
            text(meta, "stored_effects", "WEAKNESS:0.0:" + duration);
            meta.addCustomEffect(new PotionEffect(PotionEffectType.WEAKNESS, duration, 0), true);
            meta.displayName(Component.text("Potion of Weakness"));
        });
        return stack;
    }

    private static ItemStack potion(PotionType type) {
        ItemStack stack = new ItemStack(Material.POTION);
        stack.editMeta(PotionMeta.class, meta -> meta.setBasePotionType(type));
        return stack;
    }

    private static NamespacedKey key(String key) {
        return new NamespacedKey("valhallammo", key);
    }

    private static void text(ItemMeta meta, String key, String value) {
        meta.getPersistentDataContainer().set(key(key), PersistentDataType.STRING, value);
    }
}
