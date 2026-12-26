package io.github.thebusybiscuit.slimefun4.core.config;

import static org.junit.jupiter.api.Assertions.*;

import io.github.bakedlibs.dough.config.Config;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockbukkit.mockbukkit.MockBukkit;

class RegisteredItemSettingsTest {
    @BeforeEach
    void setUp() {
        MockBukkit.mock();
    }

    @AfterEach
    void tearDown() {
        MockBukkit.unmock();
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
