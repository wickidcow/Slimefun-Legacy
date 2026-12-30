package io.github.thebusybiscuit.slimefun4.implementation.listeners.crafting;

import city.norain.slimefun4.compatibillty.VersionedEvent;
import io.github.thebusybiscuit.slimefun4.implementation.Slimefun;
import javax.annotation.Nonnull;
import org.bukkit.block.Crafter;
import org.bukkit.entity.Player;
import org.bukkit.event.Event;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.block.CrafterCraftEvent;
import org.bukkit.event.inventory.InventoryAction;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryMoveItemEvent;
import org.bukkit.event.inventory.InventoryType;
import org.bukkit.inventory.Inventory;

public class VanillaCrafterListener implements SlimefunCraftingListener {
    public VanillaCrafterListener(@Nonnull Slimefun plugin) {
        plugin.getServer().getPluginManager().registerEvents(this, plugin);
    }

    @EventHandler(ignoreCancelled = true)
    public void onCrafter(InventoryClickEvent e) {
        Inventory clickedInventory = e.getClickedInventory();
        Inventory topInventory = VersionedEvent.getTopInventory(e);

        if (clickedInventory != null
                && topInventory.getType() == InventoryType.CRAFTER
                && topInventory.getHolder(false) instanceof Crafter
                && e.getWhoClicked() instanceof Player player) {

            if (e.getAction() == InventoryAction.HOTBAR_SWAP) {
                e.setCancelled(true);
                return;
            }

            if (clickedInventory.getType() == InventoryType.CRAFTER) {
                e.setCancelled(isCraftingUnallowed(e.getCursor()));
            } else {
                e.setCancelled(isCraftingUnallowed(e.getCurrentItem()));
            }

            if (e.getResult() == Event.Result.DENY) {
                Slimefun.getLocalization().sendMessage((Player) e.getWhoClicked(), "crafter.not-working", true);
            }
        }
    }

    // A saved grid or an inventory filled by another plugin can bypass both insertion events.
    // Cancel before vanilla consumes the live slots, including for repair and addon recipes.
    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onCraft(CrafterCraftEvent event) {
        if (!(event.getBlock().getState(false) instanceof Crafter crafter)) {
            event.setCancelled(true);
            return;
        }
        for (var ingredient : crafter.getInventory().getContents()) {
            if (isCraftingUnallowed(ingredient)) {
                event.setCancelled(true);
                return;
            }
        }
    }

    @EventHandler
    public void hopperOnCrafter(InventoryMoveItemEvent e) {
        if (e.getDestination().getType() == InventoryType.CRAFTER && isCraftingUnallowed(e.getItem())) {
            e.setCancelled(true);
        }
    }
}
