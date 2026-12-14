package com.xzavier0722.mc.plugin.slimefun4.storage.controller;

import java.util.Map;
import java.util.Optional;
import java.util.WeakHashMap;
import java.util.concurrent.ConcurrentHashMap;
import javax.annotation.Nullable;
import javax.annotation.ParametersAreNonnullByDefault;
import lombok.Getter;

/**
 * Base container for Slimefun-specific data, including its item identity and pending-removal state.
 *
 * <p>Mutation and cancellation share this container's monitor with synchronized addon overrides
 * and virtual replay calls. Reads stay lock-free because delayed persistence can read under its own lock.
 *
 * @author NoRainCity
 * @see ADataController
 */
public abstract class ASlimefunDataContainer extends ADataContainer {
    @Getter
    private final String sfId;

    @Getter
    private volatile boolean pendingRemove = false;

    // Weak ownership avoids retaining containers that are permanently removed. An empty value
    // represents a pending deletion, not an absent change or an empty persisted string.
    private static final WeakHashMap<ASlimefunDataContainer, Map<String, Optional<String>>> capturedPendingRemoveData =
            new WeakHashMap<>();

    protected void setWhilePendingRemove(String key, @Nullable String value) {
        synchronized (this) {
            if (pendingRemove && canMutateData()) {
                Map<String, Optional<String>> map;
                synchronized (capturedPendingRemoveData) {
                    map = capturedPendingRemoveData.computeIfAbsent(this, (k) -> new ConcurrentHashMap<>());
                }
                map.put(key, Optional.ofNullable(value));
            }
        }
    }

    public void setPendingRemove(boolean val) {
        synchronized (this) {
            if (val) {
                pendingRemove = true;
            } else {
                if (!canMutateData()) {
                    // An obsolete owner cannot replay into its successor. Discard its captured
                    // changes without changing cached values, the removal flag or persistence.
                    synchronized (capturedPendingRemoveData) {
                        capturedPendingRemoveData.remove(this);
                    }
                    return;
                }
                withDataMutation(() -> {
                    // Replay changes only when removal is cancelled. Permanently removed containers
                    // stay weakly owned and never write their captured changes back to storage.
                    pendingRemove = false;
                    Map<String, Optional<String>> map;
                    synchronized (capturedPendingRemoveData) {
                        map = capturedPendingRemoveData.remove(this);
                    }
                    if (map != null) {
                        for (var entry : map.entrySet()) {
                            // A virtual setData override can retire this owner reentrantly during
                            // replay. The remaining entries must not mutate or submit after that.
                            if (!canMutateData()) {
                                return;
                            }
                            if (entry.getValue().isPresent()) {
                                setData(entry.getKey(), entry.getValue().get());
                            } else {
                                // removeData already removed the cached value. Calling it again could
                                // skip the database update, so explicitly submit the retained deletion.
                                // Clear any value supplied by a load that completed while removal waited.
                                removeCacheInternal(entry.getKey());
                                scheduleUpdateData(entry.getKey());
                            }
                        }
                    }
                });
            }
        }
    }

    @ParametersAreNonnullByDefault
    public void setData(String key, String val) {
        synchronized (this) {
            if (!canMutateData()) {
                return;
            }
            withDataMutation(() -> {
                checkData();
                setCacheInternal(key, val, true);
                if (isPendingRemove()) {
                    // Do not save removed or virtual block data unless removal is later cancelled.
                    setWhilePendingRemove(key, val);
                    return;
                } else {
                    scheduleUpdateData(key);
                }
            });
        }
    }

    @ParametersAreNonnullByDefault
    public void removeData(String key) {
        synchronized (this) {
            if (!canMutateData()) {
                return;
            }
            withDataMutation(() -> {
                if (removeCacheInternal(key) != null || !isDataLoaded()) {
                    if (isPendingRemove()) {
                        setWhilePendingRemove(key, null);
                    } else {
                        scheduleUpdateData(key);
                    }
                }
            });
        }
    }

    @ParametersAreNonnullByDefault
    public abstract void scheduleUpdateData(String key);

    /**
     * Checks this owner's admission before a cached mutation or pending-removal replay begins.
     *
     * <p>Called with this container's monitor held. Implementations must not load data, invoke callbacks or acquire
     * persistence locks. The default preserves mutation behavior for universal and custom containers.
     */
    protected boolean canMutateData() {
        return true;
    }

    /**
     * Runs an admitted cache mutation and its write registration under the container monitor.
     * Ordinary block owners additionally reserve the network pre-queue admission boundary.
     * Universal and custom containers retain their existing behavior.
     */
    protected void withDataMutation(Runnable mutation) {
        mutation.run();
    }

    public ASlimefunDataContainer(String key, String sfId) {
        super(key);
        this.sfId = sfId;
    }

    public ASlimefunDataContainer(String key, ADataContainer other, String sfId) {
        super(key, other);
        this.sfId = sfId;
    }

    protected ASlimefunDataContainer(String key, ADataContainer other, String sfId, boolean copyData) {
        super(key, other, copyData);
        this.sfId = sfId;
    }
}
