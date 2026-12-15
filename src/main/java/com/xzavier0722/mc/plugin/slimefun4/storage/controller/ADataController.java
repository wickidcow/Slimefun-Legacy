package com.xzavier0722.mc.plugin.slimefun4.storage.controller;

import city.norain.slimefun4.utils.SlimefunPoolExecutor;
import city.norain.slimefun4.utils.TaskTimer;
import com.xzavier0722.mc.plugin.slimefun4.storage.adapter.IDataSourceAdapter;
import com.xzavier0722.mc.plugin.slimefun4.storage.adapter.InventoryParentReader;
import com.xzavier0722.mc.plugin.slimefun4.storage.adapter.OrdinaryRelocationStore;
import com.xzavier0722.mc.plugin.slimefun4.storage.callback.IAsyncReadCallback;
import com.xzavier0722.mc.plugin.slimefun4.storage.common.BackpackInventoryBatch;
import com.xzavier0722.mc.plugin.slimefun4.storage.common.BlockStorageMigration;
import com.xzavier0722.mc.plugin.slimefun4.storage.common.DataScope;
import com.xzavier0722.mc.plugin.slimefun4.storage.common.DataType;
import com.xzavier0722.mc.plugin.slimefun4.storage.common.FieldKey;
import com.xzavier0722.mc.plugin.slimefun4.storage.common.FuelCheckpointBatch;
import com.xzavier0722.mc.plugin.slimefun4.storage.common.NetworkSettlementBatch;
import com.xzavier0722.mc.plugin.slimefun4.storage.common.RecordKey;
import com.xzavier0722.mc.plugin.slimefun4.storage.common.RecordSet;
import com.xzavier0722.mc.plugin.slimefun4.storage.common.ScopeKey;
import com.xzavier0722.mc.plugin.slimefun4.storage.task.BlockRecordWriteReceipt;
import com.xzavier0722.mc.plugin.slimefun4.storage.task.DatabaseThreadFactory;
import com.xzavier0722.mc.plugin.slimefun4.storage.task.QueuedWriteTask;
import io.github.thebusybiscuit.slimefun4.implementation.Slimefun;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BiFunction;
import java.util.function.BooleanSupplier;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.logging.Level;
import java.util.logging.Logger;
import javax.annotation.OverridingMethodsMustInvokeSuper;
import lombok.Getter;
import lombok.extern.slf4j.Slf4j;

/**
 * {@link ADataController} 是 Slimefun 数据库控制器的抽象类，
 * 提供了对数据源适配器的访问和数据操作的基本方法。
 * <br/>
 * 该类提供了对数据库的增删查改操作以及异步读写的支持。
 */
@Slf4j
public abstract class ADataController {
    private final DataType dataType;
    private final Map<ScopeKey, QueuedWriteTask> scheduledWriteTasks;
    // An aborted queue may still own a claimed database write. Keep its exact scope
    // visible to completion snapshots and admission until the body actually settles.
    private final Map<ScopeKey, QueuedWriteTask> abortingWriteTasks;
    /** Generic and direct bodies have unknown mutation scope and remain tracked through actual execution. */
    private final Set<GenericWriteTask> genericWriteTasks;

    private final ScopedLock lock;
    private final Object writeSubmissionLock;
    // Held under writeSubmissionLock: a reserved endpoint is closed to new external scoped/generic writers.
    private final Set<EndpointWriteFence> endpointWriteFences = new HashSet<>();
    // Exact ordinary inventory and metadata preparations, held through delayed/save-chain registration.
    // Guarded by writeSubmissionLock; never run owner callbacks while holding that monitor.
    private final Map<String, Integer> networkWritePreparations = new HashMap<>();
    // Bulk retirement cannot be represented by a finite list of loaded
    // locations: chunk/world deletion also removes persistently stored,
    // currently unloaded owner records. Scope reservations are short-lived
    // and cover all affected canonical location strings.
    private final Set<BulkRetirementPreparation> networkBulkRetirementPreparations = new HashSet<>();

    private volatile IDataSourceAdapter<?> dataAdapter;
    /**
     * 数据库读取调度器
     */
    protected ExecutorService readExecutor;
    /**
     * 数据库写入调度器
     */
    protected ExecutorService writeExecutor;

    protected ExecutorService serialWriteExecutor;

    /**
     * 数据库回调调度器
     */
    @Getter
    protected ExecutorService callbackExecutor;
    /**
     * 标记当前控制器是否已被关闭
     */
    private volatile boolean destroyed = false;

    private volatile boolean shuttingDown = false;
    private volatile boolean lastShutdownClean = true;
    private volatile boolean writeFailureObserved = false;

    /**
     * The logger for this data controller.
     */
    protected final Logger logger;

    /**
     * Constructs a new ADataController.
     *
     * @param dataType The data type this controller manages
     */
    protected ADataController(DataType dataType) {
        this.dataType = dataType;
        scheduledWriteTasks = new ConcurrentHashMap<>();
        abortingWriteTasks = new ConcurrentHashMap<>();
        genericWriteTasks = ConcurrentHashMap.newKeySet();
        lock = new ScopedLock();
        writeSubmissionLock = new Object();
        logger = Logger.getLogger("SF-" + dataType.name() + "-Controller");
    }

    /**
     * 初始化 {@link ADataController}
     *
     * @param dataAdapter The data source adapter
     * @param maxReadThread Maximum number of read threads
     * @param maxWriteThread Maximum number of write threads
     */
    @OverridingMethodsMustInvokeSuper
    public void init(IDataSourceAdapter<?> dataAdapter, int maxReadThread, int maxWriteThread) {
        this.dataAdapter = dataAdapter;
        dataAdapter.initStorage(dataType);
        dataAdapter.patch();
        readExecutor = new TrackedReadExecutor(
                "SF-" + dataType.name() + "-Read-Executor",
                maxReadThread,
                maxReadThread,
                10,
                TimeUnit.SECONDS,
                new LinkedBlockingQueue<>(),
                new DatabaseThreadFactory("SF-" + dataType.name() + "-Read-Thread #"));

        writeExecutor = new SlimefunPoolExecutor(
                "SF-" + dataType.name() + "-Write-Executor",
                Math.max(maxWriteThread - 1, 1),
                Math.max(maxWriteThread - 1, 1),
                10,
                TimeUnit.SECONDS,
                new LinkedBlockingQueue<>(),
                new DatabaseThreadFactory("SF-" + dataType.name() + "-Write-Thread #"));

        if (maxWriteThread > 1) {
            serialWriteExecutor = new SlimefunPoolExecutor(
                    "SF-" + dataType.name() + "-SerialWrite-Executor",
                    1,
                    1,
                    10,
                    TimeUnit.SECONDS,
                    new LinkedBlockingQueue<>(),
                    new DatabaseThreadFactory("SF-" + dataType.name() + "-SerialWrite-Thread #"));
        }

        callbackExecutor = new SlimefunPoolExecutor(
                "SF-" + dataType.name() + "-Callback-Executor",
                1,
                Math.max(1, Runtime.getRuntime().availableProcessors() / 2),
                10,
                TimeUnit.SECONDS,
                new LinkedBlockingQueue<>(),
                new DatabaseThreadFactory("SF-" + dataType.name() + "-Callback-Thread #"));
    }

    /**
     * 正常关闭 {@link ADataController}
     */
    @OverridingMethodsMustInvokeSuper
    public void shutdown() {
        synchronized (writeSubmissionLock) {
            if (destroyed || shuttingDown) {
                return;
            }
            shuttingDown = true;
        }
        readExecutor.shutdownNow();
        callbackExecutor.shutdownNow();

        try {
            int totalTask = getPendingWriteTaskCount();
            int pendingTask = totalTask;
            var stalledTimer = new TaskTimer();
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(120);

            while (pendingTask > 0 && System.nanoTime() < deadline) {
                double completedPercent = totalTask == 0 ? 100.0 : (totalTask - pendingTask) * 100.0 / totalTask;
                logger.log(Level.INFO, "Saving data, please wait... Remaining tasks: {0} ({1}%)", new Object[] {
                    pendingTask, String.format("%.1f", completedPercent)
                });
                TimeUnit.SECONDS.sleep(1);
                int currentTask = getPendingWriteTaskCount();

                if (pendingTask == currentTask && stalledTimer.peek() / 1000 > 10) {
                    Slimefun.logger().warning("Detected a long-running save task. Thread dump follows:");
                    Slimefun.logger().log(Level.WARNING, Slimefun.getProfiler().snapshotThreads());
                    stalledTimer.reset();
                } else if (pendingTask != currentTask) {
                    stalledTimer.reset();
                }

                pendingTask = currentTask;
            }

            lastShutdownClean = getPendingWriteTaskCount() == 0 && !writeFailureObserved;
            if (lastShutdownClean) {
                logger.info("Data save completed.");
            } else if (getPendingWriteTaskCount() != 0) {
                logger.log(
                        Level.SEVERE, "Timed out with {0} pending database write task(s).", getPendingWriteTaskCount());
            } else {
                logger.severe("One or more database write tasks failed; shutdown is not clean.");
            }
        } catch (InterruptedException e) {
            lastShutdownClean = false;
            Thread.currentThread().interrupt();
            logger.log(Level.WARNING, "Interrupted while saving data", e);
        }
        if (getPendingWriteTaskCount() != 0) {
            abortUnclaimedWrites();
        }
        writeExecutor.shutdown();
        if (serialWriteExecutor != null) {
            serialWriteExecutor.shutdown();
        }
        try {
            if (!writeExecutor.awaitTermination(30, TimeUnit.SECONDS)) {
                lastShutdownClean = false;
                abortUnclaimedWrites();
                writeExecutor.shutdownNow();
            }
            if (serialWriteExecutor != null && !serialWriteExecutor.awaitTermination(30, TimeUnit.SECONDS)) {
                lastShutdownClean = false;
                abortUnclaimedWrites();
                serialWriteExecutor.shutdownNow();
            }
        } catch (InterruptedException e) {
            lastShutdownClean = false;
            Thread.currentThread().interrupt();
            logger.log(Level.WARNING, "Interrupted while waiting for database writers to stop", e);
        } finally {
            // An accepted executor task may never have reached its body. Retire
            // unclaimed generic bodies and scoped entries before adapter teardown.
            // An already claimed write keeps its actual execution receipt.
            abortUnclaimedWrites();
            if (getPendingWriteTaskCount() != 0 || writeFailureObserved) {
                lastShutdownClean = false;
            }
            dataAdapter = null;
            destroyed = true;
        }
    }

    /** One tracked task retains parent-profile ordering and completes only after the batch commits. */
    protected CompletableFuture<Void> scheduleBackpackSaveWithCompletion(ScopeKey owner, BackpackInventoryBatch batch) {
        var key = new RecordKey(DataScope.BACKPACK_INVENTORY);
        key.addCondition(FieldKey.BACKPACK_ID, batch.backpackId());
        return scheduleWriteTaskWithCompletion(owner, key, () -> dataAdapter.saveBackpackInventory(batch), false);
    }

    protected void scheduleDeleteTask(ScopeKey scopeKey, RecordKey key, boolean forceScopeKey) {
        scheduleDeleteTaskWithCompletion(scopeKey, key, forceScopeKey);
    }

    protected CompletableFuture<Void> scheduleDeleteTaskWithCompletion(
            ScopeKey scopeKey, RecordKey key, boolean forceScopeKey) {
        return scheduleWriteTaskWithCompletion(
                scopeKey,
                key,
                () -> {
                    executeRecordDelete(key);
                },
                forceScopeKey);
    }

    protected void scheduleWriteTask(ScopeKey scopeKey, RecordKey key, RecordSet data, boolean forceScopeKey) {
        scheduleWriteTaskWithCompletion(scopeKey, key, data, forceScopeKey);
    }

    protected CompletableFuture<Void> scheduleWriteTaskWithCompletion(
            ScopeKey scopeKey, RecordKey key, RecordSet data, boolean forceScopeKey) {
        return scheduleWriteTaskWithCompletion(scopeKey, key, () -> executeRecordWrite(key, data), forceScopeKey);
    }

    protected void scheduleWriteTask(ScopeKey scopeKey, RecordKey key, Runnable task, boolean forceScopeKey) {
        scheduleWriteTaskWithCompletion(scopeKey, key, task, forceScopeKey);
    }

    /**
     * Queues a scoped write and returns the completion future for the exact queue
     * that accepted it.
     *
     * <p>Capturing the future while submission still owns the controller's
     * submission/scope locks avoids the race where a very fast queue can drain
     * and disappear before a caller asks for its completion state. Queue-level
     * completion is also safe when {@link QueuedWriteTask} compacts repeated
     * writes for the same record key.
     */
    protected CompletableFuture<Void> scheduleWriteTaskWithCompletion(
            ScopeKey scopeKey, RecordKey key, Runnable task, boolean forceScopeKey) {
        return submitScopedWrite(scopeKey, key, task, forceScopeKey, false).completion();
    }

    /**
     * Queues an uncompacted block parent write and reports the outcome of that exact runnable.
     *
     * <p>The existing queue-wide completion methods also report failures from other writes in the same queue. This
     * receipt is independent of those failures and settles only when its own write returns, throws, or is aborted
     * before execution. A thrown database error does not by itself prove that a transaction rolled back; callers
     * must retain their operation's recovery rules for ambiguous outcomes. This method does not reserve another
     * location, freeze a live owner, or authorize cache publication.
     */
    protected CompletableFuture<Void> scheduleBlockRecordWriteWithReceipt(
            ScopeKey scopeKey, RecordKey key, Runnable task) {
        return scheduleBlockRecordWriteWithExecutionReceipt(scopeKey, key, task).completion();
    }

    /**
     * Queues one block-parent write and exposes whether that entry was claimed for execution.
     *
     * <p>The receipt distinguishes positive cancellation before claim from a claimed body that throws, including one
     * that throws a cancellation exception itself. A returned body is an execution outcome, not independent proof of
     * database commit, world publication, or a recoverable relocation. Observers cannot cancel execution by altering
     * the receipt's dependent futures.
     */
    protected BlockRecordWriteReceipt scheduleBlockRecordWriteWithExecutionReceipt(
            ScopeKey scopeKey, RecordKey key, Runnable task) {
        if (key.getScope() != DataScope.BLOCK_RECORD) {
            throw new IllegalArgumentException("Individual write receipts require a block parent record");
        }
        return submitScopedWrite(scopeKey, key, task, true, true).receipt();
    }

    protected CompletableFuture<Void> scheduleBlockRecordWriteWithReceipt(
            ScopeKey scopeKey, RecordKey key, RecordSet data) {
        return scheduleBlockRecordWriteWithReceipt(scopeKey, key, () -> executeRecordWrite(key, data));
    }

    protected BlockRecordWriteReceipt scheduleBlockRecordWriteWithExecutionReceipt(
            ScopeKey scopeKey, RecordKey key, RecordSet data) {
        return scheduleBlockRecordWriteWithExecutionReceipt(scopeKey, key, () -> executeRecordWrite(key, data));
    }

    /**
     * Attempts an all-or-none, non-blocking admission fence for two exact block locations.
     * Existing queued, aborting and unknown-scope writes must have completely retired first.
     * The caller is responsible for holding this through durable SQL resolution and the final
     * cache/world publication. This gate does not fence block loaders or physical world events.
     */
    protected final Optional<EndpointWriteFence> tryFenceOrdinaryWriteEndpoints(String source, String target) {
        Objects.requireNonNull(source, "source");
        Objects.requireNonNull(target, "target");
        if (source.isBlank() || target.isBlank() || source.equals(target)) {
            throw new IllegalArgumentException("A write fence requires two distinct nonempty endpoints");
        }
        return tryFenceWriteEndpoints(new EndpointWriteFence(source, target));
    }

    /**
     * Single-endpoint checkpoints share network settlement's preparation and
     * pre-queue checks. Live ticks, transfers and menu access still require
     * separate owner coordination.
     */
    protected final Optional<EndpointWriteFence> tryFenceFuelCheckpointWrites(String location) {
        Objects.requireNonNull(location, "location");
        if (dataType != DataType.BLOCK_STORAGE || location.isBlank()) {
            throw new IllegalArgumentException("Fuel checkpoints require one exact block storage endpoint");
        }
        return tryFenceWriteEndpoints(new EndpointWriteFence(location, null));
    }

    /** All-or-none database admission only, not live block, ticker or menu ownership. */
    protected final Optional<EndpointWriteFence> tryFenceNetworkSettlementWrites(NetworkSettlementBatch batch) {
        Objects.requireNonNull(batch, "batch");
        if (dataType != DataType.BLOCK_STORAGE) {
            throw new IllegalArgumentException("Network settlement requires block storage");
        }
        return tryFenceWriteEndpoints(new EndpointWriteFence(batch));
    }

    /**
     * Additional controller-local writes that have not reached the database queue.
     * Called under the queue admission monitor: implementations must only inspect
     * concurrent indexes, never take another lock, drain work or load a block.
     * Unknown controllers must refuse checkpoint admission. A live caller must already
     * exclude new endpoint mutations, delayed submissions and retirement.
     */
    protected boolean hasPendingNetworkPreQueueWork(Set<String> endpoints) {
        return true;
    }

    /**
     * Register an ordinary inventory preparation before capturing any menu state.
     * A checkpoint fence and preparation for the same location cannot overlap.
     * The supplier runs outside writeSubmissionLock and must publish any queued
     * save before returning. This is not a live owner or menu mutation lock.
     */
    protected final <T> T withNetworkInventoryPreparation(String location, java.util.function.Supplier<T> prepare) {
        return withNetworkWritePreparation(location, prepare, "inventory");
    }

    /**
     * Excludes checkpoint admission from before an ordinary metadata cache mutation
     * through registration of its delayed or queued write. The callback runs outside the
     * admission monitor. Nested metadata and inventory preparations share the same counter.
     */
    protected final void withNetworkMetadataPreparation(String location, Runnable mutation) {
        Objects.requireNonNull(mutation, "mutation");
        withNetworkWritePreparation(
                location,
                () -> {
                    mutation.run();
                    return null;
                },
                "metadata");
    }

    /**
     * Refuse a physical retirement callback before its first side effect if a
     * checkpoint already owns this location. Retain preparation custody
     * across the entire callback, not only its eventual database submission.
     * This is not a mutex between ordinary lifecycle operations.
     */
    protected final boolean tryRunNetworkRetirementPreparation(String location, Runnable retire) {
        Objects.requireNonNull(retire, "retire");
        if (!tryBeginNetworkWritePreparation(location)) {
            return false;
        }
        try {
            retire.run();
            return true;
        } finally {
            endNetworkWritePreparation(location);
        }
    }

    /**
     * Reserve the support and its dependent before any callback can retire either
     * owner. A refusal on the dependent releases the support preparation without
     * running the callback. Ordinary lifecycle preparations are not mutual locks.
     */
    protected final boolean tryRunNetworkRetirementPreparation(String location, String dependent, Runnable retire) {
        Objects.requireNonNull(dependent, "dependent");
        Objects.requireNonNull(retire, "retire");
        if (dependent.equals(location)) {
            return tryRunNetworkRetirementPreparation(location, retire);
        }
        if (!tryBeginNetworkWritePreparation(location)) {
            return false;
        }
        try {
            return tryRunNetworkRetirementPreparation(dependent, retire);
        } finally {
            endNetworkWritePreparation(location);
        }
    }

    /**
     * All-or-none bulk retirement preparation, including unloaded database owners.
     * The affected predicate must be pure, bounded and use only the previously
     * known world/chunk identity. Never call Bukkit or acquire another lock
     * under the admission monitor. The callback runs OUTSIDE that monitor and
     * keeps settlement admission excluded through all cache and queue changes.
     */
    protected final boolean tryRunNetworkBulkRetirementPreparation(
            Predicate<String> affected, Runnable retire) {
        Objects.requireNonNull(affected, "affected");
        Objects.requireNonNull(retire, "retire");
        var preparation = new BulkRetirementPreparation(affected);
        synchronized (writeSubmissionLock) {
            checkDestroy();
            if (dataType != DataType.BLOCK_STORAGE) {
                throw new IllegalStateException("Bulk network retirement requires ordinary block storage");
            }
            for (var fence : endpointWriteFences) {
                if (fence.isCheckpoint() && preparation.intersects(fence.endpoints)) {
                    return false;
                }
            }
            networkBulkRetirementPreparations.add(preparation);
        }
        try {
            retire.run();
            return true;
        } finally {
            synchronized (writeSubmissionLock) {
                networkBulkRetirementPreparations.remove(preparation);
            }
        }
    }

    private static final class BulkRetirementPreparation {
        private final Predicate<String> affected;

        private BulkRetirementPreparation(Predicate<String> affected) {
            this.affected = affected;
        }

        private boolean intersects(Set<String> endpoints) {
            for (String endpoint : endpoints) {
                if (affected.test(endpoint)) {
                    return true;
                }
            }
            return false;
        }
    }

    // Called only under writeSubmissionLock. Bulk removal may affect an
    // unloaded block even if no currently cached owner handle exists.
    private boolean hasIntersectingBulkRetirement(Set<String> endpoints) {
        for (var preparation : networkBulkRetirementPreparations) {
            if (preparation.intersects(endpoints)) {
                return true;
            }
        }
        return false;
    }

    protected final <T> T withNetworkRetirementPreparation(String location, java.util.function.Supplier<T> retire) {
        return withNetworkWritePreparation(location, retire, "retirement");
    }

    private <T> T withNetworkWritePreparation(
            String location, java.util.function.Supplier<T> prepare, String ownerType) {
        Objects.requireNonNull(prepare, "prepare");
        if (!tryBeginNetworkWritePreparation(location)) {
            throw new IllegalStateException("Checkpoint has reserved this " + ownerType + " owner");
        }
        try {
            return prepare.get();
        } finally {
            endNetworkWritePreparation(location);
        }
    }

    private boolean tryBeginNetworkWritePreparation(String location) {
        Objects.requireNonNull(location, "location");
        synchronized (writeSubmissionLock) {
            checkDestroy();
            for (var fence : endpointWriteFences) {
                if (fence.isCheckpoint() && fence.endpoints.contains(location)) {
                    return false;
                }
            }
            networkWritePreparations.merge(location, 1, Math::addExact);
            return true;
        }
    }

    private void endNetworkWritePreparation(String location) {
        synchronized (writeSubmissionLock) {
            networkWritePreparations.compute(location, (key, count) -> count == 1 ? null : count - 1);
        }
    }

    // Only called under writeSubmissionLock.
    private boolean hasNetworkWritePreparation(Set<String> endpoints) {
        return endpoints.stream().anyMatch(networkWritePreparations::containsKey);
    }

    private Optional<EndpointWriteFence> tryFenceWriteEndpoints(EndpointWriteFence fence) {
        return tryFenceWriteEndpoints(fence, null);
    }

    // Recovery can share only its own unpublished load attempt. No checkpoint
    // writer, network batch or ordinary read can supply that exception.
    boolean hasPendingRestoreWork(Set<String> endpoints, Object recoveryHold) {
        return recoveryHold != null || hasPendingNetworkPreQueueWork(endpoints);
    }

    private Optional<EndpointWriteFence> tryFenceWriteEndpoints(EndpointWriteFence fence, Object recoveryHold) {
        return tryFenceWriteEndpoints(fence, recoveryHold, null);
    }

    private Optional<EndpointWriteFence> tryFenceWriteEndpoints(
            EndpointWriteFence fence, Object recoveryHold, EndpointWriteFence predecessor) {
        var endpoints = fence.endpoints;
        synchronized (writeSubmissionLock) {
            checkDestroy();
            if ((fence.isCheckpoint()
                            && (hasNetworkWritePreparation(endpoints)
                                    || hasIntersectingBulkRetirement(endpoints)
                                    || hasPendingRestoreWork(endpoints, recoveryHold)))
                    || !genericWriteTasks.isEmpty()
                    || hasIntersectingQueuedWork(scheduledWriteTasks.keySet(), endpoints)
                    || hasIntersectingQueuedWork(abortingWriteTasks.keySet(), endpoints)) {
                return Optional.empty();
            }
            for (var held : endpointWriteFences) {
                if (held != predecessor && !java.util.Collections.disjoint(held.endpoints, endpoints)) {
                    return Optional.empty();
                }
            }
            endpointWriteFences.add(fence);
            return Optional.of(fence);
        }
    }

    // Unknown-scope work may touch any endpoint; it cannot be ignored when establishing custody.
    private static boolean hasIntersectingQueuedWork(Set<ScopeKey> scopes, Set<String> endpoints) {
        for (var scope : scopes) {
            if (!(scope instanceof LocationKey location) || endpoints.contains(location.getLocationKey())) {
                return true;
            }
        }
        return false;
    }

    /** A non-transferable admission token; release refuses unresolved or in-flight writes. */
    protected final class EndpointWriteFence implements AutoCloseable {
        private final String source;
        private final String target;
        private final Set<String> endpoints;
        private boolean submitted;
        private int inFlightStagedWrites;
        private boolean uncertain;
        private boolean closed;
        private final NetworkSettlementBatch networkReservation;
        private Object checkpointPlan;
        private IDataSourceAdapter<?> checkpointAdapter;
        private boolean checkpointRetryAllowed;
        private FuelCheckpointWriteReceipt restoreReceipt;
        // Set only by the exact held recovery reader. No other writes can use
        // the load exception, even if they name the same block or revision.
        private FuelRestoreTicket promotedReader;
        private Object paymentHold;
        private boolean paymentEntered;

        private EndpointWriteFence(String source, String target) {
            this.source = source;
            this.target = target;
            this.endpoints = target == null ? Set.of(source) : Set.of(source, target);
            this.networkReservation = null;
        }

        private EndpointWriteFence(NetworkSettlementBatch batch) {
            this.source = batch.fuel().location();
            this.target = null;
            var locations = new HashSet<String>();
            locations.add(source);
            for (var account : batch.accounts()) {
                locations.add(account.location());
            }
            this.endpoints = Set.copyOf(locations);
            this.networkReservation = batch;
        }

        // Only ordinary relocation supplies a distinct target. Both single
        // fuel checkpoints and network batches must exclude owner writes.
        private boolean isCheckpoint() {
            return target == null;
        }

        private void requireFor(OrdinaryRelocationJournal.PreparedIntent prepared) {
            if (closed
                    || !endpointWriteFences.contains(this)
                    || !source.equals(prepared.intent().source())
                    || target == null
                    || !target.equals(prepared.intent().target())) {
                throw new IllegalStateException("Relocation write fence does not own both exact endpoints");
            }
        }

        private void requireFuelOwner(String location) {
            if (closed || !endpointWriteFences.contains(this)
                    || target != null || networkReservation != null || !source.equals(location)) {
                throw new IllegalStateException("Fuel write fence does not own the exact single endpoint");
            }
        }

        private boolean mayHaveExecuted() {
            if (paymentHold != null) return paymentEntered;
            return promotedReader == null || promotedReader.sqlEntered;
        }

        private void requireNetworkOwner(NetworkSettlementBatch batch) {
            if (closed || !endpointWriteFences.contains(this) || networkReservation != batch) {
                throw new IllegalStateException("Network write fence does not own the exact settlement plan");
            }
        }

        @Override
        public void close() {
            synchronized (writeSubmissionLock) {
                if (closed) {
                    return;
                }
                if (inFlightStagedWrites != 0 || uncertain) {
                    throw new IllegalStateException("Endpoint write fence still has unsettled database custody");
                }
                if (!endpointWriteFences.remove(this)) {
                    throw new IllegalStateException("Relocation write fence ownership changed");
                }
                closed = true;
            }
        }
    }

    // Checked only inside the same monitor used by ordinary, generic and direct write admission.
    private void requireWriteFenceAdmission(ScopeKey scopeKey, EndpointWriteFence admitted) {
        if (admitted != null) {
            if (admitted.closed
                    || !endpointWriteFences.contains(admitted)
                    || !(scopeKey instanceof LocationKey location)
                    || !admitted.endpoints.contains(location.getLocationKey())) {
                throw new IllegalStateException("Staged relocation writer lacks an owned endpoint fence");
            }
        }
        for (var held : endpointWriteFences) {
            if (held == admitted) {
                continue;
            }
            if (!(scopeKey instanceof LocationKey location) || held.endpoints.contains(location.getLocationKey())) {
                throw new IllegalStateException("An ordinary relocation has reserved this database write scope");
            }
        }
    }

    private void requireNoActiveWriteFences() {
        if (!endpointWriteFences.isEmpty()) {
            throw new IllegalStateException("An ordinary relocation has reserved unknown-scope database writes");
        }
    }

    private record ScopedWriteSubmission(
            CompletableFuture<Void> completion, BlockRecordWriteReceipt receipt, QueuedWriteTask queue) {}

    private ScopedWriteSubmission submitScopedWrite(
            ScopeKey scopeKey, RecordKey key, Runnable task, boolean forceScopeKey, boolean individualReceipt) {
        return submitScopedWrite(scopeKey, key, task, forceScopeKey, individualReceipt, null);
    }

    private ScopedWriteSubmission submitScopedWrite(
            ScopeKey scopeKey,
            RecordKey key,
            Runnable task,
            boolean forceScopeKey,
            boolean individualReceipt,
            EndpointWriteFence admitted) {
        checkDestroy();
        validateLiteralRecordKey(key);
        synchronized (writeSubmissionLock) {
            checkDestroy();
            requireWriteFenceAdmission(scopeKey, admitted);
            lock.lock(scopeKey);

            // log.info("schedule write scope [{}], key [{}]", scopeKey, key);

            try {
                checkDestroy();
                var scopeToUse = forceScopeKey ? scopeKey : key;
                if (abortingWriteTasks.containsKey(scopeKey) || abortingWriteTasks.containsKey(scopeToUse)) {
                    throw new IllegalStateException("Previous database write scope is still settling after abort");
                }
                var queuedTask = scheduledWriteTasks.get(scopeKey);
                if (queuedTask == null && scopeKey != scopeToUse) {
                    queuedTask = scheduledWriteTasks.get(scopeToUse);
                }

                if (queuedTask != null) {
                    var accepted = enqueueWrite(queuedTask, key, task, individualReceipt);
                    if (accepted != null) {
                        return accepted;
                    }
                }

                queuedTask = new QueuedWriteTask() {
                    @Override
                    protected void onSuccess() {
                        // Abort retirement owns cleanup through aggregate completion.
                        // The worker may have exited before discarded receipts settle.
                        if (!isAborted()) {
                            scheduledWriteTasks.remove(scopeToUse, this);
                        }
                    }

                    @Override
                    protected void onError(Throwable e) {
                        writeFailureObserved = true;
                        lastShutdownClean = false;
                        Slimefun.logger()
                                .log(
                                        Level.SEVERE,
                                        "[" + Thread.currentThread().getName()
                                                + "] Exception thrown while executing write task: ",
                                        e);
                    }
                };
                ScopedWriteSubmission completion = enqueueWrite(queuedTask, key, task, individualReceipt);
                scheduledWriteTasks.put(scopeToUse, queuedTask);

                try {
                    if (serialWriteExecutor != null && key.getScope().isSerial()) {
                        serialWriteExecutor.submit(queuedTask);
                    } else {
                        writeExecutor.submit(queuedTask);
                    }
                } catch (RejectedExecutionException failure) {
                    // Registration precedes executor admission. A rejected queue has no worker
                    // to drain it, so leaving it registered would trap every later save/retry.
                    scheduledWriteTasks.remove(scopeToUse, queuedTask);
                    queuedTask.abort();
                    writeFailureObserved = true;
                    lastShutdownClean = false;
                    throw failure;
                }

                return completion;
            } finally {
                lock.unlock(scopeKey);
            }
        }
    }

    private static ScopedWriteSubmission enqueueWrite(
            QueuedWriteTask queue, RecordKey key, Runnable task, boolean individualReceipt) {
        if (individualReceipt) {
            var receipt = queue.queueBlockRecordWithExecutionReceipt(key, task);
            return receipt == null ? null : new ScopedWriteSubmission(receipt.completion(), receipt, queue);
        }
        return queue.queue(key, task) ? new ScopedWriteSubmission(queue.getCompletionFuture(), null, queue) : null;
    }

    /**
     * Returns the completion state for the supplied scoped queue and every currently registered generic write.
     *
     * <p>This is a snapshot, not a permanent barrier: writes scheduled after this method releases the scope lock are
     * represented by a later queue and must be checked again before destructive cache eviction. Generic bodies have
     * unknown mutation scope and therefore intersect every location. A body may submit later scoped work; this snapshot
     * does not include that future work transitively.
     *
     * @param scopeKey the write scope to inspect
     * @return a future that completes when the currently registered scoped queue and generic bodies finish
     */
    protected CompletableFuture<Void> getCurrentWriteCompletion(ScopeKey scopeKey) {
        checkDestroy();
        synchronized (writeSubmissionLock) {
            checkDestroy();
            lock.lock(scopeKey);
            try {
                var completions = genericWriteCompletions();
                var task = scheduledWriteTasks.get(scopeKey);
                if (task != null) {
                    completions.add(task.getCompletionFuture());
                }
                var aborting = abortingWriteTasks.get(scopeKey);
                if (aborting != null && aborting != task) {
                    completions.add(aborting.getCompletionFuture());
                }
                return CompletableFuture.allOf(completions.toArray(CompletableFuture[]::new));
            } finally {
                lock.unlock(scopeKey);
            }
        }
    }

    /**
     * Returns a completion snapshot for matching scoped queues and every currently registered generic write.
     *
     * <p>The returned future represents only queues visible during this snapshot. Callers performing destructive cache
     * work must rescan before eviction so a write queued concurrently after this snapshot cannot be missed. Generic
     * scope is unknown and intersects every filter, including a filter that selects no scoped queue. Work submitted by
     * a generic body after this snapshot is not included transitively.
     *
     * @param scopeFilter selects write scopes to include in the snapshot
     * @return a future that completes after all matching scoped queues and generic bodies from this snapshot finish
     */
    protected CompletableFuture<Void> getCurrentWriteCompletion(Predicate<ScopeKey> scopeFilter) {
        checkDestroy();
        synchronized (writeSubmissionLock) {
            checkDestroy();
            var completions = genericWriteCompletions();
            scheduledWriteTasks.forEach((scope, task) -> {
                if (scopeFilter.test(scope)) {
                    completions.add(task.getCompletionFuture());
                }
            });
            abortingWriteTasks.forEach((scope, task) -> {
                if (scopeFilter.test(scope)) {
                    completions.add(task.getCompletionFuture());
                }
            });
            return CompletableFuture.allOf(completions.toArray(CompletableFuture[]::new));
        }
    }

    // Called only while the same monitor that admits and retires generic work is held.
    private ArrayList<CompletableFuture<Void>> genericWriteCompletions() {
        var completions = new ArrayList<CompletableFuture<Void>>();
        genericWriteTasks.forEach(task -> completions.add(task.completion()));
        return completions;
    }

    /**
     * Runs a short critical section only if no matching scoped queue or unknown-scope generic body is registered.
     * New write registration is held until the action returns.
     *
     * @param scopeFilter selects write scopes that would make the action unsafe
     * @param action cache work that must not schedule another write
     * @return whether the action ran with matching write scopes idle
     */
    protected boolean runIfWriteScopesIdle(Predicate<ScopeKey> scopeFilter, Runnable action) {
        checkDestroy();
        synchronized (writeSubmissionLock) {
            checkDestroy();
            if (!endpointWriteFences.isEmpty()
                    || !genericWriteTasks.isEmpty()
                    || scheduledWriteTasks.keySet().stream().anyMatch(scopeFilter)
                    || abortingWriteTasks.keySet().stream().anyMatch(scopeFilter)) {
                return false;
            }
            action.run();
            return true;
        }
    }

    /**
     * Runs a critical section only when every controller write queue and write executor is idle.
     *
     * <p>Both scoped and generic write submissions are held until the action returns. This is intended for rare
     * administrative storage maintenance that must not race a database mutation. If an executor is not a
     * {@link ThreadPoolExecutor}, the check fails closed.
     *
     * @param action maintenance work that must not schedule another write
     * @return whether the action ran while all writes were gated and idle
     */
    protected boolean runIfAllWriteWorkIdle(Runnable action) {
        checkDestroy();
        synchronized (writeSubmissionLock) {
            checkDestroy();
            if (!endpointWriteFences.isEmpty()
                    || !genericWriteTasks.isEmpty()
                    || !scheduledWriteTasks.isEmpty()
                    || !abortingWriteTasks.isEmpty()
                    || !isExecutorIdle(writeExecutor)
                    || !isExecutorIdle(serialWriteExecutor)) {
                return false;
            }
            action.run();
            return true;
        }
    }

    private boolean isExecutorIdle(ExecutorService executor) {
        if (executor == null) {
            return true;
        }
        if (executor instanceof ThreadPoolExecutor pool) {
            return pool.getActiveCount() == 0 && pool.getQueue().isEmpty();
        }
        return false;
    }

    /**
     * Returns a completion snapshot for every read currently queued or running on this controller's read executor.
     *
     * <p>This is a snapshot rather than a permanent barrier. Use {@link #runIfReadExecutorIdle(Runnable)} for the short
     * destructive critical section after the snapshot has completed.
     *
     * @return a future that completes when the currently visible read tasks have finished
     */
    protected CompletableFuture<Void> getCurrentReadCompletion() {
        checkDestroy();
        return readExecutor instanceof TrackedReadExecutor tracked
                ? tracked.snapshot()
                : CompletableFuture.completedFuture(null);
    }

    /**
     * Runs a short critical section only when the tracked read executor is idle and prevents new read submissions until
     * that section returns.
     *
     * <p>If a subclass replaced the standard read executor, this method fails closed and does not run the action.
     *
     * @param action cache work that must not submit another read task
     * @return whether the action ran while read submissions were gated
     */
    protected boolean runIfReadExecutorIdle(Runnable action) {
        checkDestroy();
        return readExecutor instanceof TrackedReadExecutor tracked && tracked.runIfIdle(action);
    }

    protected void checkDestroy() {
        if (destroyed || shuttingDown) {
            throw new IllegalStateException("Controller cannot be accessed while shutting down or after destruction.");
        }
    }

    protected <T> void invokeCallback(IAsyncReadCallback<T> callback, T result) {
        if (callback == null) {
            return;
        }

        Runnable cb;
        if (result == null) {
            cb = callback::onResultNotFound;
        } else {
            cb = () -> callback.onResult(result);
        }

        if (callback.runOnMainThread()) {
            Slimefun.runSync(cb);
        } else {
            callbackExecutor.submit(cb);
        }
    }

    protected void scheduleReadTask(Runnable run) {
        checkDestroy();
        readExecutor.submit(run);
    }

    protected void scheduleWriteTask(Runnable run) {
        scheduleWriteTaskWithCompletion(run);
    }

    /**
     * Admits a generic background write and returns a defensive receipt for that body's actual outcome.
     *
     * <p>The unknown mutation scope is registered before executor admission, including when the configured executor
     * uses a fallback thread. Executor admission and body execution happen outside the submission monitor, so an inline
     * executor cannot run database work or completion callbacks while holding it. Sequential callers still submit each
     * task before that call returns; this does not impose a global order on concurrent callers. Idle-gate actions retain
     * their existing no-write contract and must not call this method.
     *
     * <p>Completing or cancelling the returned future cannot cancel the body or retire its registration. A thrown
     * executor admission failure is preserved for legacy void callers. If the executor already claimed the body before
     * throwing, the retained receipt still reports its actual eventual result. Existing controller checks inside the
     * body remain in force during shutdown. This is not a transaction, scope reservation or transitive write barrier.
     */
    protected CompletableFuture<Void> scheduleWriteTaskWithCompletion(Runnable run) {
        checkDestroy();
        var task = new GenericWriteTask(Objects.requireNonNull(run, "Write task cannot be null"));
        synchronized (writeSubmissionLock) {
            checkDestroy();
            requireNoActiveWriteFences();
            genericWriteTasks.add(task);
        }
        try {
            writeExecutor.execute(task);
        } catch (RuntimeException | Error failure) {
            // An executor is permitted to have dispatched before reporting failure.
            // Only an unclaimed body can be safely aborted here.
            if (!task.abortBeforeClaim(failure)) {
                writeFailureObserved = true;
                lastShutdownClean = false;
            }
            throw failure;
        }
        return task.completion();
    }

    private void abortUnclaimedWrites() {
        abortUnclaimedGenericWrites();

        Map<ScopeKey, QueuedWriteTask> pending;
        synchronized (writeSubmissionLock) {
            pending = new HashMap<>(scheduledWriteTasks);
            pending.putAll(abortingWriteTasks);
        }
        for (var entry : pending.entrySet()) {
            var scope = entry.getKey();
            var task = entry.getValue();
            var completion = task.getCompletionFuture();
            // A queue aborted before run() has no onSuccess callback to remove
            // its registration. A claimed entry must remain tracked until its
            // actual body returns, even if shutdown has cancelled the queued tail.
            // Conditional removal cannot detach a later queue for the same scope.
            completion.whenComplete((unused, failure) -> {
                scheduledWriteTasks.remove(scope, task);
                abortingWriteTasks.remove(scope, task);
            });
            if (!completion.isDone()) {
                writeFailureObserved = true;
                lastShutdownClean = false;
                // QueuedWriteTask aborts only entries not claimed by next(). Its
                // receipt callbacks run outside both the admission and queue locks.
                task.abort();
            }
        }
    }

    private void abortUnclaimedGenericWrites() {
        List<GenericWriteTask> pending;
        synchronized (writeSubmissionLock) {
            pending = List.copyOf(genericWriteTasks);
        }
        // Completing a receipt can invoke caller continuations. Keep those
        // callbacks outside the admission monitor, including during shutdown.
        for (var task : pending) {
            task.abortBeforeClaim(
                    new CancellationException("Generic write was aborted before execution during shutdown"));
        }
    }

    /**
     * Direct adapter writes have unknown mutation scope just like generic queued bodies.
     * Register an already-claimed body before releasing admission, then execute on the
     * original caller thread. Shutdown must not cancel it as unstarted work.
     */
    private void runTrackedDirectWrite(Runnable body) {
        var task = new GenericWriteTask(Objects.requireNonNull(body, "Write task cannot be null"));
        synchronized (writeSubmissionLock) {
            checkDestroy();
            requireNoActiveWriteFences();
            task.state.set(GenericWriteState.CLAIMED);
            genericWriteTasks.add(task);
        }
        task.runClaimedDirect();
    }

    private enum GenericWriteState {
        QUEUED,
        CLAIMED,
        SETTLED
    }

    private final class GenericWriteTask implements Runnable {
        private final Runnable body;
        private final AtomicReference<GenericWriteState> state = new AtomicReference<>(GenericWriteState.QUEUED);
        private final CompletableFuture<Void> receipt = new CompletableFuture<>();

        private GenericWriteTask(Runnable body) {
            this.body = body;
        }

        private CompletableFuture<Void> completion() {
            return receipt.copy();
        }

        @Override
        public void run() {
            if (!state.compareAndSet(GenericWriteState.QUEUED, GenericWriteState.CLAIMED)) {
                return;
            }
            Throwable failure = null;
            try {
                body.run();
            } catch (Throwable thrown) {
                // The old ExecutorService.submit path captured Throwable in its
                // FutureTask. Keep that body-outcome behavior and report it here.
                failure = thrown;
            } finally {
                state.set(GenericWriteState.SETTLED);
                settle(failure);
            }
            if (failure != null) {
                logger.log(Level.SEVERE, "Exception thrown while executing generic database write task", failure);
            }
        }

        private void runClaimedDirect() {
            Throwable failure = null;
            try {
                body.run();
            } catch (Throwable thrown) {
                failure = thrown;
                // Preserve the exact synchronous caller-visible failure.
                throw thrown;
            } finally {
                state.set(GenericWriteState.SETTLED);
                settle(failure);
            }
        }

        private boolean abortBeforeClaim(Throwable failure) {
            if (!state.compareAndSet(GenericWriteState.QUEUED, GenericWriteState.SETTLED)) {
                return false;
            }
            settle(failure);
            return true;
        }

        private void settle(Throwable failure) {
            synchronized (writeSubmissionLock) {
                if (failure != null) {
                    writeFailureObserved = true;
                    lastShutdownClean = false;
                }
                genericWriteTasks.remove(this);
            }
            if (failure == null) {
                receipt.complete(null);
            } else {
                receipt.completeExceptionally(failure);
            }
        }
    }

    /** Keep the historical projection for adapters without inventory-specific reads. */
    final List<RecordSet> readInventoryParents(DataScope recordScope) {
        if (dataAdapter instanceof InventoryParentReader reader) {
            return reader.readInventoryParents(recordScope);
        }
        RecordKey key = new RecordKey(recordScope);
        key.addField(
                switch (recordScope) {
                    case BLOCK_RECORD -> FieldKey.LOCATION;
                    case UNIVERSAL_RECORD -> FieldKey.UNIVERSAL_UUID;
                    default -> throw new IllegalArgumentException("Unsupported inventory parent scope: " + recordScope);
                });
        key.addField(FieldKey.SLIMEFUN_ID);
        return getData(key);
    }

    protected List<RecordSet> getData(RecordKey key) {
        return getData(key, false);
    }

    protected List<RecordSet> getData(RecordKey key, boolean distinct) {
        validateLiteralRecordKey(key);
        return dataAdapter.getData(key, distinct);
    }

    protected void validateRecordKey(RecordKey key) {
        dataAdapter.validateRecordKey(key);
    }

    private void validateLiteralRecordKey(RecordKey key) {
        if (key.hasLiteralConditions()) {
            validateRecordKey(key);
        }
    }

    /**
     * Check capability before reserving or changing a live owner. The caller must
     * still fence both endpoints and use tracked background work for this store.
     */
    protected OrdinaryRelocationStore requireOrdinaryRelocationStore() {
        checkDestroy();
        if (dataAdapter instanceof OrdinaryRelocationStore store) {
            return store;
        }
        throw new UnsupportedOperationException("This storage adapter does not support verified ordinary relocation");
    }

    /**
     * Submit a durable intent as an uncompacted parent operation. This is only
     * valid after the controller has fenced both endpoints, drained their writers
     * and persisted the intent; this method does not establish those preconditions.
     */
    protected BlockRecordWriteReceipt submitStagedOrdinaryRelocation(
            OrdinaryRelocationJournal.PreparedIntent prepared, EndpointWriteFence fence) {
        Objects.requireNonNull(prepared, "prepared");
        Objects.requireNonNull(fence, "fence");
        requireOrdinaryRelocationStore();
        var intent = prepared.intent();
        var scope = new LocationKey(DataScope.NONE, intent.source());
        var key = new RecordKey(DataScope.BLOCK_RECORD);
        key.addCondition(FieldKey.LOCATION, intent.source());
        synchronized (writeSubmissionLock) {
            checkDestroy();
            // Check this controller's ownership before invoking methods on an inner-class token.
            // A foreign token's methods inspect its own controller, not this submission monitor.
            if (!endpointWriteFences.contains(fence)) {
                throw new IllegalStateException("Relocation write fence belongs to another or retired controller");
            }
            fence.requireFor(prepared);
            // One fence authorizes one directed relocation attempt, not a retry or another intent.
            // Even a returned or unclaimed outcome needs a new admission and journal reconciliation.
            if (fence.submitted) {
                throw new IllegalStateException("Relocation write fence has already admitted an intent");
            }
            fence.submitted = true;
            fence.inFlightStagedWrites++;
        }
        BlockRecordWriteReceipt receipt;
        try {
            receipt = submitScopedWrite(
                            scope,
                            key,
                            () -> {
                                // The same fence cannot be closed while the exact claimed body executes.
                                synchronized (writeSubmissionLock) {
                                    fence.requireFor(prepared);
                                }
                                try {
                                    prepared.requireStillPresent();
                                } catch (IOException failure) {
                                    throw new UncheckedIOException("Verified relocation journal unavailable", failure);
                                }
                                requireOrdinaryRelocationStore().relocateOrdinaryBlock(intent);
                            },
                            true,
                            true,
                            fence)
                    .receipt();
        } catch (RuntimeException | Error failure) {
            // A dispatch may have claimed the entry before reporting rejection.
            // Preserve both endpoint holds instead of guessing that nothing ran.
            synchronized (writeSubmissionLock) {
                fence.inFlightStagedWrites--;
                fence.uncertain = true;
            }
            throw failure;
        }
        receipt.outcome().whenComplete((outcome, failure) -> {
            synchronized (writeSubmissionLock) {
                fence.inFlightStagedWrites--;
                if (failure != null || outcome == null || outcome.state() == BlockRecordWriteReceipt.State.FAILED) {
                    fence.uncertain = true;
                }
            }
        });
        return receipt;
    }

    /**
     * Read on an existing database worker only. Acquire custody before SQL and transfer it
     * to a single owner-thread callback. The caller must already hold the live machine
     * offline and close the ticket if owner scheduling fails or is cancelled.
     */
    final FuelRestoreTicket readFuelRestore(
            String location, String chunk, String slimefunId, Map<String, String> expectedMetadata) {
        return readFuelRestore(location, chunk, slimefunId, expectedMetadata, null);
    }

    final FuelRestoreTicket readFuelRestore(
            String location,
            String chunk,
            String slimefunId,
            Map<String, String> expectedMetadata,
            Object recoveryHold) {
        if (dataType != DataType.BLOCK_STORAGE || Objects.requireNonNull(location).isBlank()
                || Objects.requireNonNull(chunk).isBlank() || Objects.requireNonNull(slimefunId).isBlank()) {
            throw new IllegalArgumentException("Missing fuel restore identity");
        }
        var expected = Map.copyOf(expectedMetadata);
        var fence = tryFenceWriteEndpoints(new EndpointWriteFence(location, null), recoveryHold)
                .orElseThrow(() -> new IllegalStateException("Fuel restore owner is busy"));
        try {
            var adapter = Objects.requireNonNull(dataAdapter, "storage adapter");
            var snapshot = adapter.readFuelCheckpoint(location, chunk, slimefunId);
            if (snapshot == null || !snapshot.isProvisioned() || snapshot.isRestoreClaimed()
                    || !expected.equals(snapshot.data())) {
                throw new IllegalStateException("Fuel restore metadata changed or is untracked");
            }
            var ticket = new FuelRestoreTicket(fence, adapter, chunk, slimefunId, snapshot, recoveryHold);
            synchronized (writeSubmissionLock) {
                if (!ticket.current()) {
                    throw new IllegalStateException("Fuel restore lost custody during SQL read");
                }
            }
            return ticket;
        } catch (RuntimeException | Error failure) {
            fence.close();
            throw failure;
        }
    }

    final class FuelRestoreTicket implements AutoCloseable {
        private final EndpointWriteFence fence;
        private final IDataSourceAdapter<?> adapter;
        private final String chunk;
        private final String slimefunId;
        private final FuelCheckpointBatch.State snapshot;
        private final Object recoveryHold;
        private Thread consumer;
        private FuelCheckpointBatch claim;
        private FuelCheckpointBatch suspension;
        private FuelCheckpointWriteReceipt pending;

        private FuelCheckpointBatch activePlan() {
            return suspension == null ? claim : suspension;
        }
        private boolean abandoned;
        private boolean transferring;
        private boolean transferred;
        // Monotonic across identical retries. A pre-SQL rejection must not
        // release a reservation that already had an uncertain SQL attempt.
        private boolean sqlEntered;

        private FuelRestoreTicket(
                EndpointWriteFence fence,
                IDataSourceAdapter<?> adapter,
                String chunk,
                String slimefunId,
                FuelCheckpointBatch.State snapshot,
                Object recoveryHold) {
            this.recoveryHold = recoveryHold;
            this.fence = fence;
            this.adapter = adapter;
            this.chunk = chunk;
            this.slimefunId = slimefunId;
            this.snapshot = snapshot;
        }

        // Called under writeSubmissionLock. No SQL or platform callbacks under the lock.
        private boolean current() {
            return !destroyed && !shuttingDown && dataAdapter == adapter && !fence.closed
                    && endpointWriteFences.contains(fence)
                    && !hasNetworkWritePreparation(fence.endpoints)
                    && !hasIntersectingBulkRetirement(fence.endpoints)
                    && !hasPendingRestoreWork(fence.endpoints, recoveryHold);
        }

        private boolean held() {
            synchronized (writeSubmissionLock) {
                return consumer == Thread.currentThread() && current();
            }
        }

        <T> T consume(
                ADataController controller,
                String location,
                String ownerChunk,
                String ownerId,
                BiFunction<FuelCheckpointBatch.State, BooleanSupplier, T> restore) {
            synchronized (writeSubmissionLock) {
                if (consumer != null || fence.closed || claim != null) {
                    throw new IllegalStateException("Fuel restore ticket already consumed");
                }
                consumer = Thread.currentThread();
            }
            try {
                if (controller != ADataController.this || !fence.source.equals(location)
                        || !chunk.equals(ownerChunk) || !slimefunId.equals(ownerId) || !held()) {
                    throw new IllegalStateException("Fuel restore owner or storage changed");
                }
                return restore.apply(snapshot, this::held);
            } finally {
                synchronized (writeSubmissionLock) {
                    consumer = null;
                    fence.close();
                }
            }
        }

        /**
         * Transfer the existing single-owner reservation without releasing and
         * reacquiring it. The region callback runs outside the admission lock.
         * Only the exact snapshot read by this ticket may be claimed.
         */
        CompletableFuture<FuelCheckpointBatch.CommitResult> submitClaim(
                Object expectedHold,
                BiFunction<FuelCheckpointBatch.State, BooleanSupplier, FuelCheckpointBatch> build) {
            synchronized (writeSubmissionLock) {
                if (recoveryHold == null || recoveryHold != expectedHold || consumer != null
                        || claim != null || fence.closed) {
                    throw new IllegalStateException("Fuel recovery reader cannot submit another claim");
                }
                consumer = Thread.currentThread();
            }
            try {
                if (!held()) {
                    throw new IllegalStateException("Fuel recovery lost storage ownership");
                }
                var proposed = Objects.requireNonNull(build.apply(snapshot, this::planning));
                synchronized (writeSubmissionLock) {
                    if (!current() || proposed.before() != snapshot || !proposed.after().isRestoreClaimed()
                            || !fence.source.equals(proposed.location()) || !chunk.equals(proposed.chunk())
                            || !slimefunId.equals(proposed.slimefunId())) {
                        throw new IllegalStateException("Fuel claim does not match its reserved snapshot");
                    }
                    claim = proposed;
                    fence.promotedReader = this;
                }
                pending = submitFencedFuelCheckpoint(claim, fence);
                return pending.confirmation();
            } finally {
                synchronized (writeSubmissionLock) {
                    consumer = null;
                    if (pending == null && !fence.uncertain && fence.inFlightStagedWrites == 0) {
                        fence.close();
                    }
                }
            }
        }

        private boolean planning() {
            synchronized (writeSubmissionLock) {
                return claim == null && consumer == Thread.currentThread() && current();
            }
        }

        // Reconcile only an uncertain submission with its original immutable
        // plan and adapter. A retry is never permission to activate a generator.
        CompletableFuture<FuelCheckpointBatch.CommitResult> reconcileClaim() {
            synchronized (writeSubmissionLock) {
                if (consumer != null || pending == null || !pending.confirmed.isCompletedExceptionally()
                        || !fence.uncertain || !fence.checkpointRetryAllowed || !current()) {
                    throw new IllegalStateException("No uncertain fuel claim eligible for reconciliation");
                }
                abandoned = true;
                consumer = Thread.currentThread();
            }
            try {
                pending = submitFencedFuelCheckpoint(activePlan(), fence);
                return pending.confirmation();
            } finally {
                synchronized (writeSubmissionLock) {
                    consumer = null;
                }
            }
        }

        /**
         * Only the one owner callback consuming a fresh claim may extend its
         * reservation. The old fence stays active until consumeClaim returns.
         * No queued write or other owner can slip between the two reservations.
         */
        EndpointWriteFence reservePayment(NetworkSettlementBatch batch, Object pinnedOwners) {
            synchronized (writeSubmissionLock) {
                if (consumer != Thread.currentThread() || !transferring || transferred || abandoned
                        || claim == null || claim.after() != batch.fuel().before()
                        || !fence.source.equals(batch.fuel().location()) || !chunk.equals(batch.fuel().chunk())
                        || !slimefunId.equals(batch.fuel().slimefunId())
                        || dataAdapter != adapter || fence.checkpointAdapter != adapter
                        || fence.closed || !endpointWriteFences.contains(fence) || fence.checkpointPlan != claim
                        || fence.uncertain || fence.inFlightStagedWrites != 0 || fence.restoreReceipt != null) {
                    throw new IllegalStateException("Payment does not own the original fuel claim");
                }
                var next = new EndpointWriteFence(batch);
                next.paymentHold = Objects.requireNonNull(pinnedOwners);
                next.checkpointAdapter = adapter;
                // The block controller has replaced its single load hold with the
                // exact group. Check all identities under the same queue monitor.
                var reserved = tryFenceWriteEndpoints(next, pinnedOwners, fence)
                        .orElseThrow(() -> new IllegalStateException("Network participant is busy"));
                transferred = true;
                return reserved;
            }
        }

        boolean consumeClaim(BiFunction<FuelCheckpointBatch, BooleanSupplier, Boolean> admit) {
            return consumeClaim(admit, false, false);
        }

        // Only rotate an unchanged suspension. No caller-supplied next plan,
        // energy payment or second admission is possible on this path.
        CompletableFuture<FuelCheckpointBatch> suspendClaim(
                BiFunction<FuelCheckpointBatch, BooleanSupplier, Boolean> visit, boolean base64) {
            if (!consumeClaim(visit, true, base64)) {
                throw new IllegalStateException("No current native fuel suspension");
            }
            return pending.confirmation().thenApply(result -> {
                if (result != FuelCheckpointBatch.CommitResult.COMMITTED) {
                    throw new IllegalStateException("Native suspension requires a fresh durable acknowledgement");
                }
                return suspension;
            });
        }

        private boolean consumeClaim(
                BiFunction<FuelCheckpointBatch, BooleanSupplier, Boolean> admit, boolean suspend, boolean base64) {
            synchronized (writeSubmissionLock) {
                if (consumer != null || abandoned || pending == null || !current()
                        || !tryConsumeRestoreClaim(claim, fence, pending)) {
                    return false;
                }
                consumer = Thread.currentThread();
            }
            boolean submitted = false;
            try {
                transferring = !suspend;
                if (!admit.apply(claim, this::held)) {
                    return false;
                }
                if (suspend) {
                    var next = claim.suspendRestore(java.util.UUID.randomUUID(), base64);
                    synchronized (writeSubmissionLock) {
                        if (!current() || abandoned || fence.checkpointPlan != claim || suspension != null
                                || fence.uncertain || fence.inFlightStagedWrites != 0 || fence.restoreReceipt != null) {
                            throw new IllegalStateException("Fuel owner changed before suspension");
                        }
                        // Keep the original reservation and adapter with no
                        // unfenced gap between admission and suspension.
                        suspension = next;
                        fence.checkpointPlan = next;
                        fence.checkpointRetryAllowed = true;
                        sqlEntered = false;
                    }
                    pending = submitFencedFuelCheckpoint(next, fence);
                    submitted = true;
                }
                return true;
            } finally {
                synchronized (writeSubmissionLock) {
                    transferring = false;
                    consumer = null;
                    if (!submitted && !fence.uncertain && fence.inFlightStagedWrites == 0) {
                        fence.close();
                    }
                }
            }
        }

        @Override
        public void close() {
            synchronized (writeSubmissionLock) {
                if (consumer != null) {
                    throw new IllegalStateException("Fuel restore callback is still running");
                }
                abandoned = true;
                if (pending != null && !pending.confirmed.isDone()) {
                    // Cancellation disarms the callback immediately. Never release
                    // the reservation underneath a running SQL statement.
                    pending.confirmed.whenComplete((result, error) -> {
                        synchronized (writeSubmissionLock) {
                            if (!fence.uncertain && fence.inFlightStagedWrites == 0) {
                                fence.close();
                            }
                        }
                    });
                    return;
                }
                fence.close();
            }
        }
    }

    /** Exact queue outcome plus independent readback and settled custody. */
    protected static final class FuelCheckpointWriteReceipt {
        private final BlockRecordWriteReceipt execution;
        private final CompletableFuture<FuelCheckpointBatch.CommitResult> confirmed;

        private FuelCheckpointWriteReceipt(
                BlockRecordWriteReceipt execution,
                CompletableFuture<FuelCheckpointBatch.CommitResult> confirmed) {
            this.execution = execution;
            this.confirmed = confirmed;
        }

        public BlockRecordWriteReceipt execution() {
            return execution;
        }

        public CompletableFuture<FuelCheckpointBatch.CommitResult> confirmation() {
            return confirmed.copy();
        }
    }

    /**
     * Execute a prequalified immutable fuel plan using the uncompacted parent
     * queue. Commit alone is insufficient: independently read back the exact
     * reserved metadata and inventory under the same database fence. A settled
     * ambiguous execution can retry only the identical plan object. Submission
     * failure without an exact receipt retains custody and forbids live retry.
     * Caller futures cannot release custody. The owner controller must exclude
     * all delayed writers and live mutations and complete owner-side publication
     * before explicitly closing the fence.
     */
    protected final FuelCheckpointWriteReceipt submitFencedFuelCheckpoint(
            FuelCheckpointBatch batch, EndpointWriteFence fence) {
        Objects.requireNonNull(batch, "batch");
        Objects.requireNonNull(fence, "fence");
        var receipt = submitFencedCheckpoint(
                batch, batch.location(), fence, () -> fence.requireFuelOwner(batch.location()), adapter -> {
                    var committed = Objects.requireNonNull(adapter.commitFuelCheckpoint(batch));
                    var observed = adapter.readFuelCheckpoint(batch.location(), batch.chunk(), batch.slimefunId());
                    if (observed == null || !batch.after().matches(observed.data(), observed.inventory())) {
                        throw new IllegalStateException("Fuel checkpoint did not match exact stored readback");
                    }
                    return committed;
                });
        var result = new FuelCheckpointWriteReceipt(receipt.execution(), receipt.confirmed());
        if (batch.after().isRestoreClaimed()) {
            synchronized (writeSubmissionLock) {
                fence.restoreReceipt = result;
            }
        }
        return result;
    }

    /**
     * Consume storage admission once under the original fence. An idempotent
     * retry can establish what is stored, but cannot prove a prior callback
     * never ran. Keep those owners offline for explicit reconciliation.
     * Caller must separately hold the live owner through publication.
     */
    final boolean tryConsumeRestoreClaim(
            FuelCheckpointBatch claim, EndpointWriteFence fence, FuelCheckpointWriteReceipt receipt) {
        Objects.requireNonNull(receipt, "receipt");
        synchronized (writeSubmissionLock) {
            checkDestroy();
            if (!endpointWriteFences.contains(fence) || fence.closed || fence.restoreReceipt != receipt
                    || fence.checkpointPlan != claim || fence.checkpointAdapter != dataAdapter
                    || fence.uncertain || fence.inFlightStagedWrites != 0
                    || !claim.after().isRestoreClaimed() || receipt.confirmed.isCompletedExceptionally()
                    || receipt.confirmed.getNow(null) != FuelCheckpointBatch.CommitResult.COMMITTED
                    || hasCheckpointConflict(fence, claim)) {
                return false;
            }
            fence.restoreReceipt = null;
            return true;
        }
    }

    /** The same database custody contract, across every participant in an immutable network plan. */
    protected final NetworkSettlementWriteReceipt submitFencedNetworkSettlement(
            NetworkSettlementBatch batch, EndpointWriteFence fence) {
        Objects.requireNonNull(batch, "batch");
        Objects.requireNonNull(fence, "fence");
        var receipt = submitFencedCheckpoint(
                batch, batch.fuel().location(), fence, () -> fence.requireNetworkOwner(batch), adapter -> {
                    if (fence.paymentHold != null) {
                        return commitClaimPayment(adapter, batch, fence);
                    }
                    var committed = Objects.requireNonNull(adapter.commitNetworkSettlement(batch));
                    if (adapter.inspectNetworkSettlement(batch) != NetworkSettlementBatch.StoredState.AFTER) {
                        throw new IllegalStateException("Network settlement did not match exact stored readback");
                    }
                    return committed;
                });
        return new NetworkSettlementWriteReceipt(receipt.execution(), receipt.confirmed());
    }

    // A stale receiver or a failed preflight cannot have consumed the claim.
    // If the commit reply is lost, inspect the identical transaction once.
    // Never resend a payment or classify reconciliation as a fresh credit.
    private NetworkSettlementBatch.CommitResult commitClaimPayment(
            IDataSourceAdapter<?> adapter, NetworkSettlementBatch batch, EndpointWriteFence fence) {
        if (adapter.inspectNetworkSettlement(batch) != NetworkSettlementBatch.StoredState.BEFORE) {
            throw new IllegalStateException("Expected an unpaid network settlement");
        }
        synchronized (writeSubmissionLock) {
            if (adapter != dataAdapter || fence.paymentEntered || hasCheckpointConflict(fence, batch)) {
                throw new IllegalStateException("Network owner changed before payment");
            }
            fence.paymentEntered = true;
        }
        try {
            var committed = Objects.requireNonNull(adapter.commitNetworkSettlement(batch));
            if (adapter.inspectNetworkSettlement(batch) != NetworkSettlementBatch.StoredState.AFTER) {
                throw new IllegalStateException("Could not confirm fuel payment");
            }
            return committed;
        } catch (RuntimeException failure) {
            NetworkSettlementBatch.StoredState stored;
            try {
                stored = Objects.requireNonNull(adapter.inspectNetworkSettlement(batch));
            } catch (RuntimeException uncertain) {
                if (uncertain != failure) failure.addSuppressed(uncertain);
                throw failure;
            }
            if (stored == NetworkSettlementBatch.StoredState.AFTER) {
                return NetworkSettlementBatch.CommitResult.ALREADY_COMMITTED;
            }
            synchronized (writeSubmissionLock) {
                if (adapter == dataAdapter) fence.paymentEntered = false;
            }
            throw failure;
        }
    }

    protected static final class NetworkSettlementWriteReceipt {
        private final BlockRecordWriteReceipt execution;
        private final CompletableFuture<NetworkSettlementBatch.CommitResult> confirmed;

        private NetworkSettlementWriteReceipt(
                BlockRecordWriteReceipt execution, CompletableFuture<NetworkSettlementBatch.CommitResult> confirmed) {
            this.execution = execution;
            this.confirmed = confirmed;
        }

        public BlockRecordWriteReceipt execution() {
            return execution;
        }

        public CompletableFuture<NetworkSettlementBatch.CommitResult> confirmation() {
            return confirmed.copy();
        }
    }

    private record FencedWriteReceipt<T>(BlockRecordWriteReceipt execution, CompletableFuture<T> confirmed) {}

    // Under writeSubmissionLock at queue admission, worker execution and
    // receipt consumption. The held read exception is specific to one plan.
    private boolean hasCheckpointConflict(EndpointWriteFence fence, Object batch) {
        if (fence.promotedReader != null) {
            return fence.promotedReader.activePlan() != batch || !fence.promotedReader.current();
        }
        return hasNetworkWritePreparation(fence.endpoints) || hasIntersectingBulkRetirement(fence.endpoints)
                || (fence.paymentHold == null ? hasPendingNetworkPreQueueWork(fence.endpoints)
                        : hasPendingRestoreWork(fence.endpoints, fence.paymentHold));
    }

    private <T> FencedWriteReceipt<T> submitFencedCheckpoint(
            Object batch, String location, EndpointWriteFence fence, Runnable requireOwner,
            Function<IDataSourceAdapter<?>, T> commitAndVerify) {
        var scope = new LocationKey(DataScope.NONE, location);
        var key = new RecordKey(DataScope.BLOCK_RECORD);
        key.addCondition(FieldKey.LOCATION, location);
        IDataSourceAdapter<?> adapter;
        synchronized (writeSubmissionLock) {
            checkDestroy();
            if (dataType != DataType.BLOCK_STORAGE || !endpointWriteFences.contains(fence)) {
                throw new IllegalStateException("Checkpoint write fence belongs to another or retired controller");
            }
            requireOwner.run();
            if (fence.isCheckpoint() && hasCheckpointConflict(fence, batch)) {
                throw new IllegalStateException("Checkpoint has pending pre-queue owner writes");
            }
            if (fence.inFlightStagedWrites != 0
                    || (fence.submitted && (!fence.checkpointRetryAllowed || fence.checkpointPlan != batch))
                    || hasIntersectingQueuedWork(scheduledWriteTasks.keySet(), fence.endpoints)
                    || hasIntersectingQueuedWork(abortingWriteTasks.keySet(), fence.endpoints)) {
                throw new IllegalStateException("Checkpoint write is already admitted or not settled");
            }
            adapter = Objects.requireNonNull(dataAdapter, "storage adapter");
            if ((fence.submitted || fence.paymentHold != null) && fence.checkpointAdapter != adapter) {
                throw new IllegalStateException("Checkpoint retry cannot change storage adapter");
            }
            fence.checkpointPlan = batch;
            fence.checkpointAdapter = adapter;
            fence.submitted = true;
            fence.checkpointRetryAllowed = false;
            fence.inFlightStagedWrites++;
        }
        var result = new AtomicReference<T>();
        var confirmed = new CompletableFuture<T>();
        ScopedWriteSubmission submission;
        try {
            submission = submitScopedWrite(
                            scope,
                            key,
                            () -> {
                                synchronized (writeSubmissionLock) {
                                    requireOwner.run();
                                    if (dataAdapter != adapter || fence.checkpointPlan != batch) {
                                        throw new IllegalStateException("Checkpoint storage custody changed");
                                    }
                                    // Recheck known delayed/inventory work at the actual
                                    // SQL execution boundary, not just submission. This
                                    // does not fence NEW live tick/menu writes after
                                    // this check; the owning coordinator must do that.
                                    if (fence.isCheckpoint() && hasCheckpointConflict(fence, batch)) {
                                        throw new IllegalStateException(
                                                "Checkpoint gained pre-queue owner writes before SQL claim");
                                    }
                                    if (fence.promotedReader != null) {
                                        fence.promotedReader.sqlEntered = true;
                                    }
                                }
                                var committed = Objects.requireNonNull(commitAndVerify.apply(adapter));
                                if (dataAdapter != adapter) {
                                    throw new IllegalStateException("Checkpoint storage adapter changed during readback");
                                }
                                result.set(committed);
                            },
                            true,
                            true,
                            fence);
        } catch (RuntimeException | Error failure) {
            synchronized (writeSubmissionLock) {
                fence.inFlightStagedWrites--;
                // Executor rejection aborts and unregisters the queue before
                // returning. An earlier SQL attempt still requires recovery.
                fence.uncertain = !(failure instanceof RejectedExecutionException)
                        || fence.mayHaveExecuted();
                fence.checkpointRetryAllowed = false;
            }
            throw failure;
        }
        var receipt = submission.receipt();
        var completed = receipt.outcome();
        if (fence.promotedReader != null || fence.paymentHold != null) {
            // A held claim or its suspension can immediately submit another
            // transaction from a dependent callback. The per-entry outcome is
            // published before onSuccess removes the queue. Wait for that exact
            // queue to drain, including its failed path, without blocking a worker.
            // Only the entry's own outcome determines execution and SQL custody.
            completed = completed.thenCombine(
                    submission.queue().getCompletionFuture().handle((unused, error) -> null),
                    (outcome, unused) -> outcome);
        }
        completed.whenComplete((outcome, failure) -> {
            var commit = result.get();
            boolean verified;
            synchronized (writeSubmissionLock) {
                verified = failure == null && outcome != null
                        && outcome.state() == BlockRecordWriteReceipt.State.RETURNED && commit != null
                        && dataAdapter == adapter && endpointWriteFences.contains(fence)
                        && !fence.closed && fence.checkpointPlan == batch
                        && (fence.paymentHold == null || !hasCheckpointConflict(fence, batch));
                fence.inFlightStagedWrites--;
                if (verified) {
                    fence.uncertain = false;
                    fence.checkpointRetryAllowed = false;
                } else {
                    if (failure != null || outcome == null
                            || (outcome.state() != BlockRecordWriteReceipt.State.NOT_EXECUTED
                                    && fence.mayHaveExecuted())) {
                        fence.uncertain = true;
                    }
                    fence.checkpointRetryAllowed = failure == null && outcome != null;
                }
            }
            // Publish only after bookkeeping and outside the admission monitor.
            if (verified) {
                confirmed.complete(commit);
            } else {
                Throwable cause = failure != null ? failure : outcome == null ? null : outcome.failure();
                confirmed.completeExceptionally(cause == null
                        ? new IllegalStateException("Checkpoint confirmation unavailable")
                        : cause);
            }
        });
        return new FencedWriteReceipt<>(receipt, confirmed);
    }

    /** Executes only inside a tracked writer task; the adapter must provide the atomic contract. */
    protected void migrateBlockToUniversal(BlockStorageMigration migration) {
        checkDestroy();
        dataAdapter.migrateBlockToUniversal(migration);
    }

    protected void setData(RecordKey key, RecordSet data) {
        runTrackedDirectWrite(() -> executeRecordWrite(key, data));
    }

    private void executeRecordWrite(RecordKey key, RecordSet data) {
        validateLiteralRecordKey(key);
        dataAdapter.setData(key, data);
    }

    protected void deleteData(RecordKey key) {
        runTrackedDirectWrite(() -> executeRecordDelete(key));
    }

    private void executeRecordDelete(RecordKey key) {
        validateLiteralRecordKey(key);
        dataAdapter.deleteData(key);
    }

    protected void abortScopeTask(ScopeKey key) {
        QueuedWriteTask task;
        synchronized (writeSubmissionLock) {
            task = scheduledWriteTasks.get(key);
            if (task == null) {
                return;
            }
            // Transfer under the same monitor used by scoped admission and idle
            // gates. Publish the hold before detaching the ordinary registration.
            abortingWriteTasks.put(key, task);
            scheduledWriteTasks.remove(key, task);
        }
        // Aborting may complete individual receipts inline. Never invoke their
        // continuations under the admission monitor. A late completion cannot
        // remove a different queue registered for the same scope.
        task.getCompletionFuture().whenComplete((unused, failure) -> abortingWriteTasks.remove(key, task));
        task.abort();
    }

    public int getPendingWriteTaskCount() {
        // A held write fence is unsettled custody even if its scoped queue is currently empty.
        synchronized (writeSubmissionLock) {
            return scheduledWriteTasks.size()
                    + abortingWriteTasks.size()
                    + genericWriteTasks.size()
                    + endpointWriteFences.size();
        }
    }

    public boolean isShuttingDown() {
        return shuttingDown;
    }

    public boolean isDestroyed() {
        return destroyed;
    }

    public boolean wasLastShutdownClean() {
        return lastShutdownClean;
    }

    final void recordCheckpointFailure() {
        writeFailureObserved = true;
        lastShutdownClean = false;
    }

    boolean hasObservedWriteFailure() {
        return writeFailureObserved;
    }

    public final DataType getDataType() {
        return dataType;
    }
}
