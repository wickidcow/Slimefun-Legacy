package io.github.thebusybiscuit.slimefun4.implementation.items.curios;

import com.xzavier0722.mc.plugin.slimefun4.storage.controller.ASlimefunDataContainer;
import com.xzavier0722.mc.plugin.slimefun4.storage.util.StorageCacheUtils;
import io.github.thebusybiscuit.slimefun4.implementation.Slimefun;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.block.Beacon;
import org.bukkit.block.Block;
import org.bukkit.block.BlockState;
import org.bukkit.entity.Player;

/** Coordinates Resonance Beacon tier resolution and delegates bounded world effects. */
final class BeaconPlusRuntime {

    static final String EFFECTS_KEY = "beacon_plus_effects";
    private static final int PULSE_INTERVAL_TICKS = 20;
    private static final long RESOLVED_STATE_CACHE_TICKS = 200L;
    // One tier must always add exactly one chunk ring to the chunk-aligned field.
    private static final int EXTRA_RANGE_PER_TIER = 16;
    private static final double PLAYER_STATE_RECONCILE_RANGE = 128.0D;
    private static final long OBSERVED_BEACON_TTL_MILLIS = 15_000L;
    private static final Map<BeaconKey, Long> OBSERVED_BEACONS = new ConcurrentHashMap<>();
    private static final Map<BeaconKey, Long> LAST_PULSE_GAME_TICKS = new ConcurrentHashMap<>();
    private static final Map<BeaconKey, ResolvedBeaconState> RESOLVED_STATES = new ConcurrentHashMap<>();
    private static final Set<BeaconKey> POWERED_BEACONS = ConcurrentHashMap.newKeySet();

    private BeaconPlusRuntime() {}

    static void observe(Block block) {
        OBSERVED_BEACONS.put(BeaconKey.from(block.getLocation()), System.currentTimeMillis());
    }

    static void forget(Location location) {
        BeaconKey key = BeaconKey.from(location);
        OBSERVED_BEACONS.remove(key);
        LAST_PULSE_GAME_TICKS.remove(key);
        RESOLVED_STATES.remove(key);
        if (POWERED_BEACONS.remove(key)) {
            World world = location.getWorld();
            if (world != null && world.isChunkLoaded(location.getBlockX() >> 4, location.getBlockZ() >> 4)) {
                BeaconPlusRuntimeEffects.refreshNearbyPlayerStates(location.getBlock(), PLAYER_STATE_RECONCILE_RANGE);
            }
        }
        BeaconPlusBeam.markUnpowered(location);
        BeaconPlusBeam.forget(location);
    }

    static EnumSet<BeaconPlusEffect> getConfiguredEffects(Location location) {
        EnumSet<BeaconPlusEffect> effects = BeaconPlusEffect.parse(StorageCacheUtils.getData(location, EFFECTS_KEY));
        BeaconPlusManager manager = BeaconPlusManager.getInstance();
        // Preserve pre-progression/legacy Activator selections whose chunk mode was stored separately.
        if (manager != null && manager.getChunkMode(location) != BeaconPlusChunkMode.OFF) {
            effects.add(BeaconPlusEffect.ACTIVATOR);
        }
        return effects;
    }

    static void setConfiguredEffects(Location location, Set<BeaconPlusEffect> effects) {
        EnumSet<BeaconPlusEffect> stored =
                effects.isEmpty() ? EnumSet.noneOf(BeaconPlusEffect.class) : EnumSet.copyOf(effects);
        StorageCacheUtils.setData(location, EFFECTS_KEY, BeaconPlusEffect.serialize(stored));
        invalidateResolvedState(location);

        World world = location.getWorld();
        if (world != null && world.isChunkLoaded(location.getBlockX() >> 4, location.getBlockZ() >> 4)) {
            Block block = location.getBlock();
            BeaconPlusLegacyDataStore.sync(block);
            ResolvedBeaconState state = getResolvedState(block);
            BeaconPlusRuntimeEffects.refreshNearbyPlayerStates(
                    block, Math.max(PLAYER_STATE_RECONCILE_RANGE, state.range()));
            if (stored.contains(BeaconPlusEffect.PEACEFUL)
                    && state.tiers().getOrDefault(BeaconPlusEffect.PEACEFUL, 0) > 0) {
                BeaconPlusRuntimeEffects.reconcilePeacefulTargets(block, state.range());
            }
        }
    }

    static void invalidateResolvedState(Location location) {
        RESOLVED_STATES.remove(BeaconKey.from(location));
    }

    static boolean hasEffect(Location target, BeaconPlusEffect effect) {
        return getTierForEffect(target, effect) > 0;
    }

    static int getTierForEffect(Location target, BeaconPlusEffect effect) {
        if (!BeaconPlusConfig.isEnabled() || target.getWorld() == null || !BeaconPlusConfig.isPowerEnabled(effect)) {
            return 0;
        }

        purgeStaleObservedBeacons();
        int bestTier = 0;
        long now = System.currentTimeMillis();
        for (Map.Entry<BeaconKey, Long> entry : OBSERVED_BEACONS.entrySet()) {
            if (now - entry.getValue() > OBSERVED_BEACON_TTL_MILLIS) {
                continue;
            }

            BeaconKey key = entry.getKey();
            World world = target.getWorld();
            if (!key.worldId().equals(world.getUID())) {
                continue;
            }
            if (Slimefun.getSchedulerService().isFolia()
                    && (key.x() >> 4 != target.getBlockX() >> 4 || key.z() >> 4 != target.getBlockZ() >> 4)) {
                continue;
            }
            if (!world.isChunkLoaded(key.x() >> 4, key.z() >> 4)) {
                continue;
            }

            Block block = world.getBlockAt(key.x(), key.y(), key.z());
            ResolvedBeaconState state = getResolvedState(block);
            int tier = state.tiers().getOrDefault(effect, 0);
            if (tier <= 0 || !isOperational(block, state.tiers())) {
                continue;
            }

            if (state.range() <= 0.0D
                    || !BeaconPlusField.contains(
                            block.getX(), block.getZ(), state.range(), target.getBlockX(), target.getBlockZ())) {
                continue;
            }

            bestTier = Math.max(bestTier, tier);
            if (bestTier >= BeaconPlusConfig.getMaxTier()) {
                break;
            }
        }
        return bestTier;
    }

    /** Legacy helper: -1 inactive, then 0/1/2 for Tier I/II/III. */
    static int getPowerForEffect(Location target, BeaconPlusEffect effect) {
        int tier = getTierForEffect(target, effect);
        return tier <= 0 ? -1 : tier - 1;
    }

    static int getEffectiveTierAtBeacon(Block block, BeaconPlusEffect effect) {
        return getActiveTiers(block).getOrDefault(effect, 0);
    }

    static double getEffectiveRange(Block block) {
        ResolvedBeaconState state = getResolvedState(block);
        return isOperational(block, state.tiers()) ? state.range() : getRange(block, Map.of());
    }

    static int getPotentialTierAtBeacon(Block block, BeaconPlusEffect effect) {
        if (!BeaconPlusConfig.isEnabled() || !BeaconPlusConfig.isPowerEnabled(effect)) {
            return 0;
        }
        if (getOwner(block.getLocation()) == null) {
            return 0;
        }

        int naturalTier = getResolvedState(block).profile().naturalPowerTier();
        if (naturalTier <= 0) {
            return 0;
        }

        int unlocked = getUnlockedTierAtBeacon(block, effect);
        int requested = getRequestedTierAtBeacon(block, effect, unlocked);
        int baseTier = Math.min(Math.min(unlocked, requested), naturalTier);
        if (baseTier <= 0 || !supportsExtraPower(effect)) {
            return baseTier;
        }

        EnumSet<BeaconPlusEffect> configured = getConfiguredEffects(block.getLocation());
        int extraUnlocked = getUnlockedTierAtBeacon(block, BeaconPlusEffect.EXTRA_POWER);
        int extraRequested = getRequestedTierAtBeacon(block, BeaconPlusEffect.EXTRA_POWER, extraUnlocked);
        int extraTier = configured.contains(BeaconPlusEffect.EXTRA_POWER)
                ? Math.min(Math.min(extraUnlocked, extraRequested), naturalTier)
                : 0;
        return Math.min(BeaconPlusConfig.getMaxTier(), baseTier + extraTier);
    }

    static int getUnlockedTierAtBeacon(Block block, BeaconPlusEffect effect) {
        if (!effect.isConfigurable()) {
            return 0;
        }
        Location location = block.getLocation();
        int imported = BeaconPlusLegacyDataStore.getImportedUnlockedTier(location, effect);
        if (imported > 0) {
            return Math.min(imported, BeaconPlusConfig.getMaxTier());
        }
        UUID owner = getOwner(location);
        if (owner == null) {
            return 0;
        }
        int unlocked = BeaconPlusProgression.getUnlockedTier(owner, effect);
        return unlocked > 0 ? unlocked : recoverConfiguredTier(location, owner, effect);
    }

    static int getSelectedTierAtBeacon(Block block, BeaconPlusEffect effect) {
        return getRequestedTierAtBeacon(block, effect, getUnlockedTierAtBeacon(block, effect));
    }

    private static int getRequestedTierAtBeacon(Block block, BeaconPlusEffect effect, int unlocked) {
        if (unlocked <= 0) {
            return 0;
        }
        int imported = BeaconPlusLegacyDataStore.getImportedSelectedTier(block.getLocation(), effect);
        return imported > 0 ? Math.min(imported, unlocked) : unlocked;
    }

    static void tick(Block block, ASlimefunDataContainer data) {
        observe(block);
        if (!BeaconPlusConfig.isEnabled()) {
            markUnpoweredAndReconcile(block);
            return;
        }

        long gameTime = block.getWorld().getGameTime();
        if (!shouldPulse(block.getLocation(), gameTime)) {
            return;
        }

        ResolvedBeaconState state = getResolvedState(block);
        EnumMap<BeaconPlusEffect, Integer> tiers = copyTiers(state.tiers());
        long energyStart = System.nanoTime();
        boolean powered = BeaconPlusEnergy.consumePulse(block, data, tiers);
        BeaconPlusPerformance.record(BeaconPlusPerformance.Section.ENERGY, System.nanoTime() - energyStart);
        reconcileResolvedActivator(block, state, powered);
        if (!powered) {
            markUnpoweredAndReconcile(block);
            return;
        }

        if (state.range() <= 0.0D) {
            markUnpoweredAndReconcile(block);
            return;
        }

        BeaconKey key = BeaconKey.from(block.getLocation());
        boolean newlyPowered = POWERED_BEACONS.add(key);

        long visualStart = System.nanoTime();
        BeaconPlusBeam.markPowered(block);
        BeaconPlusPerformance.record(BeaconPlusPerformance.Section.VISUALS, System.nanoTime() - visualStart);
        BeaconPlusRuntimeEffects.applyPulse(block, tiers, state.range(), gameTime, newlyPowered);
    }

    static void refreshPlayerState(Player player) {
        BeaconPlusRuntimeEffects.refreshPlayerState(player);
    }

    static void clearPlayerState(Player player) {
        BeaconPlusRuntimeEffects.clearPlayerState(player);
    }

    static void shutdown() {
        BeaconPlusRuntimeEffects.shutdown();
        BeaconPlusEnergy.shutdown();
        BeaconPlusBeam.shutdown();
        OBSERVED_BEACONS.clear();
        LAST_PULSE_GAME_TICKS.clear();
        RESOLVED_STATES.clear();
        POWERED_BEACONS.clear();
        BeaconPlusPerformance.reset();
    }

    private static boolean shouldPulse(Location location, long gameTime) {
        BeaconKey key = BeaconKey.from(location);

        // Newly observed beacons previously all pulsed immediately, which synchronized every Beacon Plus instance
        // onto the same heavy 20-tick cycle. Give each location a stable startup offset while preserving the exact
        // once-per-20-game-ticks cadence after its first pulse. Slower Slimefun ticker rates simply quantize the
        // offset to the next available ticker invocation; they never reduce the steady-state pulse frequency.
        long initialPrevious = gameTime - PULSE_INTERVAL_TICKS + Math.floorMod(key.hashCode(), PULSE_INTERVAL_TICKS);
        Long previous = LAST_PULSE_GAME_TICKS.putIfAbsent(key, initialPrevious);
        if (previous == null) {
            previous = initialPrevious;
        }

        if (gameTime >= previous && gameTime - previous < PULSE_INTERVAL_TICKS) {
            return false;
        }
        LAST_PULSE_GAME_TICKS.put(key, gameTime);
        return true;
    }

    private static void markUnpoweredAndReconcile(Block block) {
        Location location = block.getLocation();
        BeaconPlusBeam.markUnpowered(location);
        if (POWERED_BEACONS.remove(BeaconKey.from(location))) {
            BeaconPlusRuntimeEffects.refreshNearbyPlayerStates(block, PLAYER_STATE_RECONCILE_RANGE);
        }
    }

    static boolean isOperational(Block block, Map<BeaconPlusEffect, Integer> tiers) {
        return tiers.isEmpty() || BeaconPlusEnergy.hasOperationalPower(block, tiers);
    }

    private static EnumMap<BeaconPlusEffect, Integer> getActiveTiers(Block block) {
        ResolvedBeaconState state = getResolvedState(block);
        if (isOperational(block, state.tiers())) {
            return copyTiers(state.tiers());
        }
        return new EnumMap<>(BeaconPlusEffect.class);
    }

    static EnumMap<BeaconPlusEffect, Integer> getPotentialActiveTiers(Block block) {
        return copyTiers(getResolvedState(block).tiers());
    }

    private static ResolvedBeaconState getResolvedState(Block block) {
        BeaconKey key = BeaconKey.from(block.getLocation());
        long gameTime = block.getWorld().getGameTime();
        ResolvedBeaconState cached = RESOLVED_STATES.get(key);
        // The global OFF policy excludes Activator from the resolved tier map.
        // Never reuse this snapshot after the operator enables it again.
        boolean activatorEnabled = BeaconPlusChunkLoadingControl.isEnabled();
        if (cached != null
                && cached.activatorEnabled() == activatorEnabled
                && gameTime >= cached.resolvedGameTime()
                && gameTime - cached.resolvedGameTime() < RESOLVED_STATE_CACHE_TICKS) {
            return cached;
        }

        long started = System.nanoTime();
        BeaconPlusPyramid.Profile profile = BeaconPlusPyramid.Profile.empty();
        EnumMap<BeaconPlusEffect, Integer> tiers = new EnumMap<>(BeaconPlusEffect.class);
        double range = 0.0D;

        if (BeaconPlusConfig.isEnabled() && getOwner(block.getLocation()) != null) {
            profile = BeaconPlusPyramid.inspect(block);
            if (profile.naturalPowerTier() > 0) {
                tiers = resolvePotentialActiveTiers(block, profile.naturalPowerTier());
                range = getRange(block, tiers);
            }
        }

        ResolvedBeaconState resolved =
                new ResolvedBeaconState(gameTime, profile, Map.copyOf(tiers), range, activatorEnabled);
        RESOLVED_STATES.put(key, resolved);
        BeaconPlusPerformance.record(BeaconPlusPerformance.Section.STATE, System.nanoTime() - started);
        return resolved;
    }

    private static EnumMap<BeaconPlusEffect, Integer> resolvePotentialActiveTiers(Block block, int naturalTier) {
        EnumMap<BeaconPlusEffect, Integer> tiers = new EnumMap<>(BeaconPlusEffect.class);
        EnumSet<BeaconPlusEffect> configured = getConfiguredEffects(block.getLocation());
        int extraPowerTier = 0;
        if (configured.contains(BeaconPlusEffect.EXTRA_POWER)
                && BeaconPlusConfig.isPowerEnabled(BeaconPlusEffect.EXTRA_POWER)) {
            int unlocked = getUnlockedTierAtBeacon(block, BeaconPlusEffect.EXTRA_POWER);
            int requested = getRequestedTierAtBeacon(block, BeaconPlusEffect.EXTRA_POWER, unlocked);
            extraPowerTier = Math.min(Math.min(unlocked, requested), naturalTier);
            if (extraPowerTier > 0) {
                tiers.put(BeaconPlusEffect.EXTRA_POWER, extraPowerTier);
            }
        }

        for (BeaconPlusEffect effect : configured) {
            if (!effect.isConfigurable()
                    || effect == BeaconPlusEffect.EXTRA_POWER
                    || !BeaconPlusConfig.isPowerEnabled(effect)) {
                continue;
            }
            int unlocked = getUnlockedTierAtBeacon(block, effect);
            int requested = getRequestedTierAtBeacon(block, effect, unlocked);
            int tier = Math.min(Math.min(unlocked, requested), naturalTier);
            if (tier <= 0) {
                continue;
            }
            if (supportsExtraPower(effect)) {
                tier = Math.min(BeaconPlusConfig.getMaxTier(), tier + extraPowerTier);
            }
            tiers.put(effect, tier);
        }
        return tiers;
    }

    private static EnumMap<BeaconPlusEffect, Integer> copyTiers(Map<BeaconPlusEffect, Integer> tiers) {
        EnumMap<BeaconPlusEffect, Integer> copy = new EnumMap<>(BeaconPlusEffect.class);
        copy.putAll(tiers);
        return copy;
    }

    private static int recoverConfiguredTier(Location location, UUID owner, BeaconPlusEffect effect) {
        if (BeaconPlusLegacyDataStore.isLegacyImported(location)
                || !getConfiguredEffects(location).contains(effect)) {
            return 0;
        }

        int minimumTier = 1;
        if (effect == BeaconPlusEffect.ACTIVATOR) {
            BeaconPlusManager manager = BeaconPlusManager.getInstance();
            BeaconPlusChunkMode mode = manager == null
                    ? BeaconPlusChunkMode.fromStored(
                            StorageCacheUtils.getData(location, BeaconPlusManager.CHUNK_MODE_KEY))
                    : manager.getChunkMode(location);
            minimumTier = switch (mode) {
                case SINGLE -> 1;
                case AREA_3X3 -> 2;
                case AREA_5X5 -> 3;
                case OFF -> 0;
            };
        }

        return minimumTier <= 0 ? 0 : BeaconPlusProgression.ensureMinimumTier(owner, effect, minimumTier);
    }

    private static boolean supportsExtraPower(BeaconPlusEffect effect) {
        return effect != BeaconPlusEffect.EXTRA_POWER
                && effect != BeaconPlusEffect.EXTRA_RANGE
                && effect != BeaconPlusEffect.ACTIVATOR;
    }

    private static UUID getOwner(Location location) {
        BeaconPlusManager manager = BeaconPlusManager.getInstance();
        if (manager != null) {
            UUID owner = manager.getOwner(location);
            if (owner != null) {
                return owner;
            }
        }
        String stored = StorageCacheUtils.getData(location, BeaconPlusManager.OWNER_KEY);
        if (stored != null && !stored.isBlank()) {
            try {
                return UUID.fromString(stored);
            } catch (IllegalArgumentException ignored) {
                // Older imported records are recovered below using their fixed compatibility owner.
            }
        }
        return BeaconPlusLegacyDataStore.isLegacyImported(location)
                ? BeaconPlusLegacyDataStore.LEGACY_IMPORTED_OWNER
                : null;
    }

    private static double getRange(Block block, Map<BeaconPlusEffect, Integer> tiers) {
        BlockState state = block.getState();
        if (!(state instanceof Beacon beacon) || beacon.getTier() <= 0) {
            return 0.0D;
        }
        double importedOverride = BeaconPlusLegacyDataStore.getImportedOverriddenRange(block.getLocation());
        double range = importedOverride > 0.0D ? importedOverride : Math.max(0.0D, beacon.getEffectRange());
        int extraRangeTier = tiers.getOrDefault(BeaconPlusEffect.EXTRA_RANGE, 0);
        return extraRangeTier > 0 ? range + EXTRA_RANGE_PER_TIER * extraRangeTier : range;
    }

    static boolean reconcileActivator(Block block, int tier) {
        // OFF is a global runtime gate, not a migration of saved beacon powers.
        // Do not rewrite stored chunk-mode selections while the operator has
        // the loader hidden and disabled.
        if (!BeaconPlusChunkLoadingControl.isEnabled()) {
            return true;
        }
        BeaconPlusManager manager = BeaconPlusManager.getInstance();
        if (manager == null) {
            return false;
        }
        BeaconPlusChunkMode desired =
                switch (tier) {
                    case 1 -> BeaconPlusChunkMode.SINGLE;
                    case 2 -> BeaconPlusChunkMode.AREA_3X3;
                    case 3 -> BeaconPlusChunkMode.AREA_5X5;
                    default -> BeaconPlusChunkMode.OFF;
                };
        if (manager.getChunkMode(block.getLocation()) == desired) {
            return !desired.isActive() || manager.resumeCoverage(block.getLocation());
        }
        UUID owner = getOwner(block.getLocation());
        return owner != null
                && manager.updateModes(
                        block.getLocation(), owner, desired, manager.getSupportMode(block.getLocation()));
    }

    static boolean reconcileActivator(Block block) {
        ResolvedBeaconState state = getResolvedState(block);
        return reconcileResolvedActivator(block, state, isOperational(block, state.tiers()));
    }

    private static boolean reconcileResolvedActivator(Block block, ResolvedBeaconState state, boolean powered) {
        if (!state.activatorEnabled() || !BeaconPlusChunkLoadingControl.isEnabled()) {
            return true;
        }
        if (powered && state.profile().naturalPowerTier() > 0) {
            return reconcileActivator(block, state.tiers().getOrDefault(BeaconPlusEffect.ACTIVATOR, 0));
        }

        // Vanilla may report tier zero until its first evaluation. An automatic OFF
        // would erase a legacy beacon's only saved Activator setting. Explicit menu
        // deactivation still uses reconcileActivator(block, 0) and persists OFF.
        BeaconPlusManager manager = BeaconPlusManager.getInstance();
        Location location = block.getLocation();
        if (manager != null && manager.getChunkMode(location).isActive()) {
            if (BeaconPlusChunkLoadingControl.shouldHoldTickets()) {
                manager.suspendCoverage(location);
            }
            if (state.profile().naturalPowerTier() <= 0) {
                // Only dormant Activators need to refresh at the normal pulse cadence.
                invalidateResolvedState(location);
            }
        }
        return true;
    }

    private static void purgeStaleObservedBeacons() {
        long cutoff = System.currentTimeMillis() - OBSERVED_BEACON_TTL_MILLIS;
        OBSERVED_BEACONS.entrySet().removeIf(entry -> {
            if (entry.getValue() >= cutoff) {
                return false;
            }
            LAST_PULSE_GAME_TICKS.remove(entry.getKey());
            RESOLVED_STATES.remove(entry.getKey());
            POWERED_BEACONS.remove(entry.getKey());
            return true;
        });
    }

    private record ResolvedBeaconState(
            long resolvedGameTime,
            BeaconPlusPyramid.Profile profile,
            Map<BeaconPlusEffect, Integer> tiers,
            double range,
            boolean activatorEnabled) {}

    private record BeaconKey(UUID worldId, int x, int y, int z) {
        private static BeaconKey from(Location location) {
            return new BeaconKey(
                    location.getWorld().getUID(), location.getBlockX(), location.getBlockY(), location.getBlockZ());
        }
    }
}
