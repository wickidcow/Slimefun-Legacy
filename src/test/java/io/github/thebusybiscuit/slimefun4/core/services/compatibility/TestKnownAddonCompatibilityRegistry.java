package io.github.thebusybiscuit.slimefun4.core.services.compatibility;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import org.junit.jupiter.api.Test;

class TestKnownAddonCompatibilityRegistry {

    @Test
    void testCommonRuntimeNamesAreRecognized() {
        KnownAddonCompatibilityRegistry registry =
                KnownAddonCompatibilityRegistry.load(getClass().getClassLoader());

        assertTrue(registry.find("Networks").isPresent());
        assertTrue(registry.find("InfinityExpansion2").isPresent());
        assertTrue(registry.find("MagicExpansion").isPresent());
        assertTrue(registry.find("FoxyMachines").isPresent());
        assertTrue(registry.find("NetworksExpansion").isPresent());
        assertTrue(registry.find("BetterChests").isPresent());
        assertTrue(registry.find("JustEnoughGuide").isPresent());
        assertTrue(registry.find("DankTech2").isPresent());
        assertTrue(registry.find("Cultivation").isPresent());
        assertTrue(registry.find("ElectricSpawners").isPresent());
        assertTrue(registry.find("ExtraTools").isPresent());
        assertTrue(registry.find("GeneticChickengineering-Reborn").isPresent());
        assertTrue(registry.find("HotbarPets").isPresent());
        assertTrue(registry.find("MagicBall 8").isPresent());
        assertTrue(registry.find("MobCapturer").isPresent());
        assertTrue(registry.find("SFMobDrops").isPresent());
        assertTrue(registry.find("SlimefunAdvancements").isPresent());
        assertTrue(registry.find("SlimeGlue").isPresent());
        assertTrue(registry.find("SimpleMaterialGenerators").isPresent());
        assertTrue(registry.find("SoulJars").isPresent());
        assertTrue(registry.find("BetterFarming").isPresent());
        assertTrue(registry.find("FNAmplifications").isPresent());
        assertTrue(registry.find("Galactifun").isPresent());
        assertTrue(registry.find("RykenSlimefunCustomizer").isPresent());
        assertTrue(registry.find("SlimefunLuckyBlocks").isPresent());
        assertFalse(registry.find("CompletelyUnknownAddon").isPresent());
    }

    @Test
    void testLegacyMaintainedForksAreMarkedMaintained() {
        KnownAddonCompatibilityRegistry registry =
                KnownAddonCompatibilityRegistry.load(getClass().getClassLoader());

        List<String> maintainedRuntimeNames = List.of(
                "FastMachines",
                "Networks",
                "SlimeTinker",
                "BetterChests",
                "JustEnoughGuide",
                "InfinityExpansion2",
                "DynaTech",
                "Supreme",
                "MagicExpansion",
                "FluffyMachines",
                "FoxyMachines",
                "FlowerPower",
                "IDreamOfEasy",
                "Gastronomicon",
                "ExoticGarden",
                "Cultivation",
                "DankTech2",
                "LiteXpansion",
                "SlimefunAdvancements",
                "ElectricSpawners",
                "SFMobDrops",
                "AlchimiaVitae",
                "LuckyBlocks",
                "SlimefunLuckyBlocks",
                "SlimefunWarfare",
                "MilitaryArsenal",
                "SlimeGlue",
                "WorldEditSlimefun",
                "MobCapturer",
                "SlimyTreeTaps",
                "WorldTaste",
                "RykenSlimeCustomizer",
                "RykenSlimefunCustomizer",
                "SlimeEasy",
                "ExtraHeads",
                "GeneticChickengineering",
                "BetterFarming",
                "ExtraTools",
                "FNAmplifications",
                "Galactifun",
                "HotbarPets",
                "Magic8Ball",
                "SimpleMaterialGenerators",
                "SoulJars");

        for (String pluginName : maintainedRuntimeNames) {
            KnownAddonCompatibilityRegistry.KnownAddonSupport support = registry.find(pluginName)
                    .orElseThrow(() -> new AssertionError("Missing maintained addon: " + pluginName));
            assertTrue(support.isLegacyMaintained(), () -> pluginName + " should be marked Legacy-maintained");
        }
    }

    @Test
    void testMaintainedRecognitionDoesNotClaimCiCoverage() {
        KnownAddonCompatibilityRegistry registry =
                KnownAddonCompatibilityRegistry.load(getClass().getClassLoader());
        KnownAddonCompatibilityRegistry.KnownAddonSupport dankTech =
                registry.find("DankTech2").orElseThrow();

        assertTrue(dankTech.isRecognizedOnly());
        assertFalse(dankTech.isCiMonitored());
        assertTrue(dankTech.isLegacyMaintained());
        assertEquals("legacy-danktech2", dankTech.slug());
    }

    @Test
    void testGeneticChickengineeringForkIsMaintainedCompatibleFallback() {
        KnownAddonCompatibilityRegistry registry =
                KnownAddonCompatibilityRegistry.load(getClass().getClassLoader());
        KnownAddonCompatibilityRegistry.KnownAddonSupport genetic =
                registry.find("GeneticChickengineering").orElseThrow();

        assertTrue(genetic.isRecognizedOnly());
        assertFalse(genetic.isCiMonitored());
        assertTrue(genetic.isLegacyMaintained());
        assertEquals("legacy-genetic-chickengineering", genetic.slug());
    }

    @Test
    void testLegacyRequiredAliasWinsOverAdvisoryAlias() {
        KnownAddonCompatibilityRegistry registry =
                KnownAddonCompatibilityRegistry.load(getClass().getClassLoader());
        KnownAddonCompatibilityRegistry.KnownAddonSupport fastMachines =
                registry.find("FastMachines").orElseThrow();

        assertTrue(fastMachines.isRequired());
        assertTrue(fastMachines.isLegacyMaintained());
        assertEquals("legacy-fastmachines", fastMachines.slug());
    }

    @Test
    void testUnknownAndUnmaintainedFamiliesStayUnmaintained() {
        KnownAddonCompatibilityRegistry registry =
                KnownAddonCompatibilityRegistry.load(getClass().getClassLoader());

        assertFalse(registry.find("Bump").orElseThrow().isLegacyMaintained());
        assertTrue(registry.find("CompletelyUnknownAddon").isEmpty());
    }
}
