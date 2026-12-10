package io.github.thebusybiscuit.slimefun4.implementation.items.curios;

import io.github.thebusybiscuit.slimefun4.api.items.ItemGroup;
import io.github.thebusybiscuit.slimefun4.api.items.SlimefunItemStack;
import io.github.thebusybiscuit.slimefun4.api.recipes.RecipeType;
import io.github.thebusybiscuit.slimefun4.core.handlers.ItemUseHandler;
import io.github.thebusybiscuit.slimefun4.implementation.Slimefun;
import io.github.thebusybiscuit.slimefun4.implementation.items.SimpleSlimefunItem;
import java.lang.ref.WeakReference;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.logging.Level;
import javax.annotation.Nonnull;
import javax.annotation.Nullable;
import javax.annotation.ParametersAreNonnullByDefault;
import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer;
import org.bukkit.Bukkit;
import org.bukkit.Chunk;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.Sound;
import org.bukkit.World;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.server.PluginDisableEvent;
import org.bukkit.event.world.WorldUnloadEvent;
import org.bukkit.inventory.ItemStack;

/** A tightly bounded, fuelled one-chunk expedition ticket with automatic expiry. */
public final class ChunkStabilizer extends SimpleSlimefunItem<ItemUseHandler> {

    static final int MAX_ACTIVE_STABILIZERS = 16;
    static final long DURATION_TICKS = 5L * 60L * 20L;
    static final long DURATION_MILLIS = 5L * 60L * 1_000L;
    private static final Map<UUID, Stabilization> ACTIVE = new ConcurrentHashMap<>();

    @ParametersAreNonnullByDefault
    public ChunkStabilizer(ItemGroup itemGroup, SlimefunItemStack item, RecipeType recipeType, ItemStack[] recipe) {
        super(itemGroup, item, recipeType, recipe);
    }

    @Override
    public void postRegister() {
        if (!isDisabled()) {
            Bukkit.getPluginManager().registerEvents(new Lifecycle(), Slimefun.instance());
        }
    }

    // Retire only local reservations. Server cleanup owns native tickets here,
    // especially on Folia where this listener does not own the affected regions.
    static final class Lifecycle implements Listener {
        @EventHandler
        public void onDisable(PluginDisableEvent event) {
            ACTIVE.values().removeIf(active -> active.ticket().plugin == event.getPlugin());
        }

        @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
        public void onUnload(WorldUnloadEvent event) {
            ACTIVE.values().removeIf(active -> active.ticket().world == event.getWorld());
        }
    }

    @Override
    public @Nonnull ItemUseHandler getItemHandler() {
        return event -> {
            event.cancel();
            Player player = event.getPlayer();
            if (player.isSneaking()) {
                release(player);
            } else {
                activate(player);
            }
        };
    }

    private void activate(Player player) {
        UUID playerId = player.getUniqueId();
        Chunk chunk = player.getChunk();
        CuriosChunkTicket ticket =
                new CuriosChunkTicket(Slimefun.instance(), chunk.getWorld(), chunk.getX(), chunk.getZ());
        Stabilization stabilization = new Stabilization(ticket, System.currentTimeMillis() + DURATION_MILLIS);

        synchronized (ACTIVE) {
            Stabilization existing = ACTIVE.get(playerId);
            if (existing != null) {
                long remaining = Math.max(1L, (existing.expiresAt() - System.currentTimeMillis() + 999L) / 1_000L);
                message(
                        player,
                        "&e" + "You already have a stabilized chunk for another " + remaining
                                + " seconds. Sneak-right-click to release it first.");
                return;
            }
            if (ACTIVE.size() >= MAX_ACTIVE_STABILIZERS) {
                message(
                        player,
                        "&c" + "The global Chunk Stabilizer limit of " + MAX_ACTIVE_STABILIZERS
                                + " is currently reached.");
                return;
            }
            if (ACTIVE.values().stream().anyMatch(stabilization::sameChunk)) {
                message(player, "&e" + "That chunk is already stabilized by another expedition.");
                return;
            }
            ACTIVE.put(playerId, stabilization);
        }

        Map<Integer, ItemStack> missing = player.getInventory().removeItem(new ItemStack(Material.REDSTONE_BLOCK, 1));
        if (!missing.isEmpty()) {
            ACTIVE.remove(playerId, stabilization);
            message(player, "&c" + "Chunk Stabilizer activation requires 1 Redstone Block as field fuel.");
            return;
        }

        boolean added = false;
        try {
            BeaconPlusManager manager = BeaconPlusManager.getInstance();
            if (Slimefun.getSchedulerService().isFolia()
                    || manager == null
                    || !manager.hasClaim(ticket.plugin, ticket.world, ticket.x, ticket.z)) {
                added = ticket.addPluginChunkTicket();
            }
        } catch (RuntimeException failure) {
            ticket.plugin.getLogger().log(Level.WARNING, "Could not acquire Chunk Stabilizer ticket", failure);
        }
        if (!added) {
            ACTIVE.remove(playerId, stabilization);
            refundFuel(player);
            message(player, "&c" + "The server refused the chunk ticket. No stabilization was started.");
            return;
        }

        Location center = chunkCenter(ticket.world, ticket.x, ticket.z);
        boolean scheduled = false;
        try {
            // ACTIVE owns the reservation. Do not keep a detached world alive
            // for the rest of the timer after manual release or unload.
            var expected = new WeakReference<>(stabilization);
            scheduled = !Slimefun.getSchedulerService()
                    .runAtLater(center, () -> expire(playerId, expected.get()), DURATION_TICKS)
                    .isCancelled();
        } catch (RuntimeException failure) {
            ticket.plugin.getLogger().log(Level.WARNING, "Could not schedule Chunk Stabilizer expiry", failure);
        }
        if (!scheduled) {
            removeTicket(playerId, stabilization);
            refundFuel(player);
            message(player, "&c" + "The server could not schedule stabilization. Your fuel was returned.");
            return;
        }
        player.playSound(player.getLocation(), Sound.BLOCK_BEACON_ACTIVATE, 0.6F, 1.4F);
        message(
                player,
                "&b" + "Chunk Stabilizer active for 5 minutes on chunk " + chunk.getX() + ", " + chunk.getZ() + "&7"
                        + ". Only this chunk is ticketed by your Stabilizer.");
    }

    private void release(Player player) {
        UUID playerId = player.getUniqueId();
        Stabilization stabilization = ACTIVE.get(playerId);
        if (stabilization == null) {
            message(player, "&7" + "You do not currently have a stabilized chunk.");
            return;
        }

        CuriosChunkTicket ticket = stabilization.ticket();
        if (Bukkit.getWorld(ticket.world.getUID()) != ticket.world) {
            ACTIVE.remove(playerId, stabilization);
            return;
        }
        Location center = chunkCenter(ticket.world, ticket.x, ticket.z);
        boolean scheduled = false;
        try {
            scheduled = !Slimefun.getSchedulerService()
                    .runAt(center, () -> removeTicket(playerId, stabilization))
                    .isCancelled();
        } catch (RuntimeException failure) {
            ticket.plugin.getLogger().log(Level.WARNING, "Could not schedule Chunk Stabilizer release", failure);
        }
        if (!scheduled) {
            message(player, "&c" + "The server could not schedule the chunk release. Please try again.");
            return;
        }
        player.playSound(player.getLocation(), Sound.BLOCK_BEACON_DEACTIVATE, 0.6F, 1.2F);
        message(player, "&e" + "Your stabilized chunk release has been requested.");
    }

    private static void expire(UUID playerId, @Nullable Stabilization expected) {
        if (expected == null || !removeTicket(playerId, expected)) {
            return;
        }
        Player player = Bukkit.getPlayer(playerId);
        if (player != null) {
            Slimefun.getSchedulerService()
                    .runFor(
                            player,
                            () -> message(player, "&e" + "Your Chunk Stabilizer's five-minute field has expired."),
                            () -> {});
        }
    }

    // Keep the exact reservation visible until the chunk-owner callback runs.
    // A beacon can legitimately acquire that chunk while a release is queued.
    static @Nullable CuriosChunkTicket findTicket(Slimefun plugin, World world, int x, int z) {
        for (Stabilization stabilization : ACTIVE.values()) {
            CuriosChunkTicket ticket = stabilization.ticket();
            if (ticket.matches(plugin, world, x, z)) {
                return ticket;
            }
        }
        return null;
    }

    private static boolean removeTicket(UUID playerId, Stabilization expected) {
        if (ACTIVE.get(playerId) != expected) {
            return false;
        }
        CuriosChunkTicket ticket = expected.ticket();
        if (Slimefun.instance() == ticket.plugin && Bukkit.getWorld(ticket.world.getUID()) == ticket.world) {
            try {
                ticket.removePluginChunkTicket();
            } catch (RuntimeException failure) {
                ticket.plugin.getLogger().log(Level.WARNING, "Could not release Chunk Stabilizer ticket", failure);
                return false;
            }
        }
        return ACTIVE.remove(playerId, expected);
    }

    private static void refundFuel(Player player) {
        Map<Integer, ItemStack> remainder = player.getInventory().addItem(new ItemStack(Material.REDSTONE_BLOCK, 1));
        for (ItemStack stack : remainder.values()) {
            player.getWorld().dropItemNaturally(player.getLocation(), stack);
        }
    }

    private static Location chunkCenter(World world, int chunkX, int chunkZ) {
        return new Location(world, (chunkX << 4) + 8.0D, world.getMinHeight() + 1.0D, (chunkZ << 4) + 8.0D);
    }

    private record Stabilization(CuriosChunkTicket ticket, long expiresAt) {
        boolean sameChunk(Stabilization other) {
            return ticket.matches(other.ticket.plugin, other.ticket.world, other.ticket.x, other.ticket.z);
        }
    }

    private static void message(Player player, String value) {
        player.sendMessage(LegacyComponentSerializer.legacyAmpersand().deserialize(value));
    }
}
