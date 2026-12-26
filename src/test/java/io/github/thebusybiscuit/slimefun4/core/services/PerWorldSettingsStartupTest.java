package io.github.thebusybiscuit.slimefun4.core.services;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.xzavier0722.mc.plugin.slimefun4.storage.controller.InventoryReadTestPlugin;
import io.github.bakedlibs.dough.config.Config;
import io.github.thebusybiscuit.slimefun4.api.MinecraftVersion;
import io.github.thebusybiscuit.slimefun4.api.items.SlimefunItem;
import io.github.thebusybiscuit.slimefun4.implementation.Slimefun;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.util.UUID;
import org.bukkit.World;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockbukkit.mockbukkit.MockBukkit;

class PerWorldSettingsStartupTest {
    private InventoryReadTestPlugin fixture;
    private World world;
    private Path file;
    private SlimefunItem item;
    private static final FileTime OLD_TIME = FileTime.fromMillis(1000000000000L);

    @BeforeEach
    void setUp() throws Exception {
        var server = MockBukkit.mock();
        fixture = new InventoryReadTestPlugin(server);
        world = server.addSimpleWorld("startup-" + UUID.randomUUID());
        var plugin = Slimefun.instance();
        // Exercise the production disk path with an isolated world name.
        var version = Slimefun.class.getDeclaredField("minecraftVersion");
        version.setAccessible(true);
        version.set(plugin, MinecraftVersion.MINECRAFT_1_21);
        file = new Config(plugin, "world-settings/" + world.getName() + ".yml")
                .getFile()
                .toPath();
        Files.createDirectories(file.getParent());
        item = mock(SlimefunItem.class);
        when(item.getId()).thenReturn("TEST_ITEM");
        when(item.getAddon()).thenReturn(plugin);
        Slimefun.getRegistry().getEnabledSlimefunItems().add(item);
    }

    @AfterEach
    void tearDown() throws Exception {
        if (fixture != null) fixture.close();
        MockBukkit.unmock();
        if (file != null) Files.deleteIfExists(file);
    }

    @Test
    void completeFileRetainsCommentsAndDisabledItemUntilExplicitSave() throws Exception {
        String original = "# Custom comment\nenabled: true\nslimefun:\n  enabled: true\n  TEST_ITEM: false\n";
        Files.writeString(file, original);
        Files.setLastModifiedTime(file, OLD_TIME);
        var service = new PerWorldSettingsService(Slimefun.instance());
        service.load(world);
        assertFalse(service.isEnabled(world, item));
        assertEquals(original, Files.readString(file));
        assertEquals(OLD_TIME, Files.getLastModifiedTime(file));

        service.setEnabled(world, item, true);
        service.load(world);
        assertTrue(service.isEnabled(world, item));
        service.save(world);
        assertTrue(YamlConfiguration.loadConfiguration(file.toFile()).getBoolean("slimefun.TEST_ITEM"));
    }

    @Test
    void missingDefaultsAreAllPersistedOnceAndRespectDisabledAddon() throws Exception {
        Files.writeString(file, "slimefun:\n  enabled: false\nother: preserved\n");
        var service = new PerWorldSettingsService(Slimefun.instance());
        assertFalse(service.isEnabled(world, item));
        var saved = YamlConfiguration.loadConfiguration(file.toFile());
        assertTrue(saved.getBoolean("enabled"));
        assertEquals(Boolean.FALSE, saved.get("slimefun.enabled"));
        assertTrue(saved.getBoolean("slimefun.TEST_ITEM"));
        assertEquals("preserved", saved.getString("other"));

        Files.setLastModifiedTime(file, OLD_TIME);
        assertFalse(new PerWorldSettingsService(Slimefun.instance()).isEnabled(world, item));
        assertEquals(OLD_TIME, Files.getLastModifiedTime(file));
    }
}
