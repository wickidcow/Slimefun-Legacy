package io.github.thebusybiscuit.slimefun4.implementation.guide;

import static org.junit.jupiter.api.Assertions.*;

import io.github.bakedlibs.dough.config.Config;
import io.github.thebusybiscuit.slimefun4.core.services.CustomItemDataService;
import io.github.thebusybiscuit.slimefun4.core.services.CustomTextureService;
import java.nio.file.Path;
import java.util.List;
import org.bukkit.Material;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.inventory.ItemStack;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockbukkit.mockbukkit.MockBukkit;

class TestGuideDisplayTextures {
    @TempDir
    Path directory;

    private CustomItemDataService itemData;
    private CustomTextureService textures;

    @BeforeEach
    void setUp() {
        MockBukkit.mock();
        itemData = new CustomItemDataService(MockBukkit.createMockPlugin(), "slimefun_item");
        Config config = new Config(directory.resolve("item-models.yml").toFile(), new YamlConfiguration());
        config.setValue("GPS_TRANSMITTER", 2200387);
        config.setValue("IE_ADVANCED_NETHER_STAR_REACTOR", 2302008);
        config.setValue("ADVANCED_NETHER_STAR_REACTOR", 2200686);
        textures = new CustomTextureService(config);
    }

    @AfterEach
    void tearDown() {
        MockBukkit.unmock();
    }

    @Test
    void cachedGpsCategoryIconReceivesConfiguredModelWithoutMutatingTemplate() {
        ItemStack icon = new ItemStack(Material.PLAYER_HEAD);
        itemData.setItemData(icon, "GPS_TRANSMITTER");
        ItemStack before = icon.clone();

        ItemStack display = SurvivalSlimefunGuide.copyWithConfiguredTexture(icon, itemData, textures);

        assertNotSame(icon, display);
        assertEquals(before, icon);
        assertEquals(List.of(2200387F), display.getItemMeta().getCustomModelDataComponent().getFloats());
        assertEquals("GPS_TRANSMITTER", itemData.getItemData(display).orElseThrow());
    }

    @Test
    void ie2IdentityWinsOverUnprefixedLegacyModelAndPreservesExtraData() {
        ItemStack reactor = new ItemStack(Material.PLAYER_HEAD);
        itemData.setItemData(reactor, "IE_ADVANCED_NETHER_STAR_REACTOR");
        var meta = reactor.getItemMeta();
        var component = meta.getCustomModelDataComponent();
        component.setFloats(List.of(2301717F, 7F));
        component.setStrings(List.of("external:retained"));
        meta.setCustomModelDataComponent(component);
        reactor.setItemMeta(meta);
        ItemStack before = reactor.clone();

        ItemStack display = SurvivalSlimefunGuide.copyWithConfiguredTexture(reactor, itemData, textures);

        assertEquals(before, reactor);
        var result = display.getItemMeta().getCustomModelDataComponent();
        assertEquals(List.of(2302008F, 7F), result.getFloats());
        assertEquals(List.of("external:retained"), result.getStrings());
        assertEquals("IE_ADVANCED_NETHER_STAR_REACTOR", itemData.getItemData(display).orElseThrow());
    }

    @Test
    void detachedDisplayCopiesSourceMetadataAndNeverCallsVirtualClone() {
        ItemStack source = new ItemStack(Material.DIAMOND_PICKAXE, 1) {
            @Override
            public ItemStack clone() {
                throw new AssertionError("Guide must not invoke the source stack's virtual clone");
            }
        };
        itemData.setItemData(source, "GPS_TRANSMITTER");
        var meta = source.getItemMeta();
        meta.displayName(net.kyori.adventure.text.Component.text("Cached guide item"));
        meta.lore(List.of(net.kyori.adventure.text.Component.text("Keep this lore")));
        var component = meta.getCustomModelDataComponent();
        component.setFloats(List.of(19F, 7F));
        component.setStrings(List.of("other:component"));
        meta.setCustomModelDataComponent(component);
        source.setItemMeta(meta);

        assertEquals(2200387, textures.getModelData("GPS_TRANSMITTER"));
        assertEquals("GPS_TRANSMITTER", itemData.getItemData(source).orElseThrow());
        var before = source.getItemMeta();
        ItemStack display = SurvivalSlimefunGuide.copyWithConfiguredTexture(source, itemData, textures);

        assertNotSame(source, display);
        assertEquals(ItemStack.class, display.getClass());
        assertEquals(source.getType(), display.getType());
        assertEquals(source.getAmount(), display.getAmount());
        assertEquals(before, source.getItemMeta());
        var after = display.getItemMeta();
        assertEquals(before.displayName(), after.displayName());
        assertEquals(before.lore(), after.lore());
        assertEquals("GPS_TRANSMITTER", itemData.getItemData(display).orElseThrow());
        assertEquals(List.of(2200387F, 7F), after.getCustomModelDataComponent().getFloats());
        assertEquals(List.of("other:component"), after.getCustomModelDataComponent().getStrings());
    }

    @Test
    void unmappedAndUnidentifiedIconsKeepTheirExistingAppearance() {
        ItemStack icon = new ItemStack(Material.PLAYER_HEAD);
        var meta = icon.getItemMeta();
        var component = meta.getCustomModelDataComponent();
        component.setFloats(List.of(9123F));
        meta.setCustomModelDataComponent(component);
        icon.setItemMeta(meta);
        assertEquals(icon, SurvivalSlimefunGuide.copyWithConfiguredTexture(icon, itemData, textures));
        itemData.setItemData(icon, "IE_UNMAPPED");
        assertEquals(icon, SurvivalSlimefunGuide.copyWithConfiguredTexture(icon, itemData, textures));
        assertNull(SurvivalSlimefunGuide.copyWithConfiguredTexture(null, itemData, textures));
    }
}
