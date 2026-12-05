package audit;

import java.util.logging.Level;
import org.bukkit.Bukkit;
import org.bukkit.Chunk;
import org.bukkit.World;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.plugin.java.JavaPlugin;

/**
 * Disposable Paper-only control for POI issue #695.
 *
 * Repeats the original native helper's ONE synchronous World#getChunkAt,
 * ONE plugin chunk ticket and ONE disable-time ticket removal, but without
 * loading or linking Slimefun, Networks, FluffyMachines or any other plugin.
 * No schedules, world editing, extra loads or shutdown delays are introduced.
 */
public final class MinimalTicketProbe extends JavaPlugin {
    private static final int CHUNK = 256;
    private static final long ORIGINAL_SEED = -5989838413632257055L;

    private Chunk heldChunk;
    private boolean requested;

    @Override
    public void onEnable() {
        getLogger().info("POI695_MINIMAL_READY");
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (args.length != 1 || !"run".equals(args[0]) || requested) {
            sender.sendMessage("Usage: /poi695ticket run (once only)");
            return true;
        }
        requested = true;
        try {
            World world = Bukkit.getWorlds().getFirst();
            if (!"poi695-world".equals(world.getName()) || world.getSeed() != ORIGINAL_SEED) {
                throw new IllegalStateException("Unpinned disposable world or seed");
            }
            getLogger().info("POI695_MINIMAL_REQUEST_BEGIN chunk=256,256 world="
                    + world.getUID() + " seed=" + world.getSeed());
            heldChunk = world.getChunkAt(CHUNK, CHUNK);
            getLogger().info("POI695_MINIMAL_REQUEST_COMPLETE chunk="
                    + heldChunk.getX() + "," + heldChunk.getZ());
            heldChunk.addPluginChunkTicket(this);
            getLogger().info("POI695_MINIMAL_TICKET_ADDED chunk=256,256");
            getLogger().info("POI695_MINIMAL_COMMAND_PASS");
        } catch (Throwable error) {
            getLogger().log(Level.SEVERE, "POI695_MINIMAL_COMMAND_FAIL", error);
        }
        return true;
    }

    @Override
    public void onDisable() {
        if (heldChunk != null) {
            boolean removed = heldChunk.removePluginChunkTicket(this);
            getLogger().info("POI695_MINIMAL_TICKET_REMOVED=" + removed);
        }
    }
}
