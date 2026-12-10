package io.github.thebusybiscuit.slimefun4.core.services.stability;

import com.xzavier0722.mc.plugin.slimefun4.storage.controller.BlockDataController;
import com.xzavier0722.mc.plugin.slimefun4.storage.controller.SlimefunBlockData;
import com.xzavier0722.mc.plugin.slimefun4.storage.controller.SlimefunChunkData;
import com.xzavier0722.mc.plugin.slimefun4.storage.event.SlimefunChunkDataLoadEvent;
import io.github.thebusybiscuit.slimefun4.api.player.PlayerBackpack;
import io.github.thebusybiscuit.slimefun4.implementation.Slimefun;
import java.util.Iterator;
import java.util.logging.Level;
import me.mrCookieSlime.Slimefun.api.inventory.BlockMenu;
import org.bukkit.Chunk;
import org.bukkit.Location;
import org.bukkit.block.BlockState;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Item;
import org.bukkit.entity.ItemFrame;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityPickupItemEvent;
import org.bukkit.event.inventory.InventoryOpenEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.world.ChunkLoadEvent;
import org.bukkit.event.world.EntitiesLoadEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;

/** Deferred model cleanup exists only after a saved, explicit install/uninstall authorization. */
final class ResourcePackDoctorListener implements Listener {
    private final Slimefun plugin;
    private final ResourcePackDoctorService service;
    private final ItemDoctorReport report = new ItemDoctorReport(true);

    ResourcePackDoctorListener(Slimefun plugin, ResourcePackDoctorService service) {
        this.plugin = plugin;
        this.service = service;
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onJoin(PlayerJoinEvent event) {
        ResourcePackModelExecutor expected = this.service.deferredExecutor();
        if (expected == null) {
            return;
        }
        Player player = event.getPlayer();
        Slimefun.getSchedulerService()
                .runForLater(
                        (Entity) player,
                        () -> {
                            if (this.service.deferredExecutor() == expected && player.isOnline()) {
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
        ResourcePackModelExecutor executor = this.service.deferredExecutor();
        if (executor == null) {
            return;
        }
        Inventory opened = event.getInventory();
        InventoryHolder holder = opened.getHolder();
        Runnable repair = () -> {
            if (this.service.deferredExecutor() != executor) return;
            String identity = holder instanceof PlayerBackpack backpack
                    ? "backpack:" + backpack.getUniqueId()
                    : executor.inventoryIdentity(opened);
            this.inventory(executor, opened, identity);
        };
        if (executor.isNumericRefresh() && holder instanceof BlockMenu menu && menu.getLocation() != null) {
            Slimefun.getSchedulerService().runAt(menu.getLocation(), () -> {
                if (this.service.deferredExecutor() != executor) return;
                var data = Slimefun.getDatabaseManager()
                        .getBlockDataController()
                        .getBlockDataFromCache(menu.getLocation());
                if (data != null && data.getBlockMenu() == menu && menu.toInventory() == opened) {
                    this.service.repairReadyNumericMenu(data, executor, this.report);
                }
            });
        } else if (holder instanceof Entity) {
            Entity entity = (Entity) holder;
            Slimefun.getSchedulerService().runFor(entity, repair);
        } else if (opened.getLocation() != null) {
            Slimefun.getSchedulerService().runAt(opened.getLocation(), repair);
        } else if (holder instanceof PlayerBackpack
                || !Slimefun.getSchedulerService().isFolia()) {
            Slimefun.getSchedulerService().runFor((Entity) event.getPlayer(), repair);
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
            if (executor.isNumericRefresh()) {
                if (event.getPlayer() instanceof Player player) {
                    executor.inspectNumericCursor(
                            player, this.report, () -> this.service.deferredExecutor() == executor);
                }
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

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onPickup(EntityPickupItemEvent event) {
        ResourcePackModelExecutor executor = this.service.deferredExecutor();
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
        ResourcePackModelExecutor expected = this.service.deferredExecutor();
        if (expected == null) {
            return;
        }
        Chunk chunk = event.getChunk();
        Slimefun.getSchedulerService().runAt(chunk.getBlock(0, 0, 0).getLocation(), () -> {
            if (this.service.deferredExecutor() != expected || !chunk.isLoaded()) {
                return;
            }
            if (expected.isNumericRefresh()) {
                // Only live upgrade work uses the continuation. Capture positions, then
                // read current block states on the owning region in each later slice.
                var anchor = chunk.getBlock(0, 0, 0).getLocation();
                visitChunkSlice(chunk, anchor, expected, chunk.getTileEntities(), 0, chunk.getEntities(), 0, null, 0);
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
                || !scheduler.isOwnedByCurrentRegion(anchor)
                || !chunk.isLoaded()) return;
        for (int remaining = 4; remaining > 0; remaining--) {
            if (this.service.deferredExecutor() != expected || !chunk.isLoaded()) return;
            if (tileIndex < tiles.length) {
                BlockState state = tiles[tileIndex++].getBlock().getState();
                Inventory inventory =
                        pendingTile == null ? DoctorPhysicalInventoryAccess.getInventory(state) : pendingTile;
                if (inventory != null && (pendingTile != null || state instanceof org.bukkit.block.Container)) {
                    int nextSlot = expected.inspectPhysicalSlice(
                            inventory,
                            state.getLocation(),
                            this.report,
                            firstSlot,
                            () -> this.service.deferredExecutor() == expected,
                            System::nanoTime);
                    if (nextSlot > 0) {
                        int sameTile = tileIndex - 1;
                        int sameEntity = entityIndex;
                        scheduler.runAtLater(
                                anchor,
                                () -> visitChunkSlice(
                                        chunk,
                                        anchor,
                                        expected,
                                        tiles,
                                        sameTile,
                                        entities,
                                        sameEntity,
                                        inventory,
                                        nextSlot),
                                1L);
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
        ResourcePackModelExecutor expected = this.service.deferredExecutor();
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
        ResourcePackModelExecutor expected = this.service.deferredExecutor();
        if (expected != null) {
            this.repairMenus(event.getChunkData(), 20, expected);
        }
    }

    private void repairMenus(SlimefunChunkData chunk, int attempts, ResourcePackModelExecutor active) {
        Slimefun.getSchedulerService()
                .runAtLater(
                        chunk.getChunk().getBlock(0, 0, 0).getLocation(),
                        () -> {
                            if (this.service.deferredExecutor() != active
                                    || !chunk.getChunk().isLoaded()) {
                                return;
                            }
                            if (active.isNumericRefresh()) {
                                // A lazy record must not postpone every ready
                                // inventory in this chunk. The completed-load
                                // notification handles later successful reads.
                                repairNumericMenus(
                                        chunk.getChunk().getBlock(0, 0, 0).getLocation(),
                                        chunk.getAllBlockData().iterator(),
                                        active);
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
                                this.inventory(active, menu.toInventory(), "BLOCK_INVENTORY:" + data.getKey());
                                if (this.service.deferredExecutor() != active) return;
                                controller.saveBlockInventoryAsync(data).whenComplete((ignored, failure) -> {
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
            Location anchor, Iterator<SlimefunBlockData> records, ResourcePackModelExecutor expected) {
        if (this.service.deferredExecutor() != expected
                || anchor.getWorld() == null
                || !Slimefun.getSchedulerService().isOwnedByCurrentRegion(anchor)
                || !anchor.getWorld().isChunkLoaded(anchor.getBlockX() >> 4, anchor.getBlockZ() >> 4)) return;
        // Bound the continuation work per owner tick. No chunk tickets,
        // forced data reads or retry loop for naturally cold records.
        for (int i = 0; i < 4 && records.hasNext(); i++) {
            this.service.repairReadyNumericMenu(records.next(), expected, this.report);
        }
        if (records.hasNext()) {
            Slimefun.getSchedulerService().runAtLater(anchor, () -> repairNumericMenus(anchor, records, expected), 1L);
        }
    }

    private void inventory(ResourcePackModelExecutor expected, Inventory inventory, String identity) {
        if (this.service.deferredExecutor() != expected) return;
        if (!(inventory.getHolder() instanceof PlayerBackpack backpack)) {
            expected.inspectInventory(inventory, this.report, identity);
            return;
        }
        java.util.concurrent.CompletableFuture<Void> pending;
        if (expected.isNumericRefresh()) {
            pending = NumericInventorySave.inspect(
                    this.report,
                    staged -> expected.inspectInventory(inventory, staged, identity),
                    () -> Slimefun.getDatabaseManager()
                            .getProfileDataController()
                            .saveBackpackInventoryAsync(backpack));
        } else {
            if (!expected.inspectInventory(inventory, this.report, identity)) return;
            pending = Slimefun.getDatabaseManager().getProfileDataController().saveBackpackInventoryAsync(backpack);
        }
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
