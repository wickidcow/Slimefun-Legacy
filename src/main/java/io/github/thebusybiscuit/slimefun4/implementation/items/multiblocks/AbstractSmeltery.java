package io.github.thebusybiscuit.slimefun4.implementation.items.multiblocks;

import io.github.bakedlibs.dough.items.ItemUtils;
import io.github.thebusybiscuit.slimefun4.api.events.MultiBlockCraftEvent;
import io.github.thebusybiscuit.slimefun4.api.items.ItemGroup;
import io.github.thebusybiscuit.slimefun4.api.items.SlimefunItemStack;
import io.github.thebusybiscuit.slimefun4.api.recipes.RecipeType;
import io.github.thebusybiscuit.slimefun4.core.multiblocks.MultiBlockMachine;
import io.github.thebusybiscuit.slimefun4.core.services.sounds.SoundEffect;
import io.github.thebusybiscuit.slimefun4.implementation.Slimefun;
import io.github.thebusybiscuit.slimefun4.utils.SlimefunUtils;
import javax.annotation.Nullable;
import javax.annotation.ParametersAreNonnullByDefault;
import org.bukkit.Bukkit;
import org.bukkit.Effect;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.block.BlockState;
import org.bukkit.block.Dispenser;
import org.bukkit.entity.Player;
import org.bukkit.event.inventory.InventoryType;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;

/**
 * An abstract super class for the {@link Smeltery} and {@link MakeshiftSmeltery}.
 *
 * @author TheBusyBiscuit
 *
 */
abstract class AbstractSmeltery extends MultiBlockMachine {

    @ParametersAreNonnullByDefault
    protected AbstractSmeltery(ItemGroup itemGroup, SlimefunItemStack item, ItemStack[] recipe, BlockFace trigger) {
        super(itemGroup, item, recipe, trigger);
    }

    @Override
    public void onInteract(Player p, Block b) {
        Block possibleDispenser = b.getRelative(BlockFace.DOWN);
        BlockState state = possibleDispenser.getState(false);

        if (state instanceof Dispenser dispenser) {
            Inventory inv = dispenser.getInventory();
            ItemStack[] contents = inv.getContents();
            for (ItemStack[] recipe : RecipeType.getRecipeInputList(this)) {
                if (reserve(contents, recipe) == null) {
                    continue;
                }

                ItemStack defaultOutput =
                        RecipeType.getRecipeOutputList(this, recipe).clone();
                MultiBlockCraftEvent event = new MultiBlockCraftEvent(p, this, recipe, defaultOutput);
                Bukkit.getPluginManager().callEvent(event);
                ItemStack output = event.getOutput();
                if (event.isCancelled() || output == null || !SlimefunUtils.canPlayerUseItem(p, output, true)) {
                    return;
                }

                // A listener may have changed the live inputs. Check the final output against
                // the space left by this craft, including any returned buckets or bottles.
                Inventory preview = previewConsumption(inv, recipe);
                if (preview == null) {
                    return;
                }
                if (findOutputInventory(output, possibleDispenser, inv, preview) == null) {
                    Slimefun.getLocalization().sendMessage(p, "machines.full-inventory", true);
                    return;
                }

                craft(p, b, inv, recipe, output, possibleDispenser);
                return;
            }

            Slimefun.getLocalization().sendMessage(p, "machines.unknown-material", true);
        }
    }

    private static @Nullable int[] reserve(ItemStack[] contents, ItemStack[] recipe) {
        int[] remainingAmounts = new int[contents.length];

        for (int slot = 0; slot < contents.length; slot++) {
            ItemStack stack = contents[slot];
            remainingAmounts[slot] = stack == null ? 0 : stack.getAmount();
        }

        boolean hasInput = false;
        for (ItemStack expectedInput : recipe) {
            if (expectedInput == null) {
                continue;
            }

            int required = expectedInput.getAmount();
            if (required <= 0 || expectedInput.getType().isAir()) {
                return null;
            }
            hasInput = true;

            for (int slot = 0; slot < contents.length && required > 0; slot++) {
                ItemStack stack = contents[slot];

                if (remainingAmounts[slot] <= 0 || !SlimefunUtils.isItemSimilar(stack, expectedInput, true, false)) {
                    continue;
                }

                int reserved = Math.min(remainingAmounts[slot], required);
                remainingAmounts[slot] -= reserved;
                required -= reserved;
            }

            if (required > 0) {
                return null;
            }
        }

        return hasInput ? remainingAmounts : null;
    }

    static @Nullable Inventory previewConsumption(Inventory inv, ItemStack[] recipe) {
        Inventory preview = Bukkit.createInventory(null, InventoryType.DISPENSER);
        preview.setMaxStackSize(inv.getMaxStackSize());
        preview.setContents(inv.getContents());
        return consumeInputs(preview, recipe) ? preview : null;
    }

    // Use the same slot reservations for simulation and live consumption. In particular,
    // a multi-item ingredient can be split across several smaller stacks.
    static boolean consumeInputs(Inventory inv, ItemStack[] recipe) {
        ItemStack[] contents = inv.getContents();
        int[] remaining = reserve(contents, recipe);
        if (remaining == null) {
            return false;
        }

        // Stage every changed slot first. A stacked filled container cannot leave both
        // the unused contents and an empty container in the same slot.
        ItemStack[] changes = new ItemStack[contents.length];
        for (int slot = 0; slot < contents.length; slot++) {
            ItemStack stack = contents[slot];
            if (stack != null && remaining[slot] < stack.getAmount()) {
                ItemStack result = stack.clone();
                ItemUtils.consumeItem(result, stack.getAmount() - remaining[slot], true);
                if (result.getType() != stack.getType() && !result.getType().isAir() && stack.getAmount() > 1) {
                    return false;
                }
                changes[slot] = result;
            }
        }
        for (int slot = 0; slot < changes.length; slot++) {
            ItemStack result = changes[slot];
            if (result != null) {
                inv.setItem(slot, result.getAmount() > 0 && !result.getType().isAir() ? result : null);
            }
        }
        return true;
    }

    protected void craft(Player p, Block b, Inventory inv, ItemStack[] recipe, ItemStack output, Block dispenser) {
        if (!consumeInputs(inv, recipe)) {
            return;
        }

        handleCraftedItem(output, dispenser, inv);
        SoundEffect.SMELTERY_CRAFT_SOUND.playAt(b);
        b.getWorld().playEffect(b.getLocation(), Effect.MOBSPAWNER_FLAMES, 1);
    }
}
