package io.github.thebusybiscuit.slimefun4.implementation.operations;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.ByteBuffer;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.Base64;
import java.util.UUID;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.inventory.ItemStack;
import org.bukkit.persistence.PersistentDataType;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockbukkit.mockbukkit.MockBukkit;

class FuelOperationCheckpointTest {
    private static final FuelOperationCheckpoint.Owner OWNER = new FuelOperationCheckpoint.Owner(
            new UUID(1, 2), -24, 64, 17, "SFUG_ENLARGED_LAVA_GENERATOR", new UUID(3, 4), new UUID(5, 6));
    private static final long CHARGE = 3_294_967_296L;
    private static final NamespacedKey ITEM_ID = NamespacedKey.fromString("slimefun:slimefun_item");

    @BeforeEach
    void setUp() {
        MockBukkit.mock();
    }

    @AfterEach
    void tearDown() {
        MockBukkit.unmock();
    }

    @Test
    void preservesExactConsumedFuelPendingResultAndRemainingTicks() {
        var ingredient = item(Material.IRON_NUGGET, 3, "SFUG_DIESEL_FUEL_CELL");
        var result = new ItemStack(Material.BUCKET);
        var nativeOperation = new FuelOperation(ingredient, result, 90);
        nativeOperation.addProgress(37);
        String encoded = FuelOperationCheckpoint.capture(OWNER, CHARGE, nativeOperation);
        ingredient.setAmount(64);
        nativeOperation.getIngredient().setAmount(1);
        nativeOperation.getResult().setAmount(8);
        nativeOperation.addProgress(1);

        var restored = FuelOperationCheckpoint.restoreDetached(OWNER, CHARGE, encoded);
        assertEquals(item(Material.IRON_NUGGET, 3, "SFUG_DIESEL_FUEL_CELL"), restored.getIngredient());
        assertEquals(new ItemStack(Material.BUCKET), restored.getResult());
        assertEquals(90, restored.getTotalTicks());
        assertEquals(37, restored.getProgress());
        assertEquals(53, restored.getRemainingTicks());
        assertFalse(restored.isFinished());

        restored.getIngredient().setAmount(7);
        var secondRead = FuelOperationCheckpoint.restoreDetached(OWNER, CHARGE, encoded);
        assertEquals(3, secondRead.getIngredient().getAmount());
        assertEquals(37, secondRead.getProgress());
    }

    @Test
    void preservesUnstartedBurnAndFinishedAwaitingByproductWithoutReplayingTicks() {
        for (int progress : new int[] {0, 80}) {
            var operation = new FuelOperation(new ItemStack(Material.LAVA_BUCKET), new ItemStack(Material.BUCKET), 80);
            if (progress > 0) {
                operation.addProgress(progress);
            }
            var restored = FuelOperationCheckpoint.restoreDetached(
                    OWNER, 0L, FuelOperationCheckpoint.capture(OWNER, 0L, operation));
            assertEquals(progress, restored.getProgress());
            assertEquals(80 - progress, restored.getRemainingTicks());
            assertEquals(progress == 80, restored.isFinished());
            assertEquals(new ItemStack(Material.BUCKET), restored.getResult());
        }
        var noResult = new FuelOperation(new ItemStack(Material.COAL), null, Integer.MAX_VALUE);
        noResult.addProgress(Integer.MAX_VALUE);
        var finished = FuelOperationCheckpoint.restoreDetached(
                OWNER, Long.MAX_VALUE, FuelOperationCheckpoint.capture(OWNER, Long.MAX_VALUE, noResult));
        assertTrue(finished.isFinished());
        assertEquals(0, finished.getRemainingTicks());
        assertNull(finished.getResult());
    }

    @Test
    void overlargeProgressCannotTurnAnAlreadyPaidBurnIntoAnUnfinishedOperation() {
        var nearLimit = new FuelOperation(new ItemStack(Material.COAL), null, Integer.MAX_VALUE);
        nearLimit.addProgress(Integer.MAX_VALUE - 1);
        nearLimit.addProgress(1);
        assertTrue(nearLimit.isFinished());
        assertEquals(Integer.MAX_VALUE, nearLimit.getProgress());
        assertEquals(0, nearLimit.getRemainingTicks());
        assertThrows(IllegalArgumentException.class, () -> nearLimit.addProgress(1));
        assertThrows(IllegalArgumentException.class, () -> nearLimit.addProgress(Integer.MAX_VALUE));
        assertEquals(Integer.MAX_VALUE, nearLimit.getProgress());
        assertTrue(nearLimit.isFinished());
        var restored = FuelOperationCheckpoint.restoreRated(
                OWNER, 73L, FuelOperationCheckpoint.captureRated(OWNER, 73L, nearLimit, 640), 640);
        assertEquals(Integer.MAX_VALUE, restored.getProgress());
        assertTrue(restored.isFinished());

        var unfinished = new FuelOperation(new ItemStack(Material.COAL), null, Integer.MAX_VALUE);
        unfinished.addProgress(Integer.MAX_VALUE - 4);
        assertThrows(IllegalArgumentException.class, () -> unfinished.addProgress(5));
        assertEquals(Integer.MAX_VALUE - 4, unfinished.getProgress());
        assertFalse(unfinished.isFinished());

        // Do not change the historical overrun contract as a side effect of the
        // overflow guard; the checkpoint encoder still rejects overrun states.
        var oldOverrun = new FuelOperation(new ItemStack(Material.COAL), null, 8);
        oldOverrun.addProgress(9);
        assertEquals(9, oldOverrun.getProgress());
        assertThrows(IllegalArgumentException.class,
                () -> FuelOperationCheckpoint.capture(OWNER, 0L, oldOverrun));
    }

    @Test
    void refusesOtherBlockGenerationsOperationsMachinesAndCharge() {
        String encoded = checkpoint();
        for (var wrong : new FuelOperationCheckpoint.Owner[] {
            new FuelOperationCheckpoint.Owner(new UUID(9, 9), -24, 64, 17, OWNER.slimefunId(),
                    OWNER.generationId(), OWNER.operationId()),
            new FuelOperationCheckpoint.Owner(OWNER.worldId(), -23, 64, 17, OWNER.slimefunId(),
                    OWNER.generationId(), OWNER.operationId()),
            new FuelOperationCheckpoint.Owner(OWNER.worldId(), -24, 64, 17, "OTHER_MACHINE",
                    OWNER.generationId(), OWNER.operationId()),
            new FuelOperationCheckpoint.Owner(OWNER.worldId(), -24, 64, 17, OWNER.slimefunId(),
                    new UUID(9, 9), OWNER.operationId()),
            new FuelOperationCheckpoint.Owner(OWNER.worldId(), -24, 64, 17, OWNER.slimefunId(),
                    OWNER.generationId(), new UUID(9, 9))
        }) {
            assertThrows(IllegalArgumentException.class,
                    () -> FuelOperationCheckpoint.restoreDetached(wrong, CHARGE, encoded));
        }
        assertThrows(IllegalArgumentException.class,
                () -> FuelOperationCheckpoint.restoreDetached(OWNER, CHARGE + 1, encoded));
    }

    @Test
    void rejectsCorruptionUnknownVersionTruncationAndTrailingBytes() throws Exception {
        byte[] bytes = Base64.getDecoder().decode(checkpoint());
        byte[] corrupt = bytes.clone();
        corrupt[10] ^= 1;
        reject(corrupt);
        reject(Arrays.copyOf(bytes, bytes.length - 1));
        reject(new byte[] {(byte) 0xac, (byte) 0xed, 0, 5});

        // Re-sign negative-control envelopes to exercise structural validation,
        // rather than having every malformed sample fail only at the digest.
        byte[] payload = Arrays.copyOf(bytes, bytes.length - 32);
        byte[] unknown = payload.clone();
        unknown[4] = 127;
        reject(withDigest(unknown));
        reject(withDigest(Arrays.copyOf(payload, payload.length + 1)));
        int progressOffset = 4 + 1 + 16 + 12 + 2 + OWNER.slimefunId().length() + 32 + 8 + 4;
        byte[] invalidProgress = payload.clone();
        ByteBuffer.wrap(invalidProgress).putInt(progressOffset, -1);
        reject(withDigest(invalidProgress));
        byte[] invalidItemLength = payload.clone();
        ByteBuffer.wrap(invalidItemLength).putInt(progressOffset + 4, Integer.MAX_VALUE);
        reject(withDigest(invalidItemLength));
        assertThrows(IllegalArgumentException.class,
                () -> FuelOperationCheckpoint.restoreDetached(OWNER, CHARGE, "not base64"));
    }

    @Test
    void refusesUnsupportedSubclassEmptyIngredientAndOverrun() {
        var custom = new FuelOperation(new ItemStack(Material.COAL), null, 8) {};
        assertThrows(IllegalArgumentException.class, () -> FuelOperationCheckpoint.capture(OWNER, 0L, custom));
        var empty = new FuelOperation(new ItemStack(Material.AIR), null, 8);
        assertThrows(IllegalArgumentException.class, () -> FuelOperationCheckpoint.capture(OWNER, 0L, empty));
        var overrun = new FuelOperation(new ItemStack(Material.COAL), null, 8);
        overrun.addProgress(9);
        assertThrows(IllegalArgumentException.class, () -> FuelOperationCheckpoint.capture(OWNER, 0L, overrun));
        assertThrows(IllegalArgumentException.class,
                () -> FuelOperationCheckpoint.capture(OWNER, -1L, new FuelOperation(new ItemStack(Material.COAL), null, 8)));
    }

    @Test
    void rateBoundEnvelopeRejectsChangedConfigurationAndUnratedCheckpoints() {
        var operation = new FuelOperation(new ItemStack(Material.LAVA_BUCKET), new ItemStack(Material.BUCKET), 80);
        operation.addProgress(26);
        String rated = FuelOperationCheckpoint.captureRated(OWNER, CHARGE, operation, 640);
        var restored = FuelOperationCheckpoint.restoreRated(OWNER, CHARGE, rated, 640);
        assertEquals(26, restored.getProgress());
        assertEquals(54, restored.getRemainingTicks());
        assertEquals(operation.getIngredient(), restored.getIngredient());
        assertEquals(operation.getResult(), restored.getResult());
        assertThrows(IllegalArgumentException.class,
                () -> FuelOperationCheckpoint.restoreRated(OWNER, CHARGE, rated, 641));
        assertThrows(IllegalArgumentException.class,
                () -> FuelOperationCheckpoint.restoreRated(OWNER, CHARGE, rated, 0));
        assertThrows(IllegalArgumentException.class,
                () -> FuelOperationCheckpoint.restoreRated(OWNER, CHARGE, checkpoint(), 640));
        assertThrows(IllegalArgumentException.class,
                () -> FuelOperationCheckpoint.restoreDetached(OWNER, CHARGE, rated));
        assertThrows(IllegalArgumentException.class,
                () -> FuelOperationCheckpoint.captureRated(OWNER, CHARGE, operation, -1));
    }

    private static String checkpoint() {
        return FuelOperationCheckpoint.capture(
                OWNER, CHARGE, new FuelOperation(new ItemStack(Material.LAVA_BUCKET), new ItemStack(Material.BUCKET), 80));
    }

    private static ItemStack item(Material material, int count, String id) {
        var item = new ItemStack(material, count);
        var meta = item.getItemMeta();
        meta.getPersistentDataContainer().set(ITEM_ID, PersistentDataType.STRING, id);
        item.setItemMeta(meta);
        return item;
    }

    private static void reject(byte[] bytes) {
        String encoded = Base64.getEncoder().encodeToString(bytes);
        assertThrows(IllegalArgumentException.class,
                () -> FuelOperationCheckpoint.restoreDetached(OWNER, CHARGE, encoded));
    }

    private static byte[] withDigest(byte[] payload) throws Exception {
        byte[] bytes = Arrays.copyOf(payload, payload.length + 32);
        System.arraycopy(MessageDigest.getInstance("SHA-256").digest(payload), 0, bytes, payload.length, 32);
        return bytes;
    }
}
