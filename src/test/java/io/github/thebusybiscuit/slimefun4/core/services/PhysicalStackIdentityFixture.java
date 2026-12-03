package io.github.thebusybiscuit.slimefun4.core.services;

import com.xzavier0722.mc.plugin.slimefun4.storage.controller.InventoryReadTestPlugin;
import io.github.thebusybiscuit.slimefun4.api.items.ItemGroup;
import io.github.thebusybiscuit.slimefun4.api.items.SlimefunItem;
import io.github.thebusybiscuit.slimefun4.api.items.SlimefunItemStack;
import io.github.thebusybiscuit.slimefun4.api.items.virtual.VirtualItemHandler;
import io.github.thebusybiscuit.slimefun4.api.items.virtual.VirtualItemHandler.ComparisonResult;
import io.github.thebusybiscuit.slimefun4.api.items.virtual.VirtualItemHandler.MatchContext;
import io.github.thebusybiscuit.slimefun4.api.recipes.RecipeType;
import io.github.thebusybiscuit.slimefun4.implementation.Slimefun;
import java.util.Arrays;
import java.util.List;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataType;
import org.mockbukkit.mockbukkit.MockBukkit;
import org.mockbukkit.mockbukkit.ServerMock;

/** Real Slimefun registry plus synthetic physical stacks with deliberately different complete metadata. */
public final class PhysicalStackIdentityFixture implements AutoCloseable {
    private static final String ID = "TEST_PHYSICAL_STACK_IDENTITY";
    private static final String OTHER_ID = "TEST_PHYSICAL_STACK_OTHER";
    private static final NamespacedKey OWNER = new NamespacedKey("stack_identity", "owner");
    private final InventoryReadTestPlugin plugin;
    private final SlimefunItem definition;
    public final ServerMock server;

    public PhysicalStackIdentityFixture() {
        server = MockBukkit.mock();
        plugin = new InventoryReadTestPlugin(server);
        definition = register(ID);
        register(OTHER_ID);
    }

    private static SlimefunItem register(String id) {
        SlimefunItem item = new SlimefunItem(
                new ItemGroup(
                        new NamespacedKey("slimefun", id.toLowerCase(java.util.Locale.ROOT)),
                        new ItemStack(Material.BOOK)),
                new SlimefunItemStack(id, Material.DIAMOND, "Physical identity fixture"),
                RecipeType.ENHANCED_CRAFTING_TABLE,
                new ItemStack[9]);
        Slimefun.getRegistry().getSlimefunItemIds().put(id, item);
        return item;
    }

    public ItemStack item(int amount) {
        ItemStack item = new ItemStack(Material.DIAMOND, amount);
        Slimefun.getItemDataService().setItemData(item, ID);
        ItemMeta meta = item.getItemMeta();
        meta.displayName(Component.text("Canonical diamond", NamedTextColor.AQUA));
        meta.lore(List.of(Component.text("Canonical lore")));
        meta.getPersistentDataContainer().set(OWNER, PersistentDataType.STRING, "original-owner");
        item.setItemMeta(meta);
        return item;
    }

    @SuppressWarnings("deprecation") // Deliberately test the retained item-model metadata bridge.
    public ItemStack different(String difference, int amount) {
        ItemStack item = item(amount);
        ItemMeta meta = item.getItemMeta();
        switch (difference) {
            case "name" -> meta.displayName(Component.text("Distinct diamond", NamedTextColor.GOLD));
            case "lore" -> meta.lore(List.of(Component.text("Distinct historical lore")));
            case "owner-value" ->
                meta.getPersistentDataContainer().set(OWNER, PersistentDataType.STRING, "different-owner");
            case "owner-type" -> {
                meta.getPersistentDataContainer().remove(OWNER);
                meta.getPersistentDataContainer().set(OWNER, PersistentDataType.LONG, 7L);
            }
            case "model" -> meta.setCustomModelData(19);
            default -> throw new IllegalArgumentException(difference);
        }
        item.setItemMeta(meta);
        return item;
    }

    public ItemStack otherId(int amount) {
        ItemStack item = item(amount);
        Slimefun.getItemDataService().setItemData(item, OTHER_ID);
        return item;
    }

    public void virtualComparison(ComparisonResult result) {
        definition.addItemHandler(new VirtualItemHandler() {
            @Override
            public boolean isVirtualItem(ItemStack stack) {
                return true;
            }

            @Override
            public ComparisonResult matches(ItemStack left, ItemStack right, MatchContext context) {
                return context == MatchContext.STACK_MERGE ? result : ComparisonResult.NOT_HANDLED;
            }
        });
    }

    public Inventory fullInventory(ItemStack first) {
        Inventory inventory = server.createInventory(null, 18);
        for (int slot = 0; slot < inventory.getSize(); slot++) {
            inventory.setItem(slot, new ItemStack(Material.BEDROCK, 64));
        }
        inventory.setItem(0, first);
        return inventory;
    }

    public static ItemStack[] snapshot(Inventory inventory) {
        return Arrays.stream(inventory.getContents())
                .map(item -> item == null ? null : item.clone())
                .toArray(ItemStack[]::new);
    }

    @Override
    public void close() {
        try {
            plugin.close();
        } finally {
            MockBukkit.unmock();
        }
    }
}
