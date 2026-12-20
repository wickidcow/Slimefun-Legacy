package io.github.thebusybiscuit.slimefun4.core.commands;

import com.xzavier0722.mc.plugin.slimefun4.storage.controller.StorageIntegrityRepairPlan;
import com.xzavier0722.mc.plugin.slimefun4.storage.controller.StorageIntegrityScanner;
import io.github.thebusybiscuit.slimefun4.api.diagnostics.LegacyItemMigrationProvider;
import io.github.thebusybiscuit.slimefun4.api.diagnostics.LegacyItemSchemaMigrator;
import io.github.thebusybiscuit.slimefun4.api.items.SlimefunItem;
import io.github.thebusybiscuit.slimefun4.api.researches.Research;
import io.github.thebusybiscuit.slimefun4.implementation.Slimefun;
import io.github.thebusybiscuit.slimefun4.implementation.items.weapons.CowHearder;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedList;
import java.util.List;
import java.util.Locale;
import java.util.stream.Collectors;
import javax.annotation.Nonnull;
import javax.annotation.Nullable;
import org.bukkit.Bukkit;
import org.bukkit.World;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.command.ConsoleCommandSender;
import org.bukkit.command.TabCompleter;
import org.bukkit.entity.Player;
import org.bukkit.generator.WorldInfo;

class SlimefunTabCompleter implements TabCompleter {

    private static final int MAX_SUGGESTIONS = 80;
    // Same-ID schema fingerprints are private short-lived command state.
    // Execution fingerprints are short-lived, single-use state; tab completion must never expose or cache them.

    private final SlimefunCommand command;

    public SlimefunTabCompleter(@Nonnull SlimefunCommand command) {
        this.command = command;
    }

    @Nullable @Override
    public List<String> onTabComplete(CommandSender sender, Command cmd, String label, String[] args) {
        if (args.length >= 3 && args[0].equalsIgnoreCase("doctor") && args[1].equalsIgnoreCase("identity")) {
            if (!sender.hasPermission("slimefun.command.doctor")) {
                return Collections.emptyList();
            }
            if (args.length == 3) {
                return createReturnList(List.of("compare", "repair", "export", "live"), args[2]);
            }
            if (sender.isOp() && args[2].equalsIgnoreCase("live")) {
                if (args.length == 4) {
                    return createReturnList(List.of("monitor", "scan", "confirm", "cancel", "scan-container"), args[3]);
                }
                if (args.length == 5 && args[3].equalsIgnoreCase("monitor")) {
                    return createReturnList(List.of("start", "status", "stop"), args[4]);
                }
            }
        }
        if (args.length > 1 && args[0].equalsIgnoreCase("admin")) {
            if (!sender.hasPermission("slimefun.command.admin") && !(sender instanceof ConsoleCommandSender)) {
                return Collections.emptyList();
            }
            if (args.length == 2) {
                return createReturnList(List.of("crafting"), args[1]);
            }
            if (!args[1].equalsIgnoreCase("crafting")) {
                return Collections.emptyList();
            }
            if (args.length == 3) {
                return createReturnList(
                        Slimefun.getRegistry().getAllSlimefunItems().stream()
                                .map(SlimefunItem::getId)
                                .sorted(String.CASE_INSENSITIVE_ORDER)
                                .toList(),
                        args[2]);
            }
            if (args.length == 4) {
                return createReturnList(List.of("disable", "enable", "status"), args[3]);
            }
            return Collections.emptyList();
        }
        if (args.length == 1) {
            List<String> names = new ArrayList<>(command.getSubCommandNames());
            if (!sender.hasPermission("slimefun.command.admin") && !(sender instanceof ConsoleCommandSender)) {
                names.remove("admin");
            }
            return createReturnList(names, args[0]);
        } else if (args.length == 2) {
            if (args[0].equalsIgnoreCase("banitem")) {
                return createReturnList(getSlimefunItems(), args[1]);
            } else if (args[0].equalsIgnoreCase("unbanitem")) {
                List<String> list = Slimefun.getRegistry().getDisabledSlimefunItems().stream()
                        .map(SlimefunItem::getId)
                        .collect(Collectors.toList());
                return createReturnList(list, args[1]);
            } else if (args[0].equalsIgnoreCase("cleardata")) {
                List<String> list = new ArrayList<>(
                        Bukkit.getWorlds().stream().map(WorldInfo::getName).toList());
                list.add("*");
                return createReturnList(list, args[1]);
            } else if (args[0].equalsIgnoreCase("tick")) {
                List<String> list =
                        new ArrayList<>(List.of("query", "show", "at", "freeze", "unfreeze", "frozen", "top", "rate"));
                list.addAll(getSlimefunItems());
                return createReturnList(list, args[1]);
            } else if (args[0].equalsIgnoreCase("owner")) {
                return createReturnList(List.of("query", "claim", "clear", "transfer"), args[1]);
            } else if (args[0].equalsIgnoreCase("chunkinfo")) {
                List<String> list = new ArrayList<>();
                list.add("top");
                list.addAll(Bukkit.getWorlds().stream().map(WorldInfo::getName).toList());
                if (sender instanceof Player player) {
                    list.add(String.valueOf(player.getLocation().getChunk().getX()));
                }
                return createReturnList(list, args[1]);
            } else if (args[0].equalsIgnoreCase("doctor")) {
                return createReturnList(
                        List.of(
                                "status",
                                "report",
                                "upgrade",
                                "core",
                                "registry",
                                "chunks",
                                "hand",
                                "identity",
                                "inventory",
                                "scan",
                                "item-models",
                                "resource-pack",
                                "update",
                                "addons",
                                "compatibility",
                                "runtime",
                                "integrations",
                                "dependencies",
                                "storage",
                                "migrate",
                                "migrations",
                                "repair",
                                "ie2",
                                "smartspawners"),
                        args[1]);
            }
            return null;
        } else if (args.length == 3) {
            if (args[0].equalsIgnoreCase("give")) {
                return createReturnList(getSlimefunItems(), args[2]);
            } else if (args[0].equalsIgnoreCase("research")) {
                List<Research> researches = Slimefun.getRegistry().getResearches();
                List<String> suggestions = new LinkedList<>();
                suggestions.add("all");
                suggestions.add("reset");
                for (Research research : researches) {
                    suggestions.add(research.getKey().toString().toLowerCase(Locale.ROOT));
                }
                return createReturnList(suggestions, args[2]);
            } else if (args[0].equalsIgnoreCase("cleardata")) {
                return createReturnList(List.of("block", "oil", "*"), args[2]);
            } else if (args[0].equalsIgnoreCase("tick")
                    && (args[1].equalsIgnoreCase("freeze") || args[1].equalsIgnoreCase("unfreeze"))) {
                List<String> list = new ArrayList<>(List.of("at"));
                list.addAll(getTickingSlimefunItems());
                return createReturnList(list, args[2]);
            } else if (args[0].equalsIgnoreCase("chunkinfo")) {
                if (args[1].equalsIgnoreCase("top")) {
                    return createReturnList(
                            Bukkit.getWorlds().stream().map(WorldInfo::getName).toList(), args[2]);
                }
                World explicitWorld = Bukkit.getWorld(args[1]);
                if (explicitWorld != null) {
                    return createReturnList(List.of(currentChunkCoordinate(sender, explicitWorld, true)), args[2]);
                } else if (sender instanceof Player player) {
                    return createReturnList(
                            List.of(String.valueOf(
                                    player.getLocation().getChunk().getZ())),
                            args[2]);
                }
                return null;
            } else if (args[0].equalsIgnoreCase("doctor") && args[1].equalsIgnoreCase("update")) {
                return createReturnList(
                        List.of("auto", "catchup", "off", "scan", "confirm", "status", "networks"), args[2]);
            } else if (args[0].equalsIgnoreCase("doctor") && args[1].equalsIgnoreCase("upgrade")) {
                return createReturnList(List.of("status", "scan", "plan", "providers"), args[2]);
            } else if (args[0].equalsIgnoreCase("doctor") && args[1].equalsIgnoreCase("storage")) {
                return createReturnList(
                        List.of("status", "scan", "plan", "verify", "repair", "recovery", "backpacks"), args[2]);
            } else if (args[0].equalsIgnoreCase("doctor") && isResourcePackDoctor(args[1])) {
                return createReturnList(
                        List.of("status", "install", "uninstall", "refresh", "sync", "resume", "live", "off"), args[2]);
            } else if (args[0].equalsIgnoreCase("doctor") && args[1].equalsIgnoreCase("item-models")) {
                return createReturnList(
                        List.of("status", "scan", "repair", "remove-resourcepack-texture-ids", "enable-pack"), args[2]);
            } else if (args[0].equalsIgnoreCase("doctor") && isDoctorMigrationRoute(args[1])) {
                return createReturnList(
                        List.of(
                                "status",
                                "list",
                                "unknown",
                                "recovery",
                                "plan",
                                "providers",
                                "scan",
                                "execute",
                                "schemas"),
                        args[2]);
            } else if (args[0].equalsIgnoreCase("doctor") && args[1].equalsIgnoreCase("ie2")) {
                return createReturnList(List.of("status", "scan", "migrate", "refresh"), args[2]);
            } else if (args[0].equalsIgnoreCase("doctor") && isSmartSpawnerDoctor(args[1])) {
                return createReturnList(List.of("status", "scan", "replace"), args[2]);
            }
            return null;
        } else if (args.length == 4
                && args[0].equalsIgnoreCase("doctor")
                && isSmartSpawnerDoctor(args[1])
                && args[2].equalsIgnoreCase("replace")) {
            return Collections.emptyList();
        } else if (args.length == 4 && args[0].equalsIgnoreCase("give")) {
            return createReturnList(Arrays.asList("1", "2", "4", "8", "16", "32", "64"), args[3]);
        } else if (args.length == 4
                && args[0].equalsIgnoreCase("doctor")
                && args[1].equalsIgnoreCase("storage")
                && args[2].equalsIgnoreCase("recovery")) {
            return createReturnList(List.of("scan", "links"), args[3]);
        } else if (args.length == 4
                && args[0].equalsIgnoreCase("doctor")
                && args[1].equalsIgnoreCase("storage")
                && (args[2].equalsIgnoreCase("backpacks") || args[2].equalsIgnoreCase("backpack"))) {
            return createReturnList(List.of("scan", "quarantine"), args[3]);
        } else if (args.length == 4
                && args[0].equalsIgnoreCase("doctor")
                && args[1].equalsIgnoreCase("update")
                && args[2].equalsIgnoreCase("auto")) {
            return createReturnList(List.of("catchup"), args[3]);
        } else if (args.length == 4
                && args[0].equalsIgnoreCase("doctor")
                && isResourcePackDoctor(args[1])
                && args[2].equalsIgnoreCase("live")) {
            // Require the operator to type the live upgrade confirmation explicitly.
            return Collections.emptyList();
        } else if (args.length == 4
                && args[0].equalsIgnoreCase("doctor")
                && args[1].equalsIgnoreCase("update")
                && args[2].equalsIgnoreCase("networks")) {
            return createReturnList(List.of("resume"), args[3]);
        } else if (args.length == 4
                && args[0].equalsIgnoreCase("doctor")
                && isResourcePackDoctor(args[1])
                && (args[2].equalsIgnoreCase("install")
                        || args[2].equalsIgnoreCase("uninstall")
                        || args[2].equalsIgnoreCase("refresh")
                        || args[2].equalsIgnoreCase("sync"))) {
            return createReturnList(List.of("scan", "confirm"), args[3]);
        } else if (args.length == 4
                && args[0].equalsIgnoreCase("doctor")
                && args[1].equalsIgnoreCase("item-models")
                && args[2].equalsIgnoreCase("enable-pack")) {
            return createReturnList(List.of("scan", "confirm"), args[3]);
        } else if (args.length == 4
                && args[0].equalsIgnoreCase("doctor")
                && args[1].equalsIgnoreCase("item-models")
                && (args[2].equalsIgnoreCase("repair")
                        || args[2].equalsIgnoreCase("remove-resourcepack-texture-ids")
                        || args[2].equalsIgnoreCase("rollback-v52"))) {
            return createReturnList(Collections.singletonList("confirm"), args[3]);
        } else if (args.length == 4
                && args[0].equalsIgnoreCase("doctor")
                && args[1].equalsIgnoreCase("storage")
                && args[2].equalsIgnoreCase("plan")) {
            return createReturnList(List.of("1"), args[3]);
        } else if (args.length == 4
                && args[0].equalsIgnoreCase("doctor")
                && args[1].equalsIgnoreCase("storage")
                && (args[2].equalsIgnoreCase("verify") || args[2].equalsIgnoreCase("repair"))) {
            StorageIntegrityRepairPlan plan = StorageIntegrityScanner.getConfirmedRepairPlan();
            return plan == null ? Collections.emptyList() : createReturnList(List.of(plan.getFingerprint()), args[3]);
        } else if (args.length == 4
                && args[0].equalsIgnoreCase("doctor")
                && isDoctorMigrationRoute(args[1])
                && args[2].equalsIgnoreCase("list")) {
            return createReturnList(List.of("1"), args[3]);
        } else if (args.length == 4
                && args[0].equalsIgnoreCase("doctor")
                && isDoctorMigrationRoute(args[1])
                && args[2].equalsIgnoreCase("schemas")) {
            return createReturnList(List.of("status", "scan", "execute", "blocks", "storage"), args[3]);
        } else if (args.length == 4
                && args[0].equalsIgnoreCase("doctor")
                && isDoctorMigrationRoute(args[1])
                && (args[2].equalsIgnoreCase("scan") || args[2].equalsIgnoreCase("execute"))) {
            return createReturnList(getLegacyMigrationProviders(), args[3]);
        } else if (args.length == 4 && args[0].equalsIgnoreCase("chunkinfo")) {
            if (args[1].equalsIgnoreCase("top")) {
                return Collections.emptyList();
            }
            World explicitWorld = Bukkit.getWorld(args[1]);
            return explicitWorld == null
                    ? null
                    : createReturnList(List.of(currentChunkCoordinate(sender, explicitWorld, false)), args[3]);
        } else if (args.length == 5
                && args[0].equalsIgnoreCase("doctor")
                && isDoctorMigrationRoute(args[1])
                && args[2].equalsIgnoreCase("schemas")
                && args[3].equalsIgnoreCase("blocks")) {
            return createReturnList(List.of("status", "scan", "execute"), args[4]);
        } else if (args.length == 5
                && args[0].equalsIgnoreCase("doctor")
                && isDoctorMigrationRoute(args[1])
                && args[2].equalsIgnoreCase("schemas")
                && args[3].equalsIgnoreCase("storage")) {
            return createReturnList(List.of("status", "scan", "execute", "ids", "backpacks"), args[4]);
        } else if (args.length == 5
                && args[0].equalsIgnoreCase("doctor")
                && isDoctorMigrationRoute(args[1])
                && args[2].equalsIgnoreCase("schemas")
                && args[3].equalsIgnoreCase("execute")) {
            return createReturnList(getSchemaMigrationProviders(), args[4]);
        } else if (args.length == 5
                && args[0].equalsIgnoreCase("doctor")
                && isDoctorMigrationRoute(args[1])
                && args[2].equalsIgnoreCase("execute")) {
            return Collections.emptyList();
        } else if (args.length == 6
                && args[0].equalsIgnoreCase("doctor")
                && isDoctorMigrationRoute(args[1])
                && args[2].equalsIgnoreCase("schemas")
                && args[3].equalsIgnoreCase("storage")
                && (args[4].equalsIgnoreCase("ids") || args[4].equalsIgnoreCase("backpacks"))) {
            return createReturnList(List.of("status", "scan", "execute"), args[5]);
        } else if (args.length == 6
                && args[0].equalsIgnoreCase("doctor")
                && isDoctorMigrationRoute(args[1])
                && args[2].equalsIgnoreCase("schemas")
                && (args[3].equalsIgnoreCase("blocks") || args[3].equalsIgnoreCase("storage"))
                && args[4].equalsIgnoreCase("execute")) {
            return Collections.emptyList();
        } else if (args.length == 6
                && args[0].equalsIgnoreCase("doctor")
                && isDoctorMigrationRoute(args[1])
                && args[2].equalsIgnoreCase("schemas")
                && args[3].equalsIgnoreCase("execute")) {
            return Collections.emptyList();
        } else if (args.length == 7
                && args[0].equalsIgnoreCase("doctor")
                && isDoctorMigrationRoute(args[1])
                && args[2].equalsIgnoreCase("schemas")
                && args[3].equalsIgnoreCase("storage")
                && (args[4].equalsIgnoreCase("ids") || args[4].equalsIgnoreCase("backpacks"))
                && args[5].equalsIgnoreCase("execute")) {
            return Collections.emptyList();
        }
        return null;
    }

    private static boolean isSmartSpawnerDoctor(@Nonnull String route) {
        return route.equalsIgnoreCase("smartspawners") || route.equalsIgnoreCase("smartspawner");
    }

    static boolean isDoctorMigrationRoute(@Nonnull String action) {
        return action.equalsIgnoreCase("migrate")
                || action.equalsIgnoreCase("migration")
                || action.equalsIgnoreCase("migrations");
    }

    private String currentChunkCoordinate(CommandSender sender, World world, boolean xAxis) {
        if (sender instanceof Player player && player.getWorld().equals(world)) {
            return String.valueOf(
                    xAxis
                            ? player.getLocation().getChunk().getX()
                            : player.getLocation().getChunk().getZ());
        }
        return "0";
    }

    @Nonnull
    private List<String> createReturnList(@Nonnull List<String> list, @Nonnull String string) {
        if (string.isEmpty()) {
            if (list.size() >= MAX_SUGGESTIONS) {
                return list.subList(0, MAX_SUGGESTIONS);
            }
            return list;
        }

        String input = string.toLowerCase(Locale.ROOT);
        List<String> returnList = new LinkedList<>();
        for (String item : list) {
            if (item.toLowerCase(Locale.ROOT).contains(input)) {
                returnList.add(item);
                if (returnList.size() >= MAX_SUGGESTIONS) {
                    break;
                }
            } else if (item.equalsIgnoreCase(input)) {
                return Collections.emptyList();
            }
        }
        return returnList;
    }

    @Nonnull
    private List<String> getSlimefunItems() {
        List<SlimefunItem> list = Slimefun.getRegistry().getEnabledSlimefunItems();
        List<String> names = new ArrayList<>(list.size());
        for (SlimefunItem item : list) {
            if (!CowHearder.ID.equals(item.getId())) {
                names.add(item.getId());
            }
        }
        return names;
    }

    @Nonnull
    private List<String> getTickingSlimefunItems() {
        List<String> list = new ArrayList<>();
        for (SlimefunItem item : Slimefun.getRegistry().getEnabledSlimefunItems()) {
            if (item.getBlockTicker() != null) {
                list.add(item.getId());
            }
        }
        return list;
    }

    @Nonnull
    private List<String> getLegacyMigrationProviders() {
        return Bukkit.getServicesManager().getRegistrations(LegacyItemMigrationProvider.class).stream()
                .filter(registration -> registration.getPlugin() != null
                        && registration.getPlugin().isEnabled())
                .map(registration -> registration.getPlugin().getName())
                .distinct()
                .sorted(String.CASE_INSENSITIVE_ORDER)
                .toList();
    }

    @Nonnull
    private List<String> getSchemaMigrationProviders() {
        return Bukkit.getServicesManager().getRegistrations(LegacyItemSchemaMigrator.class).stream()
                .filter(registration -> registration.getPlugin() != null
                        && registration.getPlugin().isEnabled())
                .map(registration -> registration.getPlugin().getName())
                .distinct()
                .sorted(String.CASE_INSENSITIVE_ORDER)
                .toList();
    }

    private boolean isResourcePackDoctor(String route) {
        return route.equalsIgnoreCase("resource-pack")
                || route.equalsIgnoreCase("resourcepack")
                || route.equalsIgnoreCase("rp");
    }
}
