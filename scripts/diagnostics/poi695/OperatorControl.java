package audit;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.bukkit.Bukkit;
import org.bukkit.World;
import org.bukkit.plugin.java.JavaPlugin;

/** Native-only control. No Slimefun symbols or plugin dependency. Only for disposable worlds. */
public final class OperatorControl extends JavaPlugin {
    private static final int X = 144, Z = 144;
    private static final long SEED = -5989838413632257055L;

    @Override
    public void onEnable() {
        Bukkit.getScheduler().runTaskLater(this, () -> {
            try {
                String phase = Files.readString(Path.of("beacon-policy-phase.txt")).trim();
                observe(Bukkit.getWorlds().getFirst(), phase, this, false);
            } catch (Throwable failure) {
                getLogger().severe("POI695_CONTROL_FAIL " + failure);
                failure.printStackTrace();
            }
        }, 80L);
    }

    static void observe(World world, String phase, JavaPlugin plugin, boolean beacon) {
        String arm = System.getProperty("poi695.arm", "");
        String prefix = beacon ? "beacon" : "helper";
        boolean present = arm.equals(prefix + "-on");
        if ((!present && !arm.equals(prefix + "-off"))
                || !Bukkit.getIp().equals("127.0.0.1")
                || !Bukkit.getOnlinePlayers().isEmpty()
                || !world.getName().equals("beacon-native-world")
                || world.getSeed() != SEED
                || world.getEnvironment() != World.Environment.NORMAL
                || !List.of("ALWAYS_FIRST", "ONLINE", "OFF", "ALWAYS_RESTART").contains(phase)
                || (Bukkit.getPluginManager().getPlugin("Slimefun") != null) != beacon) {
            throw new IllegalStateException("Unexpected native control environment");
        }
        if ("ALWAYS_FIRST".equals(phase)) {
            if (world.isChunkForceLoaded(X, Z)) throw new IllegalStateException("Pre-existing operator force load");
            if (present) world.setChunkForceLoaded(X, Z, true);
        }
        if (world.isChunkForceLoaded(X, Z) != present) throw new IllegalStateException("External state mismatch");
        plugin.getLogger().info("POI695_CONTROL_PASS " + arm + " " + phase
                + " x=144 z=144 present=" + present + " seed=" + world.getSeed() + " players=0");
    }
}
