package io.github.thebusybiscuit.slimefun4.core.services;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.xzavier0722.mc.plugin.slimefun4.storage.controller.InventoryReadTestPlugin;
import io.github.bakedlibs.dough.config.Config;
import io.github.thebusybiscuit.slimefun4.api.MinecraftVersion;
import io.github.thebusybiscuit.slimefun4.api.SlimefunAddon;
import io.github.thebusybiscuit.slimefun4.api.items.ItemState;
import io.github.thebusybiscuit.slimefun4.api.items.SlimefunItem;
import io.github.thebusybiscuit.slimefun4.implementation.Slimefun;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.util.List;
import java.util.UUID;
import org.bukkit.World;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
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
    void registrationChecksUseActualOwnersAndResolveUnregisteredDefinitionsById() throws Exception {
        Files.writeString(file, "slimefun:\n  TEST_ITEM: false\n");
        var service = new PerWorldSettingsService(Slimefun.instance());
        service.beginRegistration();
        var unknown = mock(SlimefunAddon.class);
        when(unknown.getName()).thenReturn(Slimefun.instance().getName());
        assertFalse(service.isAddonEnabled(world, unknown));
        assertTrue(service.isAddonEnabled(world, Slimefun.instance()));

        var template = mock(SlimefunItem.class);
        when(template.getState()).thenReturn(ItemState.UNREGISTERED);
        when(template.getId()).thenReturn("TEST_ITEM");
        assertFalse(service.isEnabled(world, template));
        verify(template, never()).getAddon();
        service.finishRegistration(List.of(world));
        assertFalse(service.isAddonEnabled(world, unknown));
        assertFalse(service.isEnabled(world, template));
    }

    @Test
    void freshWorldsReceiveAllDefaultsWithoutSharingLaterEdits() throws Exception {
        var other = mock(World.class);
        when(other.getUID()).thenReturn(UUID.randomUUID());
        when(other.getName()).thenReturn(world.getName() + "-other");
        var second = file.resolveSibling(other.getName() + ".yml");
        try {
            var service = new PerWorldSettingsService(Slimefun.instance());
            service.beginRegistration();
            assertTrue(service.isWorldEnabled(world));
            assertTrue(service.isAddonEnabled(other, Slimefun.instance()));
            assertFalse(Files.exists(file));
            assertFalse(Files.exists(second));

            service.finishRegistration(List.of(world, other));
            String defaults = Files.readString(file);
            assertFalse(defaults.contains(other.getName()));
            for (var path : List.of(file, second)) {
                var saved = YamlConfiguration.loadConfiguration(path.toFile());
                assertTrue(saved.getBoolean("slimefun.TEST_ITEM"));
                assertTrue(saved.getBoolean("slimefun.enabled"));
                assertTrue(saved.getBoolean("enabled"));
            }
            service.setEnabled(other, item, false);
            service.save(other);
            assertEquals(defaults, Files.readString(file));
            assertEquals(
                    Boolean.FALSE,
                    YamlConfiguration.loadConfiguration(second.toFile()).get("slimefun.TEST_ITEM"));
            assertTrue(service.isEnabled(world, item));
        } finally {
            Files.deleteIfExists(second);
        }
    }

    @Test
    void earlyQueriesRespectOwnerRulesAndWaitForLateItemsBeforeWriting() throws Exception {
        String original = "enabled: true\nslimefun:\n  enabled: false\nother: preserved\n";
        Files.writeString(file, original);
        var service = new PerWorldSettingsService(Slimefun.instance());
        service.beginRegistration();
        assertTrue(service.isWorldEnabled(world));
        assertFalse(service.isAddonEnabled(world, Slimefun.instance()));
        assertFalse(service.isEnabled(world, item));

        var late = mock(SlimefunItem.class);
        when(late.getId()).thenReturn("LATE");
        when(late.getAddon()).thenReturn(Slimefun.instance());
        Slimefun.getRegistry().getEnabledSlimefunItems().add(late);
        assertFalse(service.isEnabled(world, late));
        assertEquals(original, Files.readString(file));

        service.finishRegistration(List.of(world));
        assertFalse(service.isEnabled(world, late));
        var saved = YamlConfiguration.loadConfiguration(file.toFile());
        assertTrue(saved.getBoolean("slimefun.LATE"));
        assertTrue(saved.getBoolean("slimefun.TEST_ITEM"));
        assertEquals(Boolean.FALSE, saved.get("slimefun.enabled"));
        assertEquals("preserved", saved.getString("other"));
    }

    @Test
    void missingWorldWaitsForFinalRegistryAndSeesPolicyEditsBeforeCompletion() throws Exception {
        var service = new PerWorldSettingsService(Slimefun.instance());
        service.beginRegistration();
        assertTrue(service.isEnabled(world, item));
        assertFalse(Files.exists(file));
        String policy = "enabled: true\nslimefun:\n  enabled: true\n  TEST_ITEM: false\n";
        Files.writeString(file, policy);
        service.finishRegistration(List.of(world));
        assertFalse(service.isEnabled(world, item));
        assertEquals(policy, Files.readString(file));
    }

    @Test
    void earlyReadsRecheckBytesEvenWithTheSameLengthAndTimestamp() throws Exception {
        var second = mock(World.class);
        when(second.getUID()).thenReturn(UUID.randomUUID());
        when(second.getName()).thenReturn(world.getName() + "-other");
        var other = file.resolveSibling(second.getName() + ".yml");
        String enabled = "enabled: true\nslimefun:\n  enabled: true\n  TEST_ITEM: true  # owner\n";
        String blocked = enabled.replace("true  # owner", "false # owner");
        try {
            for (Path path : List.of(file, other)) {
                Files.writeString(path, enabled);
                Files.setLastModifiedTime(path, OLD_TIME);
            }
            var service = new PerWorldSettingsService(Slimefun.instance());
            service.beginRegistration();
            assertTrue(service.isEnabled(world, item));
            assertTrue(service.isEnabled(second, item));
            Files.writeString(file, blocked);
            Files.setLastModifiedTime(file, OLD_TIME);
            assertEquals(Files.size(file), Files.size(other));

            service.finishRegistration(List.of(world, second));
            assertFalse(service.isEnabled(world, item));
            assertTrue(service.isEnabled(second, item));
            assertEquals(blocked, Files.readString(file));
            assertEquals(enabled, Files.readString(other));
            assertEquals(OLD_TIME, Files.getLastModifiedTime(file));
            assertEquals(OLD_TIME, Files.getLastModifiedTime(other));
        } finally {
            Files.deleteIfExists(other);
        }
    }

    @Test
    void earlyValidPolicyDoesNotMaskCorruptionOrSurviveAnotherRegistration() throws Exception {
        var service = new PerWorldSettingsService(Slimefun.instance());
        Files.writeString(file, "enabled: true\n");
        service.beginRegistration();
        assertTrue(service.isWorldEnabled(world));
        service.beginRegistration();
        Files.writeString(file, "enabled: false\n");
        assertFalse(service.isWorldEnabled(world));
        byte[] corrupt = {(byte) 0xc3, 0x28};
        Files.write(file, corrupt);
        service.finishRegistration(List.of(world));
        assertFalse(service.isWorldEnabled(world));
        assertArrayEquals(corrupt, Files.readAllBytes(file));
    }

    @Test
    void earlyReadsFailClosedOnMalformedAndNonBooleanRules() throws Exception {
        for (var original : List.of(
                "enabled: false\n",
                "enabled: true\nslimefun: [bad\n",
                "enabled: true\nslimefun:\n  enabled: true\n  TEST_ITEM: 'true'\n")) {
            Files.writeString(file, original);
            var service = new PerWorldSettingsService(Slimefun.instance());
            service.beginRegistration();
            assertFalse(service.isEnabled(world, item));
            service.finishRegistration(List.of(world));
            assertFalse(service.isEnabled(world, item));
            assertEquals(original, Files.readString(file));
        }
    }

    @Test
    void explicitInMemoryEditsSurviveRegistration() throws Exception {
        var service = new PerWorldSettingsService(Slimefun.instance());
        service.beginRegistration();
        assertTrue(service.isEnabled(world, item));
        service.setEnabled(world, item, false);
        assertFalse(service.isEnabled(world, item));
        service.finishRegistration(List.of(world));
        assertFalse(service.isEnabled(world, item));
    }

    @Test
    void identicalIncompleteFilesAreCompletedOnceAndEachWorldGetsItsOwnCopy() throws Exception {
        var other = mock(World.class);
        when(other.getUID()).thenReturn(UUID.randomUUID());
        when(other.getName()).thenReturn(world.getName() + "-other");
        var second = file.resolveSibling(other.getName() + ".yml");
        try {
            String policy = "# Staff rules\n\nslimefun:\n  # local policy\n  TEST_ITEM: false # denied\nother: kept\n";
            Files.writeString(file, policy);
            Files.writeString(second, policy);
            var service = new PerWorldSettingsService(Slimefun.instance());
            clearInvocations(item);
            service.load(List.of(world, other));
            verify(item, times(1)).getAddon();
            assertArrayEquals(Files.readAllBytes(file), Files.readAllBytes(second));
            for (var path : List.of(file, second)) {
                var saved = YamlConfiguration.loadConfiguration(path.toFile());
                assertTrue(saved.getBoolean("enabled"));
                assertTrue(saved.getBoolean("slimefun.enabled"));
                assertTrue(Files.readString(path).contains("# Staff rules"));
                assertEquals(List.of("local policy"), saved.getComments("slimefun.TEST_ITEM"));
                assertEquals(List.of("denied"), saved.getInlineComments("slimefun.TEST_ITEM"));
                assertEquals(Boolean.FALSE, saved.get("slimefun.TEST_ITEM"));
                assertEquals("kept", saved.getString("other"));
            }
            service.setEnabled(world, item, true);
            assertTrue(service.isEnabled(world, item));
            assertFalse(service.isEnabled(other, item));
            assertTrue(service.isAddonEnabled(other, Slimefun.instance()));
        } finally {
            Files.deleteIfExists(second);
        }
    }

    @Test
    void differentWorldCommentsSurviveRegistrationAndExplicitSaves() throws Exception {
        var other = mock(World.class);
        when(other.getUID()).thenReturn(UUID.randomUUID());
        when(other.getName()).thenReturn(world.getName() + "-other");
        var second = file.resolveSibling(other.getName() + ".yml");
        try {
            Files.writeString(file, "slimefun:\n  TEST_ITEM: false # first\n");
            Files.writeString(second, "slimefun:\n  TEST_ITEM: false # second\n");
            var service = new PerWorldSettingsService(Slimefun.instance());
            service.load(List.of(world, other));
            service.setEnabled(world, item, true);
            service.save(world);
            var first = YamlConfiguration.loadConfiguration(file.toFile());
            var next = YamlConfiguration.loadConfiguration(second.toFile());
            assertEquals(List.of("first"), first.getInlineComments("slimefun.TEST_ITEM"));
            assertEquals(List.of("second"), next.getInlineComments("slimefun.TEST_ITEM"));
            assertTrue(first.getBoolean("slimefun.TEST_ITEM"));
            assertFalse(next.getBoolean("slimefun.TEST_ITEM"));
        } finally {
            Files.deleteIfExists(second);
        }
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

    @Test
    void identicalWorldFilesReuseOnlyTheReadOnlyPolicyAndKeepIndependentState() throws Exception {
        var other = mock(World.class);
        when(other.getUID()).thenReturn(UUID.randomUUID());
        when(other.getName()).thenReturn(world.getName() + "-other");
        var second = file.resolveSibling(other.getName() + ".yml");
        String original = "enabled: true\nslimefun:\n  enabled: true\n  TEST_ITEM: false\n";
        Files.writeString(file, original);
        Files.writeString(second, original);
        try {
            var service = new PerWorldSettingsService(Slimefun.instance());
            clearInvocations(item);
            service.load(List.of(world, other));
            verify(item, times(1)).getAddon();
            assertTrue(service.isAddonEnabled(other, Slimefun.instance()));
            assertFalse(service.isEnabled(world, item));
            assertFalse(service.isEnabled(other, item));
            service.setEnabled(other, item, true);
            assertFalse(service.isEnabled(world, item));
            assertTrue(service.isEnabled(other, item));
            assertEquals(original, Files.readString(second));
            assertEquals(original, Files.readString(file));

            // A changed rule in another world must never inherit the first world's policy.
            Files.writeString(second, original.replace("TEST_ITEM: false", "TEST_ITEM: true"));
            var reloaded = new PerWorldSettingsService(Slimefun.instance());
            reloaded.load(List.of(world, other));
            assertFalse(reloaded.isEnabled(world, item));
            assertTrue(reloaded.isEnabled(other, item));
        } finally {
            Files.deleteIfExists(second);
        }
    }

    @Test
    void addonRulesAreTrackedUnderTheirActualOwner() throws Exception {
        var addon = mock(SlimefunAddon.class);
        when(addon.getName()).thenReturn("AnotherPlugin");
        var other = mock(SlimefunItem.class);
        when(other.getId()).thenReturn("OTHER");
        when(other.getAddon()).thenReturn(addon);
        Slimefun.getRegistry().getEnabledSlimefunItems().add(other);
        Files.writeString(file, "enabled: true\nslimefun:\n  enabled: false\nanotherplugin:\n  enabled: true\n");
        var service = new PerWorldSettingsService(Slimefun.instance());
        service.load(world);
        assertFalse(service.isAddonEnabled(world, Slimefun.instance()));
        assertTrue(service.isAddonEnabled(world, addon));
        assertTrue(service.isEnabled(world, other));
        assertFalse(service.isEnabled(world, item));
    }

    @Test
    void aScalarOrListAtTheAddonPathCannotBecomeAnEnabledSection() throws Exception {
        for (String value : List.of("false", "[preserve, these]", "'custom rule'")) {
            String original = "# Keep manual settings\nenabled: true\nslimefun: " + value + "\n";
            Files.writeString(file, original);
            Files.setLastModifiedTime(file, OLD_TIME);
            var service = new PerWorldSettingsService(Slimefun.instance());
            service.beginRegistration();
            boolean early = service.isEnabled(world, item);
            service.finishRegistration(List.of(world));
            assertEquals(original, Files.readString(file));
            assertFalse(early);
            assertFalse(service.isEnabled(world, item));
            assertFalse(service.isAddonEnabled(world, Slimefun.instance()));
            service.save(world);
            assertEquals(original, Files.readString(file));
            assertEquals(OLD_TIME, Files.getLastModifiedTime(file));
        }
    }

    @Test
    void manualSaveProtectsAnOwnerPolicyDamagedAfterStartup() throws Exception {
        Files.writeString(file, "enabled: true\nslimefun:\n  enabled: true\n  TEST_ITEM: false\n");
        var service = new PerWorldSettingsService(Slimefun.instance());
        service.load(world);
        for (String edited : List.of(
                "enabled: true\nslimefun: false\n",
                "enabled: true\nslimefun:\n  enabled: true\n  TEST_ITEM: [keep, me]\n")) {
            Files.writeString(file, edited);
            service.save(world);
            assertEquals(edited, Files.readString(file));
        }
    }

    @Test
    void invalidUtf8BetweenMatchingWorldsIsNeitherReusedNorRewritten() throws Exception {
        var second = mock(World.class);
        var third = mock(World.class);
        when(second.getUID()).thenReturn(UUID.randomUUID());
        when(third.getUID()).thenReturn(UUID.randomUUID());
        when(second.getName()).thenReturn(world.getName() + "-bad");
        when(third.getName()).thenReturn(world.getName() + "-third");
        var bad = file.resolveSibling(second.getName() + ".yml");
        var good = file.resolveSibling(third.getName() + ".yml");
        String original = "# Café\nenabled: true\nslimefun:\n  enabled: true\n  TEST_ITEM: false\n";
        try {
            Files.writeString(file, original);
            Files.writeString(good, original);
            byte[] damaged = Files.readAllBytes(file);
            damaged[2] = (byte) 0xff;
            Files.write(bad, damaged);
            for (Path path : List.of(file, bad, good)) Files.setLastModifiedTime(path, OLD_TIME);

            var service = new PerWorldSettingsService(Slimefun.instance());
            service.beginRegistration();
            assertFalse(service.isWorldEnabled(second));
            service.finishRegistration(List.of(world, second, third));
            assertTrue(service.isWorldEnabled(world));
            assertFalse(service.isWorldEnabled(second));
            assertFalse(service.isEnabled(second, item));
            assertTrue(service.isWorldEnabled(third));
            assertFalse(service.isEnabled(third, item));
            service.save(second);
            assertArrayEquals(damaged, Files.readAllBytes(bad));
            for (Path path : List.of(file, good)) assertEquals(original, Files.readString(path));
            for (Path path : List.of(file, bad, good)) assertEquals(OLD_TIME, Files.getLastModifiedTime(path));
        } finally {
            Files.deleteIfExists(bad);
            Files.deleteIfExists(good);
        }
    }

    @Test
    void dottedRulesPreserveBlockedParentsAndStillRespectNestedFlags() throws Exception {
        when(item.getId()).thenReturn("TOOL.AUTO");
        String blocked = "enabled: true\nslimefun:\n  enabled: true\n  TOOL: false\n";
        Files.writeString(file, blocked);
        var service = new PerWorldSettingsService(Slimefun.instance());
        service.beginRegistration();
        assertFalse(service.isEnabled(world, item));
        service.finishRegistration(List.of(world));
        assertFalse(service.isEnabled(world, item));
        service.save(world);
        assertEquals(blocked, Files.readString(file));

        String nested = "enabled: true\nslimefun:\n  enabled: true\n  TOOL:\n    AUTO: false\n";
        Files.writeString(file, nested);
        var reloaded = new PerWorldSettingsService(Slimefun.instance());
        reloaded.load(world);
        assertTrue(reloaded.isWorldEnabled(world));
        assertFalse(reloaded.isEnabled(world, item));
        assertEquals(nested, Files.readString(file));
        reloaded.setEnabled(world, item, true);
        reloaded.save(world);
        assertTrue(YamlConfiguration.loadConfiguration(file.toFile()).getBoolean("slimefun.TOOL.AUTO"));
    }

    @Test
    void malformedPolicyIsNeverOverwrittenByStartupOrAnExplicitSave() throws Exception {
        String original = "# Owner rule\nenabled: true\nslimefun: [invalid\n";
        Files.writeString(file, original);
        var service = new PerWorldSettingsService(Slimefun.instance());
        service.load(List.of(world));
        assertFalse(service.isWorldEnabled(world));
        assertFalse(service.isEnabled(world, item));
        service.save(world);
        assertEquals(original, Files.readString(file));
    }

    @Test
    void permissionUpdatesFlushPendingDefaultsOnceWithoutRewritingOwnerSettings(@TempDir Path directory)
            throws Exception {
        var service = new PermissionsService(Slimefun.instance());
        var path = directory.resolve("permissions.yml");
        Files.writeString(path, "# Keep this comment\nTEST_ITEM:\n  permission: server.custom\n  lore: [Message]\n");
        var field = PermissionsService.class.getDeclaredField("config");
        field.setAccessible(true);
        var config = spy(new Config(path.toFile()));
        field.set(service, config);
        Files.setLastModifiedTime(path, OLD_TIME);
        service.update(List.of(item), true);
        assertEquals("server.custom", service.getPermission(item).orElseThrow());
        verify(config).getString("TEST_ITEM.permission");
        verify(config, never()).contains("TEST_ITEM.permission");
        assertEquals(OLD_TIME, Files.getLastModifiedTime(path));

        var extra = mock(SlimefunItem.class);
        when(extra.getId()).thenReturn("EXTRA");
        service.update(extra, false);
        assertTrue(service.getPermission(extra).isEmpty());
        assertEquals(OLD_TIME, Files.getLastModifiedTime(path));
        service.update(List.of(item), true);
        var saved = YamlConfiguration.loadConfiguration(path.toFile());
        assertEquals("server.custom", saved.getString("TEST_ITEM.permission"));
        assertEquals("none", saved.getString("EXTRA.permission"));
        assertEquals(2, saved.getStringList("EXTRA.lore").size());
        Files.setLastModifiedTime(path, OLD_TIME);
        service.update(extra, true);
        assertEquals(OLD_TIME, Files.getLastModifiedTime(path));

        config.setValue("EXTRA.permission", "other.permission");
        service.update(extra, false);
        assertEquals("other.permission", service.getPermission(extra).orElseThrow());
    }
}
