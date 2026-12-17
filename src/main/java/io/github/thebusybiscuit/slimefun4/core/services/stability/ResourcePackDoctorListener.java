package io.github.thebusybiscuit.slimefun4.core.services.stability;

import com.xzavier0722.mc.plugin.slimefun4.storage.controller.BlockDataController;
import com.xzavier0722.mc.plugin.slimefun4.storage.controller.SlimefunBlockData;
import com.xzavier0722.mc.plugin.slimefun4.storage.controller.SlimefunChunkData;
import com.xzavier0722.mc.plugin.slimefun4.storage.event.SlimefunChunkDataLoadEvent;
import io.github.thebusybiscuit.slimefun4.api.player.PlayerBackpack;
import io.github.thebusybiscuit.slimefun4.implementation.Slimefun;
import java.util.Iterator;
import java.util.function.BooleanSupplier;
import java.util.logging.Level;
import me.mrCookieSlime.Slimefun.api.inventory.BlockMenu;
import org.bukkit.Chunk;
import org.bukkit.Location;
import org.bukkit.block.BlockState;
import org.bukkit.block.Container;
import org.bukkit.entity.Entity;
import org.bukkit.entity.HumanEntity;
import org.bukkit.entity.Item;
import org.bukkit.entity.ItemFrame;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityPickupItemEvent;
import org.bukkit.event.inventory.InventoryOpenEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.server.PluginDisableEvent;
import org.bukkit.event.world.ChunkLoadEvent;
import org.bukkit.event.world.EntitiesLoadEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.InventoryView;
import org.bukkit.inventory.ItemStack;

/** Deferred model cleanup requires an authorized, active operation, including opt-in numeric live repair. */
final class ResourcePackDoctorListener implements Listener {
    private final NumericLiveJournal liveJournal = new NumericLiveJournal();
    private final NumericPlayerVisits players;
    private final Slimefun plugin;
    private final ResourcePackDoctorService service;
    private final ItemDoctorReport report = new ItemDoctorReport(true);

    ResourcePackDoctorListener(Slimefun plugin, ResourcePackDoctorService service) {
        this.plugin = plugin;
        this.service = service;
        this.players = new NumericPlayerVisits(service, liveJournal);
    }

    private ResourcePackModelExecutor packExecutor() {
        var expected = service.deferredExecutor();
        return service.catchup() == null ? expected : null;
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onDisable(PluginDisableEvent event) {
        service.unregisterNetworksDrawerMaintenance(event.getPlugin());
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onJoin(PlayerJoinEvent event) {
        var window = service.catchup();
        if (window != null) {
            var joining = event.getPlayer();
            Slimefun.getSchedulerService().runForLater(joining, () -> window.join(joining), 20L);
            return;
        }
        ResourcePackModelExecutor expected = packExecutor();
        if (expected == null) {
            return;
        }
        Player player = event.getPlayer();
        Slimefun.getSchedulerService()
                .runForLater(
                        (Entity) player,
                        () -> {
                            if (this.service.deferredExecutor() != expected) return;
                            if (expected.isNumericRefresh()) {
                                players.inspect(Slimefun.getSchedulerService(), expected, player, true, null);
                            } else if (player.isOnline()) {
                                this.inventory(
                                        expected,
                                        (Inventory) player.getInventory(),
                                        "player:" + String.valueOf(player.getUniqueId()) + ":inventory");
                                this.inventory(
                                        expected,
                                        player.getEnderChest(),
                                        "player:" + String.valueOf(player.getUniqueId()) + ":ender-chest");
                            }
                        },
                        20L);
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onOpen(InventoryOpenEvent event) {
        var window = service.catchup();
        if (window != null) {
            var opened = event.getInventory();
            if (opened instanceof org.bukkit.inventory.DoubleChestInventory) return;
            var target = DoctorOpenedInventoryAccess.capture(event.getPlayer(), opened, Slimefun.getSchedulerService());
            if (target == null || target.location() == null) return;
            if (target.holder() instanceof Container) window.tile(target.location());
            else if (target.holder() instanceof BlockMenu menu) {
                var controller = Slimefun.getDatabaseManager().getBlockDataController();
                var data = controller.getBlockDataFromCache(menu.getLocation());
                if (data != null && data.getBlockMenu() == menu) window.menu(data);
            }
            return;
        }
        ResourcePackModelExecutor executor = packExecutor();
        if (executor == null) {
            return;
        }
        if (executor.isNumericRefresh()) {
            HumanEntity viewer = event.getPlayer();
            InventoryView view = event.getView();
            scheduleNumericOpen(viewer, view, event.getInventory(), executor);
            if (viewer instanceof Player player) {
                var scheduler = Slimefun.getSchedulerService();
                scheduler.runFor(player, () -> players.inspect(scheduler, executor, player, false, view));
            }
            return;
        } else {
            scheduleLegacyOpen(event, executor);
        }
        Slimefun.getSchedulerService().runFor((Entity) event.getPlayer(), () -> {
            if (this.service.deferredExecutor() != executor) return;
            this.inventory(
                    executor,
                    (Inventory) event.getPlayer().getInventory(),
                    "player:" + String.valueOf(event.getPlayer().getUniqueId()) + ":inventory");
            if (this.service.deferredExecutor() != executor) {
                return;
            }
            ItemStack cursor = event.getPlayer().getItemOnCursor();
            if (executor.inspectItem(
                    cursor,
                    this.report,
                    "player:" + String.valueOf(event.getPlayer().getUniqueId()) + ":cursor")) {
                event.getPlayer().setItemOnCursor(cursor);
            }
        });
    }

    private void scheduleLegacyOpen(InventoryOpenEvent event, ResourcePackModelExecutor executor) {
        Inventory opened = event.getInventory();
        InventoryHolder holder = opened.getHolder();
        Runnable repair = () -> {
            if (this.service.deferredExecutor() != executor) return;
            String identity = holder instanceof PlayerBackpack backpack
                    ? "backpack:" + backpack.getUniqueId()
                    : executor.inventoryIdentity(opened);
            this.inventory(executor, opened, identity);
        };
        if (holder instanceof Entity) {
            Entity entity = (Entity) holder;
            Slimefun.getSchedulerService().runFor(entity, repair);
        } else if (opened.getLocation() != null) {
            Slimefun.getSchedulerService().runAt(opened.getLocation(), repair);
        } else if (holder instanceof PlayerBackpack
                || !Slimefun.getSchedulerService().isFolia()) {
            Slimefun.getSchedulerService().runFor((Entity) event.getPlayer(), repair);
        }
    }

    private void scheduleNumericOpen(
            HumanEntity viewer, InventoryView view, Inventory opened, ResourcePackModelExecutor executor) {
        var scheduler = Slimefun.getSchedulerService();
        var live = service.numericOpenReport();
        try {
            // A combined view is never a single stock owner. The chunk sweep handles
            // physical halves separately, subject to the shop admission rules.
            var target = opened instanceof org.bukkit.inventory.DoubleChestInventory
                    ? null
                    : DoctorOpenedInventoryAccess.capture(viewer, opened, scheduler);
            if (target == null) {
                live.itemModelOwnerDeferred(false);
                return;
            }
            BooleanSupplier authorized = target.numericGuard(
                    viewer,
                    scheduler,
                    () -> Slimefun.getDatabaseManager().getBlockDataController(),
                    () -> service.deferredExecutor() == executor
                            && DoctorOpenedInventoryAccess.isPlayerAvailable(viewer, scheduler)
                            && viewer.getOpenInventory() == view,
                    live);
            scheduler.runFor(
                    viewer,
                    () -> inspectNumericOpen(viewer, view, target, executor, authorized, live, 0),
                    () -> live.itemModelOwnerDeferred(false));
        } catch (RuntimeException | LinkageError failure) {
            live.failure();
            plugin.getLogger().log(Level.WARNING, "Could not capture an open numeric inventory.", failure);
        }
    }

    private void inspectNumericOpen(
            HumanEntity viewer,
            InventoryView view,
            DoctorOpenedInventoryAccess.Target target,
            ResourcePackModelExecutor executor,
            BooleanSupplier authorized,
            ItemDoctorReport live,
            int first) {
        try {
            if (!authorized.getAsBoolean()) return;
            Inventory opened = target.opened();
            if (target.holder() instanceof Container) {
                var scheduler = Slimefun.getSchedulerService();
                var batch = executor.beginPhysicalJournal();
                int next = executor.inspectPhysicalSlice(
                        opened, target.location(), live, first, authorized, System::nanoTime, batch);
                Runnable resume = () -> {
                    if (next > 0 && service.deferredExecutor() == executor) {
                        scheduler.runForLater(
                                viewer,
                                () -> inspectNumericOpen(viewer, view, target, executor, authorized, live, next),
                                () -> live.itemModelOwnerDeferred(false),
                                1L);
                    }
                };
                if (batch != null && !batch.isEmpty()) {
                    liveJournal.submit(
                            scheduler,
                            executor,
                            service,
                            opened,
                            target.location(),
                            live,
                            authorized,
                            batch.seal(),
                            viewer,
                            resume);
                } else {
                    resume.run();
                }
            } else if (target.holder() instanceof BlockMenu menu) {
                var data =
                        Slimefun.getDatabaseManager().getBlockDataController().getBlockDataFromCache(target.location());
                if (data != null && data.getBlockMenu() == menu) {
                    service.repairReadyNumericMenu(data, executor, live, authorized);
                } else {
                    live.itemModelOwnerDeferred(false);
                }
            } else if (target.holder() instanceof PlayerBackpack backpack) {
                var pending = NumericInventorySave.inspect(
                        live,
                        staged -> executor.inspectInventory(
                                opened, staged, "backpack:" + backpack.getUniqueId(), authorized),
                        authorized,
                        () -> Slimefun.getDatabaseManager()
                                .getProfileDataController()
                                .saveBackpackInventoryAsync(backpack));
                if (pending != null) {
                    pending.whenComplete((ignored, failure) -> {
                        if (failure != null) {
                            live.failure();
                            plugin.getLogger()
                                    .log(Level.WARNING, "Could not persist an open numeric backpack.", failure);
                        }
                    });
                }
            } else if (target.holder() instanceof Player player) {
                if (player != viewer) {
                    live.itemModelOwnerDeferred(false);
                    return;
                }
                players.opened(Slimefun.getSchedulerService(), executor, player, opened, view, live, authorized);
            } else if (target.holder() instanceof Entity) {
                executor.inspectInventory(opened, live, executor.inventoryIdentity(opened), authorized);
            }
        } catch (RuntimeException | LinkageError failure) {
            live.failure();
            plugin.getLogger().log(Level.WARNING, "Could not finish an open numeric inventory.", failure);
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onPickup(EntityPickupItemEvent event) {
        ResourcePackModelExecutor executor = packExecutor();
        if (executor == null || !(event.getEntity() instanceof Player)) {
            return;
        }
        if (executor.isNumericRefresh()) {
            executor.inspectNumericDropped(
                    event.getItem(),
                    this.report,
                    () -> this.service.deferredExecutor() == executor && !event.isCancelled());
            return;
        }
        ItemStack item = event.getItem().getItemStack();
        if (executor.inspectItem(
                item, this.report, "entity:" + String.valueOf(event.getItem().getUniqueId()))) {
            event.getItem().setItemStack(item);
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onChunkLoad(ChunkLoadEvent event) {
        var window = service.catchup();
        if (window != null) {
            if (!event.isNewChunk()) window.chunk(event.getChunk());
            return;
        }
        ResourcePackModelExecutor expected = packExecutor();
        if (expected == null) {
            return;
        }
        Chunk chunk = event.getChunk();
        var anchor = BlockDataController.chunkSchedulerAnchor(chunk);
        Slimefun.getSchedulerService().runAt(anchor, () -> {
            if (this.service.deferredExecutor() != expected
                    || !ItemDoctorService.ownsLoadedChunk(anchor)
                    || !chunk.isLoaded()) {
                return;
            }
            if (expected.isNumericRefresh()) {
                // Only live upgrade work uses the continuation. Capture positions, then
                // read current block states on the owning region in each later slice.
                visitChunkSlice(
                        chunk, anchor, expected, chunk.getTileEntities(false), 0, chunk.getEntities(), 0, null, 0);
                return;
            }
            for (BlockState blockState : chunk.getTileEntities()) {
                Inventory inventory = DoctorPhysicalInventoryAccess.getInventory(blockState);
                if (inventory == null) continue;
                this.inventory(
                        expected,
                        inventory,
                        "block:" + String.valueOf(chunk.getWorld().getUID()) + ":" + blockState.getX() + ":"
                                + blockState.getY() + ":" + blockState.getZ());
            }
            for (Entity entity : chunk.getEntities()) {
                if (entity instanceof ItemFrame || DoctorPhysicalInventoryAccess.isEntityTraversalTarget(entity)) {
                    Slimefun.getSchedulerService().runFor(entity, () -> inspectEntity(entity, expected));
                }
            }
        });
    }

    private void visitChunkSlice(
            Chunk chunk,
            Location anchor,
            ResourcePackModelExecutor expected,
            BlockState[] tiles,
            int tileIndex,
            Entity[] entities,
            int entityIndex,
            Inventory pendingTile,
            int firstSlot) {
        var scheduler = Slimefun.getSchedulerService();
        if (this.service.deferredExecutor() != expected
                || !ItemDoctorService.ownsLoadedChunk(anchor)
                || !chunk.isLoaded()) return;
        for (int remaining = 4; remaining > 0; remaining--) {
            if (this.service.deferredExecutor() != expected || !chunk.isLoaded()) return;
            if (tileIndex < tiles.length) {
                BlockState state = tiles[tileIndex++].getBlock().getState(false);
                Inventory inventory =
                        pendingTile == null ? DoctorPhysicalInventoryAccess.getInventory(state) : pendingTile;
                if (inventory != null && (pendingTile != null || state instanceof org.bukkit.block.Container)) {
                    var live = service.numericTileReport();
                    var batch = expected.beginPhysicalJournal();
                    Location location = state.getLocation();
                    BooleanSupplier authorized = () -> service.deferredExecutor() == expected
                            && scheduler.isOwnedByCurrentRegion(anchor)
                            && chunk.isLoaded();
                    int nextSlot = expected.inspectPhysicalSlice(
                            inventory, location, live, firstSlot, authorized, System::nanoTime, batch);
                    if (nextSlot > 0 || (batch != null && !batch.isEmpty())) {
                        int resumeTile = nextSlot > 0 ? tileIndex - 1 : tileIndex;
                        int sameEntity = entityIndex;
                        Runnable resume = () -> {
                            if (!authorized.getAsBoolean()
                                    || (resumeTile >= tiles.length && sameEntity >= entities.length)) return;
                            scheduler.runAtLater(
                                    anchor,
                                    () -> visitChunkSlice(
                                            chunk,
                                            anchor,
                                            expected,
                                            tiles,
                                            resumeTile,
                                            entities,
                                            sameEntity,
                                            nextSlot > 0 ? inventory : null,
                                            Math.max(0, nextSlot)),
                                    1L);
                        };
                        if (batch != null && !batch.isEmpty()) {
                            liveJournal.submit(
                                    scheduler,
                                    expected,
                                    service,
                                    inventory,
                                    location,
                                    live,
                                    authorized,
                                    batch.seal(),
                                    null,
                                    resume);
                        } else {
                            resume.run();
                        }
                        return;
                    }
                    pendingTile = null;
                    firstSlot = 0;
                    break;
                }
                if (inventory != null) {
                    this.inventory(
                            expected,
                            inventory,
                            "block:" + chunk.getWorld().getUID() + ":" + state.getX() + ":" + state.getY() + ":"
                                    + state.getZ());
                }
            } else if (entityIndex < entities.length) {
                Entity entity = entities[entityIndex++];
                if (entity instanceof ItemFrame || DoctorPhysicalInventoryAccess.isEntityTraversalTarget(entity)) {
                    scheduler.runFor(entity, () -> inspectEntity(entity, expected));
                }
            } else {
                return;
            }
        }
        if (tileIndex < tiles.length || entityIndex < entities.length) {
            int nextTile = tileIndex;
            int nextEntity = entityIndex;
            scheduler.runAtLater(
                    anchor,
                    () -> visitChunkSlice(chunk, anchor, expected, tiles, nextTile, entities, nextEntity, null, 0),
                    1L);
        }
    }

    // Entity storage can become available after the terrain's ChunkLoadEvent.
    // A frame is not an InventoryHolder. Schedule it on its own entity owner,
    // never force-load a chunk or mutate it on the event's foreign thread.
    @EventHandler(priority = EventPriority.MONITOR)
    public void onEntitiesLoad(EntitiesLoadEvent event) {
        ResourcePackModelExecutor expected = packExecutor();
        if (expected == null) {
            return;
        }
        for (Entity entity : event.getEntities()) {
            if (entity instanceof ItemFrame) {
                Slimefun.getSchedulerService().runForLater(entity, () -> inspectEntity(entity, expected), 1L);
            }
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onSlimefunChunkLoad(SlimefunChunkDataLoadEvent event) {
        ResourcePackModelExecutor expected = packExecutor();
        if (expected != null) {
            this.repairMenus(event.getChunkData(), 20, expected);
        }
    }

    private void repairMenus(SlimefunChunkData chunk, int attempts, ResourcePackModelExecutor active) {
        var anchor = chunk.getSchedulerAnchor();
        if (anchor == null) return;
        Slimefun.getSchedulerService()
                .runAtLater(
                        anchor,
                        () -> {
                            if (this.service.deferredExecutor() != active
                                    || !ItemDoctorService.ownsChunkData(anchor, chunk)) {
                                return;
                            }
                            if (active.isNumericRefresh()) {
                                // A lazy record must not postpone every ready
                                // inventory in this chunk. The completed-load
                                // notification handles later successful reads.
                                repairNumericMenus(
                                        anchor, chunk, chunk.getAllBlockData().iterator(), active);
                                return;
                            }
                            for (SlimefunBlockData data : chunk.getAllBlockData()) {
                                if (data.isDataLoaded()) continue;
                                if (attempts > 0) {
                                    this.repairMenus(chunk, attempts - 1, active);
                                } else {
                                    this.plugin
                                            .getLogger()
                                            .warning(
                                                    "Resource-pack Doctor deferred a chunk with unfinished inventory reads.");
                                }
                                return;
                            }
                            BlockDataController controller =
                                    Slimefun.getDatabaseManager().getBlockDataController();
                            for (SlimefunBlockData data : chunk.getAllBlockData()) {
                                BlockMenu menu = data.getBlockMenu();
                                if (menu == null
                                        || data.isPendingRemove()
                                        || controller.isInventoryMutationBlocked(data.getLocation())) continue;
                                if (this.service.deferredExecutor() != active) return;
                                // The backpack helper resolves the holder before the executor can check
                                // the backing region. A saved menu already has an explicit identity.
                                var inventory = menu.toInventory();
                                boolean changed = active.inspectInventory(
                                        inventory,
                                        this.report,
                                        "BLOCK_INVENTORY:" + data.getKey(),
                                        () -> this.service.deferredExecutor() == active);
                                if (this.service.deferredExecutor() != active) return;
                                // A save reads every slot synchronously, including protected shop stock.
                                if (!changed) continue;
                                controller
                                        .saveCurrentBlockInventoryAsync(data, menu, inventory)
                                        .whenComplete((ignored, failure) -> {
                                            if (failure != null) {
                                                this.plugin
                                                        .getLogger()
                                                        .log(
                                                                Level.WARNING,
                                                                "Could not save deferred model cleanup.",
                                                                (Throwable) failure);
                                            }
                                        });
                            }
                        },
                        2L);
    }

    private void repairNumericMenus(
            Location anchor,
            SlimefunChunkData chunk,
            Iterator<SlimefunBlockData> records,
            ResourcePackModelExecutor expected) {
        if (this.service.deferredExecutor() != expected || !ItemDoctorService.ownsChunkData(anchor, chunk)) return;
        // Bound the continuation work per owner tick. No chunk tickets,
        // forced data reads or retry loop for naturally cold records.
        for (int i = 0; i < 4 && records.hasNext(); i++) {
            this.service.repairReadyNumericMenu(records.next(), expected, this.report);
        }
        if (records.hasNext()) {
            Slimefun.getSchedulerService()
                    .runAtLater(anchor, () -> repairNumericMenus(anchor, chunk, records, expected), 1L);
        }
    }

    private void inventory(ResourcePackModelExecutor expected, Inventory inventory, String identity) {
        if (this.service.deferredExecutor() != expected) return;
        if (expected.isNumericRefresh()) {
            // Open backpacks have their own guarded persistence path above.
            expected.inspectInventory(inventory, this.report, identity, () -> service.deferredExecutor() == expected);
            return;
        }
        if (!(inventory.getHolder() instanceof PlayerBackpack backpack)) {
            expected.inspectInventory(inventory, this.report, identity);
            return;
        }
        if (!expected.inspectInventory(inventory, this.report, identity)) return;
        var pending = Slimefun.getDatabaseManager().getProfileDataController().saveBackpackInventoryAsync(backpack);
        if (pending != null) {
            pending.whenComplete((ignored, failure) -> {
                if (failure != null) {
                    this.report.failure();
                    this.plugin.getLogger().log(Level.WARNING, "Could not persist deferred backpack cleanup.", failure);
                }
            });
        }
    }

    private void inspectEntity(Entity entity, ResourcePackModelExecutor expected) {
        // A load event can outlive its Doctor job. Never borrow the next job's plan or backup.
        if (this.service.deferredExecutor() != expected) {
            return;
        }
        if (entity instanceof ItemFrame frame) {
            expected.inspectFrame(
                    frame,
                    this.report,
                    () -> this.service.deferredExecutor() == expected
                            && Slimefun.getSchedulerService().isOwnedByCurrentRegion(frame));
            return;
        }
        if (!DoctorPhysicalInventoryAccess.canInspectEntity(
                entity, Slimefun.getSchedulerService()::isOwnedByCurrentRegion)) {
            return;
        }
        if (entity instanceof Player player && expected.isNumericRefresh()) {
            players.inspect(Slimefun.getSchedulerService(), expected, player, false, null);
            return;
        }
        Inventory inventory = DoctorPhysicalInventoryAccess.getEntityInventory(entity);
        if (inventory != null) {
            this.inventory(expected, inventory, "entity:" + String.valueOf(entity.getUniqueId()));
        } else if (entity instanceof Item) {
            Item dropped = (Item) entity;
            if (this.service.deferredExecutor() != expected) return;
            if (expected.isNumericRefresh()) {
                expected.inspectNumericDropped(dropped, this.report, () -> this.service.deferredExecutor() == expected);
                return;
            }
            ItemStack item = dropped.getItemStack();
            if (this.service.deferredExecutor() == expected
                    && expected.inspectItem(item, this.report, "entity:" + String.valueOf(dropped.getUniqueId()))) {
                dropped.setItemStack(item);
            }
        }
    }
}
