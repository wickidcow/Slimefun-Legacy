package audit;

import io.github.thebusybiscuit.slimefun4.implementation.Slimefun;
import io.github.thebusybiscuit.slimefun4.implementation.items.curios.BeaconPlusChunkMode;
import io.github.thebusybiscuit.slimefun4.implementation.items.curios.BeaconPlusManager;
import io.github.thebusybiscuit.slimefun4.implementation.items.curios.BeaconPlusSupportMode;
import io.github.thebusybiscuit.slimefun4.implementation.items.curios.ChunkStabilizer;
import java.lang.reflect.Method;
import java.util.Map;
import java.util.UUID;
import java.util.logging.Level;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.plugin.java.JavaPlugin;

/** Disposable Paper-family fixture. Only player acquisition and the delayed reservation are synthetic. */
public final class SharedTicketProbe extends JavaPlugin {
    private static final UUID ID = UUID.fromString("092cf297-de0a-427f-bc0c-dbb9880ae745");
    private Slimefun plugin;
    private World world;
    private Location site;
    private BeaconPlusManager manager;
    private Map<?, ?> reservations;
    private Method release;
    private Object claim;
    private boolean complete;

    @Override
    public void onEnable() {
        Bukkit.getScheduler().runTaskLater(this, () -> step(0), 100L);
    }

    private static void check(boolean condition, String message) {
        if (!condition) throw new IllegalStateException(message);
    }

    @SuppressWarnings("unchecked")
    private void reserve() throws Exception {
        Class<?> ticketType = Class.forName(ChunkStabilizer.class.getPackageName() + ".CuriosChunkTicket",
                true, plugin.getClass().getClassLoader());
        var make = ticketType.getDeclaredConstructor(Slimefun.class, World.class, int.class, int.class);
        make.setAccessible(true);
        Object ticket = make.newInstance(plugin, world, 0, 0);
        Class<?> entry = Class.forName(ChunkStabilizer.class.getName() + "$Stabilization", true,
                plugin.getClass().getClassLoader());
        var create = entry.getDeclaredConstructor(ticketType, long.class);
        create.setAccessible(true);
        claim = create.newInstance(ticket, System.currentTimeMillis() + 300000L);
        release = ChunkStabilizer.class.getDeclaredMethod("removeTicket", UUID.class, entry);
        release.setAccessible(true);
        var acquire = ticketType.getDeclaredMethod("addPluginChunkTicket");
        acquire.setAccessible(true);
        // Reproduce the real private reservation shape without a fake player or inventory.
        check(((Map<UUID, Object>) reservations).putIfAbsent(ID, claim) == null, "Unexpected prior reservation");
        check(Boolean.TRUE.equals(acquire.invoke(ticket)), "Native add rejected");
    }

    private void releaseStabilizer() throws Exception {
        check(Boolean.TRUE.equals(release.invoke(null, ID, claim)), "Stabilizer release failed");
        check(Boolean.FALSE.equals(release.invoke(null, ID, claim)), "Repeated release succeeded");
    }

    private void observe(String stage, boolean stabilizer, boolean beacon) {
        check(Bukkit.isPrimaryThread() && Bukkit.getOnlinePlayers().isEmpty(), "Expected empty primary thread");
        check(stabilizer ? reservations.size() == 1 && reservations.get(ID) == claim : reservations.isEmpty(),
                "Reservation drift at " + stage);
        int expected = beacon ? 1 : 0;
        check(manager.getLoadedChunkCount() == expected && manager.getActiveBeaconCount() == expected,
                "Beacon count drift at " + stage);
        long count = world.getPluginChunkTickets(0, 0).stream().filter(owner -> owner == plugin).count();
        var tickets = world.getPluginChunkTickets().get(plugin);
        check(count == (stabilizer || beacon ? 1 : 0) && (tickets == null ? 0 : tickets.size()) == count
                        && !world.isChunkForceLoaded(0, 0),
                "Unexpected native ticket at " + stage);
        getLogger().info("SHARED_TICKET " + stage + " native=" + count + " stabilizer=" + reservations.size()
                + " beacon=" + expected);
    }

    private void step(int index) {
        try {
            if (index == 0) {
                plugin = Slimefun.instance();
                world = Bukkit.getWorlds().getFirst();
                check(world.getName().equals("curios-proof") && plugin.isEnabled(), "Not the isolated server");
                world.getChunkAt(0, 0);
                site = new Location(world, 8, 200, 8);
                manager = BeaconPlusManager.getInstance();
                check(manager != null && manager.isRegistryHealthy(), "No active beacon manager");
                var field = ChunkStabilizer.class.getDeclaredField("ACTIVE");
                field.setAccessible(true);
                reservations = (Map<?, ?>) field.get(null);
                observe("initial", false, false);
            }
            boolean expeditionFirst = index < 4;
            String order = expeditionFirst ? "stabilizer-first" : "beacon-first";
            switch (index % 4) {
                case 0 -> {
                    reserve();
                    observe(order + "/reserve", true, false);
                }
                case 1 -> {
                    manager.register(site, ID);
                    check(manager.updateModes(site, ID, BeaconPlusChunkMode.SINGLE, BeaconPlusSupportMode.OFF),
                            "Real beacon manager refused to share");
                    observe(order + "/shared", true, true);
                }
                case 2 -> {
                    if (expeditionFirst) releaseStabilizer();
                    else manager.unregister(site);
                    observe(order + "/one-left", !expeditionFirst, expeditionFirst);
                }
                case 3 -> {
                    // The remaining owner must still have the native ticket on a later tick.
                    observe(order + "/held", !expeditionFirst, expeditionFirst);
                    if (expeditionFirst) manager.unregister(site);
                    else releaseStabilizer();
                    observe(order + "/released", false, false);
                }
            }
            if (index < 7) Bukkit.getScheduler().runTaskLater(this, () -> step(index + 1), 4L);
            else complete = true;
        } catch (Throwable failure) {
            getLogger().log(Level.SEVERE, "SHARED_TICKET_FAIL step " + index, failure);
        }
    }

    @Override
    public void onDisable() {
        if (complete) observe("shutdown", false, false);
        else getLogger().severe("SHARED_TICKET_FAIL incomplete execution");
    }
}
