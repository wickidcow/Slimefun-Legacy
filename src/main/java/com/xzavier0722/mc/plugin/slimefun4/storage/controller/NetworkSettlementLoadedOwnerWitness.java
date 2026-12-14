package com.xzavier0722.mc.plugin.slimefun4.storage.controller;

import com.xzavier0722.mc.plugin.slimefun4.storage.common.FuelCheckpointBatch;
import com.xzavier0722.mc.plugin.slimefun4.storage.common.NetworkSettlementBatch;
import com.xzavier0722.mc.plugin.slimefun4.storage.util.LocationUtils;
import io.github.thebusybiscuit.slimefun4.implementation.Slimefun;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import me.mrCookieSlime.Slimefun.api.inventory.BlockMenu;
import org.bukkit.Location;

/**
 * Read-only, fail-closed observation of exact loaded network settlement owners.
 *
 * <p>This is NOT a reservation, durable readback, or authorization to commit.
 * The future coordinator must hold its own owner/menu/ticker/transfer and
 * database fences, and must recheck this witness after callbacks and before
 * publication. A multi-region Folia transaction cannot use this synchronous
 * witness unless the caller owns every involved location.
 */
final class NetworkSettlementLoadedOwnerWitness {
    private final BlockDataController controller;
    private final List<Owner> expected;

    private record Owner(
            String locationKey,
            String slimefunId,
            Location location,
            SlimefunBlockData data,
            BlockMenu menu,
            Map<String, String> beforeMetadata) {}

    private record LocatedOwner(
            String locationKey,
            String slimefunId,
            Location location,
            SlimefunBlockData data,
            Map<String, String> beforeMetadata) {}

    private NetworkSettlementLoadedOwnerWitness(BlockDataController controller, List<Owner> expected) {
        this.controller = controller;
        this.expected = List.copyOf(expected);
    }

    /** Never loads a chunk, writes a cache entry, or manufactures a generation UUID. */
    static NetworkSettlementLoadedOwnerWitness capture(
            BlockDataController controller,
            NetworkSettlementBatch plan,
            Map<String, SlimefunBlockData> loadedOwners) {
        Objects.requireNonNull(controller, "controller");
        Objects.requireNonNull(plan, "plan");
        Objects.requireNonNull(loadedOwners, "loadedOwners");

        Set<String> keys = new HashSet<>();
        keys.add(plan.fuel().location());
        plan.accounts().forEach(change -> keys.add(change.location()));
        if (!keys.equals(loadedOwners.keySet()) || loadedOwners.size() != plan.accounts().size() + 1) {
            throw new IllegalArgumentException("Missing or extra network owner handle");
        }

        // Phase one only copies stable handle/location identities. Do not access
        // any menu, metadata, world chunk or controller cache until ownership
        // of ALL participant regions has been established. A remote participant
        // must fail this synchronous Folia path without inspecting a local menu.
        var seen = new IdentityHashMap<SlimefunBlockData, Boolean>();
        var located = new ArrayList<LocatedOwner>(keys.size());
        var fuel = plan.fuel();
        located.add(locatedOwner(fuel.location(), fuel.slimefunId(), loadedOwners, seen,
                expectedFuelMetadata(fuel, plan.sourceChargeBase64())));
        for (var change : plan.accounts()) {
            located.add(locatedOwner(change.location(), change.slimefunId(), loadedOwners, seen,
                    Map.of(
                            NetworkSettlementBatch.ACCOUNT_GENERATION, change.generationId().toString(),
                            FuelCheckpointBatch.CHARGE, decode(change.beforeCharge(), change.base64Values()))));
        }

        var scheduler = Slimefun.getSchedulerService();
        if (scheduler == null) {
            throw new IllegalStateException("Missing scheduler for region-owned network settlement");
        }
        for (var owner : located) {
            Location location = owner.location();
            if (location.getWorld() == null || !scheduler.isOwnedByCurrentRegion(location)) {
                throw new IllegalStateException("Network settlement includes an unowned participant region");
            }
        }

        // Phase two may inspect region-owned world names and menu identities.
        // isStillCurrent repeats scheduler and owner checks after capture.
        var captured = new ArrayList<Owner>(located.size());
        for (var owner : located) {
            if (!owner.locationKey().equals(LocationUtils.getLocKey(owner.location()))) {
                throw new IllegalArgumentException("Wrong-location network block handle");
            }
            captured.add(new Owner(owner.locationKey(), owner.slimefunId(), owner.location(),
                    owner.data(), owner.data().getBlockMenu(), owner.beforeMetadata()));
        }
        var witness = new NetworkSettlementLoadedOwnerWitness(controller, captured);
        if (!witness.isStillCurrent()) {
            throw new IllegalStateException("One or more network settlement handles are not current and region-owned");
        }
        return witness;
    }

    /** No lock is acquired; a true result can become stale immediately afterward. */
    boolean isStillCurrent() {
        // Revalidate every participant's region before reading even the first
        // local owner's chunk, menu or metadata. Ownership may have changed
        // since capture. The per-owner check below still repeats this guard.
        try {
            var scheduler = Slimefun.getSchedulerService();
            if (scheduler == null) {
                return false;
            }
            for (var owner : expected) {
                if (owner.location().getWorld() == null || !scheduler.isOwnedByCurrentRegion(owner.location())) {
                    return false;
                }
            }
        } catch (IllegalStateException | LinkageError invalidRegion) {
            return false;
        }
        for (var owner : expected) {
            if (!isCurrent(owner)) {
                return false;
            }
        }
        return true;
    }

    private boolean isCurrent(Owner expectedOwner) {
        SlimefunBlockData data = expectedOwner.data();
        Location location = expectedOwner.location();
        var world = location.getWorld();
        try {
            var scheduler = Slimefun.getSchedulerService();
            // Region check MUST precede chunk and world access on Folia.
            if (world == null || scheduler == null || !scheduler.isOwnedByCurrentRegion(location)) {
                return false;
            }
            if (location.getBlockY() < world.getMinHeight()
                    || location.getBlockY() >= world.getMaxHeight()
                    || !world.isChunkLoaded(location.getBlockX() >> 4, location.getBlockZ() >> 4)) {
                return false;
            }
            if (!data.isDataLoaded() || data.isPendingRemove() || data.isInventoryPersistenceRetired()
                    || !expectedOwner.locationKey().equals(data.getKey())
                    || !expectedOwner.slimefunId().equals(data.getSfId())
                    || !expectedOwner.locationKey().equals(LocationUtils.getLocKey(data.getLocation()))
                    || expectedOwner.menu() != data.getBlockMenu()
                    || !controller.isCurrentBlockData(data)) {
                return false;
            }
            if (!hasExactReservedKeys(data.getDataKeys(), expectedOwner.beforeMetadata())) {
                return false;
            }
            for (var entry : expectedOwner.beforeMetadata().entrySet()) {
                if (!entry.getValue().equals(data.getData(entry.getKey()))) {
                    return false;
                }
            }
            // A virtual getData callback may introduce another reserved key or
            // retire the retained handle. Recheck the key set before the final
            // identity checks; this is still an observation, not a live hold.
            return hasExactReservedKeys(data.getDataKeys(), expectedOwner.beforeMetadata())
                    && !data.isPendingRemove()
                    && !data.isInventoryPersistenceRetired()
                    && controller.isCurrentBlockData(data)
                    && expectedOwner.menu() == data.getBlockMenu();
        } catch (IllegalStateException | LinkageError invalidOwner) {
            return false;
        }
    }

    /**
     * Mirror the role-specific SQL reserved-key checks, including absent
     * operation/checkpoint fields. Unrelated metadata is not compared.
     */
    private static boolean hasExactReservedKeys(Set<String> liveKeys, Map<String, String> beforeMetadata) {
        boolean chargeOnly = beforeMetadata.containsKey(NetworkSettlementBatch.ACCOUNT_GENERATION);
        var observed = new HashSet<String>();
        for (String key : liveKeys) {
            if (key == null) {
                return false;
            }
            if (FuelCheckpointBatch.isTrackingKey(key)
                    || FuelCheckpointBatch.KEYS.contains(key.strip().toLowerCase(Locale.ROOT))
                    || (chargeOnly && NetworkSettlementBatch.isTrackingKey(key))) {
                observed.add(key);
            }
        }
        return observed.equals(beforeMetadata.keySet());
    }

    private static LocatedOwner locatedOwner(
            String key,
            String sfId,
            Map<String, SlimefunBlockData> loadedOwners,
            IdentityHashMap<SlimefunBlockData, Boolean> seen,
            Map<String, String> expectedMetadata) {
        SlimefunBlockData data = Objects.requireNonNull(loadedOwners.get(key), "Missing loaded network block");
        if (seen.put(data, Boolean.TRUE) != null) {
            throw new IllegalArgumentException("The same block handle cannot represent two network participants");
        }
        // SlimefunBlockData.getLocation() clones its stored immutable identity;
        // do not dereference its world or inspect its menu on a foreign region.
        Location location = Objects.requireNonNull(data.getLocation(), "Missing loaded block location").clone();
        return new LocatedOwner(key, sfId, location, data, Map.copyOf(expectedMetadata));
    }

    private static Map<String, String> expectedFuelMetadata(FuelCheckpointBatch batch, boolean base64) {
        var metadata = new HashMap<String, String>();
        batch.before().data().forEach((key, raw) -> metadata.put(key, decode(raw, base64)));
        return Map.copyOf(metadata);
    }

    private static String decode(String stored, boolean base64) {
        Objects.requireNonNull(stored);
        return base64
                ? new String(Base64.getDecoder().decode(stored), StandardCharsets.UTF_8)
                : stored;
    }
}
