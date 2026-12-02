package io.github.thebusybiscuit.slimefun4.core.services.stability;

import io.github.thebusybiscuit.slimefun4.api.items.SlimefunItem;
import io.github.thebusybiscuit.slimefun4.core.services.scheduling.SlimefunScheduler;
import io.github.thebusybiscuit.slimefun4.core.services.scheduling.TaskHandle;
import io.github.thebusybiscuit.slimefun4.implementation.Slimefun;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;
import java.util.function.LongSupplier;
import java.util.function.Supplier;
import org.bukkit.Bukkit;
import org.bukkit.NamespacedKey;
import org.bukkit.entity.Player;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;
import org.bukkit.persistence.PersistentDataType;

/**
 * Opt-in, read-only observations of online players' ordinary storage slots.
 * A single in-flight entity task bounds total work across Folia regions. Observations
 * are not an atomic inventory snapshot, producer coverage, or repair permission.
 */
public final class LiveItemIdentityMonitor {

    private static final int STORAGE_SLOTS = 36;
    private static final int MAX_PLAYERS = 128;
    private static final int MAX_STACK_BYTES = 256 * 1024;
    private static final long SLICE_NANOS = 2_000_000L;
    private static final long PERIOD_TICKS = 4L;
    private static final NamespacedKey ITEM_ID = new NamespacedKey("slimefun", "slimefun_item");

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

    public record Snapshot(
            boolean running,
            int slotsPerSlice,
            long completedPlayerPasses,
            long completedRounds,
            int playersOutsideCapacity,
            long unavailablePlayers,
            long schedulingFailures,
            Map<Observation, Long> observations) {}

    private final Supplier<SlimefunScheduler> schedulers;
    private final Supplier<? extends Collection<? extends Player>> onlinePlayers;
    private final Function<String, ItemStack> templates;
    private final LongSupplier nanoTime;
    private final AtomicReference<Session> active = new AtomicReference<>();
    private volatile Session last;

    public LiveItemIdentityMonitor() {
        this(
                Slimefun::getSchedulerService,
                Bukkit::getOnlinePlayers,
                id -> {
                    SlimefunItem registered = SlimefunItem.getById(id);
                    return registered == null ? null : registered.getItem();
                },
                System::nanoTime);
    }

    LiveItemIdentityMonitor(
            Supplier<SlimefunScheduler> schedulers,
            Supplier<? extends Collection<? extends Player>> onlinePlayers,
            Function<String, ItemStack> templates,
            LongSupplier nanoTime) {
        this.schedulers = schedulers;
        this.onlinePlayers = onlinePlayers;
        this.templates = templates;
        this.nanoTime = nanoTime;
    }

    /** Starts fresh observation counters; never persists or changes item data. */
    public synchronized boolean start(int requestedSlotsPerSlice) {
        if (requestedSlotsPerSlice < 1 || requestedSlotsPerSlice > 8) {
            throw new IllegalArgumentException("Identity monitor slice must contain 1-8 slots");
        }
        Session session = new Session(requestedSlotsPerSlice, schedulers.get());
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
            // stop() may race scheduling or be called by a synchronous test scheduler.
            if (active.get() != session) {
                timer.cancel();
            }
            return active.get() == session;
        } catch (RuntimeException exception) {
            active.compareAndSet(session, null);
            synchronized (session) {
                session.schedulingFailures++;
            }
            return false;
        }
    }

    /** Pending entity callbacks become inert before returning. No inventory is accessed. */
    public synchronized void stop() {
        Session session = active.getAndSet(null);
        if (session != null) {
            TaskHandle timer = session.timer;
            if (timer != null) {
                timer.cancel();
            }
            synchronized (session) {
                session.players = List.of();
            }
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

    private void tick(Session session) {
        if (active.get() != session || !session.inFlight.compareAndSet(false, true)) {
            return;
        }
        try {
            // Only this global callback discovers players. It never reads inventories,
            // player locations, worlds, chunks, or other region-owned game state.
            if (session.nextPlayer >= session.players.size()) {
                Collection<? extends Player> online = onlinePlayers.get();
                List<Player> bounded = new ArrayList<>();
                for (Player player : online) {
                    if (bounded.size() == MAX_PLAYERS) {
                        break;
                    }
                    bounded.add(player);
                }
                synchronized (session) {
                    if (active.get() != session) {
                        session.inFlight.set(false);
                        return;
                    }
                    if (!session.players.isEmpty()) {
                        session.completedRounds++;
                    }
                    session.playersOutsideCapacity = Math.max(0, online.size() - bounded.size());
                    session.players = List.copyOf(bounded);
                }
                session.nextPlayer = 0;
                session.nextSlot = 0;
            }
            List<Player> targets = session.players;
            if (active.get() != session || session.nextPlayer >= targets.size()) {
                session.inFlight.set(false);
                return;
            }
            Player player = targets.get(session.nextPlayer);
            TaskHandle ownerTask =
                    session.scheduler.runFor(player, () -> inspect(session, player), () -> retire(session));
            // A quiescing scheduler may return a cancelled handle without invoking
            // entity retirement. Do not leave a permanently pending observation.
            if (ownerTask.isCancelled() && session.inFlight.compareAndSet(true, false)) {
                synchronized (session) {
                    session.schedulingFailures++;
                }
                advance(session);
            }
        } catch (RuntimeException exception) {
            synchronized (session) {
                session.schedulingFailures++;
            }
            advance(session);
            session.inFlight.set(false);
        }
    }

    private void inspect(Session session, Player player) {
        try {
            if (active.get() != session) {
                return;
            }
            // Do not even obtain the inventory until the current thread owns the player.
            if (!session.scheduler.isOwnedByCurrentRegion(player) || !player.isOnline()) {
                unavailable(session);
                return;
            }
            Inventory inventory = player.getInventory();
            if (inventory.getSize() < STORAGE_SLOTS) {
                unavailable(session);
                return;
            }
            long started = nanoTime.getAsLong();
            int inspected = 0;
            while (active.get() == session
                    && session.nextSlot < STORAGE_SLOTS
                    && inspected < session.slotsPerSlice
                    && (inspected == 0 || nanoTime.getAsLong() - started < SLICE_NANOS)) {
                Observation observation = observe(inventory, session.nextSlot++, templates);
                synchronized (session) {
                    session.observations.merge(observation, 1L, Long::sum);
                }
                inspected++;
            }
            if (session.nextSlot == STORAGE_SLOTS) {
                synchronized (session) {
                    session.completedPlayerPasses++;
                }
                advance(session);
            }
        } catch (RuntimeException exception) {
            unavailable(session);
        } finally {
            session.inFlight.set(false);
        }
    }

    private void retire(Session session) {
        // Retirement callbacks may run on another thread and must not touch the player.
        if (active.get() == session) {
            unavailable(session);
        }
        session.inFlight.set(false);
    }

    private static void unavailable(Session session) {
        synchronized (session) {
            session.unavailablePlayers++;
        }
        advance(session);
    }

    private static void advance(Session session) {
        session.nextPlayer++;
        session.nextSlot = 0;
    }

    static Observation observe(Inventory inventory, int slot, Function<String, ItemStack> templates) {
        try {
            ItemStack actual = inventory.getItem(slot);
            if (actual == null || actual.getType().isAir()) {
                return Observation.EMPTY;
            }
            String id = itemId(actual);
            if (id == null) {
                return Observation.NOT_SLIMEFUN;
            }
            ItemStack template = templates.apply(id);
            if (template == null || !id.equals(itemId(template))) {
                return Observation.UNKNOWN_ID;
            }
            byte[] original = actual.serializeAsBytes();
            byte[] registered = template.serializeAsBytes();
            if (original.length > MAX_STACK_BYTES || registered.length > MAX_STACK_BYTES) {
                return Observation.UNAVAILABLE;
            }
            HistoricalItemIdentityScanner.Result result = HistoricalItemIdentityScanner.inspect(actual, template);
            ItemStack current = inventory.getItem(slot);
            if (current == null
                    || !Arrays.equals(original, current.serializeAsBytes())
                    || !Arrays.equals(registered, template.serializeAsBytes())) {
                return Observation.UNAVAILABLE;
            }
            return switch (result) {
                case MATCH -> Observation.MATCH;
                case PRESENTATION_ONLY_CANDIDATE -> Observation.PRESENTATION_ONLY_CANDIDATE;
                case BLANK_LORE_LAYOUT_DIFFERENCE -> Observation.BLANK_LORE_LAYOUT_DIFFERENCE;
                case OTHER_DIFFERENCE -> Observation.OTHER_DIFFERENCE;
                case TEMPLATE_UNAVAILABLE -> Observation.UNAVAILABLE;
            };
        } catch (RuntimeException exception) {
            return Observation.UNAVAILABLE;
        }
    }

    private static String itemId(ItemStack item) {
        var metadata = item.getItemMeta();
        return metadata == null ? null : metadata.getPersistentDataContainer().get(ITEM_ID, PersistentDataType.STRING);
    }

    private static final class Session {
        private final int slotsPerSlice;
        private final SlimefunScheduler scheduler;
        private final AtomicBoolean inFlight = new AtomicBoolean();
        private final Map<Observation, Long> observations = new EnumMap<>(Observation.class);
        private volatile TaskHandle timer;
        private volatile List<Player> players = List.of();
        private int nextPlayer;
        private int nextSlot;
        private long completedPlayerPasses;
        private long completedRounds;
        private int playersOutsideCapacity;
        private long unavailablePlayers;
        private long schedulingFailures;

        private Session(int slotsPerSlice, SlimefunScheduler scheduler) {
            this.slotsPerSlice = slotsPerSlice;
            this.scheduler = scheduler;
        }
    }
}
