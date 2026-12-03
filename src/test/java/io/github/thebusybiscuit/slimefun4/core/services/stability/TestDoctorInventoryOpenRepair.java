package io.github.thebusybiscuit.slimefun4.core.services.stability;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.xzavier0722.mc.plugin.slimefun4.storage.controller.InventoryReadTestPlugin;
import io.github.thebusybiscuit.slimefun4.core.services.scheduling.SlimefunScheduler;
import io.github.thebusybiscuit.slimefun4.core.services.scheduling.TaskHandle;
import io.github.thebusybiscuit.slimefun4.implementation.Slimefun;
import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.List;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.event.inventory.InventoryOpenEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryView;
import org.bukkit.inventory.PlayerInventory;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockbukkit.mockbukkit.MockBukkit;

/** Exercises the real delayed listener callback, including close/teleport and shutdown races. */
class TestDoctorInventoryOpenRepair {

    private InventoryReadTestPlugin fixture;
    private ItemDoctorService service;
    private SlimefunScheduler scheduler;
    private Player player;
    private Inventory opened;
    private PlayerInventory playerInventory;
    private InventoryView view;
    private InventoryOpenEvent event;
    private final List<Runnable> callbacks = new ArrayList<>();

    @BeforeEach
    void setup() throws Exception {
        fixture = new InventoryReadTestPlugin(MockBukkit.mock());
        Slimefun.getCfg().setValue("stability.item-doctor.enabled", true);
        Slimefun.getCfg().setValue("stability.item-doctor.repair-opened-inventories", true);
        service = new ItemDoctorService(Slimefun.instance());
        scheduler = mock(SlimefunScheduler.class);
        Field field = Slimefun.class.getDeclaredField("schedulerService");
        field.setAccessible(true);
        field.set(Slimefun.instance(), scheduler);
        player = mock(Player.class);
        opened = mock(Inventory.class);
        playerInventory = mock(PlayerInventory.class);
        view = mock(InventoryView.class);
        event = mock(InventoryOpenEvent.class);
        when(event.getPlayer()).thenReturn(player);
        when(event.getInventory()).thenReturn(opened);
        when(player.getOpenInventory()).thenReturn(view);
        when(view.getTopInventory()).thenReturn(opened);
        when(player.getInventory()).thenReturn(playerInventory);
        when(playerInventory.getSize()).thenReturn(1);
        when(opened.getSize()).thenReturn(1);
        when(player.isValid()).thenReturn(true);
        when(player.isOnline()).thenReturn(true);
        when(scheduler.isOwnedByCurrentRegion(any(Entity.class))).thenReturn(true);
        when(scheduler.isOwnedByCurrentRegion(any(Location.class))).thenReturn(true);
        when(scheduler.runFor(any(Entity.class), any(Runnable.class))).thenAnswer(invocation -> {
            callbacks.add(invocation.getArgument(1));
            return mock(TaskHandle.class);
        });
    }

    @AfterEach
    void teardown() {
        try {
            if (fixture != null) {
                try {
                    Slimefun.getProfiler().kill();
                } finally {
                    fixture.close();
                }
            }
        } finally {
            MockBukkit.unmock();
        }
    }

    @Test
    void paperStillRepairsAnUnchangedGenericViewAndPlayerInventory() {
        queue();
        verify(opened, never()).getItem(anyInt());
        callbacks.getFirst().run();
        verify(opened).getItem(0);
        verify(playerInventory).getItem(0);
        verify(player).getItemOnCursor();
    }

    @Test
    void closingOrReplacingViewBeforeCallbackDoesNotInspectOldContents() {
        queue();
        when(view.getTopInventory()).thenReturn(mock(Inventory.class));
        callbacks.getFirst().run();
        verify(opened, never()).getLocation();
        verify(opened, never()).getItem(anyInt());
        verify(playerInventory).getItem(0);
        verify(player).getItemOnCursor();
    }

    @Test
    void playerRegionAfterTeleportDoesNotOwnTheOriginalChest() {
        World world = mock(World.class);
        Location chest = new Location(world, 5, 64, 5);
        when(opened.getLocation()).thenReturn(chest);
        when(world.isChunkLoaded(0, 0)).thenReturn(true);
        when(scheduler.isFolia()).thenReturn(true);
        queue();
        clearInvocations(world);
        // The entity callback follows the player; the old view is deliberately
        // retained to exercise independent physical ownership revalidation.
        when(scheduler.isOwnedByCurrentRegion(chest)).thenReturn(false);
        callbacks.getFirst().run();
        verify(opened, never()).getHolder(anyBoolean());
        verify(opened, never()).getItem(anyInt());
        verifyNoInteractions(world);
        verify(playerInventory).getItem(0);
        verify(player).getItemOnCursor();
    }

    @ParameterizedTest
    @ValueSource(strings = {"enabled", "repair-opened-inventories"})
    void disablingRepairBeforeCallbackPreventsAllInventoryAccess(String setting) {
        queue();
        Slimefun.getCfg().setValue("stability.item-doctor." + setting, false);
        callbacks.getFirst().run();
        verifyNoInteractions(opened, playerInventory, view);
        verify(player, never()).isValid();
        verify(player, never()).getItemOnCursor();
    }

    @Test
    void shutdownBeforeCallbackPreventsAllInventoryAccess() {
        queue();
        service.shutdown();
        callbacks.getFirst().run();
        verifyNoInteractions(opened, playerInventory, view);
        verify(player, never()).isValid();
        verify(player, never()).getItemOnCursor();
    }

    @Test
    void retiredPlayerPreventsAllInventoryAccess() {
        queue();
        when(player.isValid()).thenReturn(false);
        callbacks.getFirst().run();
        verifyNoInteractions(opened, playerInventory, view);
        verify(player, never()).isOnline();
        verify(player, never()).getItemOnCursor();
    }

    @Test
    void missingPlayerOwnershipPreventsEvenLivePlayerStateReads() {
        queue();
        when(scheduler.isOwnedByCurrentRegion(player)).thenReturn(false);
        callbacks.getFirst().run();
        verifyNoInteractions(opened, playerInventory, view);
        verify(player, never()).isValid();
        verify(player, never()).isOnline();
        verify(player, never()).getItemOnCursor();
    }

    private void queue() {
        service.onInventoryOpen(event);
        assertEquals(1, callbacks.size());
        clearInvocations(opened, playerInventory, player, view);
    }
}
