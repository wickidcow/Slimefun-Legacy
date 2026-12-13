package io.github.thebusybiscuit.slimefun4.core.networks.cargo;

import com.xzavier0722.mc.plugin.slimefun4.storage.controller.SlimefunBlockData;
import com.xzavier0722.mc.plugin.slimefun4.storage.util.StorageCacheUtils;
import com.xzavier0722.mc.plugin.slimefuncomplib.event.cargo.CargoTickEvent;
import io.github.bakedlibs.dough.common.CommonPatterns;
import io.github.thebusybiscuit.slimefun4.api.network.Network;
import io.github.thebusybiscuit.slimefun4.api.network.NetworkComponent;
import io.github.thebusybiscuit.slimefun4.core.attributes.HologramOwner;
import io.github.thebusybiscuit.slimefun4.implementation.Slimefun;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.logging.Level;
import javax.annotation.Nonnull;
import javax.annotation.Nullable;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.block.Block;
import org.bukkit.inventory.ItemStack;

/**
 * The {@link CargoNet} is a type of {@link Network} which deals with {@link ItemStack} transportation.
 * It is also an extension of {@link AbstractItemNetwork} which provides methods to deal
 * with the addon ChestTerminal.
 *
 * @author meiamsome
 * @author Poslovitch
 * @author John000708
 * @author BigBadE
 * @author SoSeDiK
 * @author TheBusyBiscuit
 * @author Walshy
 * @author DNx5
 *
 */
public class CargoNet extends AbstractItemNetwork implements HologramOwner {

    private static final int RANGE = 5;

    private final Set<Location> inputNodes = ConcurrentHashMap.newKeySet();
    private final Set<Location> outputNodes = ConcurrentHashMap.newKeySet();

    protected final Map<Location, Integer> roundRobin = new ConcurrentHashMap<>();

    // Keep malformed node values from filling the server log on every cargo tick.
    // This cache is diagnostic-only: every tick still reads the live stored frequency.
    private final Map<Location, String> reportedInvalidFrequencies = new ConcurrentHashMap<>();
    private int tickDelayThreshold = 0;

    public static @Nullable CargoNet getNetworkFromLocation(@Nonnull Location l) {
        return Slimefun.getNetworkManager()
                .getNetworkFromLocation(l, CargoNet.class)
                .orElse(null);
    }

    /**
     * Discards the immutable item-meta snapshots for one explicitly refreshed
     * built-in filter menu. Unlike markDirty(), removal prevents an older
     * asynchronous filter-load callback from publishing a stale snapshot into
     * the currently cached instance. No topology or saved settings are changed.
     */
    public static void invalidateNumericFilterSnapshots(@Nonnull Location node) {
        if (!Slimefun.getSchedulerService().isOwnedByCurrentRegion(node)) {
            throw new IllegalStateException("Cargo filter refresh requires its owner region");
        }
        // Include disconnected networks that may still retain a historical
        // filter for this node, not only the first presently connected network.
        for (Network network : Slimefun.getNetworkManager().getNetworkList()) {
            if (network instanceof CargoNet cargo) {
                ItemFilter discarded = cargo.filterCache.remove(node);
                if (discarded != null) discarded.markDirty();
            }
        }
    }

    public static @Nonnull CargoNet getNetworkFromLocationOrCreate(@Nonnull Location l) {
        Optional<CargoNet> cargoNetwork = Slimefun.getNetworkManager().getNetworkFromLocation(l, CargoNet.class);

        if (cargoNetwork.isPresent()) {
            return cargoNetwork.get();
        } else {
            CargoNet network = new CargoNet(l);
            Slimefun.getNetworkManager().registerNetwork(network);
            return network;
        }
    }

    /**
     * This constructs a new {@link CargoNet} at the given {@link Location}.
     *
     * @param l
     *            The {@link Location} marking the manager of this {@link Network}.
     */
    protected CargoNet(@Nonnull Location l) {
        super(l);
    }

    @Override
    public String getId() {
        return "CARGO_NETWORK";
    }

    @Override
    public int getRange() {
        return RANGE;
    }

    @Override
    public NetworkComponent classifyLocation(@Nonnull Location l) {
        var data = StorageCacheUtils.getBlock(l);

        if (data == null) {
            return null;
        }

        return switch (data.getSfId()) {
            case "CARGO_MANAGER" -> NetworkComponent.REGULATOR;
            case "CARGO_NODE" -> NetworkComponent.CONNECTOR;
            case "CARGO_NODE_INPUT", "CARGO_NODE_OUTPUT", "CARGO_NODE_OUTPUT_ADVANCED" -> NetworkComponent.TERMINUS;
            default -> null;
        };
    }

    @Override
    public void onClassificationChange(Location l, NetworkComponent from, NetworkComponent to) {
        connectorCache.remove(l);
        reportedInvalidFrequencies.remove(l);

        if (from == NetworkComponent.TERMINUS) {
            inputNodes.remove(l);
            outputNodes.remove(l);
        }

        if (to == NetworkComponent.TERMINUS) {
            var data = StorageCacheUtils.getBlock(l);
            switch (data.getSfId()) {
                case "CARGO_NODE_INPUT" -> inputNodes.add(l);
                case "CARGO_NODE_OUTPUT", "CARGO_NODE_OUTPUT_ADVANCED" -> outputNodes.add(l);
                default -> {}
            }
        }
    }

    public void tick(@Nonnull Block b, SlimefunBlockData blockData) {
        if (!regulator.equals(b.getLocation())) {
            updateHologram(b, "&4Multiple cargo regulators detected nearby", blockData::isPendingRemove);
            return;
        }

        super.tick();

        if (connectorNodes.isEmpty() && terminusNodes.isEmpty()) {
            updateHologram(b, "&cNo nearby cargo network nodes found", blockData::isPendingRemove);
        } else {
            updateHologram(b, "&7Status: &a&lConnected", blockData::isPendingRemove);

            // Skip ticking if the threshold is not reached. The delay is not same as minecraft tick,
            // but it's based on 'custom-ticker-delay' config.
            if (tickDelayThreshold < Slimefun.getCfg().getInt("networks.cargo-ticker-delay")) {
                tickDelayThreshold++;
                return;
            }

            // Reset the internal threshold, so we can start skipping again
            tickDelayThreshold = 0;

            if (StorageCacheUtils.getData(b.getLocation(), "visualizer") == null) {
                display();
            }

            Slimefun.runSyncAt(b.getLocation(), () -> {
                if (blockData.isPendingRemove()) {
                    return;
                }

                // Build a stable topology snapshot on the main thread. This avoids
                // iterating mutable node sets and resolving block data concurrently
                // with placement, breaking, or protection-plugin callbacks.
                Map<Location, Integer> inputs = mapInputNodes();
                Map<Integer, List<Location>> outputs = mapOutputNodes();
                var event = new CargoTickEvent(inputs, outputs);
                Bukkit.getPluginManager().callEvent(event);
                event.getHologramMsg().ifPresent(msg -> updateHologram(b, msg));
                if (event.isCancelled()) {
                    return;
                }

                new CargoNetworkTask(this, inputs, outputs).run();
            });
        }
    }

    private @Nonnull Map<Location, Integer> mapInputNodes() {
        Map<Location, Integer> inputs = new HashMap<>();

        for (Location node : inputNodes) {
            if (!isLocationAccessible(node)) {
                continue;
            }

            int frequency = getFrequency(node);

            if (frequency >= 0 && frequency < 16) {
                inputs.put(node, frequency);
            }
        }

        return inputs;
    }

    private @Nonnull Map<Integer, List<Location>> mapOutputNodes() {
        Map<Integer, List<Location>> outputs = new HashMap<>();

        for (Location node : outputNodes) {
            if (!isLocationAccessible(node)) {
                continue;
            }

            int frequency = getFrequency(node);
            if (frequency >= 0 && frequency < 16) {
                outputs.computeIfAbsent(frequency, ignored -> new ArrayList<>()).add(node);
            }
        }

        return outputs;
    }

    /**
     * Returns a node's currently configured frequency. Unavailable, malformed, or
     * unrepresentable values are excluded from this tick instead of aborting its
     * network scan. Frequencies outside 0-15 are still filtered by the callers.
     *
     * @param node
     *            The location of the cargo node
     * @return The configured frequency, or -1 when it cannot be read
     */
    private int getFrequency(@Nonnull Location node) {
        var data = StorageCacheUtils.getBlock(node);
        if (data == null) {
            return -1;
        }

        if (!data.isDataLoaded()) {
            StorageCacheUtils.requestLoad(data);
            return -1;
        }

        String frequency = data.getData("frequency");
        if (frequency == null) {
            reportedInvalidFrequencies.remove(node);
            return -1;
        }

        int parsed = parseFrequency(frequency);
        if (parsed < 0) {
            if (shouldReportInvalidFrequency(reportedInvalidFrequencies, node, frequency)) {
                Slimefun.logger()
                        .log(
                                Level.SEVERE,
                                () -> "Failed to parse a Cargo Node Frequency ("
                                        + node.getWorld().getName()
                                        + " - "
                                        + node.getBlockX()
                                        + ','
                                        + node.getBlockY()
                                        + ','
                                        + node.getBlockZ()
                                        + "): "
                                        + frequency);
            }
            return -1;
        }

        reportedInvalidFrequencies.remove(node);
        return parsed;
    }

    /**
     * Parse a node frequency without allocating a regex matcher for the common
     * single-digit channels. Preserve the legacy numeric validation and parse
     * leading-zero, multi-digit values exactly as before.
     */
    static int parseFrequency(@Nullable String frequency) {
        if (frequency == null) {
            return -1;
        }

        if (frequency.length() == 1) {
            char digit = frequency.charAt(0);
            if (digit >= '0' && digit <= '9') {
                return digit - '0';
            }
        }

        if (!CommonPatterns.NUMERIC.matcher(frequency).matches()) {
            return -1;
        }

        try {
            return Integer.parseInt(frequency);
        } catch (NumberFormatException ignored) {
            // Even an all-digit value may exceed the integer range.
            return -1;
        }
    }

    /** Report a changed invalid value once per node, and again after recovery. */
    static boolean shouldReportInvalidFrequency(
            @Nonnull Map<Location, String> reported, @Nonnull Location node, @Nonnull String frequency) {
        return !frequency.equals(reported.put(node, frequency));
    }
}
