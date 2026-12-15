package com.xzavier0722.mc.plugin.slimefun4.storage.controller;

import com.xzavier0722.mc.plugin.slimefun4.storage.util.StorageCacheUtils;
import io.github.bakedlibs.dough.blocks.BlockPosition;
import io.github.thebusybiscuit.slimefun4.api.items.SlimefunItem;
import io.github.thebusybiscuit.slimefun4.core.machines.MachineProcessor;
import io.github.thebusybiscuit.slimefun4.implementation.Slimefun;
import io.github.thebusybiscuit.slimefun4.implementation.operations.FuelOperation;
import io.github.thebusybiscuit.slimefun4.implementation.operations.FuelOperationCheckpoint;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.logging.Level;
import java.util.logging.Logger;
import me.mrCookieSlime.Slimefun.Objects.SlimefunItem.abstractItems.AGenerator;
import me.mrCookieSlime.Slimefun.api.inventory.BlockMenu;
import org.bukkit.Location;

/**
 * One transient owner per guarded, ordinary generator. Native code still owns the fuel,
 * progress bar, container return and charge. Never replay energy to a receiver here.
 */
final class LiveFuelTracker {
    static final String OWNER = "live-fuel-owner";
    static final String BURN = "live-fuel-burn";
    static final String PAYLOAD = "live-fuel-checkpoint";

    private final SlimefunBlockData block;
    private final AGenerator generator;
    private final Location location;
    private final BlockMenu menu;
    private final int rate;
    private UUID generation;
    private UUID burn;
    private final BlockPosition position;
    private final MachineProcessor<FuelOperation> processor;
    private volatile FuelOperation operation;
    private volatile FuelOperation ignition;
    private int progress;
    private boolean initialized;
    private CompletableFuture<UUID> claim;
    private CompletableFuture<UUID> publication;
    private String anchor;
    private SlimefunBlockData receiver;
    private long received;
    private boolean watching;
    private boolean firstAfterPause;
    private boolean paid;
    private String requestedPayload;
    private boolean held;
    private boolean inFlight;
    private boolean dispatching;
    private volatile boolean saved;
    private volatile boolean preparedForEviction;
    private String preparedCharge;
    private boolean changed;

    LiveFuelTracker(SlimefunBlockData block, AGenerator generator) {
        this.block = block;
        this.generator = generator;
        location = block.getLocation();
        position = new BlockPosition(location);
        processor = generator.getMachineProcessor();
        menu = block.getBlockMenu();
        rate = generator.getEnergyProduction();
    }

    void recordIgnition(FuelOperation started) {
        ignition = started;
    }

    boolean inProvider() {
        return Thread.holdsLock(this) && dispatching;
    }

    // A negative result excludes this owner (including its buffer) from the network pass.
    synchronized long supply(AGenerator current) {
        if (block.isInventoryPersistenceRetired()
                || held
                || saved
                || inFlight
                || menu.locked()
                || current != generator
                || menu != block.getBlockMenu()
                || rate != generator.getEnergyProduction()
                || generator.isDisabled()
                || StorageCacheUtils.getBlock(location) != block
                || block.isPendingRemove()
                || location.getBlock().getType() != generator.getItem().getType()) {
            return -1;
        }
        preparedForEviction = false;
        try {
            if (!initialized) {
                if (!resume()) return -1;
                initialized = true;
            }
            if (publication != null && !revokeQuietCheckpoint()) return -1;
            if (processor.getOperation(position) != operation
                    || (operation != null && progress != operation.getProgress())) {
                throw new IllegalStateException("Native processor ownership changed");
            }
            inFlight = true;
            paid = false;
            long output;
            dispatching = true;
            try {
                output = generator.getGeneratedOutputLong(location, (ASlimefunDataContainer) block);
            } finally {
                dispatching = false;
            }
            var after = processor.getOperation(position);
            // A coordinate lookup alone cannot prove which owner started the operation.
            if (operation == null && after != ignition) {
                throw new IllegalStateException("Unowned ignition at generator position");
            }
            if (after != operation) {
                if (output != 0 || (operation != null && (!operation.isFinished() || after != null))) {
                    throw new IllegalStateException("Unexpected fuel transition");
                }
                if (after != null) {
                    if (after.getProgress() != 0) throw new IllegalStateException("Nonzero ignition");
                    validateRecipe(after);
                    if (generation == null) generation = UUID.randomUUID();
                    burn = UUID.randomUUID();
                }
                stopWatching();
                operation = after;
                ignition = null;
                progress = 0;
                changed = true;
            } else {
                int next = after == null ? 0 : after.getProgress();
                if (!(next == progress && output == 0
                        || after != null && next == progress + 1 && next <= after.getTotalTicks() && output == rate)) {
                    throw new IllegalStateException("Unexpected fuel or energy delta");
                }
                paid = next != progress;
                progress = next;
            }
            return output;
        } catch (RuntimeException | LinkageError failure) {
            held = true;
            Logger.getLogger("Slimefun").log(Level.WARNING, "Holding native fuel at " + block.getKey(), failure);
            return -1;
        } finally {
            // Pair volatile publications with the controller's retirement check.
            // If removal raced with ignition or recovery, one side sees both.
            if (block.isInventoryPersistenceRetired()) discardRetiredBurn();
        }
    }

    void discardRetiredBurn() {
        FuelOperation starting = ignition;
        if (starting != null) processor.discardRetiredOperation(position, starting);
        FuelOperation retired = operation;
        if (retired != null) processor.discardRetiredOperation(position, retired);
    }

    synchronized void distributed(SlimefunBlockData target, long before, long after) {
        if (held || !inFlight) return;
        inFlight = false;
        if (anchor == null || !paid) return;
        if (target == null
                || target == block
                || before < 0
                || after <= before
                || after - before != rate
                || operation.isFinished()
                || (receiver != null && (receiver != target || received != before))
                || !Long.toString(after).equals(target.getData("energy-charge"))) {
            stopWatching();
            return;
        }
        receiver = target;
        received = after;
        if (!watching) {
            boolean activation = firstAfterPause;
            firstAfterPause = false;
            observePayment(progress, activation);
        }
    }

    private void stopWatching() {
        receiver = null;
        anchor = null;
        firstAfterPause = false;
    }

    // The first payment following a quiet proof gets one early checkpoint. A moving
    // burn then goes back to the quiet timer. Never write on every generated tick.
    private void observePayment(int observed, boolean activation) {
        watching = true;
        long delay =
                activation ? 1L : Math.max(12L, 2L * Slimefun.getTickerTask().getTickRate());
        try {
            Slimefun.runSyncAt(location, () -> checkpointPayment(observed, activation), delay);
        } catch (RuntimeException failure) {
            stopWatching();
            Logger.getLogger("Slimefun")
                    .log(Level.WARNING, "Could not observe quiet fuel at " + block.getKey(), failure);
        }
    }

    private synchronized void checkpointPayment(int observed, boolean activation) {
        watching = false;
        if (saved
                || held
                || preparedForEviction
                || inFlight
                || receiver == null
                || publication != null
                || block.isInventoryPersistenceRetired()
                || operation == null
                || operation.isFinished()) return;
        if (observed != progress) {
            // The receiver already changed. Never pair a past payment with newer progress.
            observePayment(progress, false);
            return;
        }
        try {
            var destination = receiver;
            var scheduler = Slimefun.getSchedulerService();
            String balance = Long.toString(received);
            if (!scheduler.isOwnedByCurrentRegion(location)
                    || !scheduler.isOwnedByCurrentRegion(destination.getLocation())
                    || !destination.canMutateData()
                    || destination.isPendingRemove()
                    || !destination.isDataLoaded()
                    || !balance.equals(destination.getData("energy-charge"))
                    || !block.canMutateData()
                    || !block.isDataLoaded()
                    || block.isPendingRemove()
                    || menu.locked()
                    || menu != block.getBlockMenu()
                    || charge() != 0
                    || !anchor.equals(block.getData(PAYLOAD))
                    || !generation.toString().equals(block.getData(OWNER))
                    || !burn.toString().equals(block.getData(BURN))
                    || rate != generator.getEnergyProduction()
                    || operation != processor.getOperation(position)
                    || progress != operation.getProgress()) {
                stopWatching();
                return;
            }
            validateRecipe(operation);
            var database = Slimefun.getDatabaseManager();
            var controller = database.getBlockDataController();
            String updated =
                    FuelOperationCheckpoint.captureRated(identity(database.getFuelLineage()), 0L, operation, rate);
            var receipt = new SlimefunBlockData.QuietBurn(anchor, updated);
            block.writeLiveFuel(PAYLOAD, updated);
            anchor = updated;
            // Only a quiet observation can arm this transition. Publishing the
            // activation itself must not create a chain of immediate writes.
            firstAfterPause = !activation;
            publication = CompletableFuture.allOf(
                            controller.flushQuietFuelField(destination, "energy-charge", balance),
                            controller.flushQuietFuelField(block, PAYLOAD, updated))
                    .thenCompose(ignored -> database.renewFuelStandby(receipt));
        } catch (RuntimeException | LinkageError failure) {
            held = true;
            Logger.getLogger("Slimefun").log(Level.WARNING, "Holding quiet fuel at " + block.getKey(), failure);
        }
    }

    // Keep the provider out of EnergyNet until the worker has retired any proof.
    private boolean revokeQuietCheckpoint() {
        if (!publication.isDone()) return false;
        UUID origin = publication.join();
        if (!anchor.equals(block.getData(PAYLOAD))) throw new IllegalStateException("Changed quiet checkpoint");
        if (origin != null) {
            if (claim == null) claim = Slimefun.getDatabaseManager().claimFuelStandby(anchor);
            if (!claim.isDone()) return false;
            if (!origin.equals(claim.join())) throw new IllegalStateException("Wrong quiet checkpoint lineage");
            claim = null;
        } else {
            stopWatching();
        }
        publication = null;
        return true;
    }

    private boolean resume() {
        if (rate <= 0
                || !generator.getId().equals(block.getSfId())
                || !generator.ownsNativeFuelPreset(menu.getPreset())
                || SlimefunItem.getById(block.getSfId()) != generator
                || Slimefun.getDatabaseManager().getFuelLineage() == null
                || block.getDataKeys().stream().anyMatch(key -> key.startsWith("native-fuel-"))
                || processor.getOperation(position) != null) {
            throw new IllegalStateException("Native fuel owner is unavailable or already claimed");
        }
        String encoded = block.getData(PAYLOAD);
        String ownerId = block.getData(OWNER);
        String operationId = block.getData(BURN);
        if (encoded == null && ownerId == null && operationId == null && claim == null) return true;
        if (claim == null) {
            generation = parse(ownerId);
            burn = parse(operationId);
            requestedPayload = java.util.Objects.requireNonNull(encoded);
            claim = Slimefun.getDatabaseManager().claimFuelStandby(encoded);
        }
        if (!claim.isDone()) return false;
        if (!requestedPayload.equals(encoded)
                || !generation.toString().equals(ownerId)
                || !burn.toString().equals(operationId)) {
            throw new IllegalStateException("Fuel identity changed during standby claim");
        }
        UUID origin = claim.join();
        var restored = FuelOperationCheckpoint.restoreRated(identity(origin), charge(), encoded, rate);
        validateRecipe(restored);
        if (!processor.startOperation(position, restored)) {
            throw new IllegalStateException("Native processor already occupied");
        }
        operation = restored;
        progress = restored.getProgress();
        // Same-session chunk snapshots also pass lineage validation. They have no spent
        // slot, so do not schedule observations or write their fields during gameplay.
        if (!restored.isFinished()
                && charge() == 0L
                && Slimefun.getDatabaseManager().canRenewFuelStandby(encoded)) {
            anchor = encoded;
        }
        changed = true;
        claim = null;
        requestedPayload = null;
        return true;
    }

    private static UUID parse(String value) {
        if (value == null
                || value.length() != 36
                || !UUID.fromString(value).toString().equals(value)) {
            throw new IllegalStateException("Invalid native fuel identity");
        }
        return UUID.fromString(value);
    }

    private FuelOperationCheckpoint.Owner identity(UUID lineage) {
        UUID scoped = UUID.nameUUIDFromBytes((lineage + "/" + generation).getBytes(StandardCharsets.UTF_8));
        return new FuelOperationCheckpoint.Owner(
                location.getWorld().getUID(),
                location.getBlockX(),
                location.getBlockY(),
                location.getBlockZ(),
                block.getSfId(),
                scoped,
                burn);
    }

    private long charge() {
        String raw = block.getData("energy-charge");
        if (raw == null) return 0L;
        long value = Long.parseLong(raw);
        if (!Long.toString(value).equals(raw) || value < 0 || value > generator.getCapacityLong()) {
            throw new IllegalStateException("Invalid native fuel buffer");
        }
        return value;
    }

    private void validateRecipe(FuelOperation actual) {
        if (actual.getClass() != FuelOperation.class
                || !generator.isRegisteredCheckpointRecipe(
                        new FuelOperation(actual.getIngredient(), actual.getResult(), actual.getTotalTicks()))) {
            throw new IllegalStateException("Fuel recipe has changed or is ambiguous");
        }
    }

    synchronized boolean busy() {
        return inFlight || operation != null || held;
    }

    synchronized void prepareEviction() {
        preparedForEviction = false;
        snapshot();
        preparedCharge = block.getData("energy-charge");
        preparedForEviction = true;
    }

    // Only read the published snapshot under the controller's final I/O fence.
    // Never enter the tick monitor while holding the delayed-write lock.
    boolean readyForEviction() {
        return preparedForEviction
                && (publication == null || publication.isDone() && !publication.isCompletedExceptionally())
                && claim == null
                && !saved
                && !held
                && !block.isPendingRemove()
                && block.isDataLoaded()
                && menu == block.getBlockMenu()
                && java.util.Objects.equals(preparedCharge, block.getData("energy-charge"))
                && processor.getOperation(position) == operation
                && (operation == null || operation.getProgress() == progress);
    }

    void releaseEvictedOwner() {
        saved = true;
        discardRetiredBurn();
    }

    synchronized void save() {
        saved = true;
        snapshot();
    }

    private void snapshot() {
        if (inFlight || held && initialized) throw new IllegalStateException("Unsettled native generator");
        if (!changed) return;
        if (!block.canMutateData()
                || !block.isDataLoaded()
                || block.isPendingRemove()
                || menu != block.getBlockMenu()
                || rate != generator.getEnergyProduction()
                || processor.getOperation(position) != operation) {
            throw new IllegalStateException("Fuel owner changed before snapshot");
        }
        if (operation == null) {
            block.writeLiveFuel(OWNER, null);
            block.writeLiveFuel(BURN, null);
            block.writeLiveFuel(PAYLOAD, null);
            return;
        }
        if (operation.getProgress() != progress) throw new IllegalStateException("Fuel changed after distribution");
        validateRecipe(operation);
        var database = Slimefun.getDatabaseManager();
        String encoded =
                FuelOperationCheckpoint.captureRated(identity(database.getFuelLineage()), charge(), operation, rate);
        block.writeLiveFuel(OWNER, generation.toString());
        block.writeLiveFuel(BURN, burn.toString());
        block.writeLiveFuel(PAYLOAD, encoded);
        if (saved) database.stageFuelStandby(encoded);
    }
}
