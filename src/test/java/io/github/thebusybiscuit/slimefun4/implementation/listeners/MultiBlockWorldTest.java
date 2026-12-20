package io.github.thebusybiscuit.slimefun4.implementation.listeners;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.CALLS_REAL_METHODS;
import static org.mockito.Mockito.doNothing;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.github.thebusybiscuit.slimefun4.core.SlimefunRegistry;
import io.github.thebusybiscuit.slimefun4.core.services.PerWorldSettingsService;
import io.github.thebusybiscuit.slimefun4.implementation.Slimefun;
import java.util.UUID;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.event.block.Action;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.world.WorldLoadEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.junit.jupiter.api.Test;

class MultiBlockWorldTest {
    @Test
    void laterWorldLoadsSettingsBeforeFirstClick() {
        var settings = mock(PerWorldSettingsService.class);
        var world = mock(World.class);
        try (var plugin = mockStatic(Slimefun.class)) {
            plugin.when(Slimefun::getWorldSettingsService).thenReturn(settings);
            mock(MultiBlockListener.class, CALLS_REAL_METHODS).onWorldLoad(new WorldLoadEvent(world));
            verify(settings).load(world);
        }
    }

    @Test
    void disabledWorldSkipsStructureScanAndCancellation() {
        var world = mock(World.class);
        var id = UUID.randomUUID();
        when(world.getUID()).thenReturn(id);
        var settings = spy(new PerWorldSettingsService(mock(Slimefun.class)));
        doNothing().when(settings).load(world);
        assertFalse(settings.isMultiblockWorldDisabled(id));
        settings.setEnabled(world, false);
        assertTrue(settings.isMultiblockWorldDisabled(id));
        assertFalse(settings.isMultiblockWorldDisabled(UUID.randomUUID()));

        var block = mock(Block.class);
        when(block.getWorld()).thenReturn(world);
        var event = mock(PlayerInteractEvent.class);
        when(event.getAction()).thenReturn(Action.RIGHT_CLICK_BLOCK);
        when(event.getHand()).thenReturn(EquipmentSlot.HAND);
        when(event.getClickedBlock()).thenReturn(block);
        try (var plugin = mockStatic(Slimefun.class)) {
            plugin.when(Slimefun::getWorldSettingsService).thenReturn(settings);
            var listener = mock(MultiBlockListener.class, CALLS_REAL_METHODS);
            listener.onRightClick(event);
            verify(event).getClickedBlock();
            verify(event, never()).setCancelled(true);
            plugin.verify(Slimefun::getRegistry, never());

            settings.setEnabled(world, true);
            assertFalse(settings.isMultiblockWorldDisabled(id));
            var registry = mock(SlimefunRegistry.class);
            plugin.when(Slimefun::getRegistry).thenReturn(registry);
            listener.onRightClick(event);
            verify(registry).getMultiBlocks();
        }
    }
}
