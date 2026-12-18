package io.github.thebusybiscuit.slimefun4.utils;

import io.github.thebusybiscuit.slimefun4.api.MinecraftVersion;
import io.github.thebusybiscuit.slimefun4.api.platform.MinecraftVersionNumber;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class TestMinecraftVersion {

    @Test
    @DisplayName("Three-arg API should match base legacy and new-version constants")
    void testThreeArgMatchesSelf() {
        Assertions.assertTrue(MinecraftVersion.MINECRAFT_1_16.isMinecraftVersion(1, 16, 0));
        Assertions.assertTrue(MinecraftVersion.MINECRAFT_1_21.isMinecraftVersion(1, 21, 3));
        Assertions.assertTrue(MinecraftVersion.MINECRAFT_26_1.isMinecraftVersion(26, 1, 0));
        Assertions.assertTrue(MinecraftVersion.MINECRAFT_26_2.isMinecraftVersion(26, 2, 0));
        Assertions.assertTrue(MinecraftVersion.MINECRAFT_26_3.isMinecraftVersion(26, 3, 0));
    }

    @Test
    @DisplayName("Three-arg API should support 26.x patch series without crossing minor versions")
    void testThreeArgMatchesNewVersioning() {
        Assertions.assertTrue(MinecraftVersion.MINECRAFT_26_1.isMinecraftVersion(26, 1, 0));
        Assertions.assertTrue(MinecraftVersion.MINECRAFT_26_1.isMinecraftVersion(26, 1, 99));
        Assertions.assertTrue(MinecraftVersion.MINECRAFT_26_2.isMinecraftVersion(26, 2, 99));
        Assertions.assertTrue(MinecraftVersion.MINECRAFT_26_3.isMinecraftVersion(26, 3, 99));

        Assertions.assertFalse(MinecraftVersion.MINECRAFT_26_1.isMinecraftVersion(26, 2, 0));
        Assertions.assertFalse(MinecraftVersion.MINECRAFT_26_2.isMinecraftVersion(26, 3, 0));
        Assertions.assertFalse(MinecraftVersion.MINECRAFT_26_3.isMinecraftVersion(26, 2, 99));
    }

    @Test
    @DisplayName("Experimental 26.4 recognition must not widen adjacent version families")
    void testExperimentalTwentySixFour() {
        Assertions.assertTrue(MinecraftVersion.MINECRAFT_26_4.isMinecraftVersion(26, 4, 0));
        Assertions.assertTrue(MinecraftVersion.MINECRAFT_26_4.isMinecraftVersion(26, 4, 1));
        Assertions.assertEquals(
                new MinecraftVersionNumber(26, 4, 1),
                MinecraftVersionNumber.parse("26.4.1").orElseThrow());
        Assertions.assertTrue(MinecraftVersion.MINECRAFT_26_4.isMinecraftVersion(26, 4, 99));
        Assertions.assertFalse(MinecraftVersion.MINECRAFT_26_3.isMinecraftVersion(26, 4, 0));
        Assertions.assertFalse(MinecraftVersion.MINECRAFT_26_4.isMinecraftVersion(26, 3, 99));
        Assertions.assertFalse(MinecraftVersion.MINECRAFT_26_4.isMinecraftVersion(26, 5, 0));
        Assertions.assertFalse(MinecraftVersion.MINECRAFT_26_3.isMinecraftVersion(26, 4));
        Assertions.assertTrue(MinecraftVersion.MINECRAFT_26_4.isAtLeast(MinecraftVersion.MINECRAFT_26_3));
        Assertions.assertFalse(MinecraftVersion.MINECRAFT_26_3.isAtLeast(MinecraftVersion.MINECRAFT_26_4));
        Assertions.assertEquals(
                new MinecraftVersionNumber(26, 4, 0),
                MinecraftVersionNumber.parse("26.4-rc-1").orElseThrow());
    }

    @Test
    @DisplayName("Three-arg API should split 1.20.x and 1.20.5+ by patch")
    void testThreeArgPatchRangeForOneTwenty() {
        Assertions.assertTrue(MinecraftVersion.MINECRAFT_1_20.isMinecraftVersion(1, 20, 0));
        Assertions.assertTrue(MinecraftVersion.MINECRAFT_1_20.isMinecraftVersion(1, 20, 4));
        Assertions.assertFalse(MinecraftVersion.MINECRAFT_1_20.isMinecraftVersion(1, 20, 5));

        Assertions.assertFalse(MinecraftVersion.MINECRAFT_1_20_5.isMinecraftVersion(1, 20, 4));
        Assertions.assertTrue(MinecraftVersion.MINECRAFT_1_20_5.isMinecraftVersion(1, 20, 5));
        Assertions.assertTrue(MinecraftVersion.MINECRAFT_1_20_5.isMinecraftVersion(1, 20, 99));
    }

    @Test
    @DisplayName("Three-arg API should reject mismatched major/minor")
    void testThreeArgRejectsWrongMajorOrMinor() {
        Assertions.assertFalse(MinecraftVersion.MINECRAFT_26_1.isMinecraftVersion(1, 26, 1));
        Assertions.assertFalse(MinecraftVersion.MINECRAFT_26_1.isMinecraftVersion(26, 2, 1));
        Assertions.assertFalse(MinecraftVersion.MINECRAFT_26_3.isMinecraftVersion(26, 2, 1));
        Assertions.assertFalse(MinecraftVersion.MINECRAFT_1_21.isMinecraftVersion(26, 1, 1));
    }

    @Test
    @DisplayName("Three-arg API should return false for virtual versions")
    void testThreeArgVirtualVersionHandling() {
        Assertions.assertFalse(MinecraftVersion.UNKNOWN.isMinecraftVersion(26, 3, 1));
        Assertions.assertFalse(MinecraftVersion.UNIT_TEST.isMinecraftVersion(1, 21, 1));
    }

    @Test
    @DisplayName("Legacy two-arg API should preserve 26.x minor boundaries")
    void testTwoArgRegression() {
        Assertions.assertTrue(MinecraftVersion.MINECRAFT_26_1.isMinecraftVersion(26, 1));
        Assertions.assertTrue(MinecraftVersion.MINECRAFT_26_2.isMinecraftVersion(26, 2));
        Assertions.assertTrue(MinecraftVersion.MINECRAFT_26_3.isMinecraftVersion(26, 3));
        Assertions.assertFalse(MinecraftVersion.MINECRAFT_26_1.isMinecraftVersion(26, 2));
        Assertions.assertFalse(MinecraftVersion.MINECRAFT_26_2.isMinecraftVersion(26, 3));
        Assertions.assertFalse(MinecraftVersion.MINECRAFT_26_1.isMinecraftVersion(1, 26));
    }

    @Test
    @DisplayName("Enum order should preserve the supported version progression")
    void testAtLeastOrderingForNewVersion() {
        Assertions.assertTrue(MinecraftVersion.MINECRAFT_26_1.isAtLeast(MinecraftVersion.MINECRAFT_1_21));
        Assertions.assertTrue(MinecraftVersion.MINECRAFT_26_2.isAtLeast(MinecraftVersion.MINECRAFT_26_1));
        Assertions.assertTrue(MinecraftVersion.MINECRAFT_26_3.isAtLeast(MinecraftVersion.MINECRAFT_26_2));
        Assertions.assertFalse(MinecraftVersion.MINECRAFT_26_2.isAtLeast(MinecraftVersion.MINECRAFT_26_3));
        Assertions.assertFalse(MinecraftVersion.MINECRAFT_1_21.isAtLeast(MinecraftVersion.MINECRAFT_26_1));
    }

    @Test
    @DisplayName("isBefore should remain symmetric across the 26.2 to 26.3 boundary")
    void testIsBeforeForNewVersion() {
        Assertions.assertTrue(MinecraftVersion.MINECRAFT_1_21.isBefore(MinecraftVersion.MINECRAFT_26_1));
        Assertions.assertTrue(MinecraftVersion.MINECRAFT_26_2.isBefore(MinecraftVersion.MINECRAFT_26_3));
        Assertions.assertFalse(MinecraftVersion.MINECRAFT_26_3.isBefore(MinecraftVersion.MINECRAFT_26_2));
        Assertions.assertFalse(MinecraftVersion.MINECRAFT_26_1.isBefore(MinecraftVersion.MINECRAFT_1_21));
    }
}
