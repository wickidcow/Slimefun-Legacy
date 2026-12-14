package io.github.thebusybiscuit.slimefun4.implementation.listeners;

import city.norain.slimefun4.compatibillty.CompatibilityUtil;
import com.xzavier0722.mc.plugin.slimefun4.storage.controller.ASlimefunDataContainer;
import com.xzavier0722.mc.plugin.slimefun4.storage.controller.BlockDataController;
import com.xzavier0722.mc.plugin.slimefun4.storage.controller.attributes.UniversalBlock;
import com.xzavier0722.mc.plugin.slimefun4.storage.util.StorageCacheUtils;
import io.github.bakedlibs.dough.protection.Interaction;
import io.github.thebusybiscuit.slimefun4.api.events.ExplosiveToolBreakBlocksEvent;
import io.github.thebusybiscuit.slimefun4.api.events.SlimefunBlockBreakEvent;
import io.github.thebusybiscuit.slimefun4.api.events.SlimefunBlockPlaceEvent;
import io.github.thebusybiscuit.slimefun4.api.items.SlimefunItem;
import io.github.thebusybiscuit.slimefun4.core.attributes.NotPlaceable;
import io.github.thebusybiscuit.slimefun4.core.attributes.rotations.NotCardinallyRotatable;
import io.github.thebusybiscuit.slimefun4.core.attributes.rotations.NotDiagonallyRotatable;
import io.github.thebusybiscuit.slimefun4.core.attributes.rotations.NotRotatable;
import io.github.thebusybiscuit.slimefun4.core.handlers.BlockBreakHandler;
import io.github.thebusybiscuit.slimefun4.core.handlers.BlockPlaceHandler;
import io.github.thebusybiscuit.slimefun4.core.handlers.ToolUseHandler;
import io.github.thebusybiscuit.slimefun4.implementation.Slimefun;
import io.github.thebusybiscuit.slimefun4.implementation.items.tools.ExplosivePickaxe;
import io.github.thebusybiscuit.slimefun4.implementation.items.tools.ExplosiveShovel;
import io.github.thebusybiscuit.slimefun4.implementation.items.tools.ExplosiveTool;
import io.github.thebusybiscuit.slimefun4.utils.tags.SlimefunTag;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.concurrent.ThreadLocalRandom;
import javax.annotation.Nonnull;
import javax.annotation.Nullable;
import javax.annotation.ParametersAreNonnullByDefault;
import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.block.data.BlockData;
import org.bukkit.block.data.Rotatable;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;

/**
 * The {@link BlockListener} is responsible for listening to the {@link BlockPlaceEvent}
 * and {@link BlockBreakEvent}.
 *
 * @author TheBusyBiscuit
 * @author Linox
 * @author Patbox
 * @see BlockPlaceHandler
 * @see BlockBreakHandler
 * @see ToolUseHandler
 */
public class BlockListener implements Listener {

    private static final BlockFace[] CARDINAL_BLOCKFACES = new BlockFace[] {
        BlockFace.WEST, BlockFace.EAST, BlockFace.NORTH, BlockFace.SOUTH, BlockFace.DOWN, BlockFace.UP
    };

    public BlockListener(@Nonnull Slimefun plugin) {
        plugin.getServer().getPluginManager().registerEvents(this, plugin);
    }

    @EventHandler(priority = EventPriority.NORMAL, ignoreCancelled = true)
    public void onBlockPlaceExisting(BlockPlaceEvent e) {
        if (!e.canBuild()) {
            return;
        }
        if (Slimefun.getDatabaseManager()
                .getBlockDataController()
                .isInventoryMutationBlocked(e.getBlock().getLocation())) {
            e.setCancelled(true);
            return;
        }
        var controller = Slimefun.getDatabaseManager().getBlockDataController();
        if (!controller.tryRunNetworkRetirementPreparation(e.getBlock().getLocation(),
                () -> handleBlockPlaceExisting(e, controller))) {
            e.setCancelled(true);
        }
    }

    private void handleBlockPlaceExisting(BlockPlaceEvent e, BlockDataController controller) {
        Block block = e.getBlock();
        var loc = block.getLocation();
        if (controller.isInventoryMutationBlocked(loc)) {
            e.setCancelled(true);
            return;
        }

        // Fixes #2636 - This will solve the "ghost blocks" issue
        if (e.getBlockReplacedState().getType().isAir()) {
            var blockData = StorageCacheUtils.getDataContainer(loc);
            if (blockData != null && blockData.isPendingRemove()) {
                e.setCancelled(true);
                return;
            }

            SlimefunItem sfItem = StorageCacheUtils.getSlimefunItem(loc);
            if (sfItem != null) {
                for (ItemStack item : sfItem.getDrops()) {
                    if (item != null && !item.getType().isAir()) {
                        block.getWorld().dropItemNaturally(block.getLocation(), item);
                    }
                }

                controller.removeBlock(loc);

                if (SlimefunItem.getByItem(e.getItemInHand()) != null) {
                    // Due to the delay of #clearBlockInfo, new sf block info will also be cleared. Set
                    // cancelled.
                    e.setCancelled(true);
                }
            }
        } else if (StorageCacheUtils.hasSlimefunBlock(loc)) {
            // If there is no air (e.g. grass) then don't let the block be placed
            e.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onExplosiveToolBlockBreak(ExplosiveToolBreakBlocksEvent e) {
        ExplosiveTool.visitAdditionalBlocks(
                e, block -> checkForSensitiveBlockAbove(e.getPlayer(), block, e.getItemInHand()));
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onBlockPlace(BlockPlaceEvent e) {
        if (!e.canBuild()) {
            return;
        }
        if (Slimefun.getDatabaseManager()
                .getBlockDataController()
                .isInventoryMutationBlocked(e.getBlock().getLocation())) {
            e.setCancelled(true);
            return;
        }
        ItemStack item = e.getItemInHand();
        SlimefunItem sfItem = SlimefunItem.getByItem(item);

        if (sfItem != null && !(sfItem instanceof NotPlaceable)) {
            // Fixes #994, should check placed block is equals to item material or not.
            if (item.getType() != e.getBlock().getType()) {
                if (item.getType()
                        != CompatibilityUtil.getPlacementMaterial(e.getBlock().getBlockData())) {
                    return;
                }
            }

            if (!sfItem.canUse(e.getPlayer(), true)) {
                e.setCancelled(true);
            } else {
                var block = e.getBlock();

                optimizePlacement(sfItem, block, e.getPlayer().getLocation());

                var placeEvent = new SlimefunBlockPlaceEvent(e.getPlayer(), item, block, sfItem);
                Bukkit.getPluginManager().callEvent(placeEvent);

                if (placeEvent.isCancelled()) {
                    e.setCancelled(true);
                } else {
                    if (Slimefun.getBlockDataService().isTileEntity(block.getType())) {
                        Slimefun.getBlockDataService().setBlockData(block, sfItem.getId());
                    }

                    if (sfItem instanceof UniversalBlock) {
                        Slimefun.getDatabaseManager()
                                .getBlockDataController()
                                .createUniversalBlock(block.getLocation(), sfItem.getId());
                    } else {
                        Slimefun.getDatabaseManager()
                                .getBlockDataController()
                                .createBlock(block.getLocation(), sfItem.getId());
                    }

                    sfItem.callItemHandler(BlockPlaceHandler.class, handler -> handler.onPlayerPlace(e));
                }
            }
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onBlockBreak(BlockBreakEvent e) {
        // Simply ignore any events that were faked by other plugins
        if (Slimefun.getIntegrations().isEventFaked(e)) {
            return;
        }

        // Also ignore custom blocks which were placed by other plugins
        if (Slimefun.getIntegrations().isCustomBlock(e.getBlock())) {
            return;
        }

        var controller = Slimefun.getDatabaseManager().getBlockDataController();
        if (!tryPreparePlayerBreak(e, controller)) {
            e.setCancelled(true);
        }
    }

    private boolean tryPreparePlayerBreak(BlockBreakEvent e, BlockDataController controller) {
        Block block = e.getBlock();
        Location location = block.getLocation();
        Runnable retirement = () -> handleBlockBreak(e, controller);
        // Refusing only the later explicit sensitive-block callback is too late:
        // vanilla can still break the support and its dependent through physics.
        // Hold the currently observed dependent before any center callbacks/drops.
        if (block.getY() + 1 < block.getWorld().getMaxHeight()) {
            Block above = block.getRelative(BlockFace.UP);
            if (SlimefunTag.SENSITIVE_MATERIALS.isTagged(above.getType())) {
                return controller.tryRunNetworkRetirementPreparation(location, above.getLocation(), retirement);
            }
        }
        return controller.tryRunNetworkRetirementPreparation(location, retirement);
    }

    private void handleBlockBreak(BlockBreakEvent e, BlockDataController controller) {
        var block = e.getBlock();
        var location = block.getLocation();
        if (controller.isInventoryMutationBlocked(location)) {
            e.setCancelled(true);
            return;
        }

        var blockData = StorageCacheUtils.getDataContainer(location);
        if (blockData != null && !readyToBreak(e, blockData)) {
            return;
        }

        var heldItem = e.getPlayer().getInventory().getItemInMainHand();
        var sfItem = blockData == null ? null : SlimefunItem.getById(blockData.getSfId());

        // If there is a Slimefun Block here, call our BreakEvent and, if cancelled, cancel this event
        // and return
        if (blockData != null) {
            if (sfItem == null) {
                // A missing addon must not turn a stored block into an ordinary vanilla break.
                e.setCancelled(true);
                return;
            }
            SlimefunBlockBreakEvent breakEvent =
                    new SlimefunBlockBreakEvent(e.getPlayer(), heldItem, e.getBlock(), sfItem);
            Bukkit.getPluginManager().callEvent(breakEvent);

            if (breakEvent.isCancelled()) {
                e.setCancelled(true);
                return;
            }
            if (!retainsBreakAdmission(e, blockData, controller)) {
                return;
            }
        }

        List<ItemStack> drops = new ArrayList<>();

        if (!heldItem.getType().isAir()) {
            int fortune = getBonusDropsWithFortune(heldItem, e.getBlock());
            callToolHandler(e, heldItem, fortune, drops);
        }

        // Tool callbacks can install, replace or quarantine a center owner, even on
        // a previously ordinary block or a Slimefun item using vanilla breaking.
        if (!retainsBreakAdmission(e, blockData, controller)) {
            return;
        }

        if (blockData != null && sfItem != null && !sfItem.useVanillaBlockBreaking()) {
            if (!callBlockHandler(e, heldItem, drops, blockData, sfItem, controller)) {
                return;
            }
        }

        dropItems(e, heldItem, block, sfItem, drops);
        // A veto also preserves any sensitive block supported by the block being broken.
        checkForSensitiveBlockAbove(e.getPlayer(), block, heldItem);
    }

    @ParametersAreNonnullByDefault
    static boolean retainsBreakAdmission(
            BlockBreakEvent event, @Nullable ASlimefunDataContainer expected, BlockDataController controller) {
        if (event.isCancelled()) {
            return false;
        }
        var location = event.getBlock().getLocation();
        if (StorageCacheUtils.getDataContainer(location) != expected
                || controller.isInventoryMutationBlocked(location)) {
            event.setCancelled(true);
            return false;
        }
        return expected == null || readyToBreak(event, expected);
    }

    @ParametersAreNonnullByDefault
    static boolean readyToBreak(BlockBreakEvent event, ASlimefunDataContainer data) {
        if (data.isPendingRemove()) {
            event.setCancelled(true);
            return false;
        }
        if (!data.isDataLoaded()) {
            // A later callback cannot veto a break that Bukkit has already applied. Warm the
            // cache only. A fresh player action must pass protection and tool checks again.
            event.setCancelled(true);
            StorageCacheUtils.requestLoad(data);
            return false;
        }
        return true;
    }

    @ParametersAreNonnullByDefault
    static void callToolHandler(BlockBreakEvent e, ItemStack item, int fortune, List<ItemStack> drops) {
        SlimefunItem tool = SlimefunItem.getByItem(item);

        if (tool == null) {
            return;
        }
        if (!tool.canUse(e.getPlayer(), true)) {
            e.setCancelled(true);
            return;
        }

        // These two core handlers skip the center and commit neighboring blocks independently.
        // Addon tools keep their original drop list and the center block's cancellation policy.
        if (tool.getClass() == ExplosivePickaxe.class || tool.getClass() == ExplosiveShovel.class) {
            List<ItemStack> completed = new ArrayList<>();
            tool.callItemHandler(ToolUseHandler.class, handler -> handler.onToolUse(e, item, fortune, completed));
            if (e.isDropItems()) {
                spawnDrops(e, e.getBlock(), completed);
            }
        } else {
            tool.callItemHandler(ToolUseHandler.class, handler -> handler.onToolUse(e, item, fortune, drops));
        }
    }

    @ParametersAreNonnullByDefault
    static boolean callBlockHandler(
            BlockBreakEvent e,
            ItemStack item,
            List<ItemStack> drops,
            ASlimefunDataContainer data,
            SlimefunItem sfItem,
            BlockDataController controller) {
        return callBlockHandler(e, item, drops, data, sfItem, controller, true);
    }

    @ParametersAreNonnullByDefault
    static boolean callBlockHandler(
            BlockBreakEvent e,
            ItemStack item,
            List<ItemStack> drops,
            ASlimefunDataContainer data,
            SlimefunItem sfItem,
            BlockDataController controller,
            boolean appendDefaultDrops) {
        var loc = e.getBlock().getLocation();
        // The Slimefun event or a tool may have changed the owner at this location.
        if (StorageCacheUtils.getDataContainer(loc) != data
                || !data.isDataLoaded()
                || data.isPendingRemove()
                || controller.isInventoryMutationBlocked(loc)) {
            e.setCancelled(true);
            return false;
        }

        data.setPendingRemove(true);
        boolean removed = false;
        try {
            sfItem.callItemHandler(BlockBreakHandler.class, handler -> {
                try {
                    handler.onPlayerBreak(e, item, drops);
                } catch (RuntimeException | LinkageError failure) {
                    // callItemHandler logs handler failures and returns normally.
                    e.setCancelled(true);
                    throw failure;
                }
            });

            if (e.isCancelled()) {
                return false;
            }

            // Even iterating an addon-provided collection can run addon code.
            if (appendDefaultDrops) {
                drops.addAll(sfItem.getDrops());
            }
            if (e.isCancelled()
                    || StorageCacheUtils.getDataContainer(loc) != data
                    || !data.isDataLoaded()
                    || !data.isPendingRemove()
                    || controller.isInventoryMutationBlocked(loc)) {
                return false;
            }
            controller.removeBlock(loc);
            removed = true;
            return true;
        } finally {
            if (!removed) {
                e.setCancelled(true);
                // Only the same owner can replay changes captured while removal was pending.
                if (StorageCacheUtils.getDataContainer(loc) == data) {
                    data.setPendingRemove(false);
                }
            }
        }
    }

    @ParametersAreNonnullByDefault
    private void dropItems(
            BlockBreakEvent e, ItemStack item, Block block, @Nullable SlimefunItem sfBlock, List<ItemStack> drops) {
        if (!drops.isEmpty()) {
            // TODO: properly support loading inventories within unit tests
            if (!Slimefun.instance().isUnitTest()) {
                // Notify plugins like CoreProtect
                Slimefun.getProtectionManager().logAction(e.getPlayer(), block, Interaction.BREAK_BLOCK);
            }

            // Fixes #2560
            if (e.isDropItems()) {
                // Disable slimefun block drops in vanilla way
                if (sfBlock != null) {
                    e.setDropItems(false);
                }

                spawnDrops(e, block, drops);
            }
        }
    }

    @ParametersAreNonnullByDefault
    private static void spawnDrops(BlockBreakEvent e, Block block, List<ItemStack> drops) {
        for (ItemStack drop : drops) {
            if (drop != null && drop.getType() != Material.AIR) {
                if (e.getPlayer().getGameMode() != GameMode.CREATIVE
                        || Slimefun.getCfg().getBoolean("options.drop-block-creative")) {
                    block.getWorld().dropItemNaturally(block.getLocation(), drop);
                    drop.setAmount(0);
                }
            }
        }
    }

    /**
     * This method checks for a sensitive {@link Block}.
     * Sensitive {@link Block Blocks} are pressure plates or saplings, which should be broken
     * when the block beneath is broken as well.
     *
     * @param player The {@link Player} who broke this {@link Block}
     * @param block  The {@link Block} that was broken
     * @param item   The {@link ItemStack} that was used to break the {@link Block}
     */
    @ParametersAreNonnullByDefault
    private void checkForSensitiveBlockAbove(Player player, Block block, ItemStack item) {
        if (block.getY() + 1 >= block.getWorld().getMaxHeight()) {
            return;
        }
        Block blockAbove = block.getRelative(BlockFace.UP);
        Material type = blockAbove.getType();
        if (!SlimefunTag.SENSITIVE_MATERIALS.isTagged(type)) {
            return;
        }

        var controller = Slimefun.getDatabaseManager().getBlockDataController();
        controller.tryRunNetworkRetirementPreparation(blockAbove.getLocation(),
                () -> retireSensitiveBlockAbove(player, block, item, blockAbove, type, controller));
    }

    private void retireSensitiveBlockAbove(
            Player player, Block block, ItemStack item, Block blockAbove, Material type, BlockDataController controller) {
        var loc = blockAbove.getLocation();
        if (controller.isInventoryMutationBlocked(loc)) {
            return;
        }

        var data = StorageCacheUtils.getDataContainer(loc);
        if (data == null) {
            return;
        }
        BlockBreakEvent event = new BlockBreakEvent(blockAbove, player);
        if (!readyToBreak(event, data)) {
            return;
        }

        SlimefunItem sfItem = StorageCacheUtils.getSlimefunItem(loc);
        if (sfItem == null || sfItem.useVanillaBlockBreaking()) {
            return;
        }

        // Preserve the original player-specific drops and let the handler edit them.
        // Never replay a delayed removal against whatever occupies this location later.
        List<ItemStack> drops = new ArrayList<>(sfItem.getDrops(player));
        if (callBlockHandler(event, item, drops, data, sfItem, controller, false)) {
            if (StorageCacheUtils.getDataContainer(loc) == null && blockAbove.getType() == type) {
                blockAbove.setType(Material.AIR);
            }
            dropItems(event, item, block, sfItem, drops);
        }
    }

    /**
     * This method checks recursively for any sensitive blocks
     * that are no longer supported due to this block breaking
     *
     * @param block The {@link Block} in question
     * @param count The amount of times this has been recursively called
     */
    @ParametersAreNonnullByDefault
    private void checkForSensitiveBlocks(Block block, Integer count, boolean isDropItems) {
        /**if (count >= Bukkit.getServer().getMaxChainedNeighborUpdates()) {
         * return;
         * }
         *
         * BlockState state = block.getState();
         * // We set the block to air to make use of BlockData#isSupported.
         * block.setType(Material.AIR, false);
         * for (BlockFace face : CARDINAL_BLOCKFACES) {
         * if (!isSupported(block.getRelative(face).getBlockData(), block.getRelative(face))) {
         * Block relative = block.getRelative(face);
         * if (!isDropItems) {
         * for (ItemStack drop : relative.getDrops()) {
         * block.getWorld().dropItemNaturally(relative.getLocation(), drop);
         * }
         * }
         * checkForSensitiveBlocks(relative, ++count, isDropItems);
         * }
         * }
         * // Set the BlockData back: this makes it so containers and spawners drop correctly. This is a hacky fix.
         * block.setBlockData(state.getBlockData(), false);
         * state.update(true, false);
         */
    }

    /**
     * This method checks if the {@link BlockData} would be
     * supported at the given {@link Block}.
     *
     * @param blockData The {@link BlockData} to check
     * @param block     The {@link Block} the {@link BlockData} would be at
     * @return Whether the {@link BlockData} would be supported at the given {@link Block}
     */
    @ParametersAreNonnullByDefault
    private boolean isSupported(BlockData blockData, Block block) {
        return blockData.isSupported(block);
    }

    private int getBonusDropsWithFortune(@Nullable ItemStack item, @Nonnull Block b) {
        int amount = 1;

        if (item != null && !item.getType().isAir() && item.hasItemMeta()) {
            /*
             * Small performance optimization:
             * ItemStack#getEnchantmentLevel() calls ItemStack#getItemMeta(), so if
             * we are handling more than one Enchantment, we should access the ItemMeta
             * directly and reuse it.
             */
            ItemMeta meta = item.getItemMeta();
            int fortuneLevel = meta.getEnchantLevel(Enchantment.FORTUNE);

            if (fortuneLevel > 0 && !meta.hasEnchant(Enchantment.SILK_TOUCH)) {
                Random random = ThreadLocalRandom.current();

                amount = Math.max(1, random.nextInt(fortuneLevel + 2) - 1);
                amount = (b.getType() == Material.LAPIS_ORE ? 4 + random.nextInt(5) : 1) * (amount + 1);
            }
        }

        return amount;
    }

    // 美化可旋转类 (如头颅) 物品放置
    private void optimizePlacement(SlimefunItem sfItem, Block block, Location l) {
        if (block.getBlockData() instanceof Rotatable rotatable
                && !(rotatable.getRotation() == BlockFace.UP || rotatable.getRotation() == BlockFace.DOWN)) {
            BlockFace rotation = null;

            if (sfItem instanceof NotCardinallyRotatable && sfItem instanceof NotDiagonallyRotatable) {
                rotation = BlockFace.NORTH;
            } else if (sfItem instanceof NotRotatable notRotatable) {
                rotation = notRotatable.getRotation();
            } else if (sfItem instanceof NotCardinallyRotatable notRotatable) {
                rotation = notRotatable.getRotation(Location.normalizeYaw(l.getYaw()));
            } else if (sfItem instanceof NotDiagonallyRotatable notRotatable) {
                rotation = notRotatable.getRotation(Location.normalizeYaw(l.getYaw()));
            }

            if (rotation != null) {
                rotatable.setRotation(rotation);
                block.setBlockData(rotatable);
            }
        }
    }
}
