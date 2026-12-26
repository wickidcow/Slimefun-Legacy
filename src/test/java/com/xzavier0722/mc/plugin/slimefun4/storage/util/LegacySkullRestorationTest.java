package com.xzavier0722.mc.plugin.slimefun4.storage.util;

import static org.mockito.Mockito.*;

import com.destroystokyo.paper.profile.PlayerProfile;
import com.destroystokyo.paper.profile.ProfileProperty;
import java.util.List;
import java.util.UUID;
import org.bukkit.Bukkit;
import org.bukkit.inventory.meta.SkullMeta;
import org.junit.jupiter.api.Test;

class LegacySkullRestorationTest {
    @Test
    void preservesExactIdentitySignedTextureAndOtherPropertiesWithoutLookup() {
        var id = UUID.randomUUID();
        var meta = mock(SkullMeta.class);
        var profile = mock(PlayerProfile.class);
        var legacy = new LegacySkullProfileDataFixer.LegacyProfile(
                id,
                "Example",
                List.of(
                        new LegacySkullProfileDataFixer.LegacyProperty("textures", "original", "signature"),
                        new LegacySkullProfileDataFixer.LegacyProperty("custom", "metadata", null)));
        try (var bukkit = mockStatic(Bukkit.class)) {
            bukkit.when(() -> Bukkit.createProfileExact(id, "Example")).thenReturn(profile);
            LegacyItemMetaDeserializer.restoreLegacySkullProfile(meta, legacy);
            verify(profile).setProperty(new ProfileProperty("textures", "original", "signature"));
            verify(profile).setProperty(new ProfileProperty("custom", "metadata", null));
            verify(meta).setPlayerProfile(profile);
            verifyNoMoreInteractions(profile);
        }
    }

    @Test
    void nameFallbackNeverReplacesAProfileOrFetchesAnOfflinePlayer() {
        var meta = mock(SkullMeta.class);
        var profile = mock(PlayerProfile.class);
        try (var bukkit = mockStatic(Bukkit.class)) {
            bukkit.when(() -> Bukkit.createProfileExact(null, "Example")).thenReturn(profile);
            LegacyItemMetaDeserializer.restoreLegacySkullOwner(meta, "Example");
            when(meta.getPlayerProfile()).thenReturn(profile);
            LegacyItemMetaDeserializer.restoreLegacySkullOwner(meta, "Other");
            verify(meta).setPlayerProfile(profile);
            bukkit.verify(() -> Bukkit.createProfileExact(null, "Example"));
            bukkit.verifyNoMoreInteractions();
        }
    }
}
