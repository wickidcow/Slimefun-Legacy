package io.github.thebusybiscuit.slimefun4.implementation.guide;

import static org.junit.jupiter.api.Assertions.*;

import io.github.bakedlibs.dough.config.Config;
import io.github.thebusybiscuit.slimefun4.core.services.CustomItemDataService;
import io.github.thebusybiscuit.slimefun4.core.services.CustomTextureService;
import java.nio.file.Path;
import java.util.List;
import org.bukkit.Color;
import org.bukkit.Material;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.inventory.meta.components.CustomModelDataComponent;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockbukkit.mockbukkit.MockBukkit;

class TestGuideDisplayTextures {
    @TempDir
    Path directory;

    private CustomItemDataService itemData;
    private RecordingTextureService textures;

    @BeforeEach
    void setUp() {
        MockBukkit.mock();
        itemData = new CustomItemDataService(MockBukkit.createMockPlugin(), "slimefun_item");
        Config config = new Config(directory.resolve("item-models.yml").toFile(), new YamlConfiguration());
        config.setValue("GPS_TRANSMITTER", 2200387);
        config.setValue("IE_ADVANCED_NETHER_STAR_REACTOR", 2302008);
        config.setValue("ADVANCED_NETHER_STAR_REACTOR", 2200686);
        textures = new RecordingTextureService(config);
    }

    @AfterEach
    void tearDown() {
        MockBukkit.unmock();
    }

    @Test
    void cachedGpsCategoryIconReceivesConfiguredModelWithoutMutatingTemplate() {
        ItemStack icon = new ModernMetaStack(new ItemStack(Material.PLAYER_HEAD));
        itemData.setItemData(icon, "GPS_TRANSMITTER");
        ItemStack before = icon.clone();

        ItemStack display = SurvivalSlimefunGuide.copyWithConfiguredTexture(icon, itemData, textures);

        assertNotSame(icon, display);
        assertEquals(before, icon);
        assertEquals("GPS_TRANSMITTER", textures.lastId);
        assertEquals(List.of(2200387F), textures.lastFloats);
        assertEquals("GPS_TRANSMITTER", itemData.getItemData(display).orElseThrow());
    }

    @Test
    void ie2IdentityWinsOverUnprefixedLegacyModelAndPreservesExtraData() {
        ItemStack reactor = new ModernMetaStack(new ItemStack(Material.PLAYER_HEAD));
        itemData.setItemData(reactor, "IE_ADVANCED_NETHER_STAR_REACTOR");
        var meta = reactor.getItemMeta();
        var component = meta.getCustomModelDataComponent();
        component.setFloats(List.of(2301717F, 7F));
        component.setStrings(List.of("external:retained"));
        component.setFlags(List.of(true, false));
        component.setColors(List.of(Color.RED));
        meta.setCustomModelDataComponent(component);
        reactor.setItemMeta(meta);
        ItemStack before = reactor.clone();
        assertEquals(
                List.of(2301717F, 7F),
                before.getItemMeta().getCustomModelDataComponent().getFloats());

        ItemStack display = SurvivalSlimefunGuide.copyWithConfiguredTexture(reactor, itemData, textures);

        assertEquals(before, reactor);
        assertEquals("IE_ADVANCED_NETHER_STAR_REACTOR", textures.lastId);
        assertEquals(List.of(2302008F, 7F), textures.lastFloats);
        assertEquals(List.of("external:retained"), textures.lastStrings);
        assertEquals(List.of(true, false), textures.lastFlags);
        assertEquals(List.of(Color.RED), textures.lastColors);
        assertEquals(
                List.of(2301717F, 7F),
                reactor.getItemMeta().getCustomModelDataComponent().getFloats());
        assertEquals(
                "IE_ADVANCED_NETHER_STAR_REACTOR", itemData.getItemData(display).orElseThrow());
    }

    @Test
    void detachedDisplayCopiesSourceMetadataAndNeverCallsVirtualClone() {
        ItemStack source = new ModernMetaStack(new ItemStack(Material.DIAMOND_PICKAXE, 1)) {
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
        assertEquals(List.of(19F, 7F), before.getCustomModelDataComponent().getFloats());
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
        assertEquals("GPS_TRANSMITTER", textures.lastId);
        assertEquals(List.of(2200387F, 7F), textures.lastFloats);
        assertEquals(List.of("other:component"), textures.lastStrings);
        assertEquals(
                List.of(19F, 7F),
                source.getItemMeta().getCustomModelDataComponent().getFloats());
    }

    @Test
    void unmappedAndUnidentifiedIconsKeepTheirExistingAppearance() {
        ItemStack icon = new ModernMetaStack(new ItemStack(Material.PLAYER_HEAD));
        var meta = icon.getItemMeta();
        var component = meta.getCustomModelDataComponent();
        component.setFloats(List.of(9123F));
        meta.setCustomModelDataComponent(component);
        icon.setItemMeta(meta);
        assertEquals(
                List.of(9123F), icon.getItemMeta().getCustomModelDataComponent().getFloats());
        ItemStack unidentified = SurvivalSlimefunGuide.copyWithConfiguredTexture(icon, itemData, textures);
        assertNotSame(icon, unidentified);
        assertEquals(ItemStack.class, unidentified.getClass());
        assertNull(textures.lastId);
        itemData.setItemData(icon, "IE_UNMAPPED");
        ItemStack unmapped = SurvivalSlimefunGuide.copyWithConfiguredTexture(icon, itemData, textures);
        assertEquals("IE_UNMAPPED", itemData.getItemData(unmapped).orElseThrow());
        assertEquals("IE_UNMAPPED", textures.lastId);
        assertEquals(List.of(9123F), textures.lastFloats);
        assertEquals(
                List.of(9123F), icon.getItemMeta().getCustomModelDataComponent().getFloats());
        assertNull(SurvivalSlimefunGuide.copyWithConfiguredTexture(null, itemData, textures));
    }

    /**
     * The production guide allocates a plain ItemStack, whose MockBukkit
     * set/getItemMeta round-trip loses modern model lanes. Observe the actual
     * metadata produced by the real service before that mocked publication.
     * Native ResourcePackPlayerProbe verifies the complete inventory round-trip.
     */
    private static final class RecordingTextureService extends CustomTextureService {
        private String lastId;
        private List<Float> lastFloats;
        private List<String> lastStrings;
        private List<Boolean> lastFlags;
        private List<Color> lastColors;

        RecordingTextureService(Config config) {
            super(config);
        }

        @Override
        public void setTexture(ItemMeta meta, String id) {
            super.setTexture(meta, id);
            var model = meta.getCustomModelDataComponent();
            lastId = id;
            lastFloats = List.copyOf(model.getFloats());
            lastStrings = List.copyOf(model.getStrings());
            lastFlags = List.copyOf(model.getFlags());
            lastColors = List.copyOf(model.getColors());
        }
    }

    /** MockBukkit 4.110 drops modern model lanes on clone; native Paper validation remains a separate gate. */
    private static class ModernMetaStack extends ItemStack {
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
