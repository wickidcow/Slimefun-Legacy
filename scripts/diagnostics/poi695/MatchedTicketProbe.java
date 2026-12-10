package audit;

import java.util.logging.Level;
import org.bukkit.Bukkit;
import org.bukkit.Chunk;
import org.bukkit.World;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.plugin.java.JavaPlugin;

/** Disposable Paper 26.3/273 diagnostic for #695. All modes use the same compiled class. */
public final class MatchedTicketProbe extends JavaPlugin {
    private static final long SEED = -5989838413632257055L;
    private boolean attempted;
    private Chunk ticket;
    private boolean released;
    private String mode;

    private void mark(String message) {
        getLogger().info("POI695_PAIR " + message);
    }

    @Override
    public void onEnable() {
        mark("READY");
    }

    private Chunk lookup(World world) {
        Chunk chunk = world.getChunkAt(256, 256);
        if (chunk.getX() != 256 || chunk.getZ() != 256 || !world.getUID().equals(chunk.getWorld().getUID())) {
            throw new IllegalStateException("Wrong FULL lookup result");
        }
        return chunk;
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        try {
            if (attempted || !Bukkit.isPrimaryThread() || args.length != 1
                    || !("lookup".equals(args[0]) || "release".equals(args[0]) || "ticket".equals(args[0]))) {
                throw new IllegalStateException("Expected one owner-thread diagnostic command");
            }
            attempted = true;
            mode = args[0];
            World world = Bukkit.getWorlds().getFirst();
            if (!"poi695-world".equals(world.getName()) || world.getSeed() != SEED) {
                throw new IllegalStateException("Unexpected world or seed");
            }
            mark("BEGIN " + mode + " world=" + world.getUID() + " seed=" + world.getSeed());
            Chunk first = lookup(world);
            mark("FIRST 256,256");
            if (!"lookup".equals(mode)) {
                // At f9a98983 CraftWorld makes its own second FULL lookup after a successful addition.
                boolean added = first.addPluginChunkTicket(this);
                if (added) {
                    ticket = first;
                }
                mark("ADD " + added);
                if (!added) {
                    throw new IllegalStateException("Plugin ticket was refused");
                }
                if ("release".equals(mode)) {
                    released = first.removePluginChunkTicket(this);
                    mark("RELEASE " + released);
                    if (!released) {
                        throw new IllegalStateException("Plugin ticket was not released");
                    }
                    ticket = null;
                }
            } else {
                lookup(world);
                mark("SECOND 256,256");
            }
            mark("PASS " + mode);
        } catch (Throwable failure) {
            getLogger().log(Level.SEVERE, "POI695_PAIR COMMAND_FAILED", failure);
        }
        return true;
    }

    @Override
    public void onDisable() {
        if (!Bukkit.isPrimaryThread()) {
            mark("OFF_THREAD");
        }
        if (ticket != null) {
            mark("REMOVE " + ticket.removePluginChunkTicket(this));
        } else if (released) {
            mark("DISABLED_RELEASED");
        } else if ("lookup".equals(mode)) {
            mark("NO_PLUGIN_TICKET");
        } else {
            mark("MISSING_TICKET");
        }
    }
}
