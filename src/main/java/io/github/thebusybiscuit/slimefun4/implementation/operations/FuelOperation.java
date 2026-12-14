package io.github.thebusybiscuit.slimefun4.implementation.operations;

import io.github.thebusybiscuit.slimefun4.core.machines.MachineOperation;
import javax.annotation.Nonnull;
import javax.annotation.Nullable;
import me.mrCookieSlime.Slimefun.Objects.SlimefunItem.abstractItems.MachineFuel;
import org.apache.commons.lang.Validate;
import org.bukkit.inventory.ItemStack;

/**
 * This {@link MachineOperation} represents the process of burning fuel.
 *
 * @author TheBusyBiscuit
 *
 */
public class FuelOperation implements MachineOperation {

    private final ItemStack ingredient;
    private final ItemStack result;

    private final int totalTicks;
    private int currentTicks = 0;

    public FuelOperation(@Nonnull MachineFuel recipe) {
        this(recipe.getInput(), recipe.getOutput(), recipe.getTicks());
    }

    public FuelOperation(@Nonnull ItemStack ingredient, @Nullable ItemStack result, int totalTicks) {
        Validate.notNull(ingredient, "The Ingredient cannot be null");
        Validate.isTrue(totalTicks > 0, "The amount of total ticks must be a positive integer");

        this.ingredient = ingredient.clone();
        this.result = result == null ? null : result.clone();
        this.totalTicks = totalTicks;
    }

    @Override
    public void addProgress(int num) {
        Validate.isTrue(num > 0, "Progress must be positive.");
        // An overflowing counter can wrap a paid/finished burn into an
        // unfinished operation and invalidate its restart checkpoint. Retain
        // existing overrun semantics, but never allow signed integer wrap.
        Validate.isTrue(num <= Integer.MAX_VALUE - currentTicks, "Fuel progress cannot overflow.");
        currentTicks += num;
    }

    @Nonnull
    public ItemStack getIngredient() {
        return ingredient;
    }

    @Nullable public ItemStack getResult() {
        return result;
    }

    @Override
    public int getProgress() {
        return currentTicks;
    }

    @Override
    public int getTotalTicks() {
        return totalTicks;
    }
}
