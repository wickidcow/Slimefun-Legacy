package io.github.thebusybiscuit.slimefun4.core.services;

import static org.junit.jupiter.api.Assertions.*;

import io.github.bakedlibs.dough.config.Config;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.inventory.ItemStack;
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

        ItemStack item = identifiedItem();
        service.setTexture(item, "STEEL_INGOT");
        assertEquals(List.of(2200080F), item.getItemMeta().getCustomModelDataComponent().getFloats());
        assertEquals(32, item.getAmount());
        assertEquals(
                "STEEL_INGOT",
                item.getItemMeta().getPersistentDataContainer()
                        .get(NamespacedKey.fromString("slimefun:slimefun_item"), PersistentDataType.STRING));

        CustomTextureService restarted = new CustomTextureService(new Config(config.getFile()));
        assertEquals(2200080, restarted.getModelData("STEEL_INGOT"));
        assertEquals(2200003, restarted.getModelData("_UI_BACK"));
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
        ItemStack item = identifiedItem();
        var meta = item.getItemMeta();
        var component = meta.getCustomModelDataComponent();
        component.setFloats(List.of(9123F, 7F));
        component.setStrings(List.of("itemsadder:existing_item"));
        component.setFlags(List.of(true));
        meta.setCustomModelDataComponent(component);
        item.setItemMeta(meta);
        ItemStack before = item.clone();
        service.setTexture(item, "STEEL_INGOT");
        assertEquals(before, item);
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
}
