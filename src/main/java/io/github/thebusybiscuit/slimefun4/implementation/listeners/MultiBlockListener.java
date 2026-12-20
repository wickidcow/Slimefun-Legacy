package io.github.thebusybiscuit.slimefun4.implementation.listeners;

import io.github.thebusybiscuit.slimefun4.api.events.MultiBlockInteractEvent;
import io.github.thebusybiscuit.slimefun4.core.handlers.MultiBlockInteractionHandler;
import io.github.thebusybiscuit.slimefun4.core.multiblocks.MultiBlock;
import io.github.thebusybiscuit.slimefun4.implementation.Slimefun;
import java.util.LinkedList;
import javax.annotation.Nonnull;
import javax.annotation.Nullable;
import javax.annotation.ParametersAreNonnullByDefault;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.Tag;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.world.WorldLoadEvent;
import org.bukkit.inventory.EquipmentSlot;

/**
 * This {@link Listener} is responsible for listening to a {@link PlayerInteractEvent} and
 * triggering any {@link MultiBlockInteractionHandler}.
 *
 * @author TheBusyBiscuit
 *
 * @see MultiBlock
 * @see MultiBlockInteractionHandler
 * @see MultiBlockInteractEvent
 *
 */
public class MultiBlockListener implements Listener {

    public MultiBlockListener(@Nonnull Slimefun plugin) {
        plugin.getServer().getPluginManager().registerEvents(this, plugin);
    }

    // The startup task covers existing worlds. Multiverse may add more afterwards.
    @EventHandler
    public void onWorldLoad(WorldLoadEvent event) {
        Slimefun.getWorldSettingsService().load(event.getWorld());
    }

    @EventHandler
    public void onRightClick(PlayerInteractEvent e) {
        if (e.getAction() != Action.RIGHT_CLICK_BLOCK || e.getHand() != EquipmentSlot.HAND) {
            return;
        }

        Block b = e.getClickedBlock();
        if (b == null || Slimefun.getWorldSettingsService().isMultiblockWorldDisabled(b.getWorld().getUID())) {
            return;
        }

        Player p = e.getPlayer();
        LinkedList<MultiBlock> multiblocks = new LinkedList<>();
        int highestSpecificity = -1;

        for (MultiBlock mb : Slimefun.getRegistry().getMultiBlocks()) {
            Block center = b.getRelative(mb.getTriggerBlock());

            if (compareMaterials(center, mb.getStructure(), mb.isSymmetric())) {
                int specificity = getSpecificity(mb.getStructure());

                // Prefer structures with the most explicitly required blocks. This prevents
                // sparse legacy multiblocks (for example the Grind Stone) from also activating
                // when their pattern is embedded inside a larger addon multiblock.
                if (specificity > highestSpecificity) {
                    multiblocks.clear();
                    highestSpecificity = specificity;
                }

                // Keep equally specific matches. Some machines intentionally share a physical
                // layout and rely on their handlers to validate different recipes/inputs.
                if (specificity == highestSpecificity) {
                    multiblocks.add(mb);
                }
            }
        }

        if (!multiblocks.isEmpty()) {
            e.setCancelled(true);

            // Preserve reverse registration order for equally specific matches.
            var iterator = multiblocks.descendingIterator();
            while (iterator.hasNext()) {
                MultiBlock mb = iterator.next();
                MultiBlockInteractEvent event = new MultiBlockInteractEvent(p, mb, b, e.getBlockFace());
                Bukkit.getPluginManager().callEvent(event);

                // Fixes #2809
                if (!event.isCancelled()) {
                    mb.getSlimefunItem()
                            .callItemHandler(
                                    MultiBlockInteractionHandler.class, handler -> handler.onInteract(p, mb, b));
                }
            }
        }
    }

    private int getSpecificity(@Nonnull Material[] blocks) {
        int specificity = 0;

        for (Material material : blocks) {
            if (material != null) {
                specificity++;
            }
        }

        return specificity;
    }

    @ParametersAreNonnullByDefault
    private boolean compareMaterials(Block b, Material[] blocks, boolean onlyTwoWay) {
        if (!compareMaterialsVertical(b, blocks[1], blocks[4], blocks[7])) {
            return false;
        }

        BlockFace[] directions = onlyTwoWay
                ? new BlockFace[] {BlockFace.NORTH, BlockFace.EAST}
                : new BlockFace[] {BlockFace.NORTH, BlockFace.EAST, BlockFace.SOUTH, BlockFace.WEST};

        for (BlockFace direction : directions) {
            if (compareMaterialsVertical(b.getRelative(direction), blocks[0], blocks[3], blocks[6])
                    && compareMaterialsVertical(
                            b.getRelative(direction.getOppositeFace()), blocks[2], blocks[5], blocks[8])) {
                return true;
            }
        }

        return false;
    }

    private boolean compareMaterialsVertical(
            @Nonnull Block b, @Nullable Material top, @Nullable Material center, @Nullable Material bottom) {
        return (center == null || equals(b.getType(), center))
                && (top == null || equals(b.getRelative(BlockFace.UP).getType(), top))
                && (bottom == null || equals(b.getRelative(BlockFace.DOWN).getType(), bottom));
    }

    @ParametersAreNonnullByDefault
    private boolean equals(Material a, Material b) {
        if (a == b) {
            return true;
        }

        for (Tag<Material> tag : MultiBlock.getSupportedTags()) {
            if (tag.isTagged(a) && tag.isTagged(b)) {
                return true;
            }
        }

        return false;
    }
}
