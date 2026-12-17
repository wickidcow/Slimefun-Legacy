package io.github.thebusybiscuit.slimefun4.core.services.stability;

import city.norain.slimefun4.api.menu.UniversalMenu;
import com.xzavier0722.mc.plugin.slimefun4.storage.controller.BlockDataController;
import com.xzavier0722.mc.plugin.slimefun4.storage.controller.ProfileDataController;
import com.xzavier0722.mc.plugin.slimefun4.storage.controller.SlimefunBlockData;
import com.xzavier0722.mc.plugin.slimefun4.storage.controller.SlimefunChunkData;
import com.xzavier0722.mc.plugin.slimefun4.storage.controller.SlimefunUniversalData;
import com.xzavier0722.mc.plugin.slimefun4.storage.event.SlimefunChunkDataLoadEvent;
import io.github.thebusybiscuit.slimefun4.api.player.PlayerBackpack;
import io.github.thebusybiscuit.slimefun4.core.services.scheduling.TaskHandle;
import io.github.thebusybiscuit.slimefun4.core.services.stability.LiveItemIdentityMonitor.Source;
import io.github.thebusybiscuit.slimefun4.implementation.Slimefun;
import java.util.Collections;
import java.util.EnumSet;
import java.util.IdentityHashMap;
import java.util.Iterator;
import java.util.Map;
import java.util.Queue;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BiFunction;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Supplier;
import java.util.logging.Level;
import javax.annotation.Nonnull;
import javax.annotation.Nullable;
import me.mrCookieSlime.Slimefun.api.inventory.BlockMenu;
import org.bukkit.Bukkit;
import org.bukkit.Chunk;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.block.BlockState;
import org.bukkit.entity.Entity;
import org.bukkit.entity.HumanEntity;
import org.bukkit.entity.Item;
import org.bukkit.entity.ItemFrame;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityPickupItemEvent;
import org.bukkit.event.entity.ItemSpawnEvent;
import org.bukkit.event.inventory.InventoryOpenEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.world.ChunkLoadEvent;
import org.bukkit.event.world.ChunkUnloadEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;

/** Automatic and operator-triggered repair service for localized item and placed-block metadata. */
public final class ItemDoctorService implements Listener {

    private static final int NUMERIC_DISPATCH_LIMIT = 4;
    private static final String INVENTORY_RECOVERY_GUARD = "inventory recovery guard";
    private static final String JOIN_REPAIR = "stability.item-doctor.repair-player-on-join";
    private static final String OPEN_REPAIR = "stability.item-doctor.repair-opened-inventories";
    private static final String CHUNK_REPAIR = "stability.item-doctor.repair-chunks-on-load";
    private static final String PICKUP_REPAIR = "stability.item-doctor.repair-picked-up-items";
    private static final int CHUNK_MENU_LOAD_ATTEMPTS = 20;
    private static final long CHUNK_MENU_RETRY_DELAY_TICKS = 2L;

    private final Slimefun plugin;
    private final ResourcePackDoctorService resourcePackDoctor;
    private final ItemPresentationDoctor doctor = new ItemPresentationDoctor();
    private final BlockPresentationDoctor blockDoctor = new BlockPresentationDoctor();
    private final LiveItemIdentityMonitor liveIdentityMonitor = new LiveItemIdentityMonitor();
    private final LiveItemIdentitySourceAccess liveIdentitySources = new LiveItemIdentitySourceAccess(
            liveIdentityMonitor,
            Slimefun::getSchedulerService,
            () -> Slimefun.getDatabaseManager().getBlockDataController());
    private final ItemDoctorReport automaticReport = new ItemDoctorReport(true);
    private final AtomicBoolean serverRunActive = new AtomicBoolean();
    private volatile ItemDoctorReport currentReport;
    private volatile ItemDoctorReport lastReport;
    private volatile ServerRun activeRun;
    private volatile boolean shuttingDown;

    public ItemDoctorService(@Nonnull Slimefun plugin) {
        this.plugin = plugin;
        resourcePackDoctor = new ResourcePackDoctorService(plugin, this);
    }

    public void register() {
        Bukkit.getPluginManager().registerEvents(this, plugin);
        resourcePackDoctor.register();
        if (Slimefun.getCfg().getBoolean("stability.item-doctor.live-identity-monitor.enabled")) {
            startLiveIdentityMonitor();
        }
        if (!isEnabled()) {
            plugin.getLogger().info("Slimefun item doctor is disabled in config.yml.");
        } else if (isAutomaticRepairEnabled()) {
            plugin.getLogger().info("Automatic English item name and lore repair is enabled.");
        } else {
            plugin.getLogger()
                    .info("Manual Item Doctor commands are available. Automatic name and lore repair is off.");
        }
    }

    public boolean isEnabled() {
        return Slimefun.getCfg().getBoolean("stability.item-doctor.enabled");
    }

    /** Automatic English name and lore repair is independent of authorized texture jobs and monitoring. */
    public boolean isAutomaticRepairEnabled() {
        return automaticRepairEnabled(JOIN_REPAIR)
                || automaticRepairEnabled(OPEN_REPAIR)
                || automaticRepairEnabled(CHUNK_REPAIR)
                || automaticRepairEnabled(PICKUP_REPAIR);
    }

    private boolean automaticRepairEnabled(String setting) {
        return !shuttingDown && isEnabled() && Slimefun.getCfg().getBoolean(setting);
    }

    public boolean isServerRunActive() {
        return serverRunActive.get();
    }

    /** Read-only opted-in source observations; independent of presentation repair settings. */
    public @Nonnull LiveItemIdentityMonitor getLiveIdentityMonitor() {
        return liveIdentityMonitor;
    }

    public boolean startLiveIdentityMonitor() {
        if (shuttingDown) {
            return false;
        }
        int configured = Slimefun.getCfg().getInt("stability.item-doctor.live-identity-monitor.slots-per-slice");
        EnumSet<Source> sources = EnumSet.of(Source.PLAYER_STORAGE);
        String prefix = "stability.item-doctor.live-identity-monitor.sources.";
        if (Slimefun.getCfg().getBoolean(prefix + "accessed-containers")) {
            sources.add(Source.ACCESSED_CONTAINER);
        }
        if (Slimefun.getCfg().getBoolean(prefix + "dropped-items")) {
            sources.add(Source.DROPPED_ITEM);
        }
        if (Slimefun.getCfg().getBoolean(prefix + "machine-menus")) {
            sources.add(Source.MACHINE_MENU);
        }
        return liveIdentityMonitor.start(configured < 1 ? 4 : Math.min(8, configured), sources);
    }

    public void shutdown() {
        shuttingDown = true;
        liveIdentityMonitor.stop();
        resourcePackDoctor.shutdown();
        ServerRun run = activeRun;
        if (run != null) {
            run.abort();
        }
    }

    public @Nonnull ItemDoctorReport getAutomaticReport() {
        return automaticReport;
    }

    public @Nullable ItemDoctorReport getCurrentReport() {
        return currentReport;
    }

    public @Nullable ItemDoctorReport getLastReport() {
        return lastReport;
    }

    public @Nonnull ItemDoctorReport inspectInventory(@Nonnull Inventory inventory, boolean repair) {
        ItemDoctorReport report = new ItemDoctorReport(repair);
        doctor.repairInventory(inventory, repair, report);
        report.markComplete();
        return report;
    }

    public @Nonnull ItemDoctorReport inspectPlayer(@Nonnull Player player, boolean repair) {
        ItemDoctorReport report = new ItemDoctorReport(repair);
        doctor.repairInventory(player.getInventory(), repair, report);
        doctor.repairInventory(player.getEnderChest(), repair, report);
        report.markComplete();
        return report;
    }

    public @Nonnull ItemDoctorReport inspectItem(@Nonnull ItemStack item, boolean repair) {
        ItemDoctorReport report = new ItemDoctorReport(repair);
        doctor.inspectItem(item, repair, report);
        report.markComplete();
        return report;
    }

    /**
     * Starts a batched scan or repair of online players, loaded storage, machines, and all database backpacks.
     *
     * @return {@code false} when another server-wide run is already active
     */
    public boolean startServerRun(boolean repair, @Nonnull Consumer<ItemDoctorReport> completion) {
        return startServerRun(repair, false, null, completion);
    }

    /**
     * Starts the normal read-only server-wide Doctor scan with addon-owned legacy schema probes enabled.
     *
     * <p>Schema probes are deliberately limited to this operator-triggered path. Automatic presentation repair
     * never creates a probe session and therefore never invokes addon migration probes.</p>
     *
     * @return {@code false} when another server-wide run is already active
     */
    public boolean startMigrationAwareServerRun(@Nonnull Consumer<ItemDoctorReport> completion) {
        return startServerRun(false, true, null, completion);
    }

    /**
     * Starts an explicit fingerprint-authorized same-ID schema migration pass using the normal Doctor traversal.
     *
     * <p>No presentation repair or schema-validation phase runs here. The supplied executor re-probes and mutates
     * only candidates authorized by its already-consumed plan. Automatic Doctor listeners never call this path.</p>
     *
     * @return {@code false} when another server-wide run is already active or Doctor is unavailable
     */
    public boolean startSchemaMigrationRun(
            @Nonnull LegacyItemSchemaMigrationExecutor executor, @Nonnull Consumer<ItemDoctorReport> completion) {
        return startServerRun(true, false, executor, completion);
    }

    /** Starts the explicit Slimefun bundled item-model compatibility scan or repair traversal. */
    public boolean startItemModelRun(boolean repair, @Nonnull Consumer<ItemDoctorReport> completion) {
        return startServerRun(repair, false, new ItemModelRepairExecutor(repair), completion);
    }

    /** Starts the explicit safe hosted-resource-pack adoption scan or repair traversal. */
    public boolean startItemModelEnableRun(boolean repair, @Nonnull Consumer<ItemDoctorReport> completion) {
        return startServerRun(repair, false, new ItemModelEnableExecutor(repair), completion);
    }

    private boolean startServerRun(
            boolean repair,
            boolean enableSchemaProbes,
            @Nullable ItemDoctorTraversalExecutor traversalExecutor,
            @Nonnull Consumer<ItemDoctorReport> completion) {
        return startServerRun(repair, enableSchemaProbes, traversalExecutor, completion, null);
    }

    private boolean startServerRun(
            boolean repair,
            boolean enableSchemaProbes,
            @Nullable ItemDoctorTraversalExecutor traversalExecutor,
            @Nonnull Consumer<ItemDoctorReport> completion,
            @Nullable ResourcePackPassProgress pass) {
        if (shuttingDown || (!isEnabled() && !(traversalExecutor instanceof ResourcePackModelExecutor))) {
            return false;
        }
        // Reserve the shared traversal under the pack lock so another server run cannot slip
        // between a legacy mapping write and its scan. Also guard direct repair API callers.
        synchronized (resourcePackDoctor) {
            if (resourcePackDoctor.catchup() != null || (pass == null && resourcePackDoctor.isSweepActive()))
                return false;
            if (repair
                    && (traversalExecutor instanceof ItemModelRepairExecutor
                            || traversalExecutor instanceof ItemModelEnableExecutor)
                    && resourcePackDoctor.isLegacyModelChangeBlocked()) {
                return false;
            }
            if (shuttingDown || !serverRunActive.compareAndSet(false, true)) {
                return false;
            }
        }

        ItemDoctorReport report = pass == null ? new ItemDoctorReport(repair) : pass.loaded;
        if (enableSchemaProbes) {
            LegacyItemSchemaProbeService.Session probes =
                    new LegacyItemSchemaProbeService(plugin).createSession(report);
            report.enableSchemaProbeSession(probes);
        }
        currentReport = report;
        ServerRun run = new ServerRun(report, completion, traversalExecutor, pass);
        activeRun = run;
        try {
            run.collectLoadedInventories();
            run.startInventoryTask();
            run.startBackpackTask();
        } catch (RuntimeException | LinkageError ex) {
            report.failure();
            run.abort();
            plugin.getLogger().log(Level.SEVERE, "The Slimefun item doctor could not start safely.", ex);
            // Its completion callback would otherwise start an unloaded storage pass after an aborted startup.
            if (pass != null) return false;
            try {
                completion.accept(report);
            } catch (RuntimeException callbackError) {
                plugin.getLogger().log(Level.WARNING, "Item doctor completion callback failed.", callbackError);
            }
        }
        return true;
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onJoin(PlayerJoinEvent event) {
        if (!automaticRepairEnabled(JOIN_REPAIR)) {
            return;
        }
        Player player = event.getPlayer();
        Slimefun.getSchedulerService()
                .runForLater(
                        player,
                        () -> {
                            if (automaticRepairEnabled(JOIN_REPAIR) && player.isOnline()) {
                                repairAutomatic(automaticReport, player.getInventory(), player.getEnderChest());
                            }
                        },
                        20L);
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onMonitorInventoryOpen(InventoryOpenEvent event) {
        if (!shuttingDown) {
            liveIdentitySources.opened(event);
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onMonitorItemSpawn(ItemSpawnEvent event) {
        if (!shuttingDown) {
            liveIdentitySources.spawned(event.getEntity());
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onMonitorChunkUnload(ChunkUnloadEvent event) {
        liveIdentityMonitor.invalidateChunk(
                event.getWorld(), event.getChunk().getX(), event.getChunk().getZ());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onInventoryOpen(InventoryOpenEvent event) {
        if (!automaticRepairEnabled(OPEN_REPAIR)) {
            return;
        }
        HumanEntity player = event.getPlayer();
        Inventory opened = event.getInventory();
        DoctorOpenedInventoryAccess.Target captured;
        try {
            captured = DoctorOpenedInventoryAccess.capture(player, opened, Slimefun.getSchedulerService());
        } catch (RuntimeException | LinkageError ex) {
            automaticReport.failure();
            plugin.getLogger().log(Level.WARNING, "Item doctor could not capture the opened inventory owner.", ex);
            captured = null;
        }
        DoctorOpenedInventoryAccess.Target target = captured;
        Slimefun.getSchedulerService().runFor(player, () -> {
            var scheduler = Slimefun.getSchedulerService();
            if (!automaticRepairEnabled(OPEN_REPAIR)
                    || !DoctorOpenedInventoryAccess.isPlayerAvailable(player, scheduler)) {
                return;
            }
            repairAutomatic(automaticReport, player.getInventory());
            try {
                if (target != null
                        && target.canRepair(
                                player,
                                scheduler,
                                () -> Slimefun.getDatabaseManager().getBlockDataController())) {
                    repairAutomatic(automaticReport, opened);
                }
            } catch (RuntimeException | LinkageError ex) {
                automaticReport.failure();
                plugin.getLogger()
                        .log(Level.WARNING, "Item doctor could not inspect the current opened inventory.", ex);
            }
            try {
                ItemStack cursor = player.getItemOnCursor();
                if (doctor.inspectItem(cursor, true, automaticReport)) {
                    player.setItemOnCursor(cursor);
                }
            } catch (RuntimeException ex) {
                automaticReport.failure();
                plugin.getLogger().log(Level.WARNING, "Item doctor could not repair the cursor item.", ex);
            }
        });
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onChunkLoad(ChunkLoadEvent event) {
        if (!automaticRepairEnabled(CHUNK_REPAIR)) {
            return;
        }

        Chunk chunk = event.getChunk();
        Location owner = BlockDataController.chunkSchedulerAnchor(chunk);
        Slimefun.getSchedulerService().runAt(owner, () -> {
            if (automaticRepairEnabled(CHUNK_REPAIR) && ownsLoadedChunk(owner) && chunk.isLoaded()) {
                repairChunk(chunk, automaticReport);
            }
        });
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onSlimefunChunkDataLoad(SlimefunChunkDataLoadEvent event) {
        if (!automaticRepairEnabled(CHUNK_REPAIR)) {
            return;
        }

        scheduleSlimefunMenuRepair(event.getChunkData(), CHUNK_MENU_LOAD_ATTEMPTS);
    }

    static boolean ownsLoadedChunk(Location owner) {
        if (!owner.isWorldLoaded()) return false;
        World world = owner.getWorld();
        return world != null
                && Bukkit.getWorld(world.getUID()) == world
                && Slimefun.getSchedulerService().isOwnedByCurrentRegion(owner)
                && world.isChunkLoaded(owner.getBlockX() >> 4, owner.getBlockZ() >> 4);
    }

    static boolean ownsChunkData(Location owner, SlimefunChunkData expected) {
        return ownsLoadedChunk(owner)
                && expected.getSchedulerAnchor() != null
                && Slimefun.getDatabaseManager().getBlockDataController().getChunkDataFromCache(owner) == expected;
    }

    private void scheduleSlimefunMenuRepair(SlimefunChunkData chunkData, int attemptsRemaining) {
        Location owner = chunkData.getSchedulerAnchor();
        if (owner == null) return;
        Slimefun.getSchedulerService()
                .runAtLater(
                        owner,
                        () -> {
                            if (!automaticRepairEnabled(CHUNK_REPAIR) || !ownsChunkData(owner, chunkData)) {
                                return;
                            }

                            if (!areBlockInventoriesLoaded(chunkData) && attemptsRemaining > 0) {
                                scheduleSlimefunMenuRepair(chunkData, attemptsRemaining - 1);
                                return;
                            }

                            BlockDataController controller =
                                    Slimefun.getDatabaseManager().getBlockDataController();
                            repairSlimefunChunkMenus(controller, chunkData, automaticReport);
                        },
                        CHUNK_MENU_RETRY_DELAY_TICKS);
    }

    private boolean areBlockInventoriesLoaded(SlimefunChunkData chunkData) {
        for (SlimefunBlockData blockData : chunkData.getAllBlockData()) {
            if (!blockData.isDataLoaded()) {
                return false;
            }
        }
        return true;
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onPickup(EntityPickupItemEvent event) {
        if (!automaticRepairEnabled(PICKUP_REPAIR) || !(event.getEntity() instanceof Player)) {
            return;
        }

        Item itemEntity = event.getItem();
        try {
            ItemStack item = itemEntity.getItemStack();
            if (doctor.inspectItem(item, true, automaticReport)) {
                itemEntity.setItemStack(item);
            }
        } catch (RuntimeException ex) {
            automaticReport.failure();
            plugin.getLogger().log(Level.WARNING, "Item doctor could not repair a picked-up item.", ex);
        }
    }

    private void repairAutomatic(ItemDoctorReport report, Inventory... inventories) {
        for (Inventory inventory : inventories) {
            if (inventory == null) {
                continue;
            }
            try {
                doctor.repairInventory(inventory, true, report);
            } catch (RuntimeException ex) {
                report.failure();
                plugin.getLogger().log(Level.WARNING, "Item doctor could not repair an automatic inventory.", ex);
            }
        }
    }

    private void inspectSlimefunBlock(Location location, boolean repair, ItemDoctorReport report) {
        try {
            blockDoctor.inspectBlock(location, repair, report);
        } catch (RuntimeException | LinkageError ex) {
            report.failure();
            plugin.getLogger().log(Level.WARNING, "Item doctor could not inspect a Slimefun block presentation.", ex);
        }
    }

    private void repairChunk(Chunk chunk, ItemDoctorReport report) {
        Set<Inventory> seen = Collections.newSetFromMap(new IdentityHashMap<>());
        for (BlockState state : chunk.getTileEntities()) {
            Inventory inventory = DoctorPhysicalInventoryAccess.getInventory(state);
            if (inventory != null && seen.add(inventory)) {
                repairAutomatic(report, inventory);
            }
        }
        for (Entity entity : chunk.getEntities()) {
            if (!DoctorPhysicalInventoryAccess.isEntityTraversalTarget(entity)) {
                continue;
            }
            try {
                var scheduler = Slimefun.getSchedulerService();
                if (scheduler.isOwnedByCurrentRegion(entity)) {
                    repairChunkEntity(entity, report);
                } else {
                    scheduler.runFor(entity, () -> repairChunkEntity(entity, report));
                }
            } catch (RuntimeException | LinkageError ex) {
                report.failure();
                plugin.getLogger().log(Level.WARNING, "Item doctor could not dispatch entity repair.", ex);
            }
        }
    }

    private void repairChunkEntity(Entity entity, ItemDoctorReport report) {
        try {
            if (!automaticRepairEnabled(CHUNK_REPAIR)
                    || !DoctorPhysicalInventoryAccess.canInspectEntity(
                            entity, Slimefun.getSchedulerService()::isOwnedByCurrentRegion)) {
                return;
            }
            Inventory inventory = DoctorPhysicalInventoryAccess.getEntityInventory(entity);
            if (inventory != null) {
                repairAutomatic(report, inventory);
            } else if (entity instanceof Item itemEntity) {
                ItemStack item = itemEntity.getItemStack();
                if (doctor.inspectItem(item, true, report)) {
                    itemEntity.setItemStack(item);
                }
            }
        } catch (RuntimeException ex) {
            report.failure();
            plugin.getLogger().log(Level.WARNING, "Item doctor could not repair an entity inventory or item.", ex);
        }
    }

    private void repairSlimefunChunkMenus(
            BlockDataController controller, SlimefunChunkData chunkData, ItemDoctorReport report) {
        for (SlimefunBlockData blockData : chunkData.getAllBlockData()) {
            // Block presentation is independent of BlockMenu availability. Inspect first so
            // menu-less blocks such as Output Chest are included in automatic chunk repair.
            inspectSlimefunBlock(blockData.getLocation(), true, report);

            BlockMenu menu = blockData.getBlockMenu();
            if (menu == null) {
                continue;
            }
            try {
                doctor.repairInventory(menu.toInventory(), true, report);
                // Always reconcile the database snapshot. The physical inventory pass may have
                // repaired the same menu before its database-backed representation was reached.
                controller.saveBlockInventory(blockData);
            } catch (RuntimeException ex) {
                report.failure();
                plugin.getLogger().log(Level.WARNING, "Item doctor could not repair a Slimefun block menu.", ex);
            }
        }
    }

    // Numeric publication can force a durable backup per changed stack. Avoid piling new
    // owner callbacks onto work still waiting for a region tick or persistence receipt.
    static int inventoryDispatchBudget(int configured, boolean numeric, int pending) {
        int limit = Math.max(1, configured);
        return numeric ? Math.max(0, Math.min(limit, NUMERIC_DISPATCH_LIMIT) - pending) : limit;
    }

    // Only the running sweep's fixed-rate task touches this state. A delayed scheduler is
    // itself a reason to back off, including on Folia where regions have different loads.
    static final class NumericSweepPacer {
        private static final long LATE_INTERVAL_NANOS = 75_000_000L;
        private static final int RECOVERY_TICKS = 20;

        private boolean started;
        private long previous;
        private int recovery;
        private int limit = NUMERIC_DISPATCH_LIMIT;

        int nextBudget(int configured, int pending, long now) {
            if (started && now - previous >= LATE_INTERVAL_NANOS) {
                limit = 1;
                recovery = 0;
            } else if (limit < NUMERIC_DISPATCH_LIMIT && ++recovery >= RECOVERY_TICKS) {
                limit++;
                recovery = 0;
            }
            started = true;
            previous = now;
            return inventoryDispatchBudget(Math.min(configured, limit), true, pending);
        }
    }

    // A preview cannot open a cold menu and must never imply a repair is resumable.
    // Preserve the existing strict failure barrier on install/uninstall writes and actual recovery holds.
    static boolean recordModelDeferral(ItemDoctorReport report, boolean numeric, String reason) {
        if (numeric || (!report.isRepairMode() && !INVENTORY_RECOVERY_GUARD.equals(reason))) {
            return report.itemModelReadinessDeferred(reason) <= 8;
        }
        report.failure();
        return report.getFailures() <= 8;
    }

    private final class ServerRun {
        private final ItemDoctorReport report;
        private final Consumer<ItemDoctorReport> completion;
        private final @Nullable LegacyItemSchemaMigrationExecutor schemaExecutor;
        private final @Nullable ItemDoctorTraversalExecutor traversalExecutor;
        private final Queue<Player> players = new ConcurrentLinkedQueue<>();
        private final Queue<InventoryTarget> inventories = new ConcurrentLinkedQueue<>();
        private final Queue<Item> droppedItems = new ConcurrentLinkedQueue<>();
        private final Queue<Entity> inventoryEntities = new ConcurrentLinkedQueue<>();
        private final Queue<SlimefunChunkData> slimefunChunks = new ConcurrentLinkedQueue<>();
        private final Queue<SlimefunUniversalData> universalData = new ConcurrentLinkedQueue<>();
        private final Queue<Chunk> physicalChunks = new ConcurrentLinkedQueue<>();
        private final Map<Inventory, InventoryTarget> inventoryTargets = new IdentityHashMap<>();
        private final @Nullable ResourcePackPassProgress pass;
        private final AtomicInteger pendingOwnedWork;
        private volatile boolean inventoriesDone;
        private volatile boolean backpacksDone;
        private volatile boolean aborted;
        private volatile TaskHandle inventoryTask;
        private Iterator<String> backpackIds = Collections.emptyIterator();

        private ServerRun(
                ItemDoctorReport report,
                Consumer<ItemDoctorReport> completion,
                @Nullable ItemDoctorTraversalExecutor traversalExecutor,
                @Nullable ResourcePackPassProgress pass) {
            this.pass = pass;
            this.pendingOwnedWork = pass == null ? new AtomicInteger() : pass.pending;
            this.report = report;
            this.completion = completion;
            this.traversalExecutor = traversalExecutor;
            this.schemaExecutor =
                    traversalExecutor instanceof LegacyItemSchemaMigrationExecutor executor ? executor : null;
        }

        private void collectLoadedInventories() {
            players.addAll(Bukkit.getOnlinePlayers());

            // Queue database-backed and physical storage for incremental collection. This keeps
            // the command responsive even when a server has thousands of loaded machines/chunks.
            BlockDataController controller = Slimefun.getDatabaseManager().getBlockDataController();
            var chunks = controller.getAllLoadedChunkData();
            var universal = controller.getAllLoadedUniversalData();
            slimefunChunks.addAll(chunks);
            universalData.addAll(universal);
            int sources = chunks.size() + universal.size();
            for (World world : Bukkit.getWorlds()) {
                Chunk[] loaded = world.getLoadedChunks();
                Collections.addAll(physicalChunks, loaded);
                sources += loaded.length;
            }
            if (pass != null) pass.sourcesRemaining = sources;
        }

        private void collectChunk(Chunk chunk) {
            boolean numeric =
                    traversalExecutor instanceof ResourcePackModelExecutor models && models.isNumericRefresh();
            // Numeric slices check the live tile again before publishing. Avoid copying all container contents here.
            for (BlockState state : numeric ? chunk.getTileEntities(false) : chunk.getTileEntities()) {
                Inventory inventory = DoctorPhysicalInventoryAccess.getInventory(state);
                if (inventory != null) {
                    addInventory(inventory, null, null, state.getLocation());
                } else if (numeric
                        && state instanceof InventoryHolder
                        && DoctorPhysicalInventoryAccess.hasAttachedLootTable(state)) {
                    report.itemModelReadinessDeferred("unopened physical loot container");
                }
            }
            for (Entity entity : chunk.getEntities()) {
                if (entity instanceof InventoryHolder
                        || (traversalExecutor instanceof ResourcePackModelExecutor && entity instanceof ItemFrame)) {
                    inventoryEntities.add(entity);
                } else if (entity instanceof Item itemEntity) {
                    droppedItems.add(itemEntity);
                }
            }
        }

        private void deferChunk(SlimefunChunkData chunkData) {
            if (traversalExecutor instanceof ResourcePackModelExecutor) {
                deferModelInventory("chunk " + chunkData.getKey(), "chunk unloaded or cache owner retired");
            }
        }

        private void collectSlimefunChunk(SlimefunChunkData chunkData) {
            if (traversalExecutor instanceof ResourcePackModelExecutor && !chunkData.isDataLoaded()) {
                deferModelInventory("chunk " + chunkData.getKey(), "chunk data not loaded");
                return;
            }
            BlockDataController controller = Slimefun.getDatabaseManager().getBlockDataController();
            for (SlimefunBlockData blockData : chunkData.getAllBlockData()) {
                if (traversalExecutor instanceof ResourcePackModelExecutor
                        && (!blockData.isDataLoaded()
                                || blockData.isPendingRemove()
                                || controller.isInventoryMutationBlocked(blockData.getLocation()))) {
                    String reason = blockData.isPendingRemove()
                            ? "block pending removal"
                            : controller.isMaintenanceMenuDeferred(blockData)
                                    ? "Networks menus offline for maintenance"
                                    : controller.isInventoryMutationBlocked(blockData.getLocation())
                                            ? INVENTORY_RECOVERY_GUARD
                                            : "block data not loaded";
                    deferModelInventory("block " + blockData.getKey() + " (" + blockData.getSfId() + ")", reason);
                    continue;
                }
                // Specialized item-only traversals must not perform placed-block presentation repair.
                if (schemaExecutor == null) {
                    if (traversalExecutor == null) {
                        inspectSlimefunBlock(blockData.getLocation(), report.isRepairMode(), report);
                    }
                }
                BlockMenu menu = blockData.getBlockMenu();
                if (menu != null) {
                    var inventory = menu.toInventory();
                    addInventory(
                            inventory,
                            () -> traversalExecutor instanceof ResourcePackModelExecutor models
                                            && models.isNumericRefresh()
                                    ? controller.saveCurrentBlockInventoryAsync(blockData, menu, inventory)
                                    : controller.saveBlockInventoryAsync(blockData),
                            null,
                            blockData.getLocation(),
                            (traversalExecutor instanceof ResourcePackModelExecutor executor
                                                    && executor.hasPortableBridge()
                                                    && blockData.getSfId().startsWith("NTW_QUANTUM_STORAGE_")
                                            ? "PLACED_QUANTUM:"
                                            : "BLOCK_INVENTORY:")
                                    + blockData.getKey());
                }
            }
        }

        private void collectUniversalData(SlimefunUniversalData data) {
            if (this.traversalExecutor instanceof ResourcePackModelExecutor
                    && (!data.isDataLoaded()
                            || data.isPendingRemove()
                            || Slimefun.getSchedulerService().isFolia())) {
                String reason = data.isPendingRemove()
                        ? "universal pending removal"
                        : !data.isDataLoaded() ? "universal data not loaded" : "universal owner region unavailable";
                this.deferModelInventory("universal " + data.getKey(), reason);
                return;
            }
            UniversalMenu menu = data.getMenu();
            if (menu != null) {
                BlockDataController controller = Slimefun.getDatabaseManager().getBlockDataController();
                this.addInventory(
                        menu.toInventory(),
                        () -> controller.saveUniversalInventoryAsync(data),
                        null,
                        null,
                        "UNIVERSAL_INVENTORY:" + data.getKey());
            }
        }

        private void deferModelInventory(String identity, String reason) {
            boolean numeric =
                    traversalExecutor instanceof ResourcePackModelExecutor models && models.isNumericRefresh();
            if (recordModelDeferral(report, numeric, reason)) {
                plugin.getLogger()
                        .warning("Resource-pack Doctor deferred " + identity + " (" + reason
                                + "). Stored items remain protected.");
            }
        }

        private void addInventory(
                Inventory inventory,
                @Nullable Supplier<CompletableFuture<Void>> saveAction,
                @Nullable Entity ownerEntity,
                @Nullable Location ownerLocation) {
            this.addInventory(inventory, saveAction, ownerEntity, ownerLocation, null);
        }

        private void addInventory(
                Inventory inventory,
                @Nullable Supplier<CompletableFuture<Void>> saveAction,
                @Nullable Entity ownerEntity,
                @Nullable Location ownerLocation,
                @Nullable String identity) {
            addInventory(inventory, saveAction, ownerEntity, ownerLocation, identity, null);
        }

        private void addInventory(
                Inventory inventory,
                @Nullable Supplier<CompletableFuture<Void>> saveAction,
                @Nullable Entity ownerEntity,
                @Nullable Location ownerLocation,
                @Nullable String identity,
                @Nullable BooleanSupplier openGuard) {
            if (inventory == null) {
                return;
            }
            Map<Inventory, InventoryTarget> map = this.inventoryTargets;
            synchronized (map) {
                InventoryTarget existing = this.inventoryTargets.get(inventory);
                if (existing != null) {
                    if (openGuard != null || existing.openGuard != null) {
                        // Two references cannot authorize a shared backpack by merging
                        // different viewers or save actions into a single visit.
                        existing.openGuard = () -> false;
                        report.itemModelOwnerDeferred(false);
                        return;
                    }
                    existing.merge(saveAction, ownerEntity, ownerLocation, identity);
                    return;
                }
                InventoryTarget target =
                        new InventoryTarget(inventory, saveAction, ownerEntity, ownerLocation, identity);
                target.openGuard = openGuard;
                this.inventoryTargets.put(inventory, target);
                this.inventories.add(target);
            }
        }

        private void queueOpenBackpack(Player player, Inventory opened) {
            try {
                var scheduler = Slimefun.getSchedulerService();
                if (opened instanceof org.bukkit.inventory.DoubleChestInventory) return;
                var target = DoctorOpenedInventoryAccess.capture(player, opened, scheduler);
                if (target == null) {
                    report.itemModelOwnerDeferred(false);
                    return;
                }
                if (!(target.holder() instanceof PlayerBackpack backpack)) return;
                var guard = target.numericGuard(
                        player,
                        scheduler,
                        () -> Slimefun.getDatabaseManager().getBlockDataController(),
                        () -> !aborted && !shuttingDown,
                        report);
                if (!guard.getAsBoolean()) return;
                addInventory(
                        opened,
                        () -> Slimefun.getDatabaseManager()
                                .getProfileDataController()
                                .saveBackpackInventoryAsync(backpack),
                        player,
                        null,
                        "backpack:" + backpack.getUniqueId(),
                        guard);
            } catch (RuntimeException | LinkageError failure) {
                report.failure();
                plugin.getLogger().log(Level.WARNING, "Could not inspect the open backpack owner.", failure);
            }
        }

        private void startInventoryTask() {
            int configured = Slimefun.getCfg().getInt("stability.item-doctor.inventories-per-tick");
            boolean numeric =
                    traversalExecutor instanceof ResourcePackModelExecutor models && models.isNumericRefresh();
            var pacer = numeric ? new NumericSweepPacer() : null;
            inventoryTask = Slimefun.getSchedulerService()
                    .runAtFixedRate(
                            () -> processInventoryBatch(
                                    pacer == null
                                            ? inventoryDispatchBudget(configured, false, 0)
                                            : pacer.nextBudget(configured, pendingOwnedWork.get(), System.nanoTime())),
                            1L,
                            1L);
        }

        private void processInventoryBatch(int perTick) {
            if (aborted || shuttingDown) {
                cancelInventoryTask();
                return;
            }

            for (int i = 0; i < perTick; i++) {
                Player player = players.poll();
                if (player != null) {
                    dispatchFor(player, () -> {
                        if (player.isOnline()) {
                            addInventory(player.getInventory(), null, player, null);
                            addInventory(player.getEnderChest(), null, player, null);
                            if (traversalExecutor instanceof ResourcePackModelExecutor models) {
                                Inventory opened = player.getOpenInventory().getTopInventory();
                                if (models.isNumericRefresh()) {
                                    queueOpenBackpack(player, opened);
                                } else if (opened.getHolder() instanceof PlayerBackpack backpack) {
                                    addInventory(
                                            opened,
                                            () -> Slimefun.getDatabaseManager()
                                                    .getProfileDataController()
                                                    .saveBackpackInventoryAsync(backpack),
                                            player,
                                            null,
                                            "backpack:" + backpack.getUniqueId());
                                }
                                if (models.isNumericRefresh()) {
                                    models.inspectNumericCursor(player, report, () -> !aborted && !shuttingDown);
                                } else {
                                    ItemStack cursor = player.getItemOnCursor();
                                    if (models.inspectItem(
                                            cursor, report, "player:" + player.getUniqueId() + ":cursor")) {
                                        player.setItemOnCursor(cursor);
                                    }
                                }
                            }
                        }
                    });
                    continue;
                }

                InventoryTarget target = inventories.poll();
                if (target != null) {
                    scheduleInventoryTarget(target);
                    // At most one placed owner per dispatch tick, regardless of reserve size.
                    if (target.isPlacedQuantum()) break;
                    continue;
                }

                Entity inventoryEntity = inventoryEntities.poll();
                if (inventoryEntity != null) {
                    dispatchFor(inventoryEntity, () -> collectEntityInventory(inventoryEntity));
                    continue;
                }

                Item itemEntity = droppedItems.poll();
                if (itemEntity != null) {
                    dispatchFor(itemEntity, () -> inspectDroppedItem(itemEntity));
                    continue;
                }

                SlimefunChunkData slimefunChunk = slimefunChunks.poll();
                if (slimefunChunk != null) {
                    if (pass != null) pass.sourcesRemaining--;
                    Location owner = slimefunChunk.getSchedulerAnchor();
                    if (owner == null) {
                        deferChunk(slimefunChunk);
                        continue;
                    }
                    dispatchAt(owner, () -> {
                        if (ownsChunkData(owner, slimefunChunk)) {
                            collectSlimefunChunk(slimefunChunk);
                        } else {
                            deferChunk(slimefunChunk);
                        }
                    });
                    continue;
                }

                SlimefunUniversalData data = universalData.poll();
                if (data != null) {
                    if (pass != null) pass.sourcesRemaining--;
                    dispatchGlobal(() -> collectUniversalData(data));
                    continue;
                }

                Chunk physicalChunk = physicalChunks.poll();
                if (physicalChunk != null) {
                    if (pass != null) pass.sourcesRemaining--;
                    Location owner = BlockDataController.chunkSchedulerAnchor(physicalChunk);
                    dispatchAt(owner, () -> {
                        if (ownsLoadedChunk(owner) && physicalChunk.isLoaded()) {
                            collectChunk(physicalChunk);
                        }
                    });
                    continue;
                }

                tryFinishInventoryPhase();
                return;
            }
        }

        private void cancelInventoryTask() {
            TaskHandle task = inventoryTask;
            if (task != null) {
                task.cancel();
            }
        }

        private void scheduleInventoryTarget(InventoryTarget target) {
            Entity ownerEntity = target.ownerEntity();
            if (ownerEntity != null) {
                dispatchFor(ownerEntity, () -> inspectInventoryTarget(target));
                return;
            }

            Location ownerLocation = target.ownerLocation();
            if (ownerLocation != null) {
                dispatchAt(ownerLocation, () -> inspectInventoryTarget(target));
                return;
            }

            dispatchGlobal(() -> inspectInventoryTarget(target));
        }

        private void dispatchGlobal(Runnable work) {
            dispatchOwnedWork(
                    work, (task, retired) -> Slimefun.getSchedulerService().run(task));
        }

        private void dispatchAt(Location location, Runnable work) {
            dispatchOwnedWork(
                    work, (task, retired) -> Slimefun.getSchedulerService().runAt(location, task));
        }

        private void dispatchFor(Entity entity, Runnable work) {
            dispatchOwnedWork(
                    work, (task, retired) -> Slimefun.getSchedulerService().runFor(entity, task, retired));
        }

        private void dispatchOwnedWork(Runnable work, BiFunction<Runnable, Runnable, TaskHandle> scheduler) {
            try {
                DoctorOwnedTask.dispatch(
                        pendingOwnedWork,
                        () -> {
                            if (!aborted && !shuttingDown) work.run();
                        },
                        scheduler);
            } catch (RuntimeException | LinkageError ex) {
                report.failure();
                plugin.getLogger().log(Level.WARNING, "Item doctor could not dispatch owned work.", ex);
            }
        }

        private void tryFinishInventoryPhase() {
            if (pendingOwnedWork.get() != 0
                    || !players.isEmpty()
                    || !inventories.isEmpty()
                    || !inventoryEntities.isEmpty()
                    || !droppedItems.isEmpty()
                    || !slimefunChunks.isEmpty()
                    || !universalData.isEmpty()
                    || !physicalChunks.isEmpty()) {
                return;
            }

            inventoriesDone = true;
            if (pass != null) pass.inventoriesDone = true;
            cancelInventoryTask();
            finishIfReady();
        }

        private void collectEntityInventory(Entity entity) {
            try {
                if (!DoctorPhysicalInventoryAccess.canInspectEntity(
                        entity, Slimefun.getSchedulerService()::isOwnedByCurrentRegion)) {
                    return;
                }
                if (entity instanceof ItemFrame frame
                        && traversalExecutor instanceof ResourcePackModelExecutor models) {
                    models.inspectFrame(
                            frame,
                            report,
                            () -> !aborted
                                    && !shuttingDown
                                    && Slimefun.getSchedulerService().isOwnedByCurrentRegion(frame));
                    return;
                }
                Inventory inventory = DoctorPhysicalInventoryAccess.getEntityInventory(entity);
                if (inventory != null) {
                    addInventory(inventory, null, entity, null);
                } else if (traversalExecutor instanceof ResourcePackModelExecutor models
                        && models.isNumericRefresh()
                        && entity instanceof InventoryHolder
                        && DoctorPhysicalInventoryAccess.hasAttachedLootTable(entity)) {
                    report.itemModelReadinessDeferred("unopened entity loot inventory");
                }
            } catch (RuntimeException ex) {
                report.failure();
                plugin.getLogger().log(Level.WARNING, "Item doctor could not obtain an owned entity inventory.", ex);
            }
        }

        private void inspectInventoryTarget(InventoryTarget target) {
            synchronized (inventoryTargets) {
                inventoryTargets.remove(target.inventory());
            }
            try {
                if (target.isPlacedQuantum()) {
                    inspectPlacedQuantum(target, (ResourcePackModelExecutor) traversalExecutor);
                    return;
                }
                if (target.openGuard != null) {
                    if (!target.openGuard.getAsBoolean()) return;
                    var models = (ResourcePackModelExecutor) traversalExecutor;
                    if (!report.isRepairMode()) {
                        models.inspectInventory(target.inventory(), report, target.identity, target.openGuard);
                        return;
                    }
                    var pending = NumericInventorySave.inspect(
                            report,
                            staged -> models.inspectInventory(
                                    target.inventory(), staged, target.identity, target.openGuard),
                            target.openGuard,
                            target.saveAction());
                    if (pending != null) awaitSave(pending, () -> {});
                    return;
                }
                Entity ownerEntity = target.ownerEntity();
                if (ownerEntity != null
                        && (!DoctorPhysicalInventoryAccess.canInspectEntity(
                                        ownerEntity, Slimefun.getSchedulerService()::isOwnedByCurrentRegion)
                                || DoctorPhysicalInventoryAccess.hasAttachedLootTable(ownerEntity))) {
                    if (traversalExecutor instanceof ResourcePackModelExecutor models && models.isNumericRefresh()) {
                        report.itemModelReadinessDeferred("entity inventory unavailable or unopened");
                    }
                    return;
                }
                Location owner = target.ownerLocation();
                if (ownerEntity instanceof Player player
                        && owner == null
                        && target.identity == null
                        && target.saveAction() == null
                        && traversalExecutor instanceof ResourcePackModelExecutor numeric
                        && numeric.hasPortableBridge()) {
                    inspectAutoPlayerSlots(target, player, numeric);
                    return;
                }
                if (owner != null
                        && target.saveAction() == null
                        && target.identity == null
                        && traversalExecutor instanceof ResourcePackModelExecutor numeric
                        && numeric.isNumericRefresh()) {
                    if (!Slimefun.getSchedulerService().isOwnedByCurrentRegion(owner)
                            || !owner.getWorld().isChunkLoaded(owner.getBlockX() >> 4, owner.getBlockZ() >> 4)) {
                        report.itemModelReadinessDeferred("physical container unloaded or unowned");
                        return;
                    }
                    var current = owner.getBlock().getState(false);
                    if (target.nextSlot > 0 || current instanceof org.bukkit.block.Container) {
                        var journal = numeric.beginPhysicalJournal();
                        target.nextSlot = numeric.inspectPhysicalSlice(
                                target.inventory(),
                                owner,
                                report,
                                target.nextSlot,
                                () -> !aborted && !shuttingDown,
                                System::nanoTime,
                                journal);
                        if (journal != null && !journal.isEmpty()) {
                            flushPhysicalJournal(target, owner, numeric, journal.seal());
                            return;
                        }
                        if (target.nextSlot > 0 && !aborted && !shuttingDown) {
                            // Re-enter the same bounded dispatcher before releasing this
                            // callback's pending count. Completion cannot race the handoff.
                            inventories.add(target);
                        }
                        return;
                    }
                    Inventory backing = DoctorPhysicalInventoryAccess.getInventory(current);
                    if (backing == null || !backing.equals(target.inventory())) {
                        report.itemModelReadinessDeferred("physical inventory replaced or unavailable");
                        return;
                    }
                }
                if (traversalExecutor instanceof ItemModelEnableExecutor
                        || traversalExecutor instanceof ItemModelRepairExecutor) {
                    boolean changed = ResourcePackModelExecutor.inspectStandaloneInventory(
                            traversalExecutor,
                            target.inventory(),
                            report,
                            target.saveAction() == null ? owner : null,
                            target.identity);
                    if (changed && target.saveAction() != null)
                        awaitSave(target.saveAction().get(), () -> {});
                    return;
                }
                // Physical tile inventories can wait in the bounded queue.
                // Recheck loot metadata on the owning region before reading
                // slots; do not load a chunk to complete an old scan target.
                if (owner != null
                        && target.saveAction() == null
                        && (!owner.getWorld().isChunkLoaded(owner.getBlockX() >> 4, owner.getBlockZ() >> 4)
                                || DoctorPhysicalInventoryAccess.hasAttachedLootTable(
                                        owner.getBlock().getState()))) {
                    return;
                }
                var save = target.saveAction();
                if (save != null
                        && target.identity != null
                        && report.isRepairMode()
                        && traversalExecutor instanceof ResourcePackModelExecutor models
                        && models.isNumericRefresh()) {
                    var pending = NumericInventorySave.inspect(
                            report,
                            staged -> models.inspectInventory(target.inventory(), staged, target.identity),
                            save);
                    if (pending != null) {
                        awaitSave(pending, () -> {});
                    }
                    return;
                }
                boolean changed = traversalExecutor == null
                        ? doctor.repairInventory(target.inventory(), report.isRepairMode(), report)
                        : traversalExecutor instanceof ResourcePackModelExecutor models && target.identity != null
                                ? models.inspectInventory(target.inventory(), report, target.identity)
                                : traversalExecutor.inspectInventory(target.inventory(), report);
                if (changed && target.saveAction() != null)
                    awaitSave(target.saveAction().get(), () -> {});
            } catch (RuntimeException ex) {
                report.failure();
                plugin.getLogger().log(Level.WARNING, "Item doctor failed to inspect an inventory.", ex);
            }
        }

        private void inspectPlacedQuantum(InventoryTarget target, ResourcePackModelExecutor models) {
            var owner = target.ownerLocation();
            if (!models.hasPortableBridge()
                    || !report.isRepairMode()
                    || owner == null
                    || target.saveAction() == null
                    || !ownsLoadedChunk(owner)) {
                report.itemModelReadinessDeferred("placed Quantum owner unavailable");
                return;
            }
            var controller = Slimefun.getDatabaseManager().getBlockDataController();
            var data = controller.getBlockDataFromCache(owner);
            var menu = data == null ? null : data.getBlockMenu();
            if (menu == null
                    || menu.toInventory() != target.inventory()
                    || !target.identity.equals("PLACED_QUANTUM:" + data.getKey())) {
                report.itemModelReadinessDeferred("placed Quantum menu retired");
                return;
            }
            // Networks may edit slots, but a reset inside its callback invalidates this save.
            Object backing;
            try {
                backing = menu.doctorBackingGeneration();
            } catch (IllegalStateException unavailable) {
                report.itemModelReadinessDeferred("placed Quantum menu rebuilding");
                return;
            }
            var publication = models.quantum()
                    .preparePlaced(
                            data,
                            report,
                            models.beginPhysicalJournal(),
                            () -> !aborted
                                    && !shuttingDown
                                    && activeRun == this
                                    && ownsLoadedChunk(owner)
                                    && data.getBlockMenu() == menu
                                    && menu.toInventory() == target.inventory()
                                    && menu.doctorBackingGeneration() == backing);
            if (publication == null) return;
            var scheduler = Slimefun.getSchedulerService();
            dispatchJournalWork(scheduler::runAsync, () -> {
                NumericPhysicalJournal.Receipt receipt;
                try {
                    receipt = publication.force();
                } catch (java.io.IOException failure) {
                    throw new java.io.UncheckedIOException(failure);
                }
                dispatchJournalWork(task -> scheduler.runAt(owner, task), () -> {
                    if (!publication.publish(receipt)) {
                        report.itemModelReadinessDeferred("placed Quantum changed during backup");
                        return;
                    }
                    // Count one owner, never the reserve amount. Do not rewind live transfers on save failure.
                    awaitSave(
                            NumericInventorySave.placedQuantum(
                                    report,
                                    models.physicalBackup(),
                                    controller.saveCurrentBlockInventoryAsync(data, menu, target.inventory(), backing)),
                            () -> {});
                });
            });
        }

        private void inspectAutoPlayerSlots(InventoryTarget target, Player player, ResourcePackModelExecutor numeric) {
            var inventory = target.inventory();
            var scheduler = Slimefun.getSchedulerService();
            boolean ender = inventory.equals(player.getEnderChest());
            String identity = numeric.inventoryIdentity(inventory);
            BooleanSupplier current = () -> !aborted
                    && !shuttingDown
                    && DoctorOpenedInventoryAccess.isPlayerAvailable(player, scheduler)
                    && inventory.getHolder() == player
                    && inventory.equals(ender ? player.getEnderChest() : player.getInventory())
                    && NumericRefreshInventoryOwners.allowsInventory(inventory, identity, report);
            if (!current.getAsBoolean()) {
                report.itemModelReadinessDeferred("player inventory no longer available");
                return;
            }
            var slots = new NumericSlots.Storage(inventory, identity + ":");
            var batch = numeric.beginPhysicalJournal();
            target.nextSlot = numeric.inspectSlotSlice(
                    slots, report, target.nextSlot, current, System::nanoTime, System.nanoTime(), batch);
            if (batch.isEmpty()) {
                if (target.nextSlot > 0 && current.getAsBoolean()) inventories.add(target);
                return;
            }
            var pending = batch.seal();
            dispatchJournalWork(scheduler::runAsync, () -> {
                NumericPhysicalJournal.Receipt receipt;
                try {
                    receipt = pending.force();
                } catch (java.io.IOException failure) {
                    throw new java.io.UncheckedIOException(failure);
                }
                dispatchFor(player, () -> {
                    if (!numeric.publishSlots(slots, report, current, receipt)) {
                        report.itemModelReadinessDeferred("player inventory retired during backup");
                    } else if (target.nextSlot > 0 && current.getAsBoolean()) {
                        inventories.add(target);
                    }
                });
            });
        }

        private void flushPhysicalJournal(
                InventoryTarget target,
                Location owner,
                ResourcePackModelExecutor numeric,
                NumericPhysicalJournal.Pending pending) {
            // The pending count transfers from owner to I/O to owner with no zero-count gap.
            // The queue only ever retains cursors, never a backlog of serialized inventories.
            dispatchJournalWork(task -> Slimefun.getSchedulerService().runAsync(task), () -> {
                NumericPhysicalJournal.Receipt receipt;
                try {
                    receipt = pending.force();
                } catch (java.io.IOException failure) {
                    throw new java.io.UncheckedIOException(failure);
                }
                dispatchJournalWork(task -> Slimefun.getSchedulerService().runAt(owner, task), () -> {
                    if (numeric.publishPhysical(
                                    target.inventory(), owner, report, () -> !aborted && !shuttingDown, receipt)
                            && target.nextSlot > 0
                            && !aborted
                            && !shuttingDown) {
                        inventories.add(target);
                    }
                });
            });
        }

        private void dispatchJournalWork(java.util.function.Function<Runnable, TaskHandle> submit, Runnable work) {
            NumericPhysicalJournal.dispatch(
                    pendingOwnedWork, () -> !aborted && !shuttingDown, submit, work, failure -> {
                        report.failure();
                        plugin.getLogger().log(Level.WARNING, "Physical upgrade paused for this container.", failure);
                    });
        }

        private void inspectDroppedItem(Item itemEntity) {
            try {
                if (!DoctorPhysicalInventoryAccess.canInspectEntity(
                        itemEntity, Slimefun.getSchedulerService()::isOwnedByCurrentRegion)) {
                    return;
                }
                if (traversalExecutor instanceof ResourcePackModelExecutor models && models.isNumericRefresh()) {
                    models.inspectNumericDropped(itemEntity, report, () -> !aborted && !shuttingDown);
                    return;
                }
                ItemStack item = itemEntity.getItemStack();
                boolean changed = traversalExecutor == null
                        ? doctor.inspectItem(item, report.isRepairMode(), report)
                        : traversalExecutor instanceof ResourcePackModelExecutor models
                                ? models.inspectItem(item, report, "entity:" + itemEntity.getUniqueId())
                                : traversalExecutor.inspectItem(item, report);
                if (changed) itemEntity.setItemStack(item);
            } catch (RuntimeException ex) {
                report.failure();
                plugin.getLogger().log(Level.WARNING, "Item doctor failed to inspect a dropped item.", ex);
            }
        }

        private void startBackpackTask() {
            ProfileDataController controller = Slimefun.getDatabaseManager().getProfileDataController();
            controller.getAllBackpackIdsAsync().whenComplete((ids, error) -> {
                if (aborted || shuttingDown) {
                    return;
                }
                Slimefun.getSchedulerService().run(() -> {
                    if (aborted || shuttingDown) {
                        return;
                    }
                    if (error != null) {
                        report.failure();
                        plugin.getLogger()
                                .log(Level.WARNING, "Item doctor could not enumerate stored backpacks.", error);
                        backpacksDone = true;
                        if (pass != null) pass.backpacksDone = true;
                        finishIfReady();
                        return;
                    }

                    if (pass != null) pass.backpackIdsRemaining = ids.size();
                    backpackIds = ids.iterator();
                    processNextBackpack();
                });
            });
        }

        private void processNextBackpack() {
            if (this.aborted || ItemDoctorService.this.shuttingDown) {
                return;
            }
            if (!this.backpackIds.hasNext()) {
                this.backpacksDone = true;
                if (pass != null) pass.backpacksDone = true;
                this.finishIfReady();
                return;
            }
            String id = this.backpackIds.next();
            ProfileDataController controller = Slimefun.getDatabaseManager().getProfileDataController();
            controller.getBackpackForMaintenanceAsync(id).whenComplete((loadedBackpack, error) -> {
                if (this.aborted || ItemDoctorService.this.shuttingDown) {
                    this.releaseMaintenanceBackpack(
                            controller, (ProfileDataController.MaintenanceBackpack) loadedBackpack);
                    return;
                }
                TaskHandle scheduled = Slimefun.getSchedulerService().run(() -> {
                    if (this.aborted || ItemDoctorService.this.shuttingDown) {
                        this.releaseMaintenanceBackpack(
                                controller, (ProfileDataController.MaintenanceBackpack) loadedBackpack);
                        return;
                    }
                    if (error != null) {
                        this.report.failure();
                        ItemDoctorService.this
                                .plugin
                                .getLogger()
                                .log(Level.WARNING, "Item doctor could not load backpack " + id + ".", (Throwable)
                                        error);
                    } else if (loadedBackpack != null) {
                        if (this.traversalExecutor instanceof ResourcePackModelExecutor
                                && Slimefun.getSchedulerService().isFolia()) {
                            boolean inspected = controller.runWhileMaintenanceBackpackOwned(
                                    loadedBackpack.backpack(),
                                    () -> this.repairBackpack(
                                            controller, loadedBackpack.backpack(), loadedBackpack.maintenanceOwned()));
                            if (!inspected) {
                                this.report.failure();
                                this.releaseMaintenanceBackpack(
                                        controller, (ProfileDataController.MaintenanceBackpack) loadedBackpack);
                                ItemDoctorService.this
                                        .plugin
                                        .getLogger()
                                        .warning("Resource-pack Doctor deferred a gameplay-owned backpack on Folia: "
                                                + id);
                            }
                        } else {
                            this.repairBackpack(
                                    controller, loadedBackpack.backpack(), loadedBackpack.maintenanceOwned());
                        }
                    }
                    if (pass != null) pass.backpackIdsRemaining--;
                    this.processNextBackpack();
                });
                if (scheduled.isCancelled() && !ItemDoctorService.this.plugin.isEnabled()) {
                    this.releaseMaintenanceBackpack(
                            controller, (ProfileDataController.MaintenanceBackpack) loadedBackpack);
                }
            });
        }

        private void releaseMaintenanceBackpack(
                ProfileDataController controller, @Nullable ProfileDataController.MaintenanceBackpack loadedBackpack) {
            if (loadedBackpack != null && loadedBackpack.maintenanceOwned()) {
                controller.releaseMaintenanceBackpack(loadedBackpack.backpack());
            }
        }

        private void repairBackpack(
                ProfileDataController controller, PlayerBackpack backpack, boolean maintenanceLoaded) {
            boolean saveStarted = false;
            try {
                if (backpack.isInvalid()) return;
                report.backpackScanned();
                if (traversalExecutor instanceof ResourcePackModelExecutor models && models.isNumericRefresh()) {
                    Inventory inventory = backpack.getInventory();
                    var guard = DoctorOpenedInventoryAccess.maintenanceGuard(
                            backpack, inventory, () -> !aborted && !shuttingDown, report);
                    String identity = "backpack:" + backpack.getUniqueId();
                    if (!report.isRepairMode()) {
                        models.inspectInventory(inventory, report, identity, guard);
                        return;
                    }
                    var pending = NumericInventorySave.inspect(
                            report,
                            staged -> models.inspectInventory(inventory, staged, identity, guard),
                            guard,
                            () -> controller.saveBackpackInventoryAsync(backpack));
                    if (pending != null) {
                        saveStarted = true;
                        awaitSave(pending, () -> {
                            if (maintenanceLoaded) controller.releaseMaintenanceBackpack(backpack);
                        });
                    }
                    return;
                }
                boolean changed = traversalExecutor == null
                        ? doctor.repairInventory(backpack.getInventory(), report.isRepairMode(), report)
                        : traversalExecutor instanceof ResourcePackModelExecutor models
                                ? models.inspectInventory(
                                        backpack.getInventory(), report, "backpack:" + backpack.getUniqueId())
                                : traversalExecutor.inspectInventory(backpack.getInventory(), report);
                if (changed) {
                    CompletableFuture<Void> save = controller.saveBackpackInventoryAsync(backpack);
                    saveStarted = true;
                    awaitSave(save, () -> {
                        if (maintenanceLoaded) controller.releaseMaintenanceBackpack(backpack);
                    });
                }
            } catch (RuntimeException ex) {
                report.failure();
                plugin.getLogger()
                        .log(
                                Level.WARNING,
                                "Item doctor failed to inspect backpack " + backpack.getUniqueId() + '.',
                                ex);
            } finally {
                if (maintenanceLoaded && !saveStarted) controller.releaseMaintenanceBackpack(backpack);
            }
        }

        private void awaitSave(CompletableFuture<Void> save, Runnable release) {
            this.pendingOwnedWork.incrementAndGet();
            save.whenComplete((ignored, failure) -> {
                if (failure != null) {
                    this.report.failure();
                    ItemDoctorService.this
                            .plugin
                            .getLogger()
                            .log(Level.WARNING, "Item Doctor could not persist a repaired inventory.", (Throwable)
                                    failure);
                }
                try {
                    release.run();
                } finally {
                    this.pendingOwnedWork.decrementAndGet();
                    this.finishIfReady();
                }
            });
        }

        private synchronized void abort() {
            if (aborted) {
                return;
            }

            aborted = true;
            cancelInventoryTask();
            if (!report.isComplete()) {
                report.markComplete();
            }
            currentReport = null;
            lastReport = report;
            activeRun = null;
            serverRunActive.set(false);
        }

        private synchronized void finishIfReady() {
            if (this.aborted
                    || !this.inventoriesDone
                    || !this.backpacksDone
                    || this.pendingOwnedWork.get() != 0
                    || this.report.isComplete()) {
                return;
            }
            this.report.markComplete();
            ItemDoctorService.this.currentReport = null;
            ItemDoctorService.this.lastReport = this.report;
            ItemDoctorService.this.activeRun = null;
            ItemDoctorService.this.serverRunActive.set(false);
            ItemDoctorService.this.logCompletion(this.report);
            try {
                this.completion.accept(this.report);
            } catch (RuntimeException ex) {
                ItemDoctorService.this
                        .plugin
                        .getLogger()
                        .log(Level.WARNING, "Item doctor completion callback failed.", ex);
            }
        }
    }

    private void logCompletion(ItemDoctorReport report) {
        plugin.getLogger()
                .info("Slimefun item doctor " + report.getModeName() + " completed: "
                        + report.getScannedStacks() + " stacks scanned, "
                        + report.getCjkStacks() + " with Chinese presentation, "
                        + report.getRepairedStacks() + " stacks repaired; "
                        + report.getScannedBlocks() + " Slimefun blocks scanned, "
                        + report.getCjkBlocks() + " with Chinese names, "
                        + report.getRepairedBlocks() + " block names repaired; "
                        + report.getFailures() + " failures.");

        if (report.getItemModelReadinessDeferrals() != 0L) {
            plugin.getLogger()
                    .info("Item-model traversal deferred "
                            + report.getItemModelReadinessDeferrals() + " inventory targets: "
                            + report.getItemModelReadinessDeferralCounts()
                            + ". These are not item failures. Unready cached data remains protected.");
        }

        if (!report.getUnknownIdSamples().isEmpty()) {
            plugin.getLogger()
                    .warning("Item doctor found unknown Slimefun IDs; display names can be recovered "
                            + "but lore remains protected: "
                            + String.join(", ", report.getUnknownIdSamples()));
        }
        if (!report.getUnresolvedTemplateSamples().isEmpty()) {
            plugin.getLogger()
                    .warning("Item doctor left protected or unresolved CJK lore on these Slimefun IDs: "
                            + String.join(", ", report.getUnresolvedTemplateSamples()));
        }
        if (!report.getUnknownBlockIdSamples().isEmpty()) {
            plugin.getLogger()
                    .warning("Item doctor found unknown persisted Slimefun block IDs; no block identity was rewritten: "
                            + String.join(", ", report.getUnknownBlockIdSamples()));
        }
    }

    private static final class InventoryTarget {
        private final Inventory inventory;
        private volatile Supplier<CompletableFuture<Void>> saveAction;
        private volatile Entity ownerEntity;
        private volatile Location ownerLocation;
        private volatile String identity;
        private int nextSlot;
        private volatile BooleanSupplier openGuard;

        private InventoryTarget(
                Inventory inventory,
                @Nullable Supplier<CompletableFuture<Void>> saveAction,
                @Nullable Entity ownerEntity,
                @Nullable Location ownerLocation,
                @Nullable String identity) {
            this.inventory = inventory;
            this.saveAction = saveAction;
            this.ownerEntity = ownerEntity;
            this.ownerLocation = ownerLocation;
            this.identity = identity;
        }

        private boolean isPlacedQuantum() {
            return identity != null && identity.startsWith("PLACED_QUANTUM:");
        }

        private Inventory inventory() {
            return this.inventory;
        }

        @Nullable private Supplier<CompletableFuture<Void>> saveAction() {
            return this.saveAction;
        }

        @Nullable private Entity ownerEntity() {
            return this.ownerEntity;
        }

        @Nullable private Location ownerLocation() {
            return this.ownerLocation;
        }

        private synchronized void merge(
                @Nullable Supplier<CompletableFuture<Void>> additionalAction,
                @Nullable Entity additionalEntity,
                @Nullable Location additionalLocation,
                @Nullable String identity) {
            if (identity != null) {
                this.identity = identity;
            }
            if (additionalAction != null && additionalAction != this.saveAction) {
                if (this.saveAction == null) {
                    this.saveAction = additionalAction;
                } else {
                    Supplier<CompletableFuture<Void>> previousAction = this.saveAction;
                    this.saveAction = () -> CompletableFuture.allOf(
                            (CompletableFuture) previousAction.get(), (CompletableFuture) additionalAction.get());
                }
            }
            if (this.ownerEntity == null && additionalEntity != null) {
                this.ownerEntity = additionalEntity;
                this.ownerLocation = null;
            } else if (this.ownerEntity == null && this.ownerLocation == null && additionalLocation != null) {
                this.ownerLocation = additionalLocation;
            }
        }
    }

    public ResourcePackDoctorService getResourcePackDoctor() {
        return this.resourcePackDoctor;
    }

    boolean startResourcePackRun(
            ResourcePackModelExecutor executor, ResourcePackPassProgress pass, Consumer<ItemDoctorReport> completion) {
        return this.startServerRun(pass.loaded.isRepairMode(), false, executor, completion, pass);
    }
}
