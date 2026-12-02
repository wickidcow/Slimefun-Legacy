package io.github.thebusybiscuit.slimefun4.core.services.stability;

import io.github.thebusybiscuit.slimefun4.api.items.SlimefunItem;
import io.github.thebusybiscuit.slimefun4.core.services.scheduling.SlimefunScheduler;
import io.github.thebusybiscuit.slimefun4.core.services.scheduling.TaskHandle;
import io.github.thebusybiscuit.slimefun4.implementation.Slimefun;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;
import java.util.function.LongSupplier;
import java.util.function.Supplier;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.NamespacedKey;
import org.bukkit.World;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;
import org.bukkit.persistence.PersistentDataType;

/**
 * Opt-in, read-only identity observations. Event-discovered sources share the same
 * single in-flight owner task and bounded slice as ordinary online player storage.
 * Observations do not establish historical producers or authorize repairs.
 */
public final class LiveItemIdentityMonitor {

    private static final int STORAGE_SLOTS = 36;
    private static final int MAX_PLAYERS = 128;
    private static final int MAX_TARGETS = 128;
    private static final int MAX_TARGET_SLOTS = 54;
    private static final int MAX_ITEM_LABELS = 128;
    private static final int MAX_ADDON_LABELS = 64;
    private static final int MAX_STACK_BYTES = 256 * 1024;
    private static final long SLICE_NANOS = 2_000_000L;
    private static final long TARGET_NANOS = 60_000_000_000L;
    private static final long PERIOD_TICKS = 4L;
    private static final NamespacedKey ITEM_ID = new NamespacedKey("slimefun", "slimefun_item");

    public enum Source {
        PLAYER_STORAGE,
        ACCESSED_CONTAINER,
        DROPPED_ITEM,
        MACHINE_MENU
    }

    public enum Observation {
        EMPTY,
        NOT_SLIMEFUN,
        UNKNOWN_ID,
        MATCH,
        PRESENTATION_ONLY_CANDIDATE,
        BLANK_LORE_LAYOUT_DIFFERENCE,
        OTHER_DIFFERENCE,
        UNAVAILABLE
    }

    /** Retains the existing public snapshot shape for consumers of the player monitor. */
    public record Snapshot(
            boolean running,
            int slotsPerSlice,
            long completedPlayerPasses,
            long completedRounds,
            int playersOutsideCapacity,
            long unavailablePlayers,
            long schedulingFailures,
            Map<Observation, Long> observations) {}

    public record SourceStats(
            Map<Observation, Long> observations,
            long completedPasses,
            int retainedTargets,
            long unavailableTargets,
            long schedulingFailures,
            long capacityRejections,
            long expiredTargets) {}

    /** Labels identify the current registry owner, never the item's historical producer. */
    public record SourceSnapshot(
            boolean running,
            Set<Source> enabledSources,
            Map<Source, SourceStats> sources,
            Map<String, Long> registeredItems,
            Map<String, Long> registeredAddons,
            long itemsOutsideCapacity,
            long addonsOutsideCapacity) {}

    /**
     * Package-private adapters admit already-accessed sources. The first four methods
     * return captured metadata only; size/item/isCurrent run exclusively on the owner.
     * Exactly one owner is required, and identity is compared by reference.
     */
    interface Target {
        Source source();

        Object identity();

        default Entity entityOwner() {
            return null;
        }

        default Location locationOwner() {
            return null;
        }

        int size();

        ItemStack item(int slot);

        boolean isCurrent();
    }

    /** Physical wrappers can be recreated on each open; only this trusted key has value equality. */
    record SourceLocationKey(World world, int blockX, int blockY, int blockZ) {
        @Override
        public boolean equals(Object other) {
            return other instanceof SourceLocationKey key
                    && world == key.world
                    && blockX == key.blockX
                    && blockY == key.blockY
                    && blockZ == key.blockZ;
        }

        @Override
        public int hashCode() {
            int hash = System.identityHashCode(world);
            hash = 31 * hash + blockX;
            hash = 31 * hash + blockY;
            return 31 * hash + blockZ;
        }
    }

    private final Supplier<SlimefunScheduler> schedulers;
    private final Supplier<? extends Collection<? extends Player>> onlinePlayers;
    private final Function<String, ItemStack> templates;
    private final Function<String, String> addonNames;
    private final LongSupplier nanoTime;
    private final AtomicReference<Session> active = new AtomicReference<>();
    // A running old session retains this lease across stop/start until its owner callback returns.
    private final AtomicReference<Work> lease = new AtomicReference<>();
    private volatile Session last;

    public LiveItemIdentityMonitor() {
        this(
                Slimefun::getSchedulerService,
                Bukkit::getOnlinePlayers,
                id -> {
                    SlimefunItem registered = SlimefunItem.getById(id);
                    return registered == null ? null : registered.getItem();
                },
                id -> {
                    SlimefunItem registered = SlimefunItem.getById(id);
                    return registered == null ? null : registered.getAddon().getName();
                },
                System::nanoTime);
    }

    LiveItemIdentityMonitor(
            Supplier<SlimefunScheduler> schedulers,
            Supplier<? extends Collection<? extends Player>> onlinePlayers,
            Function<String, ItemStack> templates,
            LongSupplier nanoTime) {
        this(schedulers, onlinePlayers, templates, ignored -> null, nanoTime);
    }

    LiveItemIdentityMonitor(
            Supplier<SlimefunScheduler> schedulers,
            Supplier<? extends Collection<? extends Player>> onlinePlayers,
            Function<String, ItemStack> templates,
            Function<String, String> addonNames,
            LongSupplier nanoTime) {
        this.schedulers = schedulers;
        this.onlinePlayers = onlinePlayers;
        this.templates = templates;
        this.addonNames = addonNames;
        this.nanoTime = nanoTime;
    }

    /** The established API remains limited to ordinary player storage. */
    public boolean start(int requestedSlotsPerSlice) {
        return start(requestedSlotsPerSlice, Set.of());
    }

    /** Starts fresh counters and opts in only the explicitly selected additional sources. */
    public synchronized boolean start(int requestedSlotsPerSlice, Set<Source> requestedSources) {
        if (requestedSlotsPerSlice < 1 || requestedSlotsPerSlice > 8) {
            throw new IllegalArgumentException("Identity monitor slice must contain 1-8 slots");
        }
        EnumSet<Source> enabled = EnumSet.of(Source.PLAYER_STORAGE);
        enabled.addAll(Set.copyOf(requestedSources));
        Session session = new Session(requestedSlotsPerSlice, schedulers.get(), Set.copyOf(enabled));
        if (!active.compareAndSet(null, session)) {
            return false;
        }
        last = session;
        try {
            TaskHandle timer = session.scheduler.runAtFixedRate(() -> tick(session), 1L, PERIOD_TICKS);
            session.timer = timer;
            if (timer.isCancelled()) {
                throw new IllegalStateException("Identity monitor scheduler is not accepting tasks");
            }
            if (active.get() != session) {
                cancel(session, Source.PLAYER_STORAGE, timer);
            }
            return active.get() == session;
        } catch (RuntimeException exception) {
            active.compareAndSet(session, null);
            synchronized (session) {
                schedulingFailure(session, Source.PLAYER_STORAGE);
            }
            invalidate(session);
            return false;
        }
    }

    /** A fast event-handler guard that performs no discovery or game-state access. */
    boolean accepts(Source source) {
        Session session = active.get();
        return session != null && session.enabled.contains(source);
    }

    /** Admits metadata only, on the source owner, with bounded retention and deduplication. */
    boolean offer(Target target) {
        Session session = active.get();
        if (session == null || target == null) {
            return false;
        }
        try {
            Source source = target.source();
            if (source == null || source == Source.PLAYER_STORAGE || !session.enabled.contains(source)) {
                return false;
            }
            Object identity = target.identity();
            Entity entity = target.entityOwner();
            Location location = target.locationOwner();
            if (identity == null
                    || (entity == null) == (location == null)
                    || (source == Source.DROPPED_ITEM && entity == null)) {
                return false;
            }
            if (identity instanceof SourceLocationKey key
                    && (source != Source.ACCESSED_CONTAINER
                            || location == null
                            || key.world == null
                            || key.world != location.getWorld()
                            || key.blockX != location.getBlockX()
                            || key.blockY != location.getBlockY()
                            || key.blockZ != location.getBlockZ())) {
                return false;
            }
            if (!(entity != null
                    ? session.scheduler.isOwnedByCurrentRegion(entity)
                    : session.scheduler.isOwnedByCurrentRegion(location))) {
                return false;
            }
            Object key = identity instanceof SourceLocationKey ? identity : new ReferenceKey(identity);
            Extra extra = new Extra(
                    target, source, key, entity, location == null ? null : location.clone(), nanoTime.getAsLong());
            synchronized (session) {
                if (active.get() != session || session.targets.containsKey(key)) {
                    return false;
                }
                expireQueued(session);
                if (session.targets.size() == MAX_TARGETS) {
                    session.stats.get(source).capacityRejections++;
                    return false;
                }
                session.targets.put(key, extra);
                session.queue.addLast(extra);
                return true;
            }
        } catch (RuntimeException exception) {
            return false;
        }
    }

    /** Chunk unload invalidates captured locations without fetching any block or inventory. */
    void invalidateChunk(World world, int chunkX, int chunkZ) {
        Session session = active.get();
        if (session == null) {
            return;
        }
        synchronized (session) {
            if (active.get() != session) {
                return;
            }
            for (Extra extra : List.copyOf(session.targets.values())) {
                Location location = extra.location;
                if (location != null
                        && location.getWorld() == world
                        && location.getBlockX() >> 4 == chunkX
                        && location.getBlockZ() >> 4 == chunkZ) {
                    remove(session, extra);
                    session.stats.get(extra.source).unavailableTargets++;
                    Work pending = session.pending.get();
                    if (pending != null && pending.extra == extra && pending.state.compareAndSet(0, 2)) {
                        cancel(session, pending.source, pending.handle);
                        finish(session, pending, false);
                    }
                }
            }
        }
    }

    /** Pending callbacks become inert; retained sources are released without game-state access. */
    public synchronized void stop() {
        Session session = active.getAndSet(null);
        if (session != null) {
            invalidate(session);
        }
    }

    private void invalidate(Session session) {
        cancel(session, Source.PLAYER_STORAGE, session.timer);
        synchronized (session) {
            session.players = List.of();
            for (Extra extra : session.targets.values()) {
                extra.invalidated = true;
            }
            session.targets.clear();
            session.queue.clear();
            Work pending = session.pending.get();
            if (pending != null && pending.state.compareAndSet(0, 2)) {
                cancel(session, pending.source, pending.handle);
                finish(session, pending, false);
            }
            session.frozen = true;
        }
    }

    public Snapshot snapshot() {
        Session session = last;
        if (session == null) {
            return new Snapshot(false, 4, 0, 0, 0, 0, 0, Map.of());
        }
        synchronized (session) {
            return new Snapshot(
                    active.get() == session,
                    session.slotsPerSlice,
                    session.completedPlayerPasses,
                    session.completedRounds,
                    session.playersOutsideCapacity,
                    session.unavailablePlayers,
                    session.schedulingFailures,
                    Map.copyOf(session.observations));
        }
    }

    public SourceSnapshot sourceSnapshot() {
        Session session = last;
        if (session == null) {
            SourceStats empty = new SourceStats(Map.of(), 0, 0, 0, 0, 0, 0);
            return new SourceSnapshot(
                    false,
                    Set.of(Source.PLAYER_STORAGE),
                    Map.of(Source.PLAYER_STORAGE, empty),
                    Map.of(),
                    Map.of(),
                    0,
                    0);
        }
        synchronized (session) {
            Map<Source, SourceStats> sources = new EnumMap<>(Source.class);
            for (Source source : session.enabled) {
                Counts counts = session.stats.get(source);
                int retained = source == Source.PLAYER_STORAGE
                        ? session.players.size()
                        : (int) session.targets.values().stream()
                                .filter(extra -> extra.source == source)
                                .count();
                sources.put(
                        source,
                        new SourceStats(
                                Map.copyOf(counts.observations),
                                counts.completedPasses,
                                retained,
                                counts.unavailableTargets,
                                counts.schedulingFailures,
                                counts.capacityRejections,
                                counts.expiredTargets));
            }
            return new SourceSnapshot(
                    active.get() == session,
                    session.enabled,
                    Map.copyOf(sources),
                    Map.copyOf(session.registeredItems),
                    Map.copyOf(session.registeredAddons),
                    session.itemsOutsideCapacity,
                    session.addonsOutsideCapacity);
        }
    }

    private void tick(Session session) {
        if (active.get() != session) {
            return;
        }
        Work work;
        synchronized (session) {
            if (active.get() != session) {
                return;
            }
            if (lease.get() != null && lease.get() != session.pending.get()) {
                return;
            }
            Work pending = session.pending.get();
            if (pending != null) {
                // Only expire work that has not started. A running callback retains the
                // global budget until its finally block; no parallel slice is admitted.
                if (elapsed(pending.submitted) && pending.state.compareAndSet(0, 2)) {
                    schedulingFailure(session, pending.source);
                    cancel(session, pending.source, pending.handle);
                    finish(session, pending, false);
                }
                return;
            }
            try {
                expireQueued(session);
                work = select(session);
                if (work == null || active.get() != session) {
                    return;
                }
                if (!lease.compareAndSet(null, work)) {
                    if (work.extra != null) {
                        session.queue.addFirst(work.extra);
                    }
                    return;
                }
                session.pending.set(work);
            } catch (RuntimeException exception) {
                schedulingFailure(session, Source.PLAYER_STORAGE);
                advance(session);
                return;
            }
        }
        try {
            TaskHandle handle = work.entity != null
                    ? session.scheduler.runFor(work.entity, () -> inspect(session, work), () -> retire(session, work))
                    : session.scheduler.runAt(work.location, () -> inspect(session, work));
            work.handle = handle;
            if (handle.isCancelled() && work.state.compareAndSet(0, 2)) {
                synchronized (session) {
                    schedulingFailure(session, work.source);
                    finish(session, work, false);
                }
            }
            if (work.state.get() == 2 || active.get() != session) {
                cancel(session, work.source, handle);
            }
        } catch (RuntimeException exception) {
            if (work.state.compareAndSet(0, 2)) {
                synchronized (session) {
                    schedulingFailure(session, work.source);
                    finish(session, work, false);
                }
            }
        }
    }

    private Work select(Session session) {
        if (session.preferExtra && !session.queue.isEmpty()) {
            session.preferExtra = false;
            return new Work(session.queue.removeFirst(), nanoTime.getAsLong());
        }
        if (session.nextPlayer >= session.players.size()) {
            // Global discovery retains references only; no inventories, locations,
            // worlds or other entity-owned state are read here.
            Collection<? extends Player> online = onlinePlayers.get();
            List<Player> bounded = new ArrayList<>();
            for (Player player : online) {
                if (bounded.size() == MAX_PLAYERS) {
                    break;
                }
                bounded.add(player);
            }
            if (active.get() != session) {
                return null;
            }
            if (!session.players.isEmpty()) {
                session.completedRounds++;
            }
            session.playersOutsideCapacity = Math.max(0, online.size() - bounded.size());
            session.stats.get(Source.PLAYER_STORAGE).capacityRejections += session.playersOutsideCapacity;
            session.players = List.copyOf(bounded);
            session.nextPlayer = 0;
            session.nextSlot = 0;
        }
        if (session.nextPlayer < session.players.size()) {
            session.preferExtra = true;
            return new Work(session.players.get(session.nextPlayer), nanoTime.getAsLong());
        }
        return session.queue.isEmpty() ? null : new Work(session.queue.removeFirst(), nanoTime.getAsLong());
    }

    private void inspect(Session session, Work work) {
        if (!work.state.compareAndSet(0, 1)) {
            return;
        }
        boolean retained = false;
        try {
            if (!current(session, work)) {
                return;
            }
            if (!(work.entity != null
                    ? session.scheduler.isOwnedByCurrentRegion(work.entity)
                    : session.scheduler.isOwnedByCurrentRegion(work.location))) {
                unavailable(session, work);
                return;
            }
            retained = work.extra == null ? inspectPlayer(session, work) : inspectExtra(session, work);
        } catch (RuntimeException exception) {
            unavailable(session, work);
        } finally {
            work.state.set(2);
            synchronized (session) {
                finish(session, work, retained);
            }
        }
    }

    private boolean inspectPlayer(Session session, Work work) {
        Player player = (Player) work.entity;
        if (!player.isOnline()) {
            unavailable(session, work);
            return false;
        }
        Inventory inventory = player.getInventory();
        if (inventory.getSize() < STORAGE_SLOTS) {
            unavailable(session, work);
            return false;
        }
        long started = nanoTime.getAsLong();
        int inspected = 0;
        while (current(session, work) && session.nextSlot < STORAGE_SLOTS && budget(session, started, inspected)) {
            int slot = session.nextSlot++;
            record(session, Source.PLAYER_STORAGE, compare(() -> inventory.getItem(slot), templates));
            inspected++;
        }
        if (session.nextSlot == STORAGE_SLOTS) {
            synchronized (session) {
                if (current(session, work)) {
                    session.completedPlayerPasses++;
                    session.stats.get(Source.PLAYER_STORAGE).completedPasses++;
                    advance(session);
                }
            }
        }
        return true;
    }

    private boolean inspectExtra(Session session, Work work) {
        Extra extra = work.extra;
        if (!available(extra)) {
            unavailable(session, work);
            return false;
        }
        int size = extra.target.size();
        if (size < 1
                || size > MAX_TARGET_SLOTS
                || (extra.source == Source.DROPPED_ITEM && size != 1)
                || extra.nextSlot >= size) {
            unavailable(session, work);
            return false;
        }
        long started = nanoTime.getAsLong();
        int inspected = 0;
        while (current(session, work) && extra.nextSlot < size && budget(session, started, inspected)) {
            if (!available(extra)) {
                unavailable(session, work);
                return false;
            }
            int slot = extra.nextSlot;
            Sample sample = compare(() -> extra.target.item(slot), templates);
            if (!available(extra)) {
                unavailable(session, work);
                return false;
            }
            record(session, extra.source, sample);
            extra.nextSlot++;
            inspected++;
        }
        if (extra.nextSlot == size) {
            synchronized (session) {
                if (current(session, work) && !extra.invalidated) {
                    session.stats.get(extra.source).completedPasses++;
                }
            }
            extra.nextSlot = 0;
        }
        return !extra.invalidated;
    }

    private boolean available(Extra extra) {
        return !extra.invalidated && !elapsed(extra.admitted) && extra.target.isCurrent();
    }

    private boolean budget(Session session, long started, int inspected) {
        return inspected < session.slotsPerSlice && (inspected == 0 || nanoTime.getAsLong() - started < SLICE_NANOS);
    }

    private boolean current(Session session, Work work) {
        return active.get() == session && session.pending.get() == work && lease.get() == work;
    }

    private void retire(Session session, Work work) {
        // Native retirement may occur on another thread; only captured metadata and
        // counters are touched, and the work-specific lease prevents double release.
        if (work.state.compareAndSet(0, 2)) {
            synchronized (session) {
                if (current(session, work)) {
                    unavailable(session, work);
                }
                finish(session, work, false);
            }
        }
    }

    private static void cancel(Session session, Source source, TaskHandle handle) {
        if (handle != null) {
            try {
                handle.cancel();
            } catch (RuntimeException | LinkageError exception) {
                // A broken cancellation hook cannot retain a terminal work lease or
                // prevent shutdown from releasing captured source references.
                synchronized (session) {
                    schedulingFailure(session, source);
                }
            }
        }
    }

    private static void schedulingFailure(Session session, Source source) {
        if (session.frozen) {
            return;
        }
        session.schedulingFailures++;
        session.stats.get(source).schedulingFailures++;
    }

    private void unavailable(Session session, Work work) {
        synchronized (session) {
            if (!current(session, work)) {
                return;
            }
            session.stats.get(work.source).unavailableTargets++;
            if (work.extra == null) {
                session.unavailablePlayers++;
            }
        }
    }

    private void finish(Session session, Work work, boolean retained) {
        if (!session.pending.compareAndSet(work, null)) {
            lease.compareAndSet(work, null);
            return;
        }
        if (work.extra == null) {
            if (!retained) {
                advance(session);
            }
        } else if (retained && !work.extra.invalidated && session.targets.get(work.extra.identity) == work.extra) {
            session.queue.addLast(work.extra);
        } else {
            remove(session, work.extra);
        }
        lease.compareAndSet(work, null);
    }

    private void expireQueued(Session session) {
        for (Extra extra : List.copyOf(session.queue)) {
            if (elapsed(extra.admitted)) {
                session.stats.get(extra.source).expiredTargets++;
                remove(session, extra);
            }
        }
    }

    private boolean elapsed(long since) {
        return nanoTime.getAsLong() - since >= TARGET_NANOS;
    }

    private static void remove(Session session, Extra extra) {
        extra.invalidated = true;
        session.targets.remove(extra.identity, extra);
        session.queue.remove(extra);
    }

    private static void advance(Session session) {
        session.nextPlayer++;
        session.nextSlot = 0;
    }

    private void record(Session session, Source source, Sample sample) {
        String addon = null;
        if (sample.registeredId != null) {
            try {
                addon = addonNames.apply(sample.registeredId);
            } catch (RuntimeException ignored) {
                // A registry owner becoming unavailable does not invent producer evidence.
            }
        }
        synchronized (session) {
            if (active.get() != session) {
                return;
            }
            session.observations.merge(sample.observation, 1L, Long::sum);
            session.stats.get(source).observations.merge(sample.observation, 1L, Long::sum);
            if (sample.registeredId != null
                    && !label(session.registeredItems, sample.registeredId, MAX_ITEM_LABELS, 128)) {
                session.itemsOutsideCapacity++;
            }
            if (addon != null && !label(session.registeredAddons, addon, MAX_ADDON_LABELS, 64)) {
                session.addonsOutsideCapacity++;
            }
        }
    }

    private static boolean label(Map<String, Long> labels, String value, int limit, int maxLength) {
        if (value.isBlank() || value.length() > maxLength || (!labels.containsKey(value) && labels.size() == limit)) {
            return false;
        }
        labels.merge(value, 1L, Long::sum);
        return true;
    }

    static Observation observe(Inventory inventory, int slot, Function<String, ItemStack> templates) {
        return compare(() -> inventory.getItem(slot), templates).observation;
    }

    private static Sample compare(Supplier<ItemStack> read, Function<String, ItemStack> templates) {
        try {
            ItemStack actual = read.get();
            if (actual == null || actual.getType().isAir()) {
                return new Sample(Observation.EMPTY, null);
            }
            String id = itemId(actual);
            if (id == null) {
                return new Sample(Observation.NOT_SLIMEFUN, null);
            }
            ItemStack template = templates.apply(id);
            if (template == null || !id.equals(itemId(template))) {
                return new Sample(Observation.UNKNOWN_ID, null);
            }
            byte[] original = actual.serializeAsBytes();
            byte[] registered = template.serializeAsBytes();
            if (original.length > MAX_STACK_BYTES || registered.length > MAX_STACK_BYTES) {
                return new Sample(Observation.UNAVAILABLE, null);
            }
            HistoricalItemIdentityScanner.Result result = HistoricalItemIdentityScanner.inspect(actual, template);
            ItemStack current = read.get();
            if (current == null
                    || !Arrays.equals(original, current.serializeAsBytes())
                    || !Arrays.equals(registered, template.serializeAsBytes())) {
                return new Sample(Observation.UNAVAILABLE, null);
            }
            Observation observation =
                    switch (result) {
                        case MATCH -> Observation.MATCH;
                        case PRESENTATION_ONLY_CANDIDATE -> Observation.PRESENTATION_ONLY_CANDIDATE;
                        case BLANK_LORE_LAYOUT_DIFFERENCE -> Observation.BLANK_LORE_LAYOUT_DIFFERENCE;
                        case OTHER_DIFFERENCE -> Observation.OTHER_DIFFERENCE;
                        case TEMPLATE_UNAVAILABLE -> Observation.UNAVAILABLE;
                    };
            return new Sample(observation, observation == Observation.UNAVAILABLE ? null : id);
        } catch (RuntimeException exception) {
            return new Sample(Observation.UNAVAILABLE, null);
        }
    }

    private static String itemId(ItemStack item) {
        var metadata = item.getItemMeta();
        return metadata == null ? null : metadata.getPersistentDataContainer().get(ITEM_ID, PersistentDataType.STRING);
    }

    private record Sample(Observation observation, String registeredId) {}

    /** Never invoke arbitrary inventory/entity equals or hashCode in the global queue. */
    private record ReferenceKey(Object value) {
        @Override
        public boolean equals(Object other) {
            return other instanceof ReferenceKey key && value == key.value;
        }

        @Override
        public int hashCode() {
            return System.identityHashCode(value);
        }
    }

    private static final class Counts {
        private final Map<Observation, Long> observations = new EnumMap<>(Observation.class);
        private long completedPasses;
        private long unavailableTargets;
        private long schedulingFailures;
        private long capacityRejections;
        private long expiredTargets;
    }

    private static final class Extra {
        private final Target target;
        private final Source source;
        private final Object identity;
        private final Entity entity;
        private final Location location;
        private final long admitted;
        private volatile boolean invalidated;
        private int nextSlot;

        private Extra(Target target, Source source, Object identity, Entity entity, Location location, long admitted) {
            this.target = target;
            this.source = source;
            this.identity = identity;
            this.entity = entity;
            this.location = location;
            this.admitted = admitted;
        }
    }

    private static final class Work {
        private final Extra extra;
        private final Source source;
        private final Entity entity;
        private final Location location;
        private final long submitted;
        // 0: queued, 1: executing, 2: completed/invalidated; running work is never timed out.
        private final AtomicInteger state = new AtomicInteger();
        private volatile TaskHandle handle;

        private Work(Player player, long submitted) {
            this.extra = null;
            this.source = Source.PLAYER_STORAGE;
            this.entity = player;
            this.location = null;
            this.submitted = submitted;
        }

        private Work(Extra extra, long submitted) {
            this.extra = extra;
            this.source = extra.source;
            this.entity = extra.entity;
            this.location = extra.location;
            this.submitted = submitted;
        }
    }

    private static final class Session {
        private final int slotsPerSlice;
        private final SlimefunScheduler scheduler;
        private final Set<Source> enabled;
        private final AtomicReference<Work> pending = new AtomicReference<>();
        private final Map<Observation, Long> observations = new EnumMap<>(Observation.class);
        private final Map<Source, Counts> stats = new EnumMap<>(Source.class);
        private final Map<Object, Extra> targets = new HashMap<>();
        private final ArrayDeque<Extra> queue = new ArrayDeque<>();
        private final Map<String, Long> registeredItems = new LinkedHashMap<>();
        private final Map<String, Long> registeredAddons = new LinkedHashMap<>();
        private volatile TaskHandle timer;
        private List<Player> players = List.of();
        private boolean preferExtra;
        private boolean frozen;
        private int nextPlayer;
        private int nextSlot;
        private long completedPlayerPasses;
        private long completedRounds;
        private int playersOutsideCapacity;
        private long unavailablePlayers;
        private long schedulingFailures;
        private long itemsOutsideCapacity;
        private long addonsOutsideCapacity;

        private Session(int slotsPerSlice, SlimefunScheduler scheduler, Set<Source> enabled) {
            this.slotsPerSlice = slotsPerSlice;
            this.scheduler = scheduler;
            this.enabled = enabled;
            for (Source source : enabled) {
                stats.put(source, new Counts());
            }
        }
    }
}
