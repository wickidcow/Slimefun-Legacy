package io.github.thebusybiscuit.slimefun4.implementation.items.multiblocks;

import io.github.bakedlibs.dough.items.ItemUtils;
import io.github.thebusybiscuit.slimefun4.api.items.ItemGroup;
import io.github.thebusybiscuit.slimefun4.api.items.SlimefunItem;
import io.github.thebusybiscuit.slimefun4.api.items.SlimefunItemStack;
import io.github.thebusybiscuit.slimefun4.api.items.virtual.VirtualItemHandler.ComparisonResult;
import io.github.thebusybiscuit.slimefun4.api.items.virtual.VirtualItemHandler.ConsumeContext;
import io.github.thebusybiscuit.slimefun4.api.items.virtual.VirtualItemHandler.MatchContext;
import io.github.thebusybiscuit.slimefun4.api.player.PlayerBackpack;
import io.github.thebusybiscuit.slimefun4.core.multiblocks.MultiBlockMachine;
import io.github.thebusybiscuit.slimefun4.implementation.Slimefun;
import io.github.thebusybiscuit.slimefun4.implementation.items.backpacks.SlimefunBackpack;
import io.github.thebusybiscuit.slimefun4.utils.SlimefunUtils;
import io.github.thebusybiscuit.slimefun4.utils.ThreadUtils;
import java.util.List;
import java.util.function.BiPredicate;
import javax.annotation.Nonnull;
import javax.annotation.Nullable;
import javax.annotation.ParametersAreNonnullByDefault;
import net.kyori.adventure.text.Component;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.entity.Player;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;

/**
 * This abstract super class is responsible for some utility methods for machines which
 * are capable of upgrading backpacks.
 *
 * @author TheBusyBiscuit
 *
 * @see EnhancedCraftingTable
 * @see MagicWorkbench
 * @see ArmorForge
 *
 */
abstract class AbstractCraftingTable extends MultiBlockMachine {

    private static final NamespacedKey REBAR_ITEM_KEY = new NamespacedKey("rebar", "rebar_item_key");

    @ParametersAreNonnullByDefault
    AbstractCraftingTable(ItemGroup itemGroup, SlimefunItemStack item, ItemStack[] recipe, BlockFace trigger) {
        super(itemGroup, item, recipe, trigger);
    }

    /**
     * Prefer a normal match anywhere in the registry before spending a custom tool as
     * vanilla equipment. Only a player-activated grid gets this second pass. Guide fill,
     * autocrafters and storage must never select a valuable tool on the player's behalf.
     */
    static @Nullable ItemStack[] findManualRecipe(
            Inventory grid, List<ItemStack[]> recipes, BiPredicate<Inventory, ItemStack[]> exact) {
        var contents = grid.getContents();
        if (contents.length != 9) return null;
        for (var recipe : recipes) {
            if (recipe.length == 9 && exact.test(grid, recipe) && preservesRebarItems(contents, recipe)) {
                return recipe;
            }
        }

        for (var item : contents) {
            if (item != null && item.getType().getMaxDurability() > 0) {
                for (var recipe : recipes) {
                    if (recipe.length == 9
                            && matchesEquipmentGrid(contents, recipe)
                            && preservesRebarItems(contents, recipe)) {
                        return recipe;
                    }
                }
                break;
            }
        }
        return null;
    }

    // Check only candidate matches. Rebar stores Pylon and other addon identities in this key,
    // even on servers where Rebar is no longer installed. Only an explicit matching stack may spend one.
    private static boolean preservesRebarItems(ItemStack[] contents, ItemStack[] recipe) {
        for (int slot = 0; slot < contents.length; slot++) {
            ItemStack item = contents[slot];
            if (item != null
                    && item.getPersistentDataContainer().has(REBAR_ITEM_KEY)
                    && !item.isSimilar(recipe[slot])) {
                return false;
            }
        }
        return true;
    }

    private static boolean matchesEquipmentGrid(ItemStack[] contents, ItemStack[] recipe) {
        boolean substituted = false;
        for (int i = 0; i < contents.length; i++) {
            var actual = contents[i];
            var expected = recipe[i];
            if (expected == null || expected.getType().isAir()) {
                if (actual != null && !actual.getType().isAir()) return false;
                continue;
            }
            if (actual == null || actual.getType() != expected.getType() || actual.getAmount() < expected.getAmount())
                return false;
            if (SlimefunUtils.isCraftingIngredient(actual, expected, true, true, true)) {
                continue;
            }
            if (expected.getType().getMaxDurability() <= 0
                    || expected instanceof SlimefunItemStack
                    || expected.hasItemMeta()
                    || SlimefunItem.getByItem(actual) instanceof SlimefunBackpack
                    || Slimefun.getItemStackService().matches(actual, expected, MatchContext.GENERIC)
                            == ComparisonResult.NO_MATCH) {
                return false;
            }
            substituted = true;
        }
        return substituted;
    }

    protected @Nonnull Inventory createVirtualInventory(@Nonnull Inventory inv, @Nonnull ItemStack[] recipe) {
        Inventory fakeInv = Bukkit.createInventory(null, 9, Component.text("Fake Inventory"));

        for (int j = 0; j < inv.getContents().length; j++) {
            ItemStack stack = inv.getContents()[j];

            /*
             * Fixes #2103 - Properly simulating the consumption
             * (which may leave behind empty buckets or glass bottles)
             */
            ItemStack recipeCell = j < recipe.length ? recipe[j] : null;
            if (stack != null && recipeCell != null && recipeCell.getType() != Material.AIR) {
                stack = stack.clone();
                stack = consumeStack(stack, recipeCell.getAmount());
            }

            fakeInv.setItem(j, stack);
        }

        return fakeInv;
    }

    /**
     * Consumes every occupied recipe slot by the amount declared by the matched recipe.
     *
     * <p>Some multiblock recipes require more than one item in a single grid cell. The
     * matching code already validates that the slot contains at least that amount, so
     * consumption must use the same amount instead of always subtracting one.</p>
     *
     * @param inv the real dispenser inventory
     * @param recipe the recipe that matched this inventory
     */
    protected final void consumeInputs(@Nonnull Inventory inv, @Nonnull ItemStack[] recipe) {
        for (int slot = 0; slot < 9 && slot < recipe.length; slot++) {
            ItemStack recipeCell = recipe[slot];
            ItemStack item = inv.getItem(slot);

            if (recipeCell != null
                    && recipeCell.getType() != Material.AIR
                    && item != null
                    && item.getType() != Material.AIR) {
                inv.setItem(slot, consumeStack(item, recipeCell.getAmount()));
            }
        }
    }

    private @Nullable ItemStack consumeStack(@Nonnull ItemStack item, int amount) {
        var consumed = Slimefun.getItemStackService().consume(item, amount, true, ConsumeContext.VIRTUAL_CRAFTING);
        if (consumed.handled()) {
            return consumed.item();
        }

        // Changing the type in place carries the potion's name, lore and persistent data
        // onto the bottle. Use the same clean remainder as the Slimefun Auto Crafter.
        if (item.getType() == Material.POTION && item.getAmount() == 1 && amount == 1) {
            return new ItemStack(Material.GLASS_BOTTLE);
        }

        ItemUtils.consumeItem(item, amount, true);
        return item.getAmount() > 0 && item.getType() != Material.AIR ? item : null;
    }

    protected final void finishCraftedItem(@Nonnull ItemStack output, @Nonnull Block dispenser) {
        finishCraftedItemSafely(output, dispenser);
    }

    // Return: true if upgrade from existing backpack, else false
    @ParametersAreNonnullByDefault
    protected boolean upgradeBackpack(
            Player p, Inventory inv, SlimefunBackpack backpack, ItemStack output, Runnable onReadyCb) {
        ItemStack input = null;

        var contents = inv.getContents();
        for (int j = 0; j < 9; j++) {
            var item = contents[j];
            if (item != null
                    && item.getType() != Material.AIR
                    && SlimefunItem.getByItem(item) instanceof SlimefunBackpack) {
                input = inv.getContents()[j];
                break;
            }
        }

        if (input == null) {
            return false;
        }

        // Fixes #2574 - Carry over the Soulbound status
        if (SlimefunUtils.isSoulbound(input)) {
            SlimefunUtils.setSoulbound(output, true);
        }

        int size = backpack.getSize();
        PlayerBackpack.getAsync(input)
                .thenAcceptAsync(
                        (result) -> {
                            if (result != null) {
                                result.setSize(size);
                                PlayerBackpack.bindItem(output, result);
                            }
                            onReadyCb.run();
                        },
                        ThreadUtils.getEntityDelayedExecutor(p));

        return true;
    }
}
