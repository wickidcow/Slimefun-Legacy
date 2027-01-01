package io.github.thebusybiscuit.slimefun4.core.services.stability;

import static org.junit.jupiter.api.Assertions.*;

import io.github.bakedlibs.dough.config.Config;
import io.github.thebusybiscuit.slimefun4.core.services.CustomTextureService;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Map;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockbukkit.mockbukkit.MockBukkit;

class BundledItemModelsTest {
    @Test
    void retainsEveryBundledIdAndOrderAcrossRefreshes() throws Exception {
        var expected = new YamlConfiguration();
        try (var in = getClass().getResourceAsStream("/item-models.yml")) {
            expected.loadFromString(new String(in.readAllBytes(), StandardCharsets.UTF_8));
        }
        var models = BundledItemModels.load();
        assertEquals(new ArrayList<>(expected.getKeys(false)), new ArrayList<>(models.keySet()));
        assertEquals(expected.getValues(false), models);
        assertEquals(models, NumericPackRefreshPlan.load().targets());
        assertSame(models, BundledItemModels.load());
        assertThrows(UnsupportedOperationException.class, () -> models.remove("SLIMEFUN_GUIDE"));
    }

    @Test
    void comparesExactBytesAndNeverPublishesAPartialOrInvalidDocument() throws Exception {
        var input = "TEST: 42\n".getBytes(StandardCharsets.UTF_8);
        var first = BundledItemModels.parse(input);
        assertSame(first, BundledItemModels.parse(input.clone()));
        input[7] = '3';
        var second = BundledItemModels.parse(input);
        assertEquals(Map.of("TEST", 42), first);
        assertEquals(Map.of("TEST", 43), second);
        for (String invalid : new String[] {"TEST: 43\nOTHER: '77'\n", "BAD: [", "# empty", "TEST: 1.5"}) {
            assertThrows(IOException.class, () -> BundledItemModels.parse(invalid.getBytes(StandardCharsets.UTF_8)));
            assertSame(second, BundledItemModels.parse(input.clone()));
        }
        assertTrue(BundledItemModels.load().containsKey("SLIMEFUN_GUIDE"));
    }

    @Test
    void anActiveOverrideOrOptOutMustNeverReuseAnOlderSyncPlan(@TempDir Path directory) throws Exception {
        MockBukkit.mock();
        try {
            var config = new Config(directory.resolve("item-models.yml").toFile(), new YamlConfiguration());
            var textures = new CustomTextureService(config, true);
            var policy = NumericPackRefreshPlan.load();
            String id = "IE_IRON_SINGULARITY";
            var initial = policy.forConfiguredModels(textures.snapshotConfiguredModels());
            int model = initial.targets().get(id);
            assertTrue(textures.hasExactModelData(id, model));
            config.setValue(id, model + 50000);
            var edited = NumericPackRefreshPlan.load().forConfiguredModels(textures.snapshotConfiguredModels());
            assertFalse(edited.matchesJournal(initial.fingerprint()));
            assertEquals(model + 50000, edited.targets().get(id));
            assertFalse(textures.hasExactModelData(id, model));
            for (Object optOut : new Object[] {0, "42", 42.5}) {
                config.setValue(id, optOut);
                var off = policy.forConfiguredModels(textures.snapshotConfiguredModels());
                assertFalse(off.targets().containsKey(id));
                assertFalse(off.matchesJournal(edited.fingerprint()));
            }
            assertEquals(model, initial.targets().get(id));
            assertEquals(model, BundledItemModels.load().get(id));
        } finally {
            MockBukkit.unmock();
        }
    }
}
