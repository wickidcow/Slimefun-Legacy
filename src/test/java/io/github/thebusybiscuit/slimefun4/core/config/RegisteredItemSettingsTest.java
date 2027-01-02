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

    @Test
    void registrationUsesBukkitPathsAndPreservesCustomSettings(@TempDir Path directory) throws Exception {
        var file = directory.resolve("Items.yml");
        String original = """
                # Albion

                # Keep this section
                TOOL:
                  # Player setting
                  enabled: false # intentional
                  list: [one, two]
                  nested:
                    delay: 17
                OTHER:
                  enabled: true
                """;
        Files.writeString(file, original);
        var config = new RegistrationItemYaml();
        config.read(file.toFile());
        var registered = new Config(file.toFile(), config);
        var independent = new Config(file.toFile());
        var baseline = SlimefunConfigManager.captureSettings(registered);
        assertNotNull(baseline);
        var tool = config.getConfigurationSection("TOOL");
        assertNotNull(tool);
        assertNotNull(RegistrationItemYaml.localKeys(config));
        assertNotNull(RegistrationItemYaml.localKeys(tool));
        assertNull(RegistrationItemYaml.localKeys(tool.getConfigurationSection("nested")));
        assertEquals(independent.getConfiguration().saveToString(), config.saveToString());
        assertTrue(SlimefunConfigManager.matchesSettings(independent, baseline));
        assertTrue(
                SlimefunConfigManager.matchesSettings(registered, SlimefunConfigManager.captureSettings(independent)));
        registered.setDefaultValue("TOOL.enabled", true);
        assertFalse(registered.getBoolean("TOOL.enabled"));
        assertTrue(SlimefunConfigManager.matchesSettings(registered, baseline));
        tool.setInlineComments("enabled", List.of("edited"));
        assertFalse(SlimefunConfigManager.matchesSettings(registered, baseline));
        tool.setInlineComments("enabled", List.of("intentional"));
        assertTrue(SlimefunConfigManager.matchesSettings(registered, baseline));
        tool.set("nested.delay", 18);
        assertFalse(SlimefunConfigManager.matchesSettings(registered, baseline));
        tool.set("nested.delay", 17);
        tool.set("enabled", null);
        tool.set("replacement", false);
        assertFalse(SlimefunConfigManager.matchesSettings(registered, baseline));
        assertEquals(original, Files.readString(file));
    }

    @Test
    void standardSwitchesKeepExactTypesAndDetectChangesAfterRegistration(@TempDir Path directory) throws Exception {
        var file = directory.resolve("Items.yml");
        var names = List.of(
                "enabled", "can-be-used-in-workbenches", "hide-in-guide", "allow-enchanting", "allow-disenchanting");
        var content = new StringBuilder("TOOL:\n");
        for (var name : names) content.append("  ").append(name).append(": true\n");
        Files.writeString(file, content);
        var yaml = new RegistrationItemYaml();
        yaml.read(file.toFile());
        var original = ItemSettingsSnapshot.capture(null, yaml);
        assertNotNull(original);
        var item = yaml.getConfigurationSection("TOOL");
        for (var key : names) {
            item.set(key, false);
            assertFalse(original.matches(null, yaml));
            item.set(key, "true");
            assertFalse(original.matches(null, yaml));
            item.set(key, null);
            item.set("addon", true);
            assertFalse(original.matches(null, yaml));
            item.set("addon", null);
            item.set(key, true);
            assertTrue(original.matches(null, yaml));
        }
        item.set("extra", List.of(1, 2));
        assertFalse(original.matches(null, yaml));
        var replacement = yaml.createSection("TOOL");
        names.forEach(key -> replacement.set(key, true));
        assertTrue(original.matches(null, yaml));
        replacement.setInlineComments("enabled", List.of("owner"));
        assertFalse(original.matches(null, yaml));
        replacement.setInlineComments("enabled", List.of());
        replacement.setComments("allow-enchanting", List.of("explanation"));
        assertFalse(original.matches(null, yaml));
        assertTrue(original.matches(null, new Config(file.toFile()).getConfiguration()));
    }

    @Test
    void commentFreeSnapshotStillDetectsRootAndChildCommentEdits(@TempDir Path directory) throws Exception {
        var file = directory.resolve("Items.yml").toFile();
        Files.writeString(file.toPath(), "TOOL:\n  enabled: false\n  nested:\n    speed: 3\n");
        for (int kind = 0; kind < 5; kind++) {
            var yaml = new RegistrationItemYaml();
            yaml.read(file);
            var tool = yaml.getConfigurationSection("TOOL");
            assertTrue(RegistrationItemYaml.withoutComments(yaml));
            assertTrue(RegistrationItemYaml.withoutComments(tool));
            var baseline = ItemSettingsSnapshot.capture(null, yaml);
            assertTrue(baseline.matches(null, yaml));
            switch (kind) {
                case 0 -> yaml.setInlineComments("TOOL.enabled", List.of("inline"));
                case 1 -> yaml.setComments("TOOL", List.of("owner"));
                case 2 -> tool.setInlineComments("enabled", List.of("inline"));
                case 3 -> tool.setComments("enabled", java.util.Arrays.asList(null, "blank before"));
                case 4 -> tool.getConfigurationSection("nested").setComments("speed", List.of("nested"));
            }
            assertFalse(baseline.matches(null, yaml));
            var commented = ItemSettingsSnapshot.capture(null, yaml);
            var clean = new RegistrationItemYaml();
            clean.read(file);
            assertFalse(commented.matches(null, clean));
        }
    }

    @Test
    void directIterationNeverHidesListsCommentsDefaultsOrReplacedSections(@TempDir Path directory) throws Exception {
        var file = directory.resolve("Items.yml").toFile();
        Files.writeString(file.toPath(), "TOOL:\n  list: [one, two]\n");
        var yaml = new RegistrationItemYaml();
        yaml.read(file);
        var registered = new Config(file, yaml);
        var baseline = SlimefunConfigManager.captureSettings(registered);
        assertNotNull(baseline);
        yaml.setComments("TOOL.list", List.of("new"));
        assertFalse(SlimefunConfigManager.matchesSettings(registered, baseline));
        yaml.setComments("TOOL.list", List.of());
        yaml.getList("TOOL.list").clear();
        assertFalse(SlimefunConfigManager.matchesSettings(registered, baseline));
        var replaced = yaml.createSection("TOOL");
        assertNull(RegistrationItemYaml.localKeys(replaced));
        replaced.set("list", List.of("one", "two"));
        assertTrue(SlimefunConfigManager.matchesSettings(registered, baseline));
        yaml.addDefault("TOOL.extra", true);
        assertNull(RegistrationItemYaml.localKeys(yaml));
        assertFalse(SlimefunConfigManager.matchesSettings(registered, baseline));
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
