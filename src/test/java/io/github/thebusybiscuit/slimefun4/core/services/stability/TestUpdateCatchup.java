package io.github.thebusybiscuit.slimefun4.core.services.stability;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.xzavier0722.mc.plugin.slimefun4.storage.controller.BlockDataController;
import com.xzavier0722.mc.plugin.slimefun4.storage.controller.SlimefunBlockData;
import io.github.thebusybiscuit.slimefun4.core.config.SlimefunDatabaseManager;
import io.github.thebusybiscuit.slimefun4.core.services.scheduling.SlimefunScheduler;
import io.github.thebusybiscuit.slimefun4.core.services.scheduling.TaskHandle;
import io.github.thebusybiscuit.slimefun4.implementation.Slimefun;
import java.util.concurrent.CompletableFuture;
import java.util.function.BooleanSupplier;
import me.mrCookieSlime.Slimefun.api.inventory.BlockMenu;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.entity.Player;
import org.bukkit.inventory.Inventory;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;

class TestUpdateCatchup {
    private final ResourcePackDoctorService service = mock(ResourcePackDoctorService.class);
    private final SlimefunScheduler scheduler = mock(SlimefunScheduler.class);
    private final ResourcePackModelExecutor executor = mock(ResourcePackModelExecutor.class);
    private final TaskHandle clock = mock(TaskHandle.class);
    private boolean overloaded;
    private final UpdateCatchup session = new UpdateCatchup(service, scheduler, executor, () -> overloaded);

    private Runnable start() {
        var task = ArgumentCaptor.forClass(Runnable.class);
        when(service.deferredExecutor()).thenReturn(executor);
        when(scheduler.runAtFixedRate(task.capture(), eq(1L), eq(1L))).thenReturn(clock);
        assertTrue(session.start());
        return task.getValue();
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void menuSaveRequiresUninterruptedOwnership(boolean loseOwnership) throws Exception {
        var tick = start();
        var world = mock(World.class);
        var loc = new Location(world, 48, 64, 16);
        var owner = ArgumentCaptor.forClass(Runnable.class);
        var worker = ArgumentCaptor.forClass(Runnable.class);
        when(scheduler.isOwnedByCurrentRegion(loc)).thenReturn(true);
        when(world.isChunkLoaded(3, 1)).thenReturn(true);
        when(scheduler.runAtLater(eq(loc), owner.capture(), eq(1L))).thenReturn(mock(TaskHandle.class));
        when(scheduler.runAsync(worker.capture())).thenReturn(mock(TaskHandle.class));

        var database = mock(SlimefunDatabaseManager.class);
        var controller = mock(BlockDataController.class);
        var data = mock(SlimefunBlockData.class);
        var menu = mock(BlockMenu.class);
        var inventory = mock(Inventory.class);
        when(database.getBlockDataController()).thenReturn(controller);
        when(controller.getBlockDataFromCache(loc)).thenReturn(data);
        when(controller.saveCurrentBlockInventoryAsync(data, menu, inventory))
                .thenReturn(CompletableFuture.completedFuture(null));
        when(data.getLocation()).thenReturn(loc);
        when(data.isDataLoaded()).thenReturn(true);
        when(data.getBlockMenu()).thenReturn(menu);
        when(menu.toInventory()).thenReturn(inventory);
        var batch = mock(NumericPhysicalJournal.class);
        var pending = mock(NumericPhysicalJournal.Pending.class);
        var receipt = mock(NumericPhysicalJournal.Receipt.class);
        when(executor.beginPhysicalJournal()).thenReturn(batch);
        when(batch.seal()).thenReturn(pending);
        when(pending.force()).thenReturn(receipt);
        when(executor.publishSlots(any(), any(), any(), eq(receipt))).thenAnswer(call -> {
            ItemDoctorReport staged = call.getArgument(1);
            staged.recordVerifiedItemModelRepairs(1, 1);
            // A later slot observes a locked menu once. Unlocking cannot authorize a save.
            when(menu.locked()).thenReturn(loseOwnership, false);
            return call.<BooleanSupplier>getArgument(2).getAsBoolean();
        });

        try (var slimefun = mockStatic(Slimefun.class);
                var owners = mockStatic(NumericRefreshInventoryOwners.class)) {
            slimefun.when(Slimefun::getDatabaseManager).thenReturn(database);
            owners.when(() -> NumericRefreshInventoryOwners.allowsInventory(eq(inventory), anyString(), any()))
                    .thenReturn(true);
            session.menu(data);
            tick.run();
            owner.getValue().run();
            worker.getValue().run();
            owner.getValue().run();
            verify(executor).publishSlots(any(), any(), any(), eq(receipt));
            verify(controller, times(loseOwnership ? 0 : 1)).saveCurrentBlockInventoryAsync(data, menu, inventory);
            assertTrue(session.status().contains("storage stacks updated " + (loseOwnership ? 0 : 1)));
        }
    }

    @Test
    void overloadIsBoundedAndRetiredTasksCannotTouchWorld() {
        var tick = start();
        var world = mock(World.class);
        var loc = new Location(world, 48, 64, 16);
        var owner = ArgumentCaptor.forClass(Runnable.class);
        when(scheduler.runAtLater(eq(loc), owner.capture(), eq(1L))).thenReturn(mock(TaskHandle.class));
        for (int i = 0; i < 130; i++) session.tile(loc);
        assertTrue(session.status().contains("queued 128 | deferred 2"));
        tick.run();
        assertTrue(session.status().contains("queued 127"));
        session.close();
        tick.run();
        owner.getValue().run();
        verify(clock).cancel();
        verify(scheduler, times(1)).runAtLater(eq(loc), any(), eq(1L));
        verify(world, never()).getBlockAt(any(Location.class));
        verifyNoInteractions(executor);
    }

    @Test
    void unloadedLocationsCannotBeResolvedIntoBlocks() {
        var tick = start();
        var world = mock(World.class);
        var loc = new Location(world, -17, 64, 15);
        var owner = ArgumentCaptor.forClass(Runnable.class);
        when(scheduler.isOwnedByCurrentRegion(loc)).thenReturn(true);
        when(scheduler.runAtLater(eq(loc), owner.capture(), eq(1L))).thenReturn(mock(TaskHandle.class));
        session.tile(loc);
        tick.run();
        owner.getValue().run();
        verify(world).isChunkLoaded(-2, 0);
        verify(world, never()).getBlockAt(any(Location.class));
        verifyNoInteractions(executor);
        assertTrue(session.status().contains("deferred 1"));
    }

    @Test
    void playerQueueIsBoundedAndCannotRunAfterReplacement() {
        var tick = start();
        var player = mock(Player.class);
        for (int i = 0; i < 67; i++) session.join(player);
        assertEquals(3, session.players.getItemModelReadinessDeferrals());
        var run = ArgumentCaptor.forClass(Runnable.class);
        when(scheduler.runForLater(eq(player), run.capture(), any(Runnable.class), eq(1L)))
                .thenReturn(mock(TaskHandle.class));
        tick.run();
        when(service.deferredExecutor()).thenReturn(null);
        run.getValue().run();
        tick.run();
        verify(scheduler, times(1)).runForLater(eq(player), any(), any(Runnable.class), eq(1L));
        verifyNoInteractions(player, executor);
    }

    @Test
    void slowTicksPauseDispatchAndResumeWithoutBursting() {
        var tick = start();
        overloaded = true;
        var player = mock(Player.class);
        session.join(player);
        session.join(player);
        tick.run();
        tick.run();
        assertTrue(session.status().contains("paused for tick load"));
        verify(scheduler, never()).runForLater(eq(player), any(), any(Runnable.class), eq(1L));
        overloaded = false;
        when(scheduler.runForLater(eq(player), any(), any(Runnable.class), eq(1L)))
                .thenReturn(clock);
        tick.run();
        verify(scheduler).runForLater(eq(player), any(), any(Runnable.class), eq(1L));
        assertTrue(session.status().contains("queued 1"));
    }
}
