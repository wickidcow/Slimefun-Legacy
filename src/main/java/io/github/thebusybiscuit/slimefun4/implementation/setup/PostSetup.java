package io.github.thebusybiscuit.slimefun4.implementation.setup;

import io.github.thebusybiscuit.slimefun4.api.addons.AddonCompatibilityResult;
import io.github.thebusybiscuit.slimefun4.api.addons.AddonCompatibilityStatus;
import io.github.thebusybiscuit.slimefun4.api.addons.AddonCompatibilitySummary;
import io.github.thebusybiscuit.slimefun4.api.events.SlimefunItemRegistryFinalizedEvent;
import io.github.thebusybiscuit.slimefun4.api.items.SlimefunItem;
import io.github.thebusybiscuit.slimefun4.core.services.registry.DefaultRegistryRuntimeService;
import io.github.thebusybiscuit.slimefun4.implementation.Slimefun;
import io.github.thebusybiscuit.slimefun4.implementation.SlimefunItems;
import io.github.thebusybiscuit.slimefun4.implementation.items.multiblocks.GrindStone;
import io.github.thebusybiscuit.slimefun4.implementation.items.multiblocks.MakeshiftSmeltery;
import io.github.thebusybiscuit.slimefun4.implementation.items.multiblocks.OreCrusher;
import io.github.thebusybiscuit.slimefun4.implementation.items.multiblocks.Smeltery;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.logging.Level;
import java.util.stream.Stream;
import javax.annotation.Nonnull;
import me.mrCookieSlime.Slimefun.Objects.SlimefunItem.abstractItems.AContainer;
import net.guizhanss.slimefun4.utils.WikiUtils;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Bukkit;
import org.bukkit.command.CommandSender;
import org.bukkit.inventory.ItemStack;

public final class PostSetup {

    private PostSetup() {}

    public static void setupWiki() {
        Slimefun.logger().log(Level.INFO, "Loading Wiki pages...");

        WikiUtils.setupJson(Slimefun.instance(), page -> page);
    }

    public static void loadItems() {
        long start = System.nanoTime();
        AdventurersCuriosSetup.setup(Slimefun.instance());
        StarterCuriosSetup.setup(Slimefun.instance());
        ArachnidWardTorchSetup.setup(Slimefun.instance());
        IrradiatedArsenalSetup.setup(Slimefun.instance());
        AdventurersToolsSetup.setup(Slimefun.instance());
        LegacyAddonSetup.setup(Slimefun.instance());

        Iterator<SlimefunItem> iterator =
                Slimefun.getRegistry().getEnabledSlimefunItems().iterator();

        while (iterator.hasNext()) {
            SlimefunItem item = iterator.next();

            if (item == null) {
                Slimefun.logger().log(Level.WARNING, "Removed bugged Item ('NULL?')");
                iterator.remove();
            } else {
                try {
                    item.load();
                } catch (Exception | LinkageError x) {
                    if (item.getAddon() != null && item.getAddon().getJavaPlugin() != null) {
                        Slimefun.getAddonRuntimeHealthService()
                                .recordFailure(item.getAddon().getJavaPlugin(), "item-load:" + item.getId(), x);
                    }
                    item.error("Failed to properly load this Item", x);
                }
            }
        }

        if (Slimefun.getRegistryRuntimeService() instanceof DefaultRegistryRuntimeService registryRuntime) {
            registryRuntime.markInitialRegistrationFinalized();
        }

        long itemsLoaded = System.nanoTime();
        Bukkit.getPluginManager().callEvent(new SlimefunItemRegistryFinalizedEvent());
        long listenersReturned = System.nanoTime();

        // Registry listeners can contribute more machines. Keep the targets local to this setup pass.
        var targets = new MachineRecipeTargets(Slimefun.getRegistry().getEnabledSlimefunItems());
        loadOreGrinderRecipes(targets);
        loadSmelteryRecipes(targets);
        if (Slimefun.getRegistryRuntimeService() instanceof DefaultRegistryRuntimeService registryRuntime) {
            registryRuntime.recordStartup(start, itemsLoaded, listenersReturned, System.nanoTime());
        }

        CommandSender sender = Bukkit.getConsoleSender();

        int total = Slimefun.getRegistry().getEnabledSlimefunItems().size();
        int slimefunOnly = countNonAddonItems();

        sender.sendMessage("");
        sendGreen(sender, "######################### - Slimefun Legacy - Snapshot - #########################");
        sender.sendMessage("");
        sendGreen(
                sender,
                "Successfully loaded " + total + " items and "
                        + Slimefun.getRegistry().getResearches().size() + " researches");
        sendGreen(
                sender,
                "( " + slimefunOnly + " items from Slimefun, " + (total - slimefunOnly) + " items from "
                        + Slimefun.getInstalledAddons().size() + " addons )");
        sender.sendMessage("");

        reportAddonCompatibility(sender);

        sender.sendMessage("");
        sendGreen(sender, " - Source:       https://github.com/wickidcow/Slimefun-Legacy");
        sendGreen(sender, " - Bug Reports:  https://github.com/wickidcow/Slimefun-Legacy/issues");

        sender.sendMessage("");

        Slimefun.getConfigManager().saveRegisteredItems(Slimefun.getItemCfg());
        Slimefun.getConfigManager().saveRegisteredResearches(Slimefun.getResearchCfg());
        Slimefun.getConfigManager().setAutoLoadingMode(true);
    }

    private static void sendGreen(CommandSender sender, String message) {
        sender.sendMessage(Component.text(message, NamedTextColor.GREEN));
    }

    private static void reportAddonCompatibility(CommandSender sender) {
        Slimefun.getAddonCompatibilityService().refresh();
        AddonCompatibilitySummary summary =
                Slimefun.getAddonCompatibilityService().getSummary();
        sendGreen(
                sender,
                "Addon compatibility: " + summary.getCount(AddonCompatibilityStatus.COMPATIBLE)
                        + " compatible, " + summary.getCount(AddonCompatibilityStatus.WARNING) + " warning, "
                        + summary.getCount(AddonCompatibilityStatus.UNDECLARED) + " undeclared, "
                        + summary.getCount(AddonCompatibilityStatus.INCOMPATIBLE) + " incompatible, "
                        + summary.getCount(AddonCompatibilityStatus.DISABLED) + " disabled");

        for (AddonCompatibilityResult result :
                Slimefun.getAddonCompatibilityService().getResults()) {
            if (result.getStatus() == AddonCompatibilityStatus.INCOMPATIBLE) {
                Slimefun.logger()
                        .warning(
                                "Addon compatibility failure for " + result.getPluginName() + ": " + result.describe());
            }
        }
    }

    /**
     * This method counts the amount of {@link SlimefunItem SlimefunItems} registered
     * by Slimefun itself and not by any addons.
     *
     * @return The amount of {@link SlimefunItem SlimefunItems} added by Slimefun itself
     */
    private static int countNonAddonItems() {
        // @formatter:off
        return (int) Slimefun.getRegistry().getEnabledSlimefunItems().stream()
                .filter(item -> item.getAddon() instanceof Slimefun)
                .count();
        // @formatter:on
    }

    private static void loadOreGrinderRecipes(MachineRecipeTargets targets) {
        List<ItemStack[]> grinderRecipes = new ArrayList<>();

        GrindStone grinder = (GrindStone) SlimefunItems.GRIND_STONE.getItem();
        if (grinder != null) {
            ItemStack[] input = null;

            for (ItemStack[] recipe : grinder.getRecipes()) {
                if (input == null) {
                    input = recipe;
                } else {
                    if (input[0] != null && recipe[0] != null) {
                        grinderRecipes.add(new ItemStack[] {input[0], recipe[0]});
                    }

                    input = null;
                }
            }
        }

        OreCrusher crusher = (OreCrusher) SlimefunItems.ORE_CRUSHER.getItem();
        if (crusher != null) {
            ItemStack[] input = null;

            for (ItemStack[] recipe : crusher.getRecipes()) {
                if (input == null) {
                    input = recipe;
                } else {
                    if (input[0] != null && recipe[0] != null) {
                        grinderRecipes.add(new ItemStack[] {input[0], recipe[0]});
                    }

                    input = null;
                }
            }
        }

        // Favour 8 Cobblestone -> 1 Sand Recipe over 1 Cobblestone -> 1 Gravel Recipe
        Stream<ItemStack[]> stream = grinderRecipes.stream();

        if (!Slimefun.getCfg().getBoolean("options.legacy-ore-grinder")) {
            stream = stream.sorted((a, b) -> Integer.compare(b[0].getAmount(), a[0].getAmount()));
        }

        stream.forEach(recipe ->
                targets.register("ELECTRIC_ORE_GRINDER", 4, new ItemStack[] {recipe[0]}, new ItemStack[] {recipe[1]}));
    }

    private static void loadSmelteryRecipes(MachineRecipeTargets targets) {
        Smeltery smeltery = (Smeltery) SlimefunItems.SMELTERY.getItem();

        if (smeltery != null && !smeltery.isDisabled()) {
            MakeshiftSmeltery makeshiftSmeltery = ((MakeshiftSmeltery) SlimefunItems.MAKESHIFT_SMELTERY.getItem());
            ItemStack[] input = null;

            for (ItemStack[] output : smeltery.getRecipes()) {
                if (input == null) {
                    input = output;
                } else {
                    if (input[0] != null && output[0] != null) {
                        addSmelteryRecipe(targets, input, output, makeshiftSmeltery);
                    }

                    input = null;
                }
            }

            targets.sortSmelteryRecipes();
        }
    }

    private static void addSmelteryRecipe(
            MachineRecipeTargets targets, ItemStack[] input, ItemStack[] output, MakeshiftSmeltery makeshiftSmeltery) {
        List<ItemStack> ingredients = new ArrayList<>();

        // Filter out 'null' items
        for (ItemStack item : input) {
            if (item != null) {
                ingredients.add(item);
            }
        }

        // We want to redirect Dust to Ingot Recipes
        if (ingredients.size() == 1 && isDust(ingredients.get(0))) {
            makeshiftSmeltery.addRecipe(new ItemStack[] {ingredients.get(0)}, output[0]);

            targets.register(
                    "ELECTRIC_INGOT_FACTORY", 8, new ItemStack[] {ingredients.get(0)}, new ItemStack[] {output[0]});
            targets.register(
                    "ELECTRIC_INGOT_PULVERIZER", 3, new ItemStack[] {output[0]}, new ItemStack[] {ingredients.get(0)});
        } else {
            targets.register(
                    "ELECTRIC_SMELTERY", 12, ingredients.toArray(new ItemStack[0]), new ItemStack[] {output[0]});
        }
    }

    private static boolean isDust(@Nonnull ItemStack item) {
        SlimefunItem sfItem = SlimefunItem.getByItem(item);
        return sfItem != null && sfItem.getId().endsWith("_DUST");
    }

    static final class MachineRecipeTargets {
        private final Map<String, List<AContainer>> byIdentifier = new HashMap<>();

        MachineRecipeTargets(Iterable<? extends SlimefunItem> enabled) {
            for (SlimefunItem item : enabled) {
                if (item instanceof AContainer machine) {
                    // Each tier registers separately, in registry order, and applies its own processing speed.
                    byIdentifier
                            .computeIfAbsent(machine.getMachineIdentifier(), ignored -> new ArrayList<>())
                            .add(machine);
                }
            }
        }

        void register(String identifier, int seconds, ItemStack[] input, ItemStack[] output) {
            for (AContainer machine : byIdentifier.getOrDefault(identifier, List.of())) {
                machine.registerRecipe(seconds, input, output);
            }
        }

        void sortSmelteryRecipes() {
            for (AContainer machine : byIdentifier.getOrDefault("ELECTRIC_SMELTERY", List.of())) {
                machine.getMachineRecipes()
                        .sort(Comparator.comparingInt(recipe -> recipe == null ? 0 : -recipe.getInput().length));
            }
        }
    }
}
