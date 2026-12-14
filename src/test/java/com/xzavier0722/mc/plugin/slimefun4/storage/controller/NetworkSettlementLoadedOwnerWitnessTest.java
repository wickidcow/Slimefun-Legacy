package com.xzavier0722.mc.plugin.slimefun4.storage.controller;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.*;

import com.xzavier0722.mc.plugin.slimefun4.storage.common.FuelCheckpointBatch;
import com.xzavier0722.mc.plugin.slimefun4.storage.common.NetworkSettlementBatch;
import io.github.thebusybiscuit.slimefun4.core.services.scheduling.SlimefunScheduler;
import io.github.thebusybiscuit.slimefun4.implementation.Slimefun;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import me.mrCookieSlime.Slimefun.api.inventory.BlockMenu;
import org.bukkit.Location;
import org.bukkit.World;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;

class NetworkSettlementLoadedOwnerWitnessTest {
    private static final String SOURCE = "world;10:64:10";
    private static final String RECEIVER = "world;11:64:10";
    private static final String CHUNK = "world;0:0";
    private static final UUID SOURCE_GEN =
            UUID.fromString("fa799f6c-c010-4088-aee5-536b26450c22");
    private static final UUID RECEIVER_GEN =
            UUID.fromString("87d59dd5-4c22-49f2-ade5-8ccb64429619");

    private MockedStatic<Slimefun> slimefun;
    private SlimefunScheduler scheduler;
    private BlockDataController controller;
    private World world;
    private Location sourceLocation;
    private Location receiverLocation;
    private SlimefunBlockData sourceOwner;
    private SlimefunBlockData receiverOwner;
    private Map<String, String> sourceData;
    private Map<String, String> receiverData;
    private BlockMenu oldMenu;

    @BeforeEach
    void setUp() {
        slimefun = mockStatic(Slimefun.class);
        scheduler = mock(SlimefunScheduler.class);
        slimefun.when(Slimefun::getSchedulerService).thenReturn(scheduler);
        when(scheduler.isOwnedByCurrentRegion(any(Location.class))).thenReturn(true);
        controller = mock(BlockDataController.class);
        when(controller.isCurrentBlockData(any(SlimefunBlockData.class))).thenReturn(true);
        world = mock(World.class);
        when(world.getName()).thenReturn("world");
        when(world.getMinHeight()).thenReturn(-64);
        when(world.getMaxHeight()).thenReturn(320);
        when(world.isChunkLoaded(anyInt(), anyInt())).thenReturn(true);
        sourceLocation = new Location(world, 10, 64, 10);
        receiverLocation = new Location(world, 11, 64, 10);
        oldMenu = mock(BlockMenu.class);
        sourceData = new HashMap<>();
        receiverData = new HashMap<>();
        sourceOwner = owner(SOURCE, "GENERATOR", sourceLocation, sourceData, oldMenu);
        receiverOwner = owner(RECEIVER, "CONSUMER", receiverLocation, receiverData, null);
    }

    @AfterEach
    void tearDown() {
        slimefun.close();
    }

    @Test
    void exactOwnerWitnessAcceptsOnlyMatchingCachedOwners() {
        var witness = capture(plan(false));
        assertTrue(witness.isStillCurrent());
        verify(controller, atLeastOnce()).isCurrentBlockData(sourceOwner);
        verify(controller, atLeastOnce()).isCurrentBlockData(receiverOwner);
        verify(scheduler, atLeastOnce()).isOwnedByCurrentRegion(sourceLocation);
        verify(scheduler, atLeastOnce()).isOwnedByCurrentRegion(receiverLocation);
    }

    @Test
    void staleSourceOrReceiverMetadataImmediatelyRejects() {
        var witness = capture(plan(false));
        assertTrue(witness.isStillCurrent());
        sourceData.put(FuelCheckpointBatch.REVISION, UUID.randomUUID().toString());
        assertFalse(witness.isStillCurrent());
        sourceData.put(FuelCheckpointBatch.REVISION, "revision-1");
        assertTrue(witness.isStillCurrent());
        receiverData.put(NetworkSettlementBatch.ACCOUNT_GENERATION, UUID.randomUUID().toString());
        assertFalse(witness.isStillCurrent());
        receiverData.put(NetworkSettlementBatch.ACCOUNT_GENERATION, RECEIVER_GEN.toString());
        receiverData.put(FuelCheckpointBatch.CHARGE, "37");
        assertFalse(witness.isStillCurrent());
    }

    @Test
    void replacementOrRetirementOrMenuSwapRejectsWithoutWrites() {
        var witness = capture(plan(false));
        assertTrue(witness.isStillCurrent());
        when(controller.isCurrentBlockData(receiverOwner)).thenReturn(false);
        assertFalse(witness.isStillCurrent());
        when(controller.isCurrentBlockData(receiverOwner)).thenReturn(true);
        when(sourceOwner.isPendingRemove()).thenReturn(true);
        assertFalse(witness.isStillCurrent());
        when(sourceOwner.isPendingRemove()).thenReturn(false);
        when(sourceOwner.isInventoryPersistenceRetired()).thenReturn(true);
        assertFalse(witness.isStillCurrent());
        when(sourceOwner.isInventoryPersistenceRetired()).thenReturn(false);
        when(sourceOwner.getBlockMenu()).thenReturn(mock(BlockMenu.class));
        assertFalse(witness.isStillCurrent());
        verify(sourceOwner, never()).setData(anyString(), anyString());
        verify(receiverOwner, never()).setData(anyString(), anyString());
    }

    @Test
    void crossRegionOrUnloadedChunkRefusesBeforeWorldAccess() {
        var witness = capture(plan(false));
        clearInvocations(world);
        when(scheduler.isOwnedByCurrentRegion(sourceLocation)).thenReturn(false);
        assertFalse(witness.isStillCurrent());
        verify(world, never()).isChunkLoaded(anyInt(), anyInt());
        assertThrows(IllegalStateException.class, () -> capture(plan(false)));
        when(scheduler.isOwnedByCurrentRegion(sourceLocation)).thenReturn(true);
        when(scheduler.isOwnedByCurrentRegion(receiverLocation)).thenReturn(false);
        assertFalse(witness.isStillCurrent());
        when(scheduler.isOwnedByCurrentRegion(receiverLocation)).thenReturn(true);
        when(world.isChunkLoaded(anyInt(), anyInt())).thenReturn(false);
        assertFalse(witness.isStillCurrent());
    }

    @Test
    void capturePreflightsEveryRegionBeforeReadingAnyMenuOrMetadata() {
        var plan = plan(false);
        when(scheduler.isOwnedByCurrentRegion(receiverLocation)).thenReturn(false);
        clearInvocations(sourceOwner, receiverOwner, world, controller);
        assertThrows(IllegalStateException.class, () -> capture(plan));
        verify(sourceOwner, never()).getBlockMenu();
        verify(receiverOwner, never()).getBlockMenu();
        verify(sourceOwner, never()).getData(anyString());
        verify(receiverOwner, never()).getData(anyString());
        verify(controller, never()).isCurrentBlockData(any(SlimefunBlockData.class));
        verify(world, never()).getName();
        verify(world, never()).isChunkLoaded(anyInt(), anyInt());

        when(scheduler.isOwnedByCurrentRegion(receiverLocation)).thenReturn(true);
        when(scheduler.isOwnedByCurrentRegion(sourceLocation)).thenReturn(false);
        clearInvocations(sourceOwner, receiverOwner, world, controller);
        assertThrows(IllegalStateException.class, () -> capture(plan));
        verify(sourceOwner, never()).getBlockMenu();
        verify(receiverOwner, never()).getBlockMenu();
        verify(controller, never()).isCurrentBlockData(any(SlimefunBlockData.class));
        verify(world, never()).isChunkLoaded(anyInt(), anyInt());

        when(scheduler.isOwnedByCurrentRegion(sourceLocation)).thenReturn(true);
        assertTrue(capture(plan).isStillCurrent());
    }

    @Test
    void recheckPreflightsEveryRegionBeforeReadingAnyMenuOrMetadata() {
        var witness = capture(plan(false));
        when(scheduler.isOwnedByCurrentRegion(receiverLocation)).thenReturn(false);
        clearInvocations(sourceOwner, receiverOwner, world, controller);
        assertFalse(witness.isStillCurrent());
        verify(sourceOwner, never()).getBlockMenu();
        verify(receiverOwner, never()).getBlockMenu();
        verify(sourceOwner, never()).getDataKeys();
        verify(receiverOwner, never()).getDataKeys();
        verify(sourceOwner, never()).getData(anyString());
        verify(receiverOwner, never()).getData(anyString());
        verify(controller, never()).isCurrentBlockData(any(SlimefunBlockData.class));
        verify(world, never()).isChunkLoaded(anyInt(), anyInt());
        when(scheduler.isOwnedByCurrentRegion(receiverLocation)).thenReturn(true);
        assertTrue(witness.isStillCurrent());
    }

    @Test
    void reservedMetadataKeySetsRejectUnexpectedTrackingAndAliases() {
        var plan = plan(false);
        var witness = capture(plan);
        sourceData.put("unrelated-addon-key", "opaque");
        receiverData.put("another-addon-key", "opaque");
        assertTrue(witness.isStillCurrent());
        for (String key : List.of("native-fuel-future", " NATIVE-FUEL-REVISION ", " ENERGY-CHARGE ")) {
            sourceData.put(key, "unexpected");
            assertFalse(witness.isStillCurrent());
            assertThrows(IllegalStateException.class, () -> capture(plan));
            sourceData.remove(key);
            assertTrue(witness.isStillCurrent());
        }
        for (String key : List.of(
                FuelCheckpointBatch.GENERATION,
                "native-fuel-future",
                "energy-settlement-revision",
                " ENERGY-SETTLEMENT-GENERATION ",
                " ENERGY-CHARGE ")) {
            receiverData.put(key, "unexpected");
            assertFalse(witness.isStillCurrent());
            assertThrows(IllegalStateException.class, () -> capture(plan));
            receiverData.remove(key);
            assertTrue(witness.isStillCurrent());
        }
        verify(sourceOwner, never()).setData(anyString(), anyString());
        verify(receiverOwner, never()).setData(anyString(), anyString());
    }

    @Test
    void idleFuelBeforeImageRejectsUnexpectedOperation() {
        var plan = plan(false, false);
        var witness = capture(plan);
        sourceData.put(FuelCheckpointBatch.OPERATION, "unexpected-operation");
        assertFalse(witness.isStillCurrent());
        assertThrows(IllegalStateException.class, () -> capture(plan));
        sourceData.remove(FuelCheckpointBatch.OPERATION);
        assertTrue(witness.isStillCurrent());
        sourceData.put(FuelCheckpointBatch.CHECKPOINT, "unexpected-checkpoint");
        assertFalse(witness.isStillCurrent());
        assertThrows(IllegalStateException.class, () -> capture(plan));
        sourceData.remove(FuelCheckpointBatch.CHECKPOINT);
        assertTrue(witness.isStillCurrent());
    }

    @Test
    void lateReservedKeyFromMetadataCallbackInvalidatesWitness() {
        var plan = plan(false);
        var witness = capture(plan);
        when(receiverOwner.getData(FuelCheckpointBatch.CHARGE)).thenAnswer(call -> {
            receiverData.put("energy-settlement-revision", "unexpected");
            return receiverData.get(FuelCheckpointBatch.CHARGE);
        });
        assertFalse(witness.isStillCurrent());
        assertEquals("unexpected", receiverData.get("energy-settlement-revision"));
        verify(receiverOwner, never()).setData(anyString(), anyString());
    }

    @Test
    void base64StoredValuesAreComparedToDecodedLiveMetadata() {
        var plan = plan(true);
        var witness = capture(plan);
        assertTrue(witness.isStillCurrent());
        sourceData.put(FuelCheckpointBatch.CHECKPOINT, "changed-checkpoint");
        assertFalse(witness.isStillCurrent());
        sourceData.put(FuelCheckpointBatch.CHECKPOINT, "checkpoint-1");
        assertTrue(witness.isStillCurrent());
    }

    @Test
    void duplicateMissingAndMisplacedOwnerHandlesFailClosed() {
        var plan = plan(false);
        assertThrows(IllegalArgumentException.class, () -> NetworkSettlementLoadedOwnerWitness.capture(
                controller, plan, Map.of(SOURCE, sourceOwner)));
        assertThrows(IllegalArgumentException.class, () -> NetworkSettlementLoadedOwnerWitness.capture(
                controller, plan, Map.of(SOURCE, sourceOwner, RECEIVER, sourceOwner)));
        assertThrows(IllegalArgumentException.class, () -> NetworkSettlementLoadedOwnerWitness.capture(
                controller, plan, Map.of(SOURCE, receiverOwner, RECEIVER, sourceOwner)));
    }

    private NetworkSettlementLoadedOwnerWitness capture(NetworkSettlementBatch plan) {
        return NetworkSettlementLoadedOwnerWitness.capture(
                controller, plan, Map.of(SOURCE, sourceOwner, RECEIVER, receiverOwner));
    }

    private NetworkSettlementBatch plan(boolean encoded) {
        return plan(encoded, true);
    }

    private NetworkSettlementBatch plan(boolean encoded, boolean active) {
        sourceData.clear();
        receiverData.clear();
        sourceData.put(FuelCheckpointBatch.GENERATION, SOURCE_GEN.toString());
        sourceData.put(FuelCheckpointBatch.REVISION, "revision-1");
        if (active) {
            sourceData.put(FuelCheckpointBatch.OPERATION, "operation-1");
            sourceData.put(FuelCheckpointBatch.CHECKPOINT, "checkpoint-1");
        }
        sourceData.put(FuelCheckpointBatch.CHARGE, "73");
        receiverData.put(NetworkSettlementBatch.ACCOUNT_GENERATION, RECEIVER_GEN.toString());
        receiverData.put(FuelCheckpointBatch.CHARGE, "0");

        var before = new HashMap<String, String>();
        sourceData.forEach((key, value) -> before.put(key, stored(value, encoded)));
        var after = new HashMap<>(before);
        after.put(FuelCheckpointBatch.REVISION, stored("revision-2", encoded));
        after.put(FuelCheckpointBatch.CHARGE, stored("36", encoded));
        var fuel = new FuelCheckpointBatch(
                SOURCE, CHUNK, "GENERATOR", new FuelCheckpointBatch.State(before, Map.of()),
                new FuelCheckpointBatch.State(after, Map.of()));
        return new NetworkSettlementBatch(fuel, encoded, 0L, 0L, List.of(
                new NetworkSettlementBatch.ChargeChange(
                        RECEIVER, CHUNK, "CONSUMER", RECEIVER_GEN, encoded, stored("0", encoded),
                        stored("37", encoded))));
    }

    private static String stored(String value, boolean encoded) {
        return encoded
                ? Base64.getEncoder().encodeToString(value.getBytes(StandardCharsets.UTF_8))
                : value;
    }

    private static SlimefunBlockData owner(
            String key, String sfId, Location location, Map<String, String> live, BlockMenu menu) {
        var data = mock(SlimefunBlockData.class);
        when(data.getKey()).thenReturn(key);
        when(data.getSfId()).thenReturn(sfId);
        when(data.getLocation()).thenReturn(location.clone());
        when(data.getBlockMenu()).thenReturn(menu);
        when(data.isDataLoaded()).thenReturn(true);
        when(data.getDataKeys()).thenAnswer(call -> live.keySet());
        when(data.getData(anyString())).thenAnswer(call -> live.get(call.getArgument(0, String.class)));
        return data;
    }
}
