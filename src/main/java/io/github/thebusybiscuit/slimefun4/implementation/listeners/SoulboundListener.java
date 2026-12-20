package io.github.thebusybiscuit.slimefun4.implementation.listeners;

import io.github.thebusybiscuit.slimefun4.core.attributes.Soulbound;
import io.github.thebusybiscuit.slimefun4.implementation.Slimefun;
import io.github.thebusybiscuit.slimefun4.utils.SlimefunUtils;
import java.util.ArrayList;
import java.util.List;
import javax.annotation.Nonnull;
import org.bukkit.World;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.player.PlayerRespawnEvent;
import org.bukkit.inventory.ItemStack;

/**
 * Retains {@link Soulbound} equipment during death processing so Paper can save it
 * with the player even if the server stops before respawn.
 *
 * @author TheBusyBiscuit
 */
public class SoulboundListener implements Listener {

    public SoulboundListener(@Nonnull Slimefun plugin) {
        plugin.getServer().getPluginManager().registerEvents(this, plugin);
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onDamage(PlayerDeathEvent e) {
        if (e.getKeepInventory()) {
            return;
        }

        World world = e.getEntity().getWorld();
        List<ItemStack> drops = e.getDrops();
        List<ItemStack> retained = e.getItemsToKeep();
        // An earlier listener may have moved one of several equal stacks. Count each claim once.
        List<ItemStack> unclaimed = new ArrayList<>(retained);
        List<ItemStack> alreadyKept = new ArrayList<>();

        for (ItemStack item : e.getEntity().getInventory().getContents()) {
            if (item == null || item.getType().isAir() || !SlimefunUtils.isSoulbound(item, world)) {
                continue;
            }

            if (unclaimed.remove(item)) {
                alreadyKept.add(item);
                continue;
            }

            // Paper excludes vanishing gear from drops. Preserve Legacy's Soulbound precedence.
            // Otherwise a missing drop may already belong to a grave or another retention plugin.
            if (drops.remove(item) || item.containsEnchantment(Enchantment.VANISHING_CURSE)) {
                retained.add(item.clone());
            }
        }

        // A plugin that registered a keep without removing its drop must not create a second copy.
        // Match these last so they cannot consume another equal slot's only remaining drop.
        for (ItemStack item : alreadyKept) {
            drops.remove(item);
        }
    }

    /**
     * @deprecated Retention completes in {@link #onDamage(PlayerDeathEvent)}.
     * Kept for binary compatibility with existing callers.
     */
    @Deprecated
    public void onRespawn(PlayerRespawnEvent e) {
        // Paper owns the retained stacks. Never overwrite slots populated by another respawn listener.
    }
}
