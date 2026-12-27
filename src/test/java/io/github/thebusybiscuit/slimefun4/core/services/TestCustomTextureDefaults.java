package io.github.thebusybiscuit.slimefun4.core.services;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import io.github.bakedlibs.dough.config.Config;
import io.github.thebusybiscuit.slimefun4.api.items.SlimefunItem;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.util.List;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.inventory.meta.components.CustomModelDataComponent;
import org.bukkit.persistence.PersistentDataType;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockbukkit.mockbukkit.MockBukkit;

class TestCustomTextureDefaults {
    @TempDir
    Path directory;

    @BeforeEach
    void startServer() {
        MockBukkit.mock();
    }

    @AfterEach
    void stopServer() {
        MockBukkit.unmock();
    }

    private Config configuration() {
        return new Config(directory.resolve("item-models.yml").toFile(), new YamlConfiguration());
    }

    @Test
    void warmStartupKeepsTheOperatorFileAndExplicitRegistrationStillSaves() throws Exception {
        Config config = configuration();
        var item = mock(SlimefunItem.class);
        when(item.getId()).thenReturn("STEEL_INGOT");
        var service = new CustomTextureService(config);
        config.setValue("OWNER_MODEL", 90123);
        service.registerForStartup(List.of(item));

        Path file = config.getFile().toPath();
        String original = "# Keep the owner's comments\n" + Files.readString(file);
        Files.writeString(file, original);
        var old = FileTime.fromMillis(1000000000000L);
        Files.setLastModifiedTime(file, old);
        Config reloaded = new Config(file.toFile());
        var restarted = new CustomTextureService(reloaded);
        restarted.registerForStartup(List.of(item));
        assertEquals(0, restarted.getModelData("STEEL_INGOT"));
        assertEquals(90123, restarted.getModelData("OWNER_MODEL"));
        assertEquals(old, Files.getLastModifiedTime(file));
        assertEquals(original, Files.readString(file));

        reloaded.setValue("OWNER_MODEL", 90124);
        restarted.register(List.of(item), true);
        assertEquals(90124, new Config(file.toFile()).getInt("OWNER_MODEL"));
    }

    @Test
    void startupFlushesPendingBatchDefaultsAndRecreatesMissingMaps() throws Exception {
        Config config = configuration();
        var service = new CustomTextureService(config, true);
        var custom = mock(SlimefunItem.class);
        when(custom.getId()).thenReturn("NEW_ADDON_TOOL");
        service.register(List.of(custom), false);
        assertFalse(new Config(config.getFile()).contains("NEW_ADDON_TOOL"));
        service.registerForStartup(List.of(custom));
        var loaded = new Config(config.getFile());
        assertTrue(loaded.contains("NEW_ADDON_TOOL"));
        assertEquals(0, loaded.getInt("NEW_ADDON_TOOL"));
        assertEquals(2200080, loaded.getInt("STEEL_INGOT"));

        Files.delete(config.getFile().toPath());
        service.registerForStartup(List.of(custom));
        assertTrue(new Config(config.getFile()).contains("NEW_ADDON_TOOL"));
    }

    @Test
    void unknownInstallationStateDoesNotOptIntoBundledModels() {
        Config config = configuration();
        CustomTextureService service = new CustomTextureService(config);
        assertTrue(config.contains("STEEL_INGOT"));
        assertTrue(config.contains("_UI_BACK"));
        assertEquals(0, service.getModelData("STEEL_INGOT"));
        assertEquals(0, service.getModelData("SLIMEFUN_GUIDE"));
        for (String id : config.getKeys()) {
            if (!id.startsWith("_SLIMEFUN_LEGACY_MIGRATIONS")) {
                assertEquals(0, config.getInt(id), id);
            }
        }
    }

    @Test
    void freshInstallSeedsBundledItemsAndGuideBeforeRegistration() {
        Config config = configuration();
        CustomTextureService service = new CustomTextureService(config, true);
        assertEquals(2200080, service.getModelData("STEEL_INGOT"));
        assertEquals(2200001, service.getModelData("SLIMEFUN_GUIDE"));
        assertEquals(2200003, service.getModelData("_UI_BACK"));
        assertEquals(2300000, service.getModelData("CLT_BANANA"));
        assertEquals(0, service.getModelData("UNMAPPED_ADDON_ITEM"));
        assertTrue(service.isActive());

        ItemStack item = new ModernMetaStack(identifiedItem());
        service.setTexture(item, "STEEL_INGOT");
        assertEquals(
                List.of(2200080F),
                item.getItemMeta().getCustomModelDataComponent().getFloats());
        assertEquals(32, item.getAmount());
        assertEquals(
                "STEEL_INGOT",
                item.getItemMeta()
                        .getPersistentDataContainer()
                        .get(NamespacedKey.fromString("slimefun:slimefun_item"), PersistentDataType.STRING));

        CustomTextureService restarted = new CustomTextureService(new Config(config.getFile()));
        assertEquals(2200080, restarted.getModelData("STEEL_INGOT"));
        assertEquals(2200003, restarted.getModelData("_UI_BACK"));
    }

    private YamlConfiguration bundledModels() throws Exception {
        try (var reader =
                new InputStreamReader(getClass().getResourceAsStream("/item-models.yml"), StandardCharsets.UTF_8)) {
            return YamlConfiguration.loadConfiguration(reader);
        }
    }

    @Test
    void allFreshModelNumbersSurviveFirstSaveAndRestart() throws Exception {
        var bundled = bundledModels();
        Config config = configuration();
        var fresh = new CustomTextureService(config, true);
        var restarted = new CustomTextureService(new Config(config.getFile()));
        assertEquals(2201302, bundled.getInt("ADVENTURERS_DEEPCORE_PAXEL_3X3"));
        for (String id : bundled.getKeys(false)) {
            assertEquals(bundled.getInt(id), fresh.getModelData(id), id);
            assertEquals(bundled.getInt(id), restarted.getModelData(id), id);
        }
    }

    @Test
    void completeReplacementMapPreservesDeepcoreAndOperatorOverrides() throws Exception {
        var bundled = bundledModels();
        bundled.set("ADVENTURERS_DEEPCORE_PAXEL_5X5", 0);
        bundled.set("ADVENTURERS_DEEPCORE_PAXEL_9X9", 99123);
        bundled.set("EXTERNAL_ADDON_ITEM", 87654);
        var file = directory.resolve("item-models.yml").toFile();
        bundled.save(file);
        var config = new Config(file);
        var service = new CustomTextureService(config);
        assertEquals(2201302, service.getModelData("ADVENTURERS_DEEPCORE_PAXEL_3X3"));
        assertEquals(0, service.getModelData("ADVENTURERS_DEEPCORE_PAXEL_5X5"));
        assertEquals(99123, service.getModelData("ADVENTURERS_DEEPCORE_PAXEL_9X9"));
        assertEquals(87654, service.getModelData("EXTERNAL_ADDON_ITEM"));
        config.save();
        assertEquals(
                2201302, new CustomTextureService(new Config(file)).getModelData("ADVENTURERS_DEEPCORE_PAXEL_3X3"));
    }

    @Test
    void partialMapKeepsEnabledDisabledAndCustomDeepcoreValues() {
        Config config = configuration();
        String three = "ADVENTURERS_DEEPCORE_PAXEL_3X3";
        String five = "ADVENTURERS_DEEPCORE_PAXEL_5X5";
        String nine = "ADVENTURERS_DEEPCORE_PAXEL_9X9";
        config.setValue(three, 2201302);
        config.setValue(five, 0);
        config.setValue(nine, 99123);
        var service = new CustomTextureService(config);
        assertEquals(2201302, service.getModelData(three));
        assertEquals(0, service.getModelData(five));
        assertEquals(99123, service.getModelData(nine));
        assertFalse(config.contains("_SLIMEFUN_LEGACY_MIGRATIONS"));
        config.save();
        assertEquals(2201302, new CustomTextureService(new Config(config.getFile())).getModelData(three));
    }

    @Test
    void oneUnrelatedMissingMappingDoesNotInvalidateTheWholePack() throws Exception {
        var bundled = bundledModels();
        assertTrue(bundled.isInt("PIGLIN_ATTRACTOR"));
        bundled.set("PIGLIN_ATTRACTOR", null);
        var file = directory.resolve("item-models.yml").toFile();
        bundled.save(file);
        var config = new Config(file);
        var service = new CustomTextureService(config);
        config.save();
        var restarted = new CustomTextureService(new Config(file));
        assertEquals(0, restarted.getModelData("PIGLIN_ATTRACTOR"));
        for (String id : bundled.getKeys(false)) {
            assertEquals(bundled.getInt(id), service.getModelData(id), id);
            assertEquals(bundled.getInt(id), restarted.getModelData(id), id);
        }
    }

    @Test
    void preserveExistingMigrationMarkersAndTheirTypes() {
        String root = "_SLIMEFUN_LEGACY_MIGRATIONS";
        String marker = root + ".DEEPCORE_PAXEL_VISUAL_SEPARATION";
        for (Object value : List.of(true, false, "true", "external")) {
            var config = configuration();
            config.setValue(marker, value);
            config.setValue(root + ".HOSTED_PACK_MODEL_MAP_2026_09", true);
            var service = new CustomTextureService(config);
            assertTrue(service.wasHostedPackModelMigrationApplied());
            assertEquals(value, config.getConfiguration().get(marker));
        }
        var config = configuration();
        config.setValue(root, "existing metadata");
        new CustomTextureService(config);
        assertEquals("existing metadata", config.getConfiguration().get(root));
    }

    @Test
    void explicitValuesArePreservedEvenWhenFreshDefaultsAreRequested() {
        Config config = configuration();
        config.setValue("STEEL_INGOT", 0);
        config.setValue("_UI_BACK", 73421);
        CustomTextureService service = new CustomTextureService(config, true);
        assertEquals(0, service.getModelData("STEEL_INGOT"));
        assertEquals(73421, service.getModelData("_UI_BACK"));
        assertEquals(2200001, service.getModelData("SLIMEFUN_GUIDE"));
    }

    @Test
    void freshDetectionRequiresNoConfigurationOrStorageEvidence() throws Exception {
        Path pluginDirectory = directory.resolve("plugins/Slimefun");
        Path storageDirectory = directory.resolve("data-storage/Slimefun");
        assertTrue(CustomTextureService.isFreshInstallation(pluginDirectory, storageDirectory));
        Files.createDirectories(pluginDirectory);
        assertTrue(CustomTextureService.isFreshInstallation(pluginDirectory, storageDirectory));

        Path existingConfig = Files.createFile(pluginDirectory.resolve("config.yml"));
        assertFalse(CustomTextureService.isFreshInstallation(pluginDirectory, storageDirectory));
        Files.delete(existingConfig);

        Files.createDirectories(storageDirectory);
        assertFalse(CustomTextureService.isFreshInstallation(pluginDirectory, storageDirectory));
        Files.delete(storageDirectory);

        Path existingModels = Files.createFile(pluginDirectory.resolve("item-models.yml"));
        assertFalse(CustomTextureService.isFreshInstallation(pluginDirectory, storageDirectory));
        Files.delete(existingModels);
        Files.delete(pluginDirectory);
        Files.createFile(pluginDirectory);
        assertFalse(CustomTextureService.isFreshInstallation(pluginDirectory, storageDirectory));
    }

    @Test
    void incompleteExistingFileKeepsExplicitValuesAndAddsOnlyZeros() {
        Config config = configuration();
        config.setValue("STEEL_INGOT", 0);
        config.setValue("SLIMEFUN_GUIDE", 2200001);
        config.setValue("_UI_BACK", 73421);
        config.setValue("EXTERNAL_ADDON_ITEM", 87654);
        CustomTextureService service = new CustomTextureService(config);
        assertEquals(0, service.getModelData("STEEL_INGOT"));
        assertEquals(0, service.getModelData("BRONZE_INGOT"));
        assertEquals(2200001, service.getModelData("SLIMEFUN_GUIDE"));
        assertEquals(73421, service.getModelData("_UI_BACK"));
        assertEquals(87654, service.getModelData("EXTERNAL_ADDON_ITEM"));
    }

    @Test
    void persistedDefaultsRemainDisabledAfterRestart() {
        Config config = configuration();
        config.setValue("SLIMEFUN_GUIDE", 2200001);
        new CustomTextureService(config);
        config.save();
        Config reloaded = new Config(config.getFile());
        CustomTextureService restarted = new CustomTextureService(reloaded);
        assertEquals(0, restarted.getModelData("STEEL_INGOT"));
        assertEquals(2200001, restarted.getModelData("SLIMEFUN_GUIDE"));
    }

    @Test
    void newUnmappedItemStillStacksWithOldItem() {
        CustomTextureService service = new CustomTextureService(configuration());
        ItemStack oldItem = identifiedItem();
        ItemStack newItem = oldItem.clone();
        service.setTexture(newItem, "STEEL_INGOT");
        assertEquals(oldItem, newItem);
        assertTrue(oldItem.isSimilar(newItem));
        assertFalse(newItem.getItemMeta().hasCustomModelDataComponent());
    }

    @Test
    void zeroMappingPreservesAllExternalModelDataAndItemIdentity() {
        CustomTextureService service = new CustomTextureService(configuration());
        ItemStack item = new ModernMetaStack(identifiedItem());
        var meta = item.getItemMeta();
        var component = meta.getCustomModelDataComponent();
        component.setFloats(List.of(9123F, 7F));
        component.setStrings(List.of("itemsadder:existing_item"));
        component.setFlags(List.of(true));
        meta.setCustomModelDataComponent(component);
        item.setItemMeta(meta);
        ItemStack before = item.clone();
        assertEquals(
                List.of(9123F, 7F),
                before.getItemMeta().getCustomModelDataComponent().getFloats());
        service.setTexture(item, "STEEL_INGOT");
        assertEquals(before, item);
        var preserved = item.getItemMeta().getCustomModelDataComponent();
        assertEquals(List.of(9123F, 7F), preserved.getFloats());
        assertEquals(List.of("itemsadder:existing_item"), preserved.getStrings());
        assertEquals(List.of(true), preserved.getFlags());
    }

    private ItemStack identifiedItem() {
        ItemStack item = new ItemStack(Material.IRON_INGOT, 32);
        var meta = item.getItemMeta();
        meta.getPersistentDataContainer()
                .set(NamespacedKey.fromString("slimefun:slimefun_item"), PersistentDataType.STRING, "STEEL_INGOT");
        meta.getPersistentDataContainer()
                .set(NamespacedKey.fromString("other:preserve"), PersistentDataType.INTEGER, 17);
        item.setItemMeta(meta);
        return item;
    }

    /** MockBukkit 4.110 drops modern model lanes on clone; native Paper validation remains a separate gate. */
    private static final class ModernMetaStack extends ItemStack {
        private ItemMeta modernMeta;

        ModernMetaStack(ItemStack source) {
            super(source.getType(), source.getAmount());
            this.setItemMeta(source.getItemMeta());
        }

        public ItemMeta getItemMeta() {
            return ModernMetaStack.copyMeta(this.modernMeta);
        }

        public boolean hasItemMeta() {
            return this.modernMeta != null;
        }

        public boolean setItemMeta(ItemMeta meta) {
            this.modernMeta = ModernMetaStack.copyMeta(meta);
            return super.setItemMeta(meta);
        }

        public ItemStack clone() {
            return new ModernMetaStack(this);
        }

        private static ItemMeta copyMeta(ItemMeta source) {
            if (source == null) {
                return null;
            }
            ItemMeta copy = source.clone();
            if (source.hasCustomModelDataComponent()) {
                CustomModelDataComponent original = source.getCustomModelDataComponent();
                CustomModelDataComponent component = copy.getCustomModelDataComponent();
                component.setFloats(original.getFloats());
                component.setFlags(original.getFlags());
                component.setStrings(original.getStrings());
                component.setColors(original.getColors());
                copy.setCustomModelDataComponent(component);
            }
            return copy;
        }
    }
}
