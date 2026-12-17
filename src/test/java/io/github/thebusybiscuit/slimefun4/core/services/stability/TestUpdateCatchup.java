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
    @ValueSource(
            strings = {
                "current",
                "lock",
                "reset",
                "transfer",
                "retired",
                "during-policy",
                "during-edit",
                "between-slices",
                "replace"
            })
    void menuSaveRequiresUninterruptedOwnership(String change) throws Exception {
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
        var backing = new Object();
        when(menu.doctorBackingGeneration()).thenReturn(backing);
        when(database.getBlockDataController()).thenReturn(controller);
        when(controller.isCurrentDoctorInventoryOwner(data)).thenReturn(true);
        when(controller.saveCurrentBlockInventoryAsync(data, menu, inventory, backing))
                .thenReturn(CompletableFuture.completedFuture(null));
        when(data.getLocation()).thenReturn(loc);
        when(data.getBlockMenu()).thenReturn(menu);
        when(menu.toInventory()).thenReturn(inventory);
        var batch = mock(NumericPhysicalJournal.class);
        var pending = mock(NumericPhysicalJournal.Pending.class);
        var receipt = mock(NumericPhysicalJournal.Receipt.class);
        when(executor.beginPhysicalJournal()).thenReturn(batch);
        when(executor.inspectSlotSlice(any(), any(), eq(0), any(), any(), anyLong(), eq(batch)))
                .thenReturn(4);
        when(batch.seal()).thenReturn(pending);
        when(pending.force()).thenReturn(receipt);
        when(executor.publishSlots(any(), any(), any(), eq(receipt))).thenAnswer(call -> {
            ItemDoctorReport staged = call.getArgument(1);
            staged.recordVerifiedItemModelRepairs(1, 1);
            // A later slot observes a locked menu once. Unlocking cannot authorize a save.
            if (change.equals("lock")) when(menu.locked()).thenReturn(true, false);
            if (change.equals("during-edit"))
                when(menu.doctorBackingGeneration()).thenReturn(new Object());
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
            switch (change) {
                case "reset" -> when(menu.doctorBackingGeneration()).thenReturn(new Object());
                case "retired" ->
                    when(controller.isCurrentDoctorInventoryOwner(data)).thenReturn(false);
                case "transfer" -> when(menu.captureChangeSequence()).thenReturn(2L);
                case "during-policy" ->
                    owners.when(() -> NumericRefreshInventoryOwners.allowsInventory(eq(inventory), anyString(), any()))
                            .thenAnswer(call -> {
                                when(menu.doctorBackingGeneration()).thenReturn(new Object());
                                return true;
                            });
                default -> {}
            }
            owner.getValue().run();
            boolean stale =
                    switch (change) {
                        case "reset", "transfer", "retired", "during-policy" -> true;
                        default -> false;
                    };
            if (stale) assertTrue(session.status().contains("deferred 1"));
            verify(executor, times(stale ? 0 : 1)).publishSlots(any(), any(), any(), eq(receipt));
            boolean saved = !stale && !change.equals("lock") && !change.equals("during-edit");
            verify(controller, never()).saveCurrentBlockInventoryAsync(data, menu, inventory);
            verify(controller, times(saved ? 1 : 0)).saveCurrentBlockInventoryAsync(data, menu, inventory, backing);
            assertTrue(session.status().contains("storage stacks updated " + (saved ? 1 : 0)));
            if (saved) {
                if (change.equals("between-slices"))
                    when(menu.doctorBackingGeneration()).thenReturn(new Object());
                if (change.equals("replace")) {
                    var other = mock(BlockMenu.class);
                    when(other.toInventory()).thenReturn(inventory);
                    when(data.getBlockMenu()).thenReturn(other);
                }
                tick.run();
                owner.getValue().run();
                if (!change.equals("current")) assertTrue(session.status().contains("deferred 1"));
                verify(executor, times(change.equals("current") ? 1 : 0))
                        .inspectSlotSlice(any(), any(), eq(4), any(), any(), anyLong(), any());
            }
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
