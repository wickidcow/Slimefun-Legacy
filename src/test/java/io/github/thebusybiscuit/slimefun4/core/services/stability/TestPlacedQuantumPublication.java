package io.github.thebusybiscuit.slimefun4.core.services.stability;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.xzavier0722.mc.plugin.slimefun4.storage.controller.BlockDataController;
import com.xzavier0722.mc.plugin.slimefun4.storage.controller.SlimefunBlockData;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import me.mrCookieSlime.Slimefun.api.inventory.BlockMenu;
import org.bukkit.Material;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockbukkit.mockbukkit.MockBukkit;

class TestPlacedQuantumPublication {
    @BeforeEach
    void setup() {
        MockBukkit.mock();
    }

    @AfterEach
    void close() {
        MockBukkit.unmock();
    }

    private static NumericPhysicalJournal batch(ResourcePackDoctorBackup backup) throws IOException {
        var batch = new NumericPhysicalJournal(backup);
        String key = "PLACED_QUANTUM:world;1:64:1:NTW_QUANTUM_STORAGE_14:0:9000000009:false:";
        batch.stage(0, key + "template", new ItemStack(Material.DIAMOND));
        batch.stage(1, key + "display", new ItemStack(Material.DIAMOND));
        batch.stage(2, key + "output", new ItemStack(Material.DIAMOND, 64));
        return batch;
    }

    @ParameterizedTest
    @ValueSource(strings = {"shutdown", "stop-in-policy", "transfer", "retirement", "denied", "unchanged"})
    void forcedReceiptCannotOutliveTheRunOrMenu(String change, @TempDir Path directory) throws Exception {
        var owner = Thread.currentThread();
        var backup = ResourcePackDoctorBackup.create(directory, "server-update");
        var batch = batch(backup);
        var controller = mock(BlockDataController.class);
        var data = mock(SlimefunBlockData.class);
        var menu = mock(BlockMenu.class);
        var inventory = mock(Inventory.class);
        when(data.getBlockMenu()).thenReturn(menu);
        when(menu.toInventory()).thenReturn(inventory);
        when(inventory.getHolder(false)).thenReturn(menu);
        when(controller.isCurrentDoctorInventoryOwner(data)).thenReturn(true);
        var active = new AtomicBoolean(true);
        var current = PortableQuantumUpdate.placedMenuGuard(controller, data, batch, active::get);
        var checks = new AtomicInteger();
        var edits = new AtomicInteger();
        var publication = new PlacedQuantumJournal.Publication(
                batch,
                current,
                () -> {
                    assertSame(owner, Thread.currentThread());
                    checks.incrementAndGet();
                    switch (change) {
                        case "stop-in-policy" -> active.set(false);
                        case "transfer" -> when(menu.captureChangeSequence()).thenReturn(2L);
                        case "retirement" ->
                            when(controller.isCurrentDoctorInventoryOwner(data)).thenReturn(false);
                        default -> {}
                    }
                    return !change.equals("denied");
                },
                () -> {
                    assertSame(owner, Thread.currentThread());
                    edits.incrementAndGet();
                    return true;
                });
        var worker = new FutureTask<>(publication::force);
        Thread.startVirtualThread(worker);
        var receipt = worker.get(5, TimeUnit.SECONDS);
        assertEquals(
                3, Files.readAllLines(backup.directory().resolve("items.tsv")).size());
        assertEquals(0, checks.get());
        assertEquals(0, edits.get());
        assertThrows(
                IllegalStateException.class,
                () -> publication.publish(batch(backup).seal().force()));
        if (change.equals("shutdown")) active.set(false);
        assertEquals(change.equals("unchanged"), publication.publish(receipt));
        active.set(true);
        assertThrows(IllegalStateException.class, () -> publication.publish(receipt));
        assertEquals(change.equals("shutdown") ? 0 : 1, checks.get());
        assertEquals(change.equals("unchanged") ? 1 : 0, edits.get());
    }
}
