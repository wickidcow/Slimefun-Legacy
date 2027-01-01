package io.github.thebusybiscuit.slimefun4.api.items;

import static org.junit.jupiter.api.Assertions.*;

import com.xzavier0722.mc.plugin.slimefun4.storage.controller.InventoryReadTestPlugin;
import io.github.thebusybiscuit.slimefun4.api.SlimefunAddon;
import io.github.thebusybiscuit.slimefun4.implementation.Slimefun;
import io.papermc.paper.datacomponent.DataComponentType;
import io.papermc.paper.datacomponent.DataComponentTypes;
import java.util.List;
import net.kyori.adventure.text.Component;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.java.JavaPlugin;
import org.junit.jupiter.api.Test;
import org.mockbukkit.mockbukkit.MockBukkit;

class ItemGroupSortTest {
    private static final class Group extends ItemGroup {
        String label;
        int reads;

        Group(String key, String label) {
            super(new NamespacedKey("test", key), new ItemStack(Material.STONE));
            this.label = label;
        }

        @Override
        public String getUnlocalizedName() {
            reads++;
            return label;
        }
    }

    @Test
    void registrationFollowsLiveGroupKeysAfterReorderingRemovalAndReplacement() {
        try (var fixture = new InventoryReadTestPlugin(MockBukkit.mock())) {
            var groups = Slimefun.getRegistry().getAllItemGroups();
            var first = new Group("first", "First");
            var second = new Group("second", "Second");
            var alias = new Group("second", "Same key");

            first.register(Slimefun.instance());
            second.register(Slimefun.instance());
            assertTrue(second.isRegistered());
            assertTrue(second.isRegistered());
            assertFalse(alias.isRegistered());

            second.setTier(first.getTier() - 1);
            assertSame(second, groups.getFirst());
            assertTrue(second.isRegistered());
            groups.set(0, alias);
            assertTrue(second.isRegistered());
            assertFalse(alias.isRegistered());
            assertThrows(UnsupportedOperationException.class, () -> second.register(Slimefun.instance()));

            groups.subList(0, 1).clear();
            assertFalse(second.isRegistered());
            groups.add(second);
            assertTrue(second.isRegistered());
            groups.clear();
            assertFalse(second.isRegistered());
        } finally {
            MockBukkit.unmock();
        }
    }

    @Test
    void largeGroupsKeepIdEqualityAndOrderAfterAddonEdits() {
        try (var fixture = new InventoryReadTestPlugin(MockBukkit.mock())) {
            var group = new Group("large", "Large");
            var items = group.getItems();
            for (int i = 0; i < 128; i++) group.add(item(group, i));
            var first = items.getFirst();
            group.add(item(group, 0));
            assertSame(first, items.getFirst());
            assertEquals(128, items.size());

            // Addons can insert duplicate IDs directly and mutate the returned list through views.
            items.add(1, item(group, 0));
            items.subList(0, 1).clear();
            group.add(first);
            assertEquals(128, items.size());
            items.subList(0, 5).set(0, item(group, 200));
            assertFalse(group.contains(first));
            group.add(first);
            assertSame(first, items.getLast());
            var cursor = items.listIterator();
            cursor.next();
            cursor.remove();
            assertFalse(group.contains(item(group, 200)));
            group.add(item(group, 200));
            items.removeIf(it -> it.getId().equals("GROUP_1"));
            assertFalse(group.contains(item(group, 1)));
            items.replaceAll(it -> it.equals(first) ? item(group, 301) : it);
            assertFalse(group.contains(first));
            assertTrue(group.contains(item(group, 301)));
            items.clear();
            assertTrue(items.isEmpty());
            group.add(first);
            assertEquals(List.of(first), items);
        } finally {
            MockBukkit.unmock();
        }
    }

    private static SlimefunItem item(ItemGroup group, int number) {
        return new SlimefunItem(
                group,
                new ItemStack(Material.STONE),
                "GROUP_" + number,
                io.github.thebusybiscuit.slimefun4.api.recipes.RecipeType.ENHANCED_CRAFTING_TABLE,
                new ItemStack[9]);
    }

    @Test
    void plainNameTracksLiveIconChangesWithoutUsingTheMaterialName() {
        try (var fixture = new InventoryReadTestPlugin(MockBukkit.mock())) {
            var icon = new ItemStack(Material.CHEST);
            var group = new ItemGroup(new NamespacedKey("test", "live"), icon);
            assertEquals("", group.getUnlocalizedName());
            var meta = icon.getItemMeta();
            meta.displayName(
                    net.kyori.adventure.text.Component.text("Ore", net.kyori.adventure.text.format.NamedTextColor.RED)
                            .append(net.kyori.adventure.text.Component.text(" storage")));
            assertTrue(icon.setItemMeta(meta));
            var before = icon.clone();
            assertEquals("Ore storage", group.getUnlocalizedName());
            assertEquals(before, icon);
            meta.displayName(null);
            assertTrue(icon.setItemMeta(meta));
            assertEquals("", group.getUnlocalizedName());
        } finally {
            MockBukkit.unmock();
        }
    }

    private static final class CountingIcon extends ItemStack {
        int reads;
        boolean copyable = true;

        @Override
        public boolean isSimilar(ItemStack other) {
            if (other instanceof CountingIcon) throw new ClassCastException("wrapped comparison target");
            return super.isSimilar(other);
        }

        CountingIcon() {
            super(Material.CHEST);
        }

        @Override
        @SuppressWarnings("unchecked")
        public <T> T getData(DataComponentType.Valued<T> type) {
            if (type != DataComponentTypes.CUSTOM_NAME) return super.getData(type);
            reads++;
            return (T) getItemMeta().displayName();
        }

        @Override
        public ItemStack clone() {
            if (!copyable) throw new UnsupportedOperationException();
            return super.clone();
        }
    }

    @Test
    void reusesOnlyTheCurrentNativeIconNameAndDoesNotRequireCloning() {
        try (var fixture = new InventoryReadTestPlugin(MockBukkit.mock())) {
            var icon = new CountingIcon();
            var group = new ItemGroup(new NamespacedKey("test", "cached"), icon);
            icon.editMeta(meta -> meta.displayName(Component.text("First")));
            var original = icon.clone();
            icon.reads = 0;
            for (int i = 0; i < 100; i++) assertEquals("First", group.getUnlocalizedName());
            assertEquals(1, icon.reads);
            assertEquals(original.getItemMeta(), icon.getItemMeta());
            icon.editMeta(meta -> meta.displayName(Component.text("Second")));
            assertEquals("Second", group.getUnlocalizedName());
            assertEquals(2, icon.reads);
            icon.editMeta(meta -> meta.displayName(null));
            assertEquals("", group.getUnlocalizedName());
            icon.editMeta(meta -> meta.displayName(Component.text("Read only")));
            icon.copyable = false;
            assertEquals("Read only", group.getUnlocalizedName());
            assertEquals("Read only", group.getUnlocalizedName());
        } finally {
            MockBukkit.unmock();
        }
    }

    @Test
    void namesAreReadAtMostOncePerSortAndRefreshedNextTime() {
        try (var fixture = new InventoryReadTestPlugin(MockBukkit.mock())) {
            var addon = new SlimefunAddon() {
                @Override
                public JavaPlugin getJavaPlugin() {
                    return Slimefun.instance();
                }

                @Override
                public String getBugTrackerURL() {
                    return null;
                }
            };
            var builtIn = new Group("z_builtin", "Z");
            var second = new Group("a_builtin", "A");
            var alpha = new Group("alpha", "Apple");
            var beta = new Group("beta", "apple");
            var other = new Group("other", "Orange");
            var groups = Slimefun.getRegistry().getAllItemGroups();
            builtIn.register(Slimefun.instance());
            second.register(Slimefun.instance());
            other.register(addon);
            beta.register(addon);
            alpha.reads = beta.reads = other.reads = 0;
            alpha.register(addon);
            assertEquals(List.of(builtIn, second, alpha, beta, other), groups);
            assertEquals(0, builtIn.reads + second.reads);
            assertEquals(1, alpha.reads);
            assertEquals(1, beta.reads);
            assertEquals(1, other.reads);
            other.label = "Aardvark";
            other.setTier(3);
            assertEquals(List.of(builtIn, second, other, alpha, beta), groups);
            beta.setTier(1);
            assertEquals(List.of(beta, builtIn, second, other, alpha), groups);
        } finally {
            MockBukkit.unmock();
        }
    }
}
