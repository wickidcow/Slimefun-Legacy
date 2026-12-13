package io.github.thebusybiscuit.slimefun4.core.services.stability;

import static io.github.thebusybiscuit.slimefun4.core.services.stability.ItemModelEnableExecutor.matchesNumericMaterial;
import static org.bukkit.Material.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import io.github.thebusybiscuit.slimefun4.api.items.ItemState;
import io.github.thebusybiscuit.slimefun4.api.items.SlimefunItem;
import io.github.thebusybiscuit.slimefun4.implementation.Slimefun;
import io.github.thebusybiscuit.slimefun4.implementation.items.tools.DeepcoreTunnelTool;
import io.github.thebusybiscuit.slimefun4.implementation.items.tools.Paxel;
import java.util.List;
import java.util.Set;
import org.bukkit.Material;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockbukkit.mockbukkit.MockBukkit;

class TestNumericPaxelForms {
    private static final String ID = "ADVENTURERS_PAXEL";

    @BeforeEach
    void start() {
        MockBukkit.mock();
    }

    @AfterEach
    void stop() {
        MockBukkit.unmock();
    }

    @Test
    void acceptsOnlyTheCarriersForEachRegisteredCoreTool() throws Exception {
        var map = NumericPackRefreshPlan.load().targets();
        var plugin = mock(Slimefun.class);
        try (var core = mockStatic(Slimefun.class)) {
            core.when(Slimefun::instance).thenReturn(plugin);
            for (String id : List.of(
                    ID,
                    "ADVENTURERS_DEEPCORE_PAXEL_3X3",
                    "ADVENTURERS_DEEPCORE_PAXEL_5X5",
                    "ADVENTURERS_DEEPCORE_PAXEL_9X9")) {
                boolean basic = id.equals(ID);
                var definition = basic ? mock(Paxel.class) : mock(DeepcoreTunnelTool.class);
                when(definition.getAddon()).thenReturn(plugin);
                when(definition.getId()).thenReturn(id);
                when(definition.getState()).thenReturn(ItemState.ENABLED);
                var template = basic ? DIAMOND_PICKAXE : NETHERITE_PICKAXE;
                var allowed = basic
                        ? Set.of(
                                DIAMOND_PICKAXE,
                                DIAMOND_SHOVEL,
                                DIAMOND_AXE,
                                NETHERITE_PICKAXE,
                                NETHERITE_SHOVEL,
                                NETHERITE_AXE)
                        : Set.of(NETHERITE_PICKAXE, NETHERITE_SHOVEL, NETHERITE_AXE);
                for (Material form : Material.values()) {
                    assertEquals(
                            allowed.contains(form),
                            matchesNumericMaterial(definition, id, template, form, map.get(id)),
                            id + " " + form);
                    assertEquals(form == template, matchesNumericMaterial(definition, id, template, form, 99123));
                }
            }
        }
    }

    @Test
    void refusesForeignDisabledOrMismatchedAlternateTools() {
        var plugin = mock(Slimefun.class);
        try (var core = mockStatic(Slimefun.class)) {
            core.when(Slimefun::instance).thenReturn(plugin);
            for (var item : List.of(mock(Paxel.class), mock(SlimefunItem.class))) {
                when(item.getAddon()).thenReturn(plugin);
                when(item.getId()).thenReturn(ID);
                when(item.getState()).thenReturn(ItemState.ENABLED);
                assertEquals(
                        item instanceof Paxel,
                        matchesNumericMaterial(item, ID, DIAMOND_PICKAXE, NETHERITE_AXE, 2201302));
                assertFalse(matchesNumericMaterial(item, "PAXEL", DIAMOND_PICKAXE, NETHERITE_AXE, 2201302));
                assertFalse(matchesNumericMaterial(item, ID, IRON_PICKAXE, NETHERITE_AXE, 2201302));
                when(item.getState()).thenReturn(ItemState.DISABLED);
                assertFalse(matchesNumericMaterial(item, ID, DIAMOND_PICKAXE, NETHERITE_AXE, 2201302));
                when(item.getState()).thenReturn(ItemState.ENABLED);
                when(item.getAddon()).thenReturn(mock(Slimefun.class));
                assertFalse(matchesNumericMaterial(item, ID, DIAMOND_PICKAXE, NETHERITE_AXE, 2201302));
            }
            assertFalse(matchesNumericMaterial(null, ID, DIAMOND_PICKAXE, NETHERITE_AXE, 2201302));
        }
    }
}
