package io.github.thebusybiscuit.slimefun4.implementation.operations;

import com.xzavier0722.mc.plugin.slimefun4.storage.common.FuelCheckpointBatch;
import com.xzavier0722.mc.plugin.slimefun4.storage.controller.ASlimefunDataContainer;
import com.xzavier0722.mc.plugin.slimefun4.storage.controller.SlimefunBlockData;
import com.xzavier0722.mc.plugin.slimefun4.storage.util.StorageCacheUtils;
import io.github.thebusybiscuit.slimefun4.api.items.SlimefunItem;
import io.github.thebusybiscuit.slimefun4.core.attributes.EnergyNetProvider;
import io.github.thebusybiscuit.slimefun4.core.machines.MachineProcessor;
import io.github.thebusybiscuit.slimefun4.implementation.Slimefun;
import java.util.Arrays;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BooleanSupplier;
import me.mrCookieSlime.Slimefun.Objects.SlimefunItem.abstractItems.AGenerator;
import me.mrCookieSlime.Slimefun.api.inventory.BlockMenu;
import me.mrCookieSlime.Slimefun.api.inventory.BlockMenuPreset;
import org.bukkit.Location;
import org.bukkit.inventory.ItemStack;

/**
 * One checkpoint lifecycle handoff between a durable fuel checkpoint and the
 * native processor. Internal use only: the controller must own a unique
 * ticket for the current boundary, hold the owner-thread mutation/retirement fence,
 * and exclude all old storage writes, menu transfers and energy ticks until
 * admission or suspension succeeds. The fence predicate is an assertion of that external
 * reservation, not a mechanism for obtaining one.
 *
 * <p>There are no database writes, ingredient debits, paid ticks, result
 * deliveries or automatic resume hooks here. The caller must retain a recovery
 * hold on any rejected/failed admission, never fall back to an idle generator.
 * This initial subset supports ordinary AGenerator, not native Reactor.
 */
public final class FuelCheckpointHandoff {
    public enum Result {
        RESTORED,
        SUSPENDED,
        IDLE,
        OCCUPIED,
        REJECTED,
        ALREADY_ATTEMPTED
    }

    private final FuelCheckpointPlanner.Machine machine;
    private final FuelCheckpointBatch.State stored;
    private final FuelOperation recipe;
    private final SlimefunBlockData owner;
    private final BlockMenu menu;
    private final Location location;
    private final MachineProcessor<FuelOperation> processor;
    private final BooleanSupplier fenceHeld;
    private final BooleanSupplier currentNativeOwner;
    private final AtomicBoolean attempted = new AtomicBoolean();

    /**
     * Capture a single independently qualified load or suspension boundary under
     * the controller's existing fence. The supplied recipe must come from the current native
     * registration, never from trusting the stored checkpoint contents.
     */
    public static FuelCheckpointHandoff forLoadedGenerator(
            AGenerator generator,
            SlimefunBlockData owner,
            FuelCheckpointPlanner.Machine machine,
            FuelCheckpointBatch.State stored,
            FuelOperation recipe,
            BooleanSupplier fenceHeld) {
        Objects.requireNonNull(generator, "generator");
        if (!hasNativeFixedRatePath(generator.getClass())) {
            throw new IllegalArgumentException("Generator requires a separately qualified fuel checkpoint contract");
        }
        Objects.requireNonNull(owner, "owner");
        Objects.requireNonNull(machine, "machine");
        Objects.requireNonNull(fenceHeld, "fenceHeld");
        Location location = owner.getLocation().clone();
        if (generator.getEnergyProduction() != machine.energyPerTick()
                || !generator.getId().equals(machine.slimefunId())
                || !Arrays.stream(generator.getInputSlots()).boxed().toList().equals(machine.inputs())
                || !Arrays.stream(generator.getOutputSlots()).boxed().toList().equals(machine.outputs())) {
            throw new IllegalArgumentException("Fuel handoff slot layout or registered machine differs");
        }
        if (recipe == null || recipe.getClass() != FuelOperation.class || recipe.getProgress() != 0) {
            throw new IllegalArgumentException("Expected independently selected native recipe");
        }
        // Snapshot the exact recipe once. The caller's ItemStacks are mutable;
        // final registration checks must refer to the same recipe we install.
        FuelOperation selected = new FuelOperation(recipe.getIngredient(), recipe.getResult(), recipe.getTotalTicks());
        if (!generator.isRegisteredCheckpointRecipe(selected)) {
            throw new IllegalArgumentException("Fuel handoff recipe is not uniquely registered");
        }
        return new FuelCheckpointHandoff(machine, stored, selected, owner, generator.getMachineProcessor(), fenceHeld,
                () -> {
                    var world = location.getWorld();
                    return world != null
                            && Slimefun.getSchedulerService().isOwnedByCurrentRegion(location)
                            && location.getBlockY() >= world.getMinHeight()
                            && location.getBlockY() < world.getMaxHeight()
                            && world.isChunkLoaded(location.getBlockX() >> 4, location.getBlockZ() >> 4)
                            && StorageCacheUtils.getBlock(location) == owner
                            && SlimefunItem.getById(machine.slimefunId()) == generator
                            && !generator.isDisabled()
                            && generator.getEnergyProduction() == machine.energyPerTick()
                            && generator.isRegisteredCheckpointRecipe(selected)
                            && location.getBlock().getType() == generator.getItem().getType();
                });
    }

    /**
     * Bind the current ordinary generator, processor, empty machine position
     * and native menu for an unpublished owner. The controller must separately
     * check the owner, chunk and region before calling this predicate.
     */
    public static BooleanSupplier heldRegistration(
            AGenerator generator, BlockMenuPreset preset, Location position,
            FuelCheckpointPlanner.Machine machine, FuelOperation selected) {
        if (!hasNativeFixedRatePath(generator.getClass()) || !generator.ownsNativeFuelPreset(preset)) {
            throw new IllegalArgumentException("Fuel registration requires a stock fixed-rate generator and menu");
        }
        var processor = Objects.requireNonNull(generator.getMachineProcessor());
        var location = position.clone();
        return () -> SlimefunItem.getById(machine.slimefunId()) == generator
                && machine.slimefunId().equals(generator.getId()) && !generator.isDisabled()
                && BlockMenuPreset.getPreset(machine.slimefunId()) == preset
                && generator.ownsNativeFuelPreset(preset)
                && generator.getEnergyProduction() == machine.energyPerTick()
                && Arrays.stream(generator.getInputSlots()).boxed().toList().equals(machine.inputs())
                && Arrays.stream(generator.getOutputSlots()).boxed().toList().equals(machine.outputs())
                && generator.isRegisteredCheckpointRecipe(selected)
                && generator.getMachineProcessor() == processor && processor.getOperation(location) == null
                && location.getBlockY() >= location.getWorld().getMinHeight()
                && location.getBlockY() < location.getWorld().getMaxHeight()
                && location.getWorld().isChunkLoaded(location.getBlockX() >> 4, location.getBlockZ() >> 4)
                && location.getBlock().getType() == generator.getItem().getType();
    }

    // This is only the initial ordinary fixed-rate subset. A subclass can report
    // the same configured rate and still override actual generation (e.g. a
    // weather or crystal bonus). Never infer payment semantics from that rate.
    // Native admission is the opt-in boundary. Do not enroll unguarded legacy
    // implementations, nor subclasses that intercept either provider bridge.
    private static final ClassValue<Boolean> GUARDED_FIXED = new ClassValue<>() {
        @Override
        protected Boolean computeValue(Class<?> type) {
            if (!hasNativeFixedRatePath(type.asSubclass(AGenerator.class))) return false;
            try {
                return type.getDeclaredMethod("permitsNativeFuelTick", Location.class, ASlimefunDataContainer.class)
                        .getReturnType() == boolean.class;
            } catch (NoSuchMethodException | SecurityException unavailable) {
                return false;
            }
        }
    };

    public static boolean isGuardedFixedRate(AGenerator generator) {
        return GUARDED_FIXED.get(generator.getClass());
    }

    static boolean hasNativeFixedRatePath(Class<? extends AGenerator> type) {
        try {
            return type.getMethod("getGeneratedOutput", Location.class, ASlimefunDataContainer.class)
                            .getDeclaringClass() == AGenerator.class
                    // EnergyNet invokes the LONG bridge, which subclasses can
                    // override independently of the old int rate. Check both
                    // overloads to avoid checkpointing an unobserved bonus.
                    && type.getMethod("getGeneratedOutputLong", Location.class, ASlimefunDataContainer.class)
                            .getDeclaringClass() == EnergyNetProvider.class
                    && type.getMethod("getGeneratedOutputLong", Location.class, SlimefunBlockData.class)
                            .getDeclaringClass() == EnergyNetProvider.class
                    && type.getMethod("getGeneratedOutput", Location.class, SlimefunBlockData.class)
                            .getDeclaringClass() == EnergyNetProvider.class
                    && type.getMethod("getEnergyProduction").getDeclaringClass() == AGenerator.class
                    && type.getMethod("getMachineProcessor").getDeclaringClass() == AGenerator.class;
        } catch (NoSuchMethodException | SecurityException unavailable) {
            return false;
        }
    }

    // Separate the real platform/cache checks from the deterministic handoff
    // unit tests. Production callers use forLoadedGenerator.
    FuelCheckpointHandoff(
            FuelCheckpointPlanner.Machine machine,
            FuelCheckpointBatch.State stored,
            FuelOperation recipe,
            SlimefunBlockData owner,
            MachineProcessor<FuelOperation> processor,
            BooleanSupplier fenceHeld,
            BooleanSupplier currentNativeOwner) {
        this.machine = Objects.requireNonNull(machine);
        this.stored = Objects.requireNonNull(stored);
        Objects.requireNonNull(recipe);
        if (recipe.getClass() != FuelOperation.class || recipe.getProgress() != 0) {
            throw new IllegalArgumentException("Expected independently selected native recipe");
        }
        this.recipe = new FuelOperation(recipe.getIngredient(), recipe.getResult(), recipe.getTotalTicks());
        this.owner = Objects.requireNonNull(owner);
        this.menu = Objects.requireNonNull(owner.getBlockMenu(), "loaded menu");
        this.location = owner.getLocation().clone();
        this.processor = Objects.requireNonNull(processor);
        this.fenceHeld = Objects.requireNonNull(fenceHeld);
        this.currentNativeOwner = Objects.requireNonNull(currentNativeOwner);
    }

    /**
     * Consume this unique ticket at most once. A duplicate callback may not
     * restart an already completed/suspended operation even if its old receipt
     * remains available. Failure consumes the ticket; recovery is an explicit
     * new owner-qualified load, not retrying stale callback data.
     */
    public Result apply() {
        if (!attempted.compareAndSet(false, true)) {
            return Result.ALREADY_ATTEMPTED;
        }
        if (!currentAndFenced() || !stored.isProvisioned() || !matchesLoadedState()) {
            return Result.REJECTED;
        }
        FuelOperation operation = FuelCheckpointPlanner.restore(machine, stored, recipe);
        // Decode/validation can be nontrivial. Recheck the reservation and live
        // identity before any mutation of the native processor. A menu readback
        // can cross an extension callback boundary, so check authority again after it.
        // The controller must still hold a real reservation through installation.
        if (!currentAndFenced() || !matchesLoadedState() || !currentAndFenced()) {
            return Result.REJECTED;
        }
        if (processor.getOperation(location) != null) {
            return Result.OCCUPIED;
        }
        if (operation == null) {
            return Result.IDLE;
        }
        return processor.startOperation(location, operation) ? Result.RESTORED : Result.OCCUPIED;
    }

    /**
     * Suspend an already durably checkpointed native operation. Unlike a normal
     * endOperation, neither a partial burn nor a finished-but-blocked result is
     * canceled or completed. The receipt and live cache must describe the same
     * exact operation, including its paid progress. A consumed ticket cannot be
     * used to suspend a later operation at the same coordinates.
     *
     * <p>Only after the controller has committed/read back this checkpoint
     * while holding the actual fence may it call this method. Successful
     * detachment does not itself grant permission to retire the block owner.
     */
    public Result suspend(FuelOperation expected) {
        if (!attempted.compareAndSet(false, true)) {
            return Result.ALREADY_ATTEMPTED;
        }
        if (expected == null || !currentAndFenced() || !stored.isProvisioned()
                || processor.getOperation(location) != expected || !matchesLoadedState()) {
            return Result.REJECTED;
        }
        FuelOperation committed = FuelCheckpointPlanner.restore(machine, stored, recipe);
        if (committed == null || !currentAndFenced() || !matchesLoadedState() || !currentAndFenced()
                || !sameOperation(committed, expected)) {
            return Result.REJECTED;
        }
        return processor.detachCheckpointedOperation(location, expected) ? Result.SUSPENDED : Result.REJECTED;
    }

    private static boolean sameOperation(FuelOperation committed, FuelOperation live) {
        return live.getClass() == FuelOperation.class
                && committed.getTotalTicks() == live.getTotalTicks()
                && committed.getProgress() == live.getProgress()
                && committed.getIngredient().equals(live.getIngredient())
                && Objects.equals(committed.getResult(), live.getResult());
    }

    private boolean currentAndFenced() {
        if (!fenceHeld.getAsBoolean() || !currentNativeOwner.getAsBoolean()
                || !owner.isDataLoaded() || owner.isPendingRemove() || owner.getBlockMenu() != menu
                || !machine.slimefunId().equals(owner.getSfId())
                || !machine.location().equals(owner.getKey())) {
            return false;
        }
        Location now = owner.getLocation();
        var world = now.getWorld();
        return world != null && machine.worldId().equals(world.getUID())
                && machine.worldName().equals(world.getName())
                && machine.x() == now.getBlockX() && machine.y() == now.getBlockY()
                && machine.z() == now.getBlockZ()
                && location.getWorld() == world && location.getBlockX() == now.getBlockX()
                && location.getBlockY() == now.getBlockY() && location.getBlockZ() == now.getBlockZ();
    }

    private boolean matchesLoadedState() {
        // The SQL snapshot contains raw stored representations; the loaded
        // container exposes decoded metadata. Compare every reserved field,
        // including absences, using the independently configured encoding.
        for (String key : FuelCheckpointBatch.KEYS) {
            String value = owner.getData(key);
            String actual = value == null ? null : machine.encode(value);
            if (!Objects.equals(stored.data().get(key), actual)) {
                return false;
            }
        }
        var inventory = stored.inventory();
        ItemStack[] contents = owner.getMenuContents();
        if (contents == null || contents.length > 54) {
            return false;
        }
        for (int slot = 0; slot < 54; slot++) {
            ItemStack actual = slot < contents.length ? contents[slot] : null;
            if (actual != null && (actual.getType().isAir() || actual.getAmount() <= 0)) {
                actual = null;
            }
            // Only current native or empty payloads are qualified here. An
            // opaque historical slot holds recovery; do not rewrite or decode
            // unknown Java-object representations through a new path.
            ItemStack wanted = FuelCheckpointPlanner.nativeItem(inventory.get(slot));
            if (!Objects.equals(wanted, actual)) {
                return false;
            }
        }
        return true;
    }
}
