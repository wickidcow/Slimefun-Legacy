package io.github.thebusybiscuit.slimefun4.core.services.registry;

import io.github.thebusybiscuit.slimefun4.api.SlimefunAddon;
import io.github.thebusybiscuit.slimefun4.api.annotations.SlimefunInternal;
import io.github.thebusybiscuit.slimefun4.api.items.ItemGroup;
import io.github.thebusybiscuit.slimefun4.api.items.SlimefunItem;
import io.github.thebusybiscuit.slimefun4.api.registry.AddonRegistrySnapshot;
import io.github.thebusybiscuit.slimefun4.api.registry.RegistryRuntimeService;
import io.github.thebusybiscuit.slimefun4.api.registry.RegistryRuntimeSnapshot;
import io.github.thebusybiscuit.slimefun4.core.SlimefunRegistry;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import javax.annotation.Nonnull;
import org.bukkit.plugin.Plugin;

/** Internal read-only registry observer. It never mutates registered Slimefun content. */
@SlimefunInternal
public final class DefaultRegistryRuntimeService implements RegistryRuntimeService {

    private final SlimefunRegistry registry;
    private final AtomicBoolean finalized = new AtomicBoolean();
    private volatile long finalizedAtMillis;
    private volatile int finalizedItemCount;
    private final AtomicReference<StartupTimings> startup = new AtomicReference<>();

    /** Wall times for one completed registry pass, including synchronous addon callbacks. */
    public record StartupTimings(long itemsMillis, long listenersMillis, long machineRecipesMillis) {}

    public void recordStartup(long start, long itemsLoaded, long listenersReturned, long recipesLoaded) {
        startup.compareAndSet(
                null,
                new StartupTimings(
                        TimeUnit.NANOSECONDS.toMillis(itemsLoaded - start),
                        TimeUnit.NANOSECONDS.toMillis(listenersReturned - itemsLoaded),
                        TimeUnit.NANOSECONDS.toMillis(recipesLoaded - listenersReturned)));
    }

    public Optional<StartupTimings> getStartupTimings() {
        return Optional.ofNullable(startup.get());
    }

    public DefaultRegistryRuntimeService(@Nonnull SlimefunRegistry registry) {
        this.registry = Objects.requireNonNull(registry, "registry");
    }

    public void markInitialRegistrationFinalized() {
        if (finalized.compareAndSet(false, true)) {
            finalizedItemCount = registry.getAllSlimefunItems().size();
            finalizedAtMillis = System.currentTimeMillis();
        }
    }

    @Override
    public @Nonnull RegistryRuntimeSnapshot getSnapshot() {
        return collect(false).summary();
    }

    @Override
    public @Nonnull List<AddonRegistrySnapshot> getAddonSnapshots() {
        return getReport().addons();
    }

    @Override
    public @Nonnull Report getReport() {
        return collect(true);
    }

    private Report collect(boolean includeAddons) {
        // Keep the defensive copies local to this request. Addons can register more items after startup.
        var items = new ArrayList<>(registry.getAllSlimefunItems());
        var groups = new ArrayList<>(registry.getAllItemGroups());
        var enabled = registry.getEnabledSlimefunItems();
        int enabledCount = enabled.size();
        var enabledItems = includeAddons ? new HashSet<>(enabled) : null;
        var counts = new PluginCounts();
        int disabledItems = 0;

        for (SlimefunItem item : items) {
            // Disabled items without an owner still contribute to the registry total.
            boolean disabled = item.isDisabled();
            if (disabled) {
                disabledItems++;
            }
            Plugin plugin = plugin(item);
            if (plugin == null) {
                continue;
            }
            MutableAddonCounts entry = counts.forPlugin(plugin);
            if (enabledItems == null) {
                continue;
            }
            entry.totalItems++;
            if (enabledItems.contains(item)) {
                entry.enabledItems++;
            }
            if (disabled) {
                entry.disabledItems++;
            }
            if (item.getBlockTicker() != null) {
                entry.tickingItems++;
            }
        }

        for (ItemGroup group : groups) {
            SlimefunAddon addon = group.getAddon();
            Plugin plugin = addon == null ? null : addon.getJavaPlugin();
            if (plugin != null) {
                counts.forPlugin(plugin).itemGroups++;
            }
        }

        int totalItems = items.size();
        boolean initialized = finalized.get();
        int runtimeItems = initialized ? Math.max(0, totalItems - finalizedItemCount) : 0;
        var summary = new RegistryRuntimeSnapshot(
                initialized,
                finalizedAtMillis,
                finalizedItemCount,
                runtimeItems,
                totalItems,
                enabledCount,
                disabledItems,
                groups.size(),
                registry.getResearches().size(),
                registry.getTickerBlocks().size(),
                counts.byName.size());
        return new Report(summary, includeAddons ? counts.snapshots() : List.of());
    }

    private static final class PluginCounts {
        private final Map<Plugin, MutableAddonCounts> byPlugin = new IdentityHashMap<>();
        private final Map<String, MutableAddonCounts> byName = new LinkedHashMap<>();

        private MutableAddonCounts forPlugin(Plugin plugin) {
            // Normalize names once per owner while retaining case-insensitive grouping.
            return byPlugin.computeIfAbsent(plugin, this::resolve);
        }

        private MutableAddonCounts resolve(Plugin plugin) {
            return byName.computeIfAbsent(key(plugin), ignored -> new MutableAddonCounts(plugin));
        }

        private List<AddonRegistrySnapshot> snapshots() {
            return byName.values().stream()
                    .map(MutableAddonCounts::snapshot)
                    .sorted(Comparator.comparing(AddonRegistrySnapshot::getPluginName, String.CASE_INSENSITIVE_ORDER))
                    .toList();
        }
    }

    private static Plugin plugin(SlimefunItem item) {
        try {
            SlimefunAddon addon = item.getAddon();
            return addon == null ? null : addon.getJavaPlugin();
        } catch (RuntimeException | LinkageError ignored) {
            return null;
        }
    }

    private static String key(Plugin plugin) {
        return plugin.getName().toLowerCase(Locale.ROOT);
    }

    private static final class MutableAddonCounts {
        private final Plugin plugin;
        private int totalItems;
        private int enabledItems;
        private int disabledItems;
        private int itemGroups;
        private int tickingItems;

        private MutableAddonCounts(Plugin plugin) {
            this.plugin = plugin;
        }

        private AddonRegistrySnapshot snapshot() {
            return new AddonRegistrySnapshot(
                    plugin.getName(),
                    plugin.getPluginMeta().getVersion(),
                    totalItems,
                    enabledItems,
                    disabledItems,
                    itemGroups,
                    tickingItems);
        }
    }
}
