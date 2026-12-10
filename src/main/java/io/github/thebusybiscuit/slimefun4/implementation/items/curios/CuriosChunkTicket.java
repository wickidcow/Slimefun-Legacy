package io.github.thebusybiscuit.slimefun4.implementation.items.curios;

import io.github.thebusybiscuit.slimefun4.implementation.Slimefun;
import org.bukkit.World;

/**
 * One native Slimefun ticket. An expedition and the beacon manager can share it;
 * the manager tracks its individual beacons separately. Mutate on the chunk owner
 * only. Beacon coverage is disabled on region-owned servers.
 */
final class CuriosChunkTicket {
    final Slimefun plugin;
    final World world;
    final int x;
    final int z;
    private int holders;
    private boolean releasing;
    private boolean removalFailed;

    CuriosChunkTicket(Slimefun plugin, World world, int x, int z) {
        this.plugin = plugin;
        this.world = world;
        this.x = x;
        this.z = z;
    }

    boolean matches(Slimefun owner, World target, int chunkX, int chunkZ) {
        return plugin == owner && world == target && x == chunkX && z == chunkZ;
    }

    boolean addPluginChunkTicket() {
        if (holders != 0 || !world.addPluginChunkTicket(x, z, plugin)) {
            return false;
        }
        holders = 1;
        return true;
    }

    boolean shareWithBeacons() {
        if (holders != 1 || releasing || removalFailed) {
            return false;
        }
        holders++;
        return true;
    }

    void removePluginChunkTicket() {
        if (holders == 2) {
            holders--;
            return;
        }
        if (holders != 1 || releasing) {
            throw new IllegalStateException("Invalid Curios chunk ticket release");
        }
        releasing = true;
        try {
            boolean removed = world.removePluginChunkTicket(x, z, plugin);
            // False means the native ticket was already absent. Retrying could
            // remove a later ticket for this plugin. An exception keeps the claim.
            holders = 0;
            if (!removed) {
                plugin.getLogger().warning("Curios chunk ticket already absent at " + x + ", " + z);
            }
        } catch (RuntimeException failure) {
            removalFailed = true;
            throw failure;
        } finally {
            releasing = false;
        }
    }
}
