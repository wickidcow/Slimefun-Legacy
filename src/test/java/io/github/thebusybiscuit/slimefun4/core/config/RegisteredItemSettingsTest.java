package io.github.thebusybiscuit.slimefun4.core.config;

import static org.junit.jupiter.api.Assertions.*;

import io.github.bakedlibs.dough.config.Config;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockbukkit.mockbukkit.MockBukkit;

class RegisteredItemSettingsTest {
    @Test
    void compareWarmStartupWithBothSettingsReaders(@TempDir Path directory) throws Exception {
        var path = directory.resolve("Items.yml");
        String contents = """
                # Server settings

                TOOL:
                  enabled: false
                  mode:
                    # Keep custom costs
                    cost: 42 # player price
                    choices: [one, two]
                """;
        Files.writeString(path, contents);
        var original = new Config(path.toFile());
        var baseline = SlimefunConfigManager.captureSettings(original);
        assertNotNull(baseline);
        var active = new Config(path.toFile());
        active.setDefaultValue("TOOL.enabled", true);
        assertTrue(SlimefunConfigManager.matchesSettings(active, baseline));
        assertFalse(active.getBoolean("TOOL.enabled"));
        for (String setting : List.of("TOOL.mode.cost", "TOOL.mode.choices", "TOOL.enabled", "NEW.enabled")) {
            var edited = new Config(path.toFile());
            edited.setValue(setting, "changed");
            assertFalse(SlimefunConfigManager.matchesSettings(edited, baseline), setting);
            assertFalse(SlimefunConfigManager.sameItemSettings(edited, original), setting);
        }
        // Equal key counts cannot hide an added default and a removed setting.
        active.setValue("TOOL.enabled", null);
        active.setValue("TOOL.other", false);
        assertFalse(SlimefunConfigManager.matchesSettings(active, baseline));
        var yaml = original.getConfiguration();
        var choices = yaml.getList("TOOL.mode.choices");
        assertNotNull(choices);
        choices.clear();
        assertFalse(SlimefunConfigManager.matchesSettings(original, baseline));
        assertEquals(contents, Files.readString(path));
        Files.delete(path);
        assertFalse(SlimefunConfigManager.matchesSettings(new Config(path.toFile()), baseline));
    }

    @Test
    void startupSnapshotTracksCommentsHeadersAndUnsupportedValues(@TempDir Path directory) throws Exception {
        var path = directory.resolve("Items.yml");
        Files.writeString(path, "TOOL:\n  enabled: true\n");
        var active = new Config(path.toFile());
        var yaml = active.getConfiguration();
        yaml.setComments("TOOL.enabled", java.util.Arrays.asList("before", null, "after"));
        var baseline = SlimefunConfigManager.captureSettings(active);
        assertNotNull(baseline);
        assertTrue(SlimefunConfigManager.matchesSettings(active, baseline));
        yaml.setInlineComments("TOOL.enabled", List.of("owner"));
        assertFalse(SlimefunConfigManager.matchesSettings(active, baseline));
        yaml.setInlineComments("TOOL.enabled", List.of());
        assertTrue(SlimefunConfigManager.matchesSettings(active, baseline));
        yaml.options().setFooter(List.of("footer"));
        assertFalse(SlimefunConfigManager.matchesSettings(active, baseline));
        yaml.options().setFooter(List.of());
        yaml.options().setHeader(List.of("header"));
        assertFalse(SlimefunConfigManager.matchesSettings(active, baseline));
        yaml.options().setHeader(List.of());
        assertTrue(SlimefunConfigManager.matchesSettings(active, baseline));
        yaml.setComments("TOOL.enabled", List.of("revised"));
        assertFalse(SlimefunConfigManager.matchesSettings(active, baseline));
        yaml.set("TOOL.custom", List.of(new java.util.ArrayList<>()));
        assertNull(SlimefunConfigManager.captureSettings(active));
        yaml.set("TOOL.custom", new StringBuilder("custom value"));
        assertNull(SlimefunConfigManager.captureSettings(active));
    }

    @BeforeEach
    void setUp() {
        MockBukkit.mock();
    }

    @AfterEach
    void tearDown() {
        MockBukkit.unmock();
    }

    @Test
    void researchDefaultsAreSavedButUnchangedCostsAndCommentsSurvive(@TempDir Path directory) throws Exception {
        var path = directory.resolve("Researches.yml");
        String original = "# Owner settings\naddon:\n  tool:\n    enabled: false\n    cost: 42\n";
        Files.writeString(path, original);
        var old = FileTime.fromMillis(1000000000000L);
        Files.setLastModifiedTime(path, old);
        var baseline = new Config(path.toFile());
        var registered = new Config(path.toFile());
        registered.setDefaultValue("addon.tool.cost", 5);
        SlimefunConfigManager.saveIfChanged(registered, baseline);
        assertEquals(old, Files.getLastModifiedTime(path));
        assertEquals(original, Files.readString(path));

        registered.setDefaultValue("enable-researching", true);
        SlimefunConfigManager.saveIfChanged(registered, baseline);
        var reloaded = new Config(path.toFile());
        assertTrue(reloaded.getBoolean("enable-researching"));
        assertFalse(reloaded.getBoolean("addon.tool.enabled"));
        assertEquals(42, reloaded.getInt("addon.tool.cost"));
    }

    @Test
    void skipOnlyUnchangedIndependentCopiesOfTheSameItemFile(@TempDir Path directory) throws Exception {
        var path = directory.resolve("Items.yml");
        Files.writeString(path, "MACHINE:\n  enabled: false\n  mode:\n    name: custom\n  choices: [one, two]\n");
        var saved = new Config(path.toFile());
        var current = new Config(path.toFile());
        current.setDefaultValue("MACHINE.enabled", true);
        assertTrue(SlimefunConfigManager.sameItemSettings(current, saved));
        assertFalse(SlimefunConfigManager.sameItemSettings(current, current));
        current.setValue("MACHINE.mode.name", "different");
        assertFalse(SlimefunConfigManager.sameItemSettings(current, saved));
        current.setValue("MACHINE.mode.name", "custom");
        current.setDefaultValue("MACHINE.new-default", true);
        assertFalse(SlimefunConfigManager.sameItemSettings(current, saved));
        current.setValue("MACHINE.new-default", null);
        current.getConfiguration().setInlineComments("MACHINE.enabled", List.of("owner"));
        assertFalse(SlimefunConfigManager.sameItemSettings(current, saved));
        current.getConfiguration().setInlineComments("MACHINE.enabled", List.of());
        assertTrue(SlimefunConfigManager.sameItemSettings(current, saved));
        current.setValue("MACHINE.choices", List.of("two", "one"));
        assertFalse(SlimefunConfigManager.sameItemSettings(current, saved));
        Files.delete(path);
        assertFalse(SlimefunConfigManager.sameItemSettings(new Config(path.toFile()), new Config(path.toFile())));
    }
}
