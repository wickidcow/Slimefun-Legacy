package me.mrCookieSlime.Slimefun.Objects.SlimefunItem.abstractItems;

import com.xzavier0722.mc.plugin.slimefun4.storage.controller.ASlimefunDataContainer;
import com.xzavier0722.mc.plugin.slimefun4.storage.controller.SlimefunBlockData;
import com.xzavier0722.mc.plugin.slimefun4.storage.util.StorageCacheUtils;
import io.github.bakedlibs.dough.items.CustomItemStack;
import io.github.bakedlibs.dough.protection.Interaction;
import io.github.thebusybiscuit.slimefun4.api.SlimefunAddon;
import io.github.thebusybiscuit.slimefun4.api.items.ItemGroup;
import io.github.thebusybiscuit.slimefun4.api.items.ItemState;
import io.github.thebusybiscuit.slimefun4.api.items.SlimefunItemStack;
import io.github.thebusybiscuit.slimefun4.api.recipes.RecipeType;
import io.github.thebusybiscuit.slimefun4.core.attributes.MachineProcessHolder;
import io.github.thebusybiscuit.slimefun4.core.handlers.BlockBreakHandler;
import io.github.thebusybiscuit.slimefun4.core.machines.MachineProcessor;
import io.github.thebusybiscuit.slimefun4.implementation.Slimefun;
import io.github.thebusybiscuit.slimefun4.implementation.SlimefunItems;
import io.github.thebusybiscuit.slimefun4.implementation.handlers.SimpleBlockBreakHandler;
import io.github.thebusybiscuit.slimefun4.implementation.items.electric.AbstractEnergyProvider;
import io.github.thebusybiscuit.slimefun4.implementation.operations.FuelOperation;
import io.github.thebusybiscuit.slimefun4.utils.ChestMenuUtils;
import io.github.thebusybiscuit.slimefun4.utils.SlimefunUtils;
import io.github.thebusybiscuit.slimefun4.utils.itemstack.ItemStackWrapper;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.function.Function;
import javax.annotation.Nonnull;
import javax.annotation.Nullable;
import javax.annotation.ParametersAreNonnullByDefault;
import me.mrCookieSlime.CSCoreLibPlugin.general.Inventory.ChestMenu.AdvancedMenuClickHandler;
import me.mrCookieSlime.CSCoreLibPlugin.general.Inventory.ClickAction;
import me.mrCookieSlime.Slimefun.api.inventory.BlockMenu;
import me.mrCookieSlime.Slimefun.api.inventory.BlockMenuPreset;
import me.mrCookieSlime.Slimefun.api.item_transport.ItemTransportFlow;
import org.apache.commons.lang.Validate;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.block.Block;
import org.bukkit.entity.Player;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.inventory.ItemStack;

public abstract class AGenerator extends AbstractEnergyProvider implements MachineProcessHolder<FuelOperation> {

    private static final int[] border = {0, 1, 2, 3, 4, 5, 6, 7, 8, 13, 31, 36, 37, 38, 39, 40, 41, 42, 43, 44};
    private static final int[] border_in = {9, 10, 11, 12, 18, 21, 27, 28, 29, 30};
    private static final int[] border_out = {14, 15, 16, 17, 23, 26, 32, 33, 34, 35};

    private final BlockMenuPreset fuelMenuPreset;
    private final MachineProcessor<FuelOperation> processor = new MachineProcessor<>(this);

    private int energyProducedPerTick = -1;
    private int energyCapacity = -1;

    @ParametersAreNonnullByDefault
    protected AGenerator(ItemGroup itemGroup, SlimefunItemStack item, RecipeType recipeType, ItemStack[] recipe) {
        super(itemGroup, item, recipeType, recipe);

        processor.setProgressBar(getProgressBar());

        fuelMenuPreset = new BlockMenuPreset(item.getItemId(), getInventoryTitle()) {

            @Override
            public void init() {
                constructMenu(this);
            }

            @Override
            public boolean canOpen(Block b, Player p) {
                return p.hasPermission("slimefun.inventory.bypass")
                        || Slimefun.getProtectionManager()
                                .hasPermission(p, b.getLocation(), Interaction.INTERACT_BLOCK);
            }

            @Override
            public int[] getSlotsAccessedByItemTransport(ItemTransportFlow flow) {
                if (flow == ItemTransportFlow.INSERT) {
                    return getInputSlots();
                } else {
                    return getOutputSlots();
                }
            }
        };

        addItemHandler(onBlockBreak());
        registerDefaultFuelTypes();
    }

    /** Only the exact native preset created for this registration may hydrate a saved burn. */
    public final boolean ownsNativeFuelPreset(@Nullable BlockMenuPreset preset) {
        return preset != null && preset == fuelMenuPreset;
    }

    @Override
    public MachineProcessor<FuelOperation> getMachineProcessor() {
        return processor;
    }

    @Nonnull
    protected BlockBreakHandler onBlockBreak() {
        return new SimpleBlockBreakHandler() {

            @Override
            public void onBlockBreak(Block b) {
                BlockMenu inv = StorageCacheUtils.getMenu(b.getLocation());

                if (inv != null) {
                    inv.dropItems(b.getLocation(), getInputSlots());
                    inv.dropItems(b.getLocation(), getOutputSlots());
                }

                processor.endOperation(b);
            }
        };
    }

    private void constructMenu(BlockMenuPreset preset) {
        for (int i : border) {
            preset.addItem(i, ChestMenuUtils.getBackground(), ChestMenuUtils.getEmptyClickHandler());
        }

        for (int i : border_in) {
            preset.addItem(i, ChestMenuUtils.getInputSlotTexture(), ChestMenuUtils.getEmptyClickHandler());
        }

        for (int i : border_out) {
            preset.addItem(i, ChestMenuUtils.getOutputSlotTexture(), ChestMenuUtils.getEmptyClickHandler());
        }

        for (int i : getOutputSlots()) {
            preset.addMenuClickHandler(i, new AdvancedMenuClickHandler() {

                @Override
                public boolean onClick(Player p, int slot, ItemStack cursor, ClickAction action) {
                    return false;
                }

                @Override
                public boolean onClick(
                        InventoryClickEvent e, Player p, int slot, ItemStack cursor, ClickAction action) {
                    return cursor == null || cursor.getType() == null || cursor.getType() == Material.AIR;
                }
            });
        }

        preset.addItem(
                22, new CustomItemStack(Material.BLACK_STAINED_GLASS_PANE, " "), ChestMenuUtils.getEmptyClickHandler());
    }

    @Override
    public int[] getInputSlots() {
        return new int[] {19, 20};
    }

    @Override
    public int[] getOutputSlots() {
        return new int[] {24, 25};
    }

    /**
     * Optional admission check for a native fixed-rate tick. Subclasses may
     * reject stale owners or pause idle admission. Keep this check read-only:
     * the native path owns fuel consumption, progress, output and energy.
     * A rejected tick leaves even a finished operation untouched.
     */
    protected boolean permitsNativeFuelTick(@Nonnull Location location, @Nonnull ASlimefunDataContainer data) {
        return true;
    }

    @Override
    public int getGeneratedOutput(@Nonnull Location l, @Nonnull ASlimefunDataContainer data) {
        if (!permitsNativeFuelTick(l, data)) {
            return 0;
        }
        BlockMenu inv = StorageCacheUtils.getMenu(l);
        if (inv == null || data instanceof SlimefunBlockData owner && !owner.allowsFuelDispatch()) {
            return 0;
        }

        FuelOperation operation = processor.getOperation(l);

        if (operation != null) {
            if (!operation.isFinished()) {
                processor.updateProgressBar(inv, 22, operation);

                if (isChargeable(l, data)) {
                    long charge = getChargeLong(l, data);

                    if (getCapacityLong(l, data) - charge >= getEnergyProduction()) {
                        operation.addProgress(1);
                        return getEnergyProduction();
                    }

                    return 0;
                } else {
                    operation.addProgress(1);
                    return getEnergyProduction();
                }
            } else {
                ItemStack result = operation.getResult();

                if (result != null) {
                    // Output slots are extraction-only, but revalidate at commit time anyway so
                    // a custom menu implementation cannot make a finished fuel operation lossy.
                    if (!inv.fits(result, getOutputSlots())) {
                        return 0;
                    }

                    ItemStack remainder = inv.pushItem(result.clone(), getOutputSlots());
                    if (remainder != null) {
                        // fits(...) should make this unreachable for the stock menu. Preserve the
                        // remainder rather than retrying the full result and risking duplication.
                        l.getWorld().dropItemNaturally(l, remainder);
                    }
                }

                inv.replaceExistingItem(22, new CustomItemStack(Material.BLACK_STAINED_GLASS_PANE, " "));

                processor.endOperation(l);
                return 0;
            }
        } else {
            Map<Integer, Integer> found = new HashMap<>();
            MachineFuel fuel = findRecipe(inv, found);

            if (fuel != null) {
                ItemStack result = getFuelResult(fuel);
                if (result != null && !inv.fits(result, getOutputSlots())) {
                    return 0;
                }

                for (Map.Entry<Integer, Integer> entry : found.entrySet()) {
                    inv.consumeItem(entry.getKey(), entry.getValue());
                }

                var started = new FuelOperation(
                        fuel.getInput(), result == null ? null : result.clone(), fuel.getTicks());
                if (processor.startOperation(l, started) && data instanceof SlimefunBlockData owner) {
                    owner.recordNativeIgnition(started);
                }
            }

            return 0;
        }
    }

    /**
     * Verify an independently selected checkpoint recipe against the current ordinary
     * fuel registration, including the effective native container return. This is
     * only a recipe identity check, not authority to restore a machine or credit energy.
     */
    public final boolean isRegisteredCheckpointRecipe(@Nullable FuelOperation recipe) {
        return matchesRegisteredCheckpointRecipe(fuelTypes, recipe, AGenerator::getFuelResult);
    }

    static boolean matchesRegisteredCheckpointRecipe(
            Iterable<MachineFuel> registered, @Nullable FuelOperation recipe,
            Function<MachineFuel, ItemStack> effectiveResult) {
        if (recipe == null || recipe.getClass() != FuelOperation.class || recipe.getProgress() != 0) {
            return false;
        }
        boolean matched = false;
        for (MachineFuel fuel : registered) {
            if (fuel.getTicks() != recipe.getTotalTicks() || !recipe.getIngredient().equals(fuel.getInput())
                    || !Objects.equals(recipe.getResult(), effectiveResult.apply(fuel))) {
                continue;
            }
            if (matched || fuel.getClass() != MachineFuel.class) {
                return false;
            }
            matched = true;
        }
        return matched;
    }

    @Nullable static ItemStack getFuelResult(@Nonnull MachineFuel fuel) {
        ItemStack configuredResult = fuel.getOutput();
        if (configuredResult != null) {
            return configuredResult.clone();
        }

        return isBucket(fuel.getInput()) ? new ItemStack(Material.BUCKET) : null;
    }

    private static boolean isBucket(@Nullable ItemStack item) {
        if (item == null) {
            return false;
        }

        ItemStackWrapper wrapper = ItemStackWrapper.wrap(item);
        return item.getType() == Material.LAVA_BUCKET
                || SlimefunUtils.isItemSimilar(wrapper, SlimefunItems.FUEL_BUCKET, true)
                || SlimefunUtils.isItemSimilar(wrapper, SlimefunItems.OIL_BUCKET, true);
    }

    private MachineFuel findRecipe(BlockMenu menu, Map<Integer, Integer> found) {
        for (MachineFuel fuel : fuelTypes) {
            int requiredAmount = fuel.getInput().getAmount();

            for (int slot : getInputSlots()) {
                ItemStack candidate = menu.getItemInSlot(slot);
                if (candidate != null && candidate.getAmount() >= requiredAmount && fuel.test(candidate)) {
                    found.put(slot, requiredAmount);
                    return fuel;
                }
            }
        }

        return null;
    }

    /**
     * This method returns the max amount of electricity this machine can hold.
     *
     * @return The max amount of electricity this Block can store.
     */
    public int getCapacity() {
        return energyCapacity;
    }

    /**
     * This method returns the amount of energy that is consumed per operation.
     *
     * @return The rate of energy consumption
     */
    @Override
    public int getEnergyProduction() {
        return energyProducedPerTick;
    }

    /**
     * This sets the energy capacity for this machine.
     * This method <strong>must</strong> be called before registering the item
     * and only before registering.
     *
     * @param capacity
     *            The amount of energy this machine can store
     *
     * @return This method will return the current instance of {@link AGenerator}, so that can be chained.
     */
    public final AGenerator setCapacity(int capacity) {
        Validate.isTrue(capacity >= 0, "The capacity cannot be negative!");

        if (getState() == ItemState.UNREGISTERED) {
            this.energyCapacity = capacity;
            return this;
        } else {
            throw new IllegalStateException("You cannot modify the capacity after the Item was registered.");
        }
    }

    /**
     * This method sets the energy produced by this machine per tick.
     *
     * @param energyProduced
     *            The energy produced per tick
     *
     * @return This method will return the current instance of {@link AGenerator}, so that can be chained.
     */
    public final AGenerator setEnergyProduction(int energyProduced) {
        Validate.isTrue(energyProduced > 0, "The energy production must be greater than zero!");

        this.energyProducedPerTick = energyProduced;
        return this;
    }

    @Override
    public void register(@Nonnull SlimefunAddon addon) {
        this.addon = addon;

        if (getCapacity() < 0) {
            warn("The capacity has not been configured correctly. The Item was disabled.");
            warn("Make sure to call '" + getClass().getSimpleName() + "#setEnergyCapacity(...)' before registering!");
        }

        if (getEnergyProduction() <= 0) {
            warn("The energy consumption has not been configured correctly. The Item was disabled.");
            warn("Make sure to call '" + getClass().getSimpleName() + "#setEnergyProduction(...)' before registering!");
        }

        if (getCapacity() >= 0 && getEnergyProduction() > 0) {
            super.register(addon);
        }
    }
}
