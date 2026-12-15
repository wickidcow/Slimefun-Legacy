package io.github.thebusybiscuit.slimefun4.implementation.operations;

import static com.xzavier0722.mc.plugin.slimefun4.storage.common.FuelCheckpointBatch.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.*;

import com.xzavier0722.mc.plugin.slimefun4.storage.controller.ASlimefunDataContainer;
import com.xzavier0722.mc.plugin.slimefun4.storage.controller.SlimefunBlockData;
import com.xzavier0722.mc.plugin.slimefun4.storage.util.ItemStackDataCodec;
import com.xzavier0722.mc.plugin.slimefun4.storage.util.StorageCacheUtils;
import io.github.thebusybiscuit.slimefun4.api.items.ItemGroup;
import io.github.thebusybiscuit.slimefun4.api.items.SlimefunItemStack;
import io.github.thebusybiscuit.slimefun4.api.recipes.RecipeType;
import io.github.thebusybiscuit.slimefun4.core.attributes.MachineProcessHolder;
import io.github.thebusybiscuit.slimefun4.core.machines.MachineProcessor;
import io.github.thebusybiscuit.slimefun4.implementation.items.electric.generators.CoalGenerator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import me.mrCookieSlime.Slimefun.api.inventory.BlockMenu;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.inventory.ItemStack;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockbukkit.mockbukkit.MockBukkit;

class FuelCheckpointHandoffTest {
    private final AtomicBoolean held = new AtomicBoolean(true);
    private final AtomicBoolean current = new AtomicBoolean(true);
    private final Map<String, String> liveMetadata = new HashMap<>();
    private final ItemStack[] liveInventory = new ItemStack[54];
    private Location location;
    private SlimefunBlockData owner;
    private BlockMenu menu;
    private FuelCheckpointPlanner.Machine machine;
    private MachineProcessor<FuelOperation> processor;
    private FuelOperation recipe;
    private State saved;

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() {
        var server = MockBukkit.mock();
        var world = server.addSimpleWorld("checkpoint-handoff");
        location = new Location(world, 10, 64, -20);
        machine = new FuelCheckpointPlanner.Machine(
                world.getName(), world.getUID(), 10, 64, -20, "GENERATOR",
                UUID.randomUUID(), true, 640, List.of(19, 20), List.of(24, 25));
        owner = mock(SlimefunBlockData.class);
        menu = mock(BlockMenu.class);
        when(owner.getLocation()).thenReturn(location);
        when(owner.getKey()).thenReturn(machine.location());
        when(owner.getSfId()).thenReturn(machine.slimefunId());
        when(owner.getBlockMenu()).thenReturn(menu);
        when(owner.isDataLoaded()).thenReturn(true);
        when(owner.getData(anyString())).thenAnswer(call -> liveMetadata.get(call.getArgument(0)));
        when(owner.getMenuContents()).thenReturn(liveInventory);
        processor = new MachineProcessor<>((MachineProcessHolder<FuelOperation>) mock(MachineProcessHolder.class));
        recipe = new FuelOperation(new ItemStack(Material.DRAGON_BREATH), new ItemStack(Material.GLASS_BOTTLE), 40);
        var observed = new FuelOperation(recipe.getIngredient(), recipe.getResult(), recipe.getTotalTicks());
        observed.addProgress(13);
        UUID operation = UUID.randomUUID();
        liveMetadata.put(GENERATION, machine.generationId().toString());
        liveMetadata.put(REVISION, UUID.randomUUID().toString());
        liveMetadata.put(OPERATION, operation.toString());
        liveMetadata.put(CHARGE, "73");
        liveMetadata.put(CHECKPOINT, FuelOperationCheckpoint.captureRated(machine.owner(operation), 73L, observed, machine.energyPerTick()));
        liveInventory[20] = new ItemStack(Material.AMETHYST_SHARD, 3);
        saved = snapshot();
    }

    @AfterEach
    void tearDown() {
        MockBukkit.unmock();
    }

    @Test
    void exactActiveCheckpointInstallsNativeOperationOnceWithoutConsumingInventory() {
        var ticket = ticket();
        assertEquals(FuelCheckpointHandoff.Result.RESTORED, ticket.apply());
        var installed = processor.getOperation(location);
        assertNotNull(installed);
        assertEquals(13, installed.getProgress());
        assertEquals(27, installed.getRemainingTicks());
        assertEquals(recipe.getResult(), installed.getResult());
        assertNull(liveInventory[19]);
        assertEquals(new ItemStack(Material.AMETHYST_SHARD, 3), liveInventory[20]);
        assertEquals("73", liveMetadata.get(CHARGE));
        assertEquals(FuelCheckpointHandoff.Result.ALREADY_ATTEMPTED, ticket.apply());
        assertSame(installed, processor.getOperation(location));
        // A still-retained callback cannot recreate an ended operation.
        assertTrue(processor.endOperation(location));
        assertEquals(FuelCheckpointHandoff.Result.ALREADY_ATTEMPTED, ticket.apply());
        assertNull(processor.getOperation(location));
        verify(owner, never()).setData(anyString(), anyString());
    }

    @Test
    void finishedCheckpointRestoresOnlyPendingOperationNotAByproductOrNewBurn() {
        UUID operation = UUID.fromString(liveMetadata.get(OPERATION));
        var finished = new FuelOperation(recipe.getIngredient(), recipe.getResult(), 40);
        finished.addProgress(40);
        liveMetadata.put(CHECKPOINT, FuelOperationCheckpoint.captureRated(machine.owner(operation), 73L, finished, machine.energyPerTick()));
        liveInventory[24] = new ItemStack(Material.COBBLESTONE, 64);
        saved = snapshot();
        assertEquals(FuelCheckpointHandoff.Result.RESTORED, ticket().apply());
        assertTrue(processor.getOperation(location).isFinished());
        assertEquals(0, processor.getOperation(location).getRemainingTicks());
        assertEquals(new ItemStack(Material.COBBLESTONE, 64), liveInventory[24]);
        assertNull(liveInventory[25]);
    }

    @Test
    void missingFenceOrRetiredOwnerOrDifferentMenuRejectsBeforeProcessorMutation() {
        var stale = ticket();
        current.set(false);
        assertEquals(FuelCheckpointHandoff.Result.REJECTED, stale.apply());
        current.set(true);
        assertEquals(FuelCheckpointHandoff.Result.ALREADY_ATTEMPTED, stale.apply());
        held.set(false);
        assertEquals(FuelCheckpointHandoff.Result.REJECTED, ticket().apply());
        held.set(true);
        when(owner.isPendingRemove()).thenReturn(true);
        assertEquals(FuelCheckpointHandoff.Result.REJECTED, ticket().apply());
        when(owner.isPendingRemove()).thenReturn(false);
        var oldMenu = ticket();
        when(owner.getBlockMenu()).thenReturn(mock(BlockMenu.class));
        assertEquals(FuelCheckpointHandoff.Result.REJECTED, oldMenu.apply());
        assertNull(processor.getOperation(location));
    }

    @Test
    void changedRevisionOrInventoryCannotBeAppliedFromAnOldReceipt() {
        liveMetadata.put(REVISION, UUID.randomUUID().toString());
        assertEquals(FuelCheckpointHandoff.Result.REJECTED, ticket().apply());
        liveMetadata.put(REVISION, machine.decode(saved.data().get(REVISION)));
        liveInventory[20].setAmount(2);
        assertEquals(FuelCheckpointHandoff.Result.REJECTED, ticket().apply());
        liveInventory[20].setAmount(3);
        liveMetadata.put(CHARGE, "74");
        assertEquals(FuelCheckpointHandoff.Result.REJECTED, ticket().apply());
        liveMetadata.put(CHARGE, "73");
        var inventory = saved.inventory();
        inventory.put(24, new byte[0]);
        saved = new State(saved.data(), inventory);
        var corrupt = ticket();
        assertThrows(IllegalArgumentException.class, corrupt::apply);
        assertEquals(FuelCheckpointHandoff.Result.ALREADY_ATTEMPTED, corrupt.apply());
        assertArrayEquals(new byte[0], saved.inventory().get(24));
        assertNull(liveInventory[24]);
        assertNull(processor.getOperation(location));
    }

    @Test
    void neverOverwritesAnExistingNativeOperationOrStartsAnIdleCheckpoint() {
        var existing = new FuelOperation(new ItemStack(Material.COAL), null, 8);
        assertTrue(processor.startOperation(location, existing));
        assertEquals(FuelCheckpointHandoff.Result.OCCUPIED, ticket().apply());
        assertSame(existing, processor.getOperation(location));
        assertTrue(processor.endOperation(location));
        liveMetadata.remove(CHECKPOINT);
        liveMetadata.remove(OPERATION);
        saved = snapshot();
        assertEquals(FuelCheckpointHandoff.Result.IDLE, ticket().apply());
        assertNull(processor.getOperation(location));
    }

    @Test
    void rejectsWrongLocationAndRechecksFenceBeforeAdmission() {
        var old = ticket();
        location.setX(11);
        assertEquals(FuelCheckpointHandoff.Result.REJECTED, old.apply());
        location.setX(10);
        var checks = new java.util.concurrent.atomic.AtomicInteger();
        var closing = new FuelCheckpointHandoff(machine, saved, recipe, owner, processor,
                () -> checks.incrementAndGet() == 1, current::get);
        assertEquals(FuelCheckpointHandoff.Result.REJECTED, closing.apply());
        assertNull(processor.getOperation(location));
    }

    @Test
    void mismatchedRateOrUnratedReceiptCannotInstallAnOperation() {
        UUID operation = UUID.fromString(liveMetadata.get(OPERATION));
        var observed = new FuelOperation(recipe.getIngredient(), recipe.getResult(), recipe.getTotalTicks());
        observed.addProgress(13);
        liveMetadata.put(CHECKPOINT, FuelOperationCheckpoint.captureRated(
                machine.owner(operation), 73L, observed, machine.energyPerTick() + 1));
        saved = snapshot();
        var mismatch = ticket();
        assertThrows(IllegalArgumentException.class, mismatch::apply);
        assertEquals(FuelCheckpointHandoff.Result.ALREADY_ATTEMPTED, mismatch.apply());
        assertNull(processor.getOperation(location));
        liveMetadata.put(CHECKPOINT, FuelOperationCheckpoint.capture(machine.owner(operation), 73L, observed));
        saved = snapshot();
        assertThrows(IllegalArgumentException.class, ticket()::apply);
        assertNull(processor.getOperation(location));
        assertEquals(new ItemStack(Material.AMETHYST_SHARD, 3), liveInventory[20]);
        assertEquals("73", liveMetadata.get(CHARGE));
    }

    @Test
    void rejectsFenceLostDuringFinalMenuReadback() {
        var reads = new java.util.concurrent.atomic.AtomicInteger();
        when(owner.getMenuContents()).thenAnswer(call -> {
            if (reads.incrementAndGet() == 2) {
                held.set(false);
            }
            return liveInventory;
        });
        var handoff = ticket();
        assertEquals(FuelCheckpointHandoff.Result.REJECTED, handoff.apply());
        assertEquals(2, reads.get());
        assertNull(processor.getOperation(location));
        assertEquals(FuelCheckpointHandoff.Result.ALREADY_ATTEMPTED, handoff.apply());
        assertEquals(new ItemStack(Material.AMETHYST_SHARD, 3), liveInventory[20]);
        assertEquals("73", liveMetadata.get(CHARGE));
        verify(owner, never()).setData(anyString(), anyString());
    }

    @Test
    void durablyCheckpointedPartialAndFinishedOperationsSuspendWithoutInventoryOrChargeMutation() {
        for (int elapsed : new int[] {13, 40}) {
            UUID operation = UUID.fromString(liveMetadata.get(OPERATION));
            var observed = new FuelOperation(recipe.getIngredient(), recipe.getResult(), recipe.getTotalTicks());
            observed.addProgress(elapsed);
            liveMetadata.put(CHECKPOINT, FuelOperationCheckpoint.captureRated(
                    machine.owner(operation), 73L, observed, machine.energyPerTick()));
            if (elapsed == 40) {
                liveInventory[24] = new ItemStack(Material.COBBLESTONE, 64);
            }
            saved = snapshot();
            assertTrue(processor.startOperation(location, observed));
            var suspension = ticket();
            assertEquals(FuelCheckpointHandoff.Result.SUSPENDED, suspension.suspend(observed));
            assertNull(processor.getOperation(location));
            assertEquals(elapsed, observed.getProgress());
            assertEquals("73", liveMetadata.get(CHARGE));
            assertEquals(new ItemStack(Material.AMETHYST_SHARD, 3), liveInventory[20]);
            assertNull(liveInventory[19]);
            assertNull(liveInventory[25]);
            if (elapsed == 40) {
                assertEquals(new ItemStack(Material.COBBLESTONE, 64), liveInventory[24]);
            }
            assertEquals(FuelCheckpointHandoff.Result.ALREADY_ATTEMPTED, suspension.apply());
            assertEquals(FuelCheckpointHandoff.Result.RESTORED, ticket().apply());
            var restored = processor.getOperation(location);
            assertEquals(elapsed, restored.getProgress());
            assertEquals(40 - elapsed, restored.getRemainingTicks());
            assertEquals(recipe.getResult(), restored.getResult());
            // Use a fresh qualified suspension for the newly installed instance.
            assertEquals(FuelCheckpointHandoff.Result.ALREADY_ATTEMPTED, suspension.suspend(restored));
            assertSame(restored, processor.getOperation(location));
            assertEquals(FuelCheckpointHandoff.Result.SUSPENDED, ticket().suspend(restored));
        }
        verify(owner, never()).setData(anyString(), anyString());
    }

    @Test
    void staleSuspensionCannotDetachAnEquivalentReplacementOperation() {
        var first = FuelCheckpointPlanner.restore(machine, saved, recipe);
        assertTrue(processor.startOperation(location, first));
        var stale = ticket();
        assertEquals(FuelCheckpointHandoff.Result.SUSPENDED, ticket().suspend(first));
        var replacement = FuelCheckpointPlanner.restore(machine, saved, recipe);
        assertNotSame(first, replacement);
        assertTrue(processor.startOperation(location, replacement));
        assertEquals(FuelCheckpointHandoff.Result.REJECTED, stale.suspend(first));
        assertEquals(FuelCheckpointHandoff.Result.ALREADY_ATTEMPTED, stale.suspend(replacement));
        assertSame(replacement, processor.getOperation(location));
    }

    @Test
    void suspensionRejectsProgressOrChargeThatDoesNotMatchDurableReadback() {
        var live = FuelCheckpointPlanner.restore(machine, saved, recipe);
        assertTrue(processor.startOperation(location, live));
        live.addProgress(1);
        assertEquals(FuelCheckpointHandoff.Result.REJECTED, ticket().suspend(live));
        assertSame(live, processor.getOperation(location));
        // A readback must reflect the new independently paid progress before it
        // may authorize suspension. Keep both metadata and actual menu intact.
        UUID operation = UUID.fromString(liveMetadata.get(OPERATION));
        liveMetadata.put(CHECKPOINT, FuelOperationCheckpoint.captureRated(
                machine.owner(operation), 73L, live, machine.energyPerTick()));
        liveMetadata.put(REVISION, UUID.randomUUID().toString());
        saved = snapshot();
        liveMetadata.put(CHARGE, "74");
        assertEquals(FuelCheckpointHandoff.Result.REJECTED, ticket().suspend(live));
        assertSame(live, processor.getOperation(location));
        liveMetadata.put(CHARGE, "73");
        assertEquals(FuelCheckpointHandoff.Result.SUSPENDED, ticket().suspend(live));
    }

    @Test
    void suspensionRejectsAuthorityLostAtFinalReadback() {
        var live = FuelCheckpointPlanner.restore(machine, saved, recipe);
        assertTrue(processor.startOperation(location, live));
        var reads = new java.util.concurrent.atomic.AtomicInteger();
        when(owner.getMenuContents()).thenAnswer(call -> {
            if (reads.incrementAndGet() == 2) {
                held.set(false);
            }
            return liveInventory;
        });
        var suspension = ticket();
        assertEquals(FuelCheckpointHandoff.Result.REJECTED, suspension.suspend(live));
        assertEquals(2, reads.get());
        assertSame(live, processor.getOperation(location));
        assertEquals(FuelCheckpointHandoff.Result.ALREADY_ATTEMPTED, suspension.suspend(live));
    }

    @Test
    void guardedNativeTickChecksAdmissionBeforeAnyMenuAccess() {
        assertTrue(FuelCheckpointHandoff.hasNativeFixedRatePath(NativeAdmission.class));
        var generator = mock(NativeAdmission.class, CALLS_REAL_METHODS);
        try (var storage = mockStatic(StorageCacheUtils.class)) {
            assertEquals(0, generator.getGeneratedOutput(location, (ASlimefunDataContainer) owner));
            storage.verifyNoInteractions();
            generator.allow = true;
            assertEquals(0, generator.getGeneratedOutput(location, (ASlimefunDataContainer) owner));
            storage.verify(() -> StorageCacheUtils.getMenu(location));
            var menu = mock(BlockMenu.class);
            storage.when(() -> StorageCacheUtils.getMenu(location)).thenReturn(menu);
            when(owner.allowsFuelDispatch()).thenReturn(false);
            assertEquals(0, generator.getGeneratedOutput(location, (ASlimefunDataContainer) owner));
            verify(owner).allowsFuelDispatch();
            verifyNoInteractions(menu);
        }
    }

    @Test
    void fixedRateHandoffRefusesOverriddenGenerationEvenWithMatchingDeclaredRate() {
        assertTrue(FuelCheckpointHandoff.hasNativeFixedRatePath(CoalGenerator.class));
        assertTrue(FuelCheckpointHandoff.hasNativeFixedRatePath(InheritedNativeDispatch.class));
        assertFalse(FuelCheckpointHandoff.hasNativeFixedRatePath(GuardedDispatch.class));
        assertFalse(FuelCheckpointHandoff.hasNativeFixedRatePath(InheritedBonusDispatch.class));
        assertFalse(FuelCheckpointHandoff.hasNativeFixedRatePath(OverriddenRate.class));
        assertFalse(FuelCheckpointHandoff.hasNativeFixedRatePath(OverriddenLongOutput.class));
        assertFalse(FuelCheckpointHandoff.hasNativeFixedRatePath(OverriddenLegacyLongOutput.class));
        assertFalse(FuelCheckpointHandoff.hasNativeFixedRatePath(OverriddenLegacyIntOutput.class));
        assertFalse(FuelCheckpointHandoff.hasNativeFixedRatePath(OverriddenProcessor.class));

        var bonus = mock(InheritedBonusDispatch.class);
        assertThrows(IllegalArgumentException.class, () -> FuelCheckpointHandoff.forLoadedGenerator(
                bonus, owner, machine, saved, recipe, held::get));
        assertNull(processor.getOperation(location));
        verify(owner, never()).setData(anyString(), anyString());
    }

    private abstract static class InheritedNativeDispatch extends CoalGenerator {
        InheritedNativeDispatch(ItemGroup group, SlimefunItemStack item, RecipeType type, ItemStack[] recipe) {
            super(group, item, type, recipe);
        }
    }

    private abstract static class NativeAdmission extends InheritedNativeDispatch {
        private boolean allow;

        NativeAdmission(ItemGroup group, SlimefunItemStack item, RecipeType type, ItemStack[] recipe) {
            super(group, item, type, recipe);
        }

        @Override
        protected boolean permitsNativeFuelTick(Location location, ASlimefunDataContainer data) {
            return allow;
        }
    }

    private abstract static class GuardedDispatch extends InheritedNativeDispatch {
        GuardedDispatch(ItemGroup group, SlimefunItemStack item, RecipeType type, ItemStack[] recipe) {
            super(group, item, type, recipe);
        }

        @Override
        public final int getGeneratedOutput(Location location, ASlimefunDataContainer data) {
            return generateFromLiveBlock(location, data);
        }

        protected int generateFromLiveBlock(Location location, ASlimefunDataContainer data) {
            return super.getGeneratedOutput(location, data);
        }
    }

    private abstract static class InheritedBonusDispatch extends GuardedDispatch {
        InheritedBonusDispatch(ItemGroup group, SlimefunItemStack item, RecipeType type, ItemStack[] recipe) {
            super(group, item, type, recipe);
        }

        @Override
        protected int generateFromLiveBlock(Location location, ASlimefunDataContainer data) {
            return super.generateFromLiveBlock(location, data) + 256;
        }
    }

    private abstract static class OverriddenRate extends InheritedNativeDispatch {
        OverriddenRate(ItemGroup group, SlimefunItemStack item, RecipeType type, ItemStack[] recipe) {
            super(group, item, type, recipe);
        }

        @Override
        public int getEnergyProduction() {
            return super.getEnergyProduction();
        }
    }

    private abstract static class OverriddenLongOutput extends InheritedNativeDispatch {
        OverriddenLongOutput(ItemGroup group, SlimefunItemStack item, RecipeType type, ItemStack[] recipe) {
            super(group, item, type, recipe);
        }

        @Override
        public long getGeneratedOutputLong(Location location, ASlimefunDataContainer data) {
            return (long) getGeneratedOutput(location, data) + 256L;
        }
    }

    private abstract static class OverriddenLegacyLongOutput extends InheritedNativeDispatch {
        OverriddenLegacyLongOutput(ItemGroup group, SlimefunItemStack item, RecipeType type, ItemStack[] recipe) {
            super(group, item, type, recipe);
        }

        @Override
        @SuppressWarnings("deprecation")
        public long getGeneratedOutputLong(Location location, SlimefunBlockData data) {
            return (long) getGeneratedOutput(location, (ASlimefunDataContainer) data) + 256L;
        }
    }

    private abstract static class OverriddenLegacyIntOutput extends InheritedNativeDispatch {
        OverriddenLegacyIntOutput(ItemGroup group, SlimefunItemStack item, RecipeType type, ItemStack[] recipe) {
            super(group, item, type, recipe);
        }

        @Override
        @SuppressWarnings("deprecation")
        public int getGeneratedOutput(Location location, SlimefunBlockData data) {
            return getGeneratedOutput(location, (ASlimefunDataContainer) data) + 256;
        }
    }

    private abstract static class OverriddenProcessor extends InheritedNativeDispatch {
        OverriddenProcessor(ItemGroup group, SlimefunItemStack item, RecipeType type, ItemStack[] recipe) {
            super(group, item, type, recipe);
        }

        @Override
        public MachineProcessor<FuelOperation> getMachineProcessor() {
            return super.getMachineProcessor();
        }
    }

    private State snapshot() {
        Map<String, String> data = new HashMap<>();
        liveMetadata.forEach((key, value) -> data.put(key, machine.encode(value)));
        Map<Integer, byte[]> inventory = new HashMap<>();
        for (int i = 0; i < liveInventory.length; i++) {
            if (liveInventory[i] != null) {
                inventory.put(i, ItemStackDataCodec.serialize(liveInventory[i]));
            }
        }
        return new State(data, inventory);
    }

    private FuelCheckpointHandoff ticket() {
        return new FuelCheckpointHandoff(machine, saved, recipe, owner, processor, held::get, current::get);
    }
}
