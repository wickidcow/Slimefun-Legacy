package com.xzavier0722.mc.plugin.slimefun4.storage.controller;

import static com.xzavier0722.mc.plugin.slimefun4.storage.common.FuelCheckpointBatch.*;

import io.github.thebusybiscuit.slimefun4.implementation.Slimefun;
import io.github.thebusybiscuit.slimefun4.implementation.operations.FuelCheckpointPlanner;
import io.github.thebusybiscuit.slimefun4.implementation.operations.FuelOperation;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Base64;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import java.util.function.Supplier;
import javax.annotation.Nullable;
import me.mrCookieSlime.Slimefun.Objects.SlimefunItem.abstractItems.AGenerator;
import org.bukkit.Material;
import org.jetbrains.annotations.ApiStatus;

/**
 * Owner and storage handoff when a registered native generator has a saved
 * operation but the energy network is unavailable. Only for explicitly enrolled
 * ordinary blocks. Never infer a generation or operation from an unknown record.
 */
@ApiStatus.Internal
public final class NativeFuelRecovery {
    private NativeFuelRecovery() {}

    /** All four values must come from independent, previously recorded ownership evidence. */
    public record Expected(UUID generation, UUID revision, UUID operation, long charge) {
        public Expected {
            Objects.requireNonNull(generation);
            Objects.requireNonNull(revision);
            Objects.requireNonNull(operation);
            if (charge < 0 || generation.equals(revision) || generation.equals(operation) || revision.equals(operation)) {
                throw new IllegalArgumentException("Invalid fuel recovery identity");
            }
        }

        void require(Map<String, String> raw, boolean base64) {
            if (!encode(generation, base64).equals(raw.get(GENERATION))
                    || !encode(revision, base64).equals(raw.get(REVISION))
                    || !encode(operation, base64).equals(raw.get(OPERATION))
                    || !encode(charge, base64).equals(raw.get(CHARGE))
                    || raw.containsKey(RESTORE_CLAIM) || !raw.containsKey(CHECKPOINT)) {
                throw new IllegalStateException("Fuel ownership, progress revision or charge changed");
            }
        }

        private static String encode(Object value, boolean base64) {
            String raw = value.toString();
            return base64 ? Base64.getEncoder().encodeToString(raw.getBytes(StandardCharsets.UTF_8)) : raw;
        }
    }

    /** Observations only. This is not a ticket for another admission or an energy credit. */
    public record Observation(
            int progress, int remainingTicks, int menuSize, @Nullable Material result, int amount, boolean blocked) {}

    public record Suspended(UUID revision, Observation observed) {}

    /**
     * Start on the block's owning region. Both SQL transactions and the initial
     * read run on storage workers. No worker accesses the native processor.
     * The returned future is observational. Cancellation cannot release custody.
     */
    public static CompletableFuture<Suspended> restoreAndSuspend(
            SlimefunBlockData owner, AGenerator generator, FuelOperation recipe, Expected expected) {
        var location = owner.getLocation();
        if (!Slimefun.getSchedulerService().isOwnedByCurrentRegion(location)) {
            throw new IllegalStateException("Start fuel restoration on the owning region");
        }
        var database = Slimefun.getDatabaseManager();
        return start(database.getBlockDataController(), owner, generator, recipe, expected,
                database.isBlockDataBase64Enabled(), task -> {
                    var scheduled = Slimefun.getSchedulerService().runAt(location, task);
                    if (scheduled.isCancelled()) {
                        throw new IllegalStateException("Owner rejected fuel restoration");
                    }
                });
    }

    static CompletableFuture<Suspended> start(
            BlockDataController controller, SlimefunBlockData owner, AGenerator generator, FuelOperation recipe,
            Expected expected, boolean base64, Consumer<Runnable> schedule) {
        Objects.requireNonNull(schedule);
        var location = owner.getLocation();
        var world = Objects.requireNonNull(location.getWorld());
        if (!Slimefun.getSchedulerService().isOwnedByCurrentRegion(location)
                || !world.isChunkLoaded(location.getBlockX() >> 4, location.getBlockZ() >> 4)
                || !controller.isCurrentBlockData(owner) || owner.isDataLoaded() || owner.isPendingRemove()
                || !owner.getSfId().equals(generator.getId()) || recipe == null
                || recipe.getClass() != FuelOperation.class || recipe.getProgress() != 0) {
            throw new IllegalStateException("Expected an unpublished native fuel owner and current recipe");
        }
        var machine = new FuelCheckpointPlanner.Machine(world.getName(), world.getUID(),
                location.getBlockX(), location.getBlockY(), location.getBlockZ(), owner.getSfId(),
                expected.generation(), base64, generator.getEnergyProduction(),
                Arrays.stream(generator.getInputSlots()).boxed().toList(),
                Arrays.stream(generator.getOutputSlots()).boxed().toList());
        var selected = new FuelOperation(recipe.getIngredient(), recipe.getResult(), recipe.getTotalTicks());
        return CompletableFuture.supplyAsync(
                        () -> controller.readNativeFuel(owner, expected, base64), controller::scheduleReadTask)
                .thenCompose(request -> onOwner(schedule, () ->
                                request.claimNative(machine, selected, () -> controller.isCurrentBlockData(owner), generator))
                        .thenCompose(status -> {
                            if (status != CommitResult.COMMITTED) {
                                throw new IllegalStateException("Unconfirmed native fuel admission");
                            }
                            return onOwner(schedule, request::suspendNative);
                        })
                        .thenApply(report -> {
                            request.close();
                            return report;
                        })
                        .exceptionallyCompose(failure -> releaseFailed(request, failure)))
                .copy();
    }

    private static CompletableFuture<Suspended> releaseFailed(
            BlockDataController.HeldFuelRestore request, Throwable failure) {
        try {
            request.close();
        } catch (IllegalStateException uncertain) {
            // An uncertain write retains its original fence. One exact-plan
            // reconciliation can settle storage but never authorize a replay.
            try {
                return request.reconcileClaim().handle((ignored, error) -> {
                    if (error == null) request.close();
                    else failure.addSuppressed(error);
                    throw new java.util.concurrent.CompletionException(failure);
                });
            } catch (RuntimeException unavailable) {
                failure.addSuppressed(unavailable);
            }
        }
        return CompletableFuture.failedFuture(failure);
    }

    // Bound the wait for a dropped owner task. Once the real task starts,
    // only its storage receipt can settle or release the request.
    private static <T> CompletableFuture<T> onOwner(
            Consumer<Runnable> schedule, Supplier<CompletableFuture<T>> work) {
        var started = new AtomicBoolean();
        var response = new CompletableFuture<T>();
        try {
            schedule.accept(() -> {
                if (!started.compareAndSet(false, true)) return;
                try {
                    work.get().whenComplete((value, error) -> {
                        if (error != null) response.completeExceptionally(error);
                        else response.complete(value);
                    });
                } catch (RuntimeException | Error failure) {
                    response.completeExceptionally(failure);
                }
            });
        } catch (RuntimeException | Error failure) {
            if (started.compareAndSet(false, true)) response.completeExceptionally(failure);
        }
        if (!started.get()) {
            CompletableFuture.delayedExecutor(30, TimeUnit.SECONDS).execute(() -> {
                if (started.compareAndSet(false, true)) {
                    response.completeExceptionally(new IllegalStateException("Native owner task never started"));
                }
            });
        }
        return response;
    }
}
