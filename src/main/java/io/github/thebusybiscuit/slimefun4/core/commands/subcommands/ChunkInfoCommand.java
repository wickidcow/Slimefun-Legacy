package io.github.thebusybiscuit.slimefun4.core.commands.subcommands;

import com.xzavier0722.mc.plugin.slimefun4.storage.controller.SlimefunBlockData;
import com.xzavier0722.mc.plugin.slimefun4.storage.controller.SlimefunChunkData;
import io.github.thebusybiscuit.slimefun4.api.SlimefunAddon;
import io.github.thebusybiscuit.slimefun4.api.items.SlimefunItem;
import io.github.thebusybiscuit.slimefun4.core.commands.SlimefunCommand;
import io.github.thebusybiscuit.slimefun4.core.commands.SubCommand;
import io.github.thebusybiscuit.slimefun4.core.limiting.ChunkMachineLimitPolicy;
import io.github.thebusybiscuit.slimefun4.core.ticker.ChunkTickerBudgetPolicy;
import io.github.thebusybiscuit.slimefun4.core.ticker.TickLocation;
import io.github.thebusybiscuit.slimefun4.implementation.Slimefun;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import javax.annotation.Nonnull;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer;
import org.bukkit.Bukkit;
import org.bukkit.Chunk;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;

/**
 * Native replacement for the old SfChunkInfo addon.
 *
 * <p>The command uses Slimefun's chunk-indexed storage cache and ticker registry. It never scans every physical block
 * position in a chunk and it never force-loads an unloaded Minecraft chunk just to produce a report.
 */
final class ChunkInfoCommand extends SubCommand {

    private static final int TOP_LIMIT = 10;

    ChunkInfoCommand(@Nonnull Slimefun plugin, @Nonnull SlimefunCommand cmd) {
        super(plugin, cmd, "chunkinfo", false);
    }

    @Override
    public void onExecute(@Nonnull CommandSender sender, @Nonnull String[] args) {
        if (!sender.hasPermission("slimefun.command.chunkinfo")) {
            Slimefun.getLocalization().sendMessage(sender, "messages.no-permission", true);
            return;
        }

        if (args.length > 1 && args[1].equalsIgnoreCase("top")) {
            showTopTickerChunks(sender, args);
            return;
        }

        ChunkTarget target = resolveTarget(sender, args);
        if (target == null) {
            sendUsage(sender);
            return;
        }

        Location anchor = new Location(
                target.world(), (target.chunkX() << 4) + 8, target.world().getMinHeight(), (target.chunkZ() << 4) + 8);

        var task = Slimefun.getSchedulerService().runAt(anchor, () -> inspectChunk(sender, target));
        if (task.isCancelled()) {
            send(sender, "&cUnable to schedule chunk diagnostics for that region.");
        }
    }

    @Override
    public @Nonnull String getDescription(@Nonnull CommandSender sender) {
        return "Shows Slimefun chunk diagnostics and registered ticker hotspots";
    }

    private void showTopTickerChunks(CommandSender sender, String[] args) {
        if (args.length > 3) {
            sendUsage(sender);
            return;
        }

        World worldFilter = null;
        if (args.length == 3) {
            worldFilter = Bukkit.getWorld(args[2]);
            if (worldFilter == null) {
                send(sender, "&cUnknown world: &e" + args[2]);
                return;
            }
        }

        Map<ChunkKey, Integer> counts = new HashMap<>();
        int totalRegistrations = 0;

        // This is an on-demand snapshot over the concurrent ticker registry. It does not touch block state, inspect
        // inventories or force-load chunks, so it remains safe as an operator diagnostic on Paper and Folia.
        for (Set<TickLocation> registered :
                Slimefun.getTickerTask().getTickLocations().values()) {
            if (registered.isEmpty()) {
                continue;
            }

            for (TickLocation tickLocation : new HashSet<>(registered)) {
                Location location = tickLocation.getLocation();
                World world = location.getWorld();
                if (world == null || (worldFilter != null && !worldFilter.equals(world))) {
                    continue;
                }

                ChunkKey key = new ChunkKey(world.getName(), location.getBlockX() >> 4, location.getBlockZ() >> 4);
                counts.merge(key, 1, Integer::sum);
                totalRegistrations++;
            }
        }

        List<Map.Entry<ChunkKey, Integer>> ranked = new ArrayList<>(counts.entrySet());
        ranked.sort((left, right) -> {
            int count = Integer.compare(right.getValue(), left.getValue());
            if (count != 0) {
                return count;
            }

            int world =
                    left.getKey().worldName().compareToIgnoreCase(right.getKey().worldName());
            if (world != 0) {
                return world;
            }

            int x = Integer.compare(left.getKey().chunkX(), right.getKey().chunkX());
            return x != 0
                    ? x
                    : Integer.compare(left.getKey().chunkZ(), right.getKey().chunkZ());
        });

        List<String> lines = new ArrayList<>();
        lines.add("&6&m----------------------------------------");
        lines.add("&6&lSlimefun Ticker Hotspots");
        lines.add("&7Scope: &f" + (worldFilter == null ? "all worlds" : worldFilter.getName()));
        lines.add("&7Registered ticker locations: &f" + totalRegistrations);
        boolean quotaEnabled = Slimefun.getCfg().getBoolean("machine-limiter.enabled");
        int quota = ChunkMachineLimitPolicy.effectiveLimit(
                Slimefun.getCfg().getInt("machine-limiter.max-ticking-machines-per-chunk"));
        lines.add(
                quotaEnabled
                        ? "&7New ticking machine quota per chunk: &f" + quota + " &a(enabled)"
                        : "&7New ticking machine quota per chunk: &8disabled");
        boolean tickerBudgetEnabled = Slimefun.getCfg().getBoolean("stability.chunk-ticker-budget.enabled");
        int tickerBudget = ChunkTickerBudgetPolicy.effectiveLimit(
                Slimefun.getCfg().getInt("stability.chunk-ticker-budget.max-tickers-per-chunk-per-cycle"));
        lines.add(
                tickerBudgetEnabled
                        ? "&7Existing chunk ticker budget per Slimefun cycle: &f" + tickerBudget + " &a(enabled)"
                        : "&7Existing chunk ticker budget: &8disabled");
        lines.add("&7Chunks with ticker registrations: &f" + counts.size());

        if (ranked.isEmpty()) {
            lines.add("&7No ticker registrations matched this scope.");
        } else {
            int shown = Math.min(TOP_LIMIT, ranked.size());
            for (int i = 0; i < shown; i++) {
                Map.Entry<ChunkKey, Integer> entry = ranked.get(i);
                ChunkKey key = entry.getKey();
                lines.add("&e" + (i + 1) + ". &f" + key.worldName() + " &7" + key.chunkX() + ", " + key.chunkZ()
                        + " &8— &f" + entry.getValue() + " &7ticker(s)");
            }
            if (ranked.size() > shown) {
                lines.add("&8... and " + (ranked.size() - shown) + " more registered chunks");
            }
        }

        lines.add("&8Registration count is not timing cost and includes unloaded registrations.");
        lines.add("&8Use /sf tick top for live timing data, then /sf chunkinfo <world> <x> <z> for detail.");
        lines.add("&6&m----------------------------------------");
        deliver(sender, lines);
    }

    private void inspectChunk(CommandSender sender, ChunkTarget target) {
        World world = target.world();
        int chunkX = target.chunkX();
        int chunkZ = target.chunkZ();

        if (!world.isChunkLoaded(chunkX, chunkZ)) {
            deliver(
                    sender,
                    List.of(
                            "&6Slimefun Chunk Info",
                            "&7World: &f" + world.getName() + " &7Chunk: &f" + chunkX + ", " + chunkZ,
                            "&eThat chunk is not loaded. Slimefun Legacy will not force-load it for diagnostics."));
            return;
        }

        Chunk chunk = world.getChunkAt(chunkX, chunkZ);
        Set<TickLocation> tickingLocations =
                new HashSet<>(Slimefun.getTickerTask().getTickLocations(chunk));
        // Capture only immutable settings before asynchronous chunk-data loading.
        boolean quotaEnabled = Slimefun.getCfg().getBoolean("machine-limiter.enabled");
        int quota = ChunkMachineLimitPolicy.effectiveLimit(
                Slimefun.getCfg().getInt("machine-limiter.max-ticking-machines-per-chunk"));
        boolean tickerBudgetEnabled = Slimefun.getCfg().getBoolean("stability.chunk-ticker-budget.enabled");
        int tickerBudget = ChunkTickerBudgetPolicy.effectiveLimit(
                Slimefun.getCfg().getInt("stability.chunk-ticker-budget.max-tickers-per-chunk-per-cycle"));
        List<TickerSnapshot> tickerSnapshot = new ArrayList<>(tickingLocations.size());

        // Resolve ticker IDs while we still own the target region. The asynchronous storage completion below only
        // consumes immutable strings/booleans and never reaches back into Bukkit world state.
        for (TickLocation location : tickingLocations) {
            String id = resolveTickerId(location);
            SlimefunItem item = id.isEmpty() ? null : SlimefunItem.getById(id);
            boolean knownTicker = item != null && item.getBlockTicker() != null;
            boolean synchronizedTicker = knownTicker && item.getBlockTicker().isSynchronized();
            tickerSnapshot.add(new TickerSnapshot(location.isUniversal(), knownTicker, synchronizedTicker));
        }

        Slimefun.getDatabaseManager()
                .getBlockDataController()
                .getChunkDataAsync(chunk)
                .whenComplete((chunkData, error) -> {
                    if (error != null || chunkData == null) {
                        deliver(
                                sender,
                                List.of(
                                        "&6Slimefun Chunk Info",
                                        "&cUnable to read Slimefun data for " + world.getName() + " " + chunkX + ", "
                                                + chunkZ
                                                + (error == null || error.getMessage() == null
                                                        ? "."
                                                        : ": " + error.getMessage())));
                        return;
                    }

                    deliver(
                            sender,
                            buildReport(
                                    world.getName(),
                                    chunkX,
                                    chunkZ,
                                    chunkData,
                                    tickerSnapshot,
                                    quotaEnabled,
                                    quota,
                                    tickerBudgetEnabled,
                                    tickerBudget));
                });
    }

    private List<String> buildReport(
            String worldName,
            int chunkX,
            int chunkZ,
            SlimefunChunkData chunkData,
            List<TickerSnapshot> tickerLocations,
            boolean quotaEnabled,
            int quota,
            boolean tickerBudgetEnabled,
            int tickerBudget) {
        Map<String, Integer> items = new HashMap<>();
        Map<String, Integer> addons = new HashMap<>();
        int pendingRemoval = 0;
        int unresolvedItems = 0;

        for (SlimefunBlockData data : chunkData.getAllBlockData()) {
            if (data.isPendingRemove()) {
                pendingRemoval++;
            }

            String id = data.getSfId();
            items.merge(id, 1, Integer::sum);

            SlimefunItem item = SlimefunItem.getById(id);
            if (item == null) {
                unresolvedItems++;
                addons.merge("Missing/unknown addon", 1, Integer::sum);
                continue;
            }

            SlimefunAddon addon = item.getAddon();
            addons.merge(addon == null ? "Slimefun" : addon.getName(), 1, Integer::sum);
        }

        int universalTickers =
                (int) tickerLocations.stream().filter(TickerSnapshot::universal).count();
        int unresolvedTickers = (int) tickerLocations.stream()
                .filter(snapshot -> !snapshot.knownTicker())
                .count();
        int synchronizedTickers = (int) tickerLocations.stream()
                .filter(TickerSnapshot::knownTicker)
                .filter(TickerSnapshot::synchronizedTicker)
                .count();
        int asynchronousTickers = (int) tickerLocations.stream()
                .filter(TickerSnapshot::knownTicker)
                .filter(snapshot -> !snapshot.synchronizedTicker())
                .count();

        List<String> lines = new ArrayList<>();
        lines.add("&6&m----------------------------------------");
        lines.add("&6&lSlimefun Chunk Info");
        lines.add("&7World: &f" + worldName + " &7Chunk: &f" + chunkX + ", " + chunkZ);
        lines.add("&7Stored Slimefun blocks: &f"
                + items.values().stream().mapToInt(Integer::intValue).sum());
        lines.add("&7Unique item types: &f" + items.size());
        lines.add("&7Registered ticking locations: &f" + tickerLocations.size() + " &8(&f" + synchronizedTickers
                + " sync&8, &f" + asynchronousTickers + " async&8)");
        if (quotaEnabled) {
            lines.add("&7Chunk machine placement quota: &f" + tickerLocations.size() + "/" + quota
                    + (tickerLocations.size() >= quota ? " &c(at or above limit)" : " &a(available)"));
        } else {
            lines.add("&7Chunk machine placement quota: &8disabled &7(config.yml)");
        }

        if (tickerBudgetEnabled) {
            int selected = Math.min(tickerLocations.size(), tickerBudget);
            int cycles = ChunkTickerBudgetPolicy.cyclesToVisitAll(tickerLocations.size(), tickerBudget);
            lines.add("&7Ticker callback budget: &f" + selected + " &7of &f" + tickerLocations.size()
                    + " &7per Slimefun cycle");
            lines.add("&7Full rotation estimate: &f" + cycles + " &7Slimefun cycle(s)");
        } else {
            lines.add("&7Ticker callback budget: &8disabled &7(config.yml)");
        }

        if (universalTickers > 0) {
            lines.add("&7Universal ticker registrations: &f" + universalTickers
                    + " &8(separate from normal chunk block storage)");
        }
        if (unresolvedTickers > 0) {
            lines.add("&eTicker registrations with unresolved data: &f" + unresolvedTickers);
        }
        if (pendingRemoval > 0) {
            lines.add("&ePending removal records: &f" + pendingRemoval);
        }
        if (unresolvedItems > 0) {
            lines.add("&cStored IDs with no registered item: &f" + unresolvedItems);
        }

        appendRanking(lines, "&bTop block types", items, TOP_LIMIT);
        appendRanking(lines, "&dAddon breakdown", addons, TOP_LIMIT);
        lines.add("&8Tip: /sf tick top collects live machine timing data.");
        lines.add("&6&m----------------------------------------");
        return lines;
    }

    private String resolveTickerId(TickLocation tickLocation) {
        if (tickLocation.isUniversal()) {
            var data = Slimefun.getDatabaseManager()
                    .getBlockDataController()
                    .getUniversalBlockDataFromCache(tickLocation.getUuid());
            return data == null ? "" : data.getSfId();
        }

        var data = Slimefun.getDatabaseManager()
                .getBlockDataController()
                .getBlockDataFromCache(tickLocation.getLocation());
        return data == null ? "" : data.getSfId();
    }

    private void appendRanking(List<String> lines, String title, Map<String, Integer> counts, int limit) {
        if (counts.isEmpty()) {
            return;
        }

        List<Map.Entry<String, Integer>> entries = new ArrayList<>(counts.entrySet());
        entries.sort((left, right) -> {
            int count = Integer.compare(right.getValue(), left.getValue());
            return count != 0 ? count : left.getKey().compareToIgnoreCase(right.getKey());
        });

        lines.add(title + ":");
        int shown = Math.min(limit, entries.size());
        for (int i = 0; i < shown; i++) {
            Map.Entry<String, Integer> entry = entries.get(i);
            lines.add("&8 - &f" + entry.getKey() + " &7x" + entry.getValue());
        }

        if (entries.size() > shown) {
            lines.add("&8 - ... and " + (entries.size() - shown) + " more");
        }
    }

    private ChunkTarget resolveTarget(CommandSender sender, String[] args) {
        if (args.length == 1) {
            if (sender instanceof Player player) {
                Chunk chunk = player.getLocation().getChunk();
                return new ChunkTarget(player.getWorld(), chunk.getX(), chunk.getZ());
            }
            return null;
        }

        if (args.length == 3 && sender instanceof Player player) {
            Integer x = parseInt(args[1]);
            Integer z = parseInt(args[2]);
            return x == null || z == null ? null : new ChunkTarget(player.getWorld(), x, z);
        }

        if (args.length == 4) {
            World world = Bukkit.getWorld(args[1]);
            Integer x = parseInt(args[2]);
            Integer z = parseInt(args[3]);
            return world == null || x == null || z == null ? null : new ChunkTarget(world, x, z);
        }

        return null;
    }

    private Integer parseInt(String value) {
        try {
            return Integer.valueOf(value);
        } catch (NumberFormatException ignored) {
            return null;
        }
    }

    private void sendUsage(CommandSender sender) {
        send(sender, "&eUsage: /sf chunkinfo [top [world] | <chunkX> <chunkZ> | <world> <chunkX> <chunkZ>]");
    }

    private void deliver(CommandSender sender, List<String> lines) {
        Runnable delivery = () -> lines.forEach(line -> sender.sendMessage(color(line)));
        if (sender instanceof Player player) {
            Slimefun.getSchedulerService().runFor(player, delivery, () -> {});
        } else {
            Slimefun.getSchedulerService().run(delivery);
        }
    }

    private void send(CommandSender sender, String message) {
        sender.sendMessage(color(message));
    }

    private Component color(String message) {
        return LegacyComponentSerializer.legacyAmpersand().deserialize(message);
    }

    private record ChunkTarget(World world, int chunkX, int chunkZ) {}

    private record ChunkKey(String worldName, int chunkX, int chunkZ) {}

    private record TickerSnapshot(boolean universal, boolean knownTicker, boolean synchronizedTicker) {}
}
