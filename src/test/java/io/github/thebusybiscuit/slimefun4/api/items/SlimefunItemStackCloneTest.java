package io.github.thebusybiscuit.slimefun4.api.items;

import static org.junit.jupiter.api.Assertions.*;

import com.xzavier0722.mc.plugin.slimefun4.storage.controller.InventoryReadTestPlugin;
import io.github.bakedlibs.dough.config.Config;
import io.github.thebusybiscuit.slimefun4.api.exceptions.WrongItemStackException;
import io.github.thebusybiscuit.slimefun4.core.services.CustomTextureService;
import io.github.thebusybiscuit.slimefun4.implementation.Slimefun;
import io.github.thebusybiscuit.slimefun4.utils.itemstack.ItemStackWrapper;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import net.kyori.adventure.text.Component;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataType;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockbukkit.mockbukkit.MockBukkit;

class SlimefunItemStackCloneTest {
    private static final String ID = "CLONE_TEST";
    private static final NamespacedKey OWNER = new NamespacedKey("otheraddon", "owner");
    private InventoryReadTestPlugin fixture;
    private Config models;

    @BeforeEach
    void setUp(@TempDir Path directory) throws ReflectiveOperationException {
        fixture = new InventoryReadTestPlugin(MockBukkit.mock());
        var field = CustomTextureService.class.getDeclaredField("config");
        field.setAccessible(true);
        models = new Config(directory.resolve("item-models.yml").toFile(), (FileConfiguration) new YamlConfiguration());
        field.set(Slimefun.getItemTextureService(), models);
    }

    @AfterEach
    void tearDown() {
        if (fixture != null) fixture.close();
        MockBukkit.unmock();
    }

    private SlimefunItemStack original() {
        var item = new SlimefunItemStack(ID, Material.DIAMOND, meta -> {
            meta.displayName(Component.translatable("addon.test"));
            meta.lore(List.of(Component.text("Original")));
            meta.getPersistentDataContainer().set(OWNER, PersistentDataType.LONG, Long.MAX_VALUE);
        });
        item.setAmount(37);
        return item;
    }

    @Test
    void rejectedMetadataLeavesTheSnapshotAndOriginalStackUntouched() {
        // Use two different specialized ItemMeta types. MockBukkit accepts any
        // specialized meta for a generic item such as a diamond.
        var source = new SlimefunItemStack(ID, Material.POTION, meta -> {
            meta.displayName(Component.text("Original"));
            meta.getPersistentDataContainer().set(OWNER, PersistentDataType.LONG, Long.MAX_VALUE);
        });
        source.setAmount(2);
        var snapshot = source.getItemMetaSnapshot();
        var before = source.getItemMeta();
        var incompatible = new ItemStack(Material.PLAYER_HEAD).getItemMeta();
        incompatible.displayName(Component.text("Rejected"));
        assertFalse(source.setItemMeta(incompatible));
        assertSame(snapshot, source.getItemMetaSnapshot());
        assertEquals(before, source.getItemMeta());
        assertEquals(2, source.getAmount());
        assertEquals(
                Long.MAX_VALUE,
                source.getItemMeta().getPersistentDataContainer().get(OWNER, PersistentDataType.LONG));
    }

    @Test
    void currentDefinitionHasAnIndependentUnlockedCopy() {
        var source = original();
        source.lock();
        var copy = assertInstanceOf(SlimefunItemStack.class, source.clone());
        assertNotSame(source, copy);
        assertEquals(source, copy);
        assertEquals(ID, copy.getItemId());
        assertEquals(37, copy.getAmount());
        assertNotSame(source.getItemMetaSnapshot(), copy.getItemMetaSnapshot());
        assertEquals(source.getDisplayName(), copy.getDisplayName());
        assertEquals(source.getItemMeta(), copy.getItemMeta());

        var meta = copy.getItemMeta();
        meta.getPersistentDataContainer().remove(OWNER);
        meta.lore(List.of(Component.text("Edited")));
        assertTrue(copy.setItemMeta(meta));
        copy.setAmount(1);
        assertEquals(
                Long.MAX_VALUE,
                source.getItemMeta().getPersistentDataContainer().get(OWNER, PersistentDataType.LONG));
        assertEquals(List.of(Component.text("Original")), source.getItemMeta().lore());
        assertEquals(37, source.getAmount());
        assertThrows(WrongItemStackException.class, () -> source.setAmount(1));
    }

    @Test
    void ordinaryCompanionMatchesTheSubclassPathWithoutSharingTheSource() {
        var source = original();
        var before = source.getItemMeta();
        var snapshot = source.getItemMetaSnapshot();
        var companion = new SlimefunItemStack("COMPANION", source);
        var reference = new SlimefunItemStack("COMPANION", source) {};
        assertEquals(reference.getItemMeta(), companion.getItemMeta());
        assertEquals(37, companion.getAmount());
        assertEquals(
                reference.getItemMetaSnapshot().getLore(),
                companion.getItemMetaSnapshot().getLore());
        assertEquals(
                reference.getItemMetaSnapshot().getDisplayName(),
                companion.getItemMetaSnapshot().getDisplayName());
        assertEquals(
                "COMPANION",
                companion
                        .getPersistentDataContainer()
                        .get(Slimefun.getItemDataService().getKey(), PersistentDataType.STRING));
        assertEquals(Long.MAX_VALUE, companion.getPersistentDataContainer().get(OWNER, PersistentDataType.LONG));
        assertTrue(companion.editMeta(meta -> {
            meta.lore(List.of(Component.text("Changed")));
            meta.getPersistentDataContainer().remove(OWNER);
        }));
        assertNotSame(snapshot, companion.getItemMetaSnapshot());
        assertSame(snapshot, source.getItemMetaSnapshot());
        assertEquals(before, source.getItemMeta());
        assertEquals(reference.getItemMeta().lore(), before.lore());
    }

    @Test
    void lockedTemplateCompanionDefersItsOwnSnapshotUntilUse() throws Exception {
        var source = original();
        var original = source.getItemMetaSnapshot();
        source.lock();
        var copy = new SlimefunItemStack("COMPANION", source);
        var reference = new SlimefunItemStack("COMPANION", source) {};
        var snapshot = SlimefunItemStack.class.getDeclaredField("itemMetaSnapshot");
        snapshot.setAccessible(true);
        assertNull(snapshot.get(copy));
        assertNotNull(snapshot.get(reference));
        assertEquals(reference.getItemMeta(), copy.getItemMeta());

        var first = copy.getItemMetaSnapshot();
        assertNotSame(original, first);
        assertSame(first, copy.getItemMetaSnapshot());
        assertEquals(original.getLore(), first.getLore());
        assertTrue(copy.editMeta(meta -> meta.lore(List.of(Component.text("Changed")))));
        assertNotSame(first, copy.getItemMetaSnapshot());
        assertNotEquals(first.getLore(), copy.getItemMetaSnapshot().getLore());
        assertSame(original, source.getItemMetaSnapshot());
        assertEquals(List.of(Component.text("Original")), source.getItemMeta().lore());
    }

    @Test
    void companionCopiesKeepOnlyTheFinalSnapshotAndTheirOwnIdentity() throws Exception {
        var source = original();
        var before = source.getItemMeta();
        var field = SlimefunItemStack.class.getDeclaredField("itemMetaSnapshot");
        field.setAccessible(true);
        var captured = new ArrayList<Boolean>();
        var companion = new SlimefunItemStack("COMPANION", source) {
            @Override
            public boolean setItemMeta(ItemMeta meta) {
                boolean accepted = super.setItemMeta(meta);
                try {
                    captured.add(field.get(this) != null);
                } catch (IllegalAccessException e) {
                    throw new AssertionError(e);
                }
                return accepted;
            }
        };
        assertEquals(List.of(false, true), captured);
        var key = Slimefun.getItemDataService().getKey();
        assertEquals("COMPANION", companion.getPersistentDataContainer().get(key, PersistentDataType.STRING));
        assertEquals(Long.MAX_VALUE, companion.getPersistentDataContainer().get(OWNER, PersistentDataType.LONG));
        assertEquals(
                source.getItemMetaSnapshot().getLore(),
                companion.getItemMetaSnapshot().getLore());
        assertEquals(
                source.getItemMetaSnapshot().getDisplayName(),
                companion.getItemMetaSnapshot().getDisplayName());
        assertEquals(source.getAmount(), companion.getAmount());
        assertEquals(before, source.getItemMeta());
    }

    @Test
    void recipeCopyDefersSnapshotAndKeepsAcceptedWritesIndependent() throws Exception {
        var source = original();
        var copy = assertInstanceOf(SlimefunItemStack.class, source.clone());
        var snapshot = SlimefunItemStack.class.getDeclaredField("itemMetaSnapshot");
        snapshot.setAccessible(true);
        assertNull(snapshot.get(copy));
        assertEquals(source.getDisplayName(), copy.getDisplayName());
        assertNull(snapshot.get(copy));

        var first = copy.getItemMetaSnapshot();
        assertSame(first, copy.getItemMetaSnapshot());
        assertNotSame(first, source.getItemMetaSnapshot());
        var changed = copy.getItemMeta();
        changed.lore(List.of(Component.text("New lore")));
        assertTrue(copy.setItemMeta(changed));
        assertNotSame(first, copy.getItemMetaSnapshot());
        assertEquals(List.of(Component.text("Original")), source.getItemMeta().lore());
        assertEquals(
                Long.MAX_VALUE, copy.getItemMeta().getPersistentDataContainer().get(OWNER, PersistentDataType.LONG));
    }

    @Test
    void wrongTypedIdentityIsRepairedOnlyOnTheCopy() {
        var source = original();
        var key = Slimefun.getItemDataService().getKey();
        var changed = source.getItemMeta();
        changed.getPersistentDataContainer().set(key, PersistentDataType.INTEGER, 41);
        assertTrue(source.setItemMeta(changed));
        var copy = source.clone();
        assertEquals(41, source.getItemMeta().getPersistentDataContainer().get(key, PersistentDataType.INTEGER));
        assertEquals(ID, copy.getItemMeta().getPersistentDataContainer().get(key, PersistentDataType.STRING));
        assertEquals(
                Long.MAX_VALUE, copy.getItemMeta().getPersistentDataContainer().get(OWNER, PersistentDataType.LONG));
    }

    @Test
    void changedModelPreservesTheOtherChannels() {
        // MockBukkit 4.110 drops modern model components on ItemMeta.clone(). Exercise the
        // decision on live metadata here. ItemIdentityProbe checks the actual copy on Paper.
        var meta = original().getItemMeta();
        var model = meta.getCustomModelDataComponent();
        model.setFloats(List.of(32F, 4.5F));
        model.setFlags(List.of(true, false));
        model.setStrings(List.of("owned"));
        meta.setCustomModelDataComponent(model);
        Slimefun.getItemTextureService().setTexture(meta, ID);
        assertEquals(List.of(32F, 4.5F), meta.getCustomModelDataComponent().getFloats());
        models.setValue(ID, 32);
        Slimefun.getItemTextureService().setTexture(meta, ID);
        assertEquals(List.of(32F, 4.5F), meta.getCustomModelDataComponent().getFloats());
        models.setValue(ID, 99);
        Slimefun.getItemTextureService().setTexture(meta, ID);
        var after = meta.getCustomModelDataComponent();
        assertEquals(List.of(99F, 4.5F), after.getFloats());
        assertEquals(List.of(true, false), after.getFlags());
        assertEquals(List.of("owned"), after.getStrings());
        assertEquals(Long.MAX_VALUE, meta.getPersistentDataContainer().get(OWNER, PersistentDataType.LONG));
    }

    @Test
    void nativeDataReadsFollowLiveIdsAndWrappersKeepTheirOwnMetadata() {
        var service = Slimefun.getItemDataService();
        assertTrue(service.getItemData((ItemStack) null).isEmpty());
        assertTrue(service.getItemData(new ItemStack(Material.AIR)).isEmpty());
        for (var item : List.of(new ItemStack(Material.DIAMOND), ItemStack.of(Material.DIAMOND))) {
            assertTrue(service.getItemData(item).isEmpty());
            service.setItemData(item, ID);
            var cached = ItemStackWrapper.forceWrap(item);
            assertEquals(ID, service.getItemData(item).orElseThrow());
            service.setItemData(item, "CHANGED_ID");
            assertEquals("CHANGED_ID", service.getItemData(item).orElseThrow());
            assertEquals(ID, service.getItemData(cached).orElseThrow());
            var meta = item.getItemMeta();
            meta.getPersistentDataContainer().remove(service.getKey());
            assertTrue(item.setItemMeta(meta));
            assertTrue(service.getItemData(item).isEmpty());
            assertEquals(ID, service.getItemData(cached).orElseThrow());
        }
    }

    @Test
    void derivedDefinitionsMayPresentTheirOwnMetadata() {
        var data = Slimefun.getItemDataService();
        var custom = new SlimefunItemStack(ID, new ItemStack(Material.DIAMOND)) {
            @Override
            public org.bukkit.inventory.meta.ItemMeta getItemMeta() {
                var meta = super.getItemMeta();
                data.setItemData(meta, "CUSTOM_VIEW");
                return meta;
            }
        };
        assertEquals(ID, custom.getPersistentDataContainer().get(data.getKey(), PersistentDataType.STRING));
        assertEquals("CUSTOM_VIEW", data.getItemData(custom).orElseThrow());
    }

    @Test
    void missingOrChangedDefinitionIdIsReappliedToTheCopyOnly() {
        var data = Slimefun.getItemDataService();
        for (String changed : List.of("", "OTHER_ITEM")) {
            var source = original();
            var meta = source.getItemMeta();
            if (changed.isEmpty()) {
                meta.getPersistentDataContainer().remove(data.getKey());
            } else {
                data.setItemData(meta, changed);
            }
            assertTrue(source.setItemMeta(meta));
            var copy = source.clone();
            assertEquals(ID, data.getItemData(copy).orElseThrow());
            assertEquals(changed, data.getItemData(source).orElse(""));
            assertEquals(
                    Long.MAX_VALUE,
                    copy.getItemMeta().getPersistentDataContainer().get(OWNER, PersistentDataType.LONG));
        }
    }

    @Test
    void wrongPrimitiveIdIsRepairedOnDetachedCopyOnly() {
        var source = original();
        var key = Slimefun.getItemDataService().getKey();
        var meta = source.getItemMeta();
        meta.getPersistentDataContainer().set(key, PersistentDataType.INTEGER, 17);
        assertTrue(source.setItemMeta(meta));
        var copy = source.clone();
        assertEquals(ID, copy.getPersistentDataContainer().get(key, PersistentDataType.STRING));
        assertEquals(17, source.getPersistentDataContainer().get(key, PersistentDataType.INTEGER));
        assertEquals(Long.MAX_VALUE, copy.getPersistentDataContainer().get(OWNER, PersistentDataType.LONG));
        assertEquals(37, copy.getAmount());
    }
}
