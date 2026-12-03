package io.github.thebusybiscuit.slimefun4.implementation.listeners;

import io.github.thebusybiscuit.slimefun4.api.items.HashedArmorpiece;
import io.github.thebusybiscuit.slimefun4.api.items.SlimefunItem;
import io.github.thebusybiscuit.slimefun4.api.player.PlayerProfile;
import io.github.thebusybiscuit.slimefun4.core.services.ExternalResourcePackService;
import io.github.thebusybiscuit.slimefun4.implementation.Slimefun;
import io.github.thebusybiscuit.slimefun4.implementation.items.armor.SlimefunArmorPiece;
import io.github.thebusybiscuit.slimefun4.implementation.tasks.armor.RadiationTask;
import io.github.thebusybiscuit.slimefun4.utils.ThreadUtils;
import javax.annotation.Nonnull;
import org.bukkit.Material;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.inventory.ItemStack;

/**
 * This {@link Listener} caches the armor of the player on join.
 * This is mainly for the {@link RadiationTask}.
 *
 * @author iTwins
 */
public class JoinListener implements Listener {

    private final ExternalResourcePackService resourcePackService;

    public JoinListener(@Nonnull Slimefun plugin) {
        resourcePackService = new ExternalResourcePackService(plugin);
        plugin.getServer().getPluginManager().registerEvents(this, plugin);
    }

    @EventHandler
    public void onJoin(@Nonnull PlayerJoinEvent e) {
        final var p = e.getPlayer();

        PlayerProfile.get(
                p,
                playerProfile -> ThreadUtils.getEntityThreadExecutor(p).execute(() -> {
                    // A cold profile completes on the database callback executor. Read inventory and update armor on
                    // the player's current owner; a late completion must not inspect a disconnected player.
                    if (!Slimefun.getSchedulerService().isOwnedByCurrentRegion(p) || !p.isValid() || !p.isOnline()) {
                        return;
                    }

                    final ItemStack[] armorContents = p.getInventory().getArmorContents();
                    final HashedArmorpiece[] hashedArmorpieces = playerProfile.getArmor();
                    for (int i = 0; i < 4; i++) {
                        final ItemStack armorPiece = armorContents[i];
                        if (armorPiece != null
                                && armorPiece.getType() != Material.AIR
                                && SlimefunItem.getByItem(armorPiece) instanceof SlimefunArmorPiece sfArmorPiece) {
                            hashedArmorpieces[i].update(armorPiece, sfArmorPiece);
                        }
                    }
                }));

        resourcePackService.sendIfEnabled(p);
        Slimefun.getGitHubService().notifyUpdateIfAvailable(p);
    }
}
