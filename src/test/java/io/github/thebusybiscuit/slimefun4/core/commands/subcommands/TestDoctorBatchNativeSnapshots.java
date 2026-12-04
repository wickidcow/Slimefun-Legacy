package io.github.thebusybiscuit.slimefun4.core.commands.subcommands;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.TextDecoration;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.util.io.BukkitObjectInputStream;
import org.bukkit.util.io.BukkitObjectOutputStream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockbukkit.mockbukkit.MockBukkit;

class TestDoctorBatchNativeSnapshots {
    @TempDir
    Path data;

    private PlayerInventory inventory;

    @BeforeEach
    void setup() {
        inventory = MockBukkit.mock().addPlayer().getInventory();
    }

    @AfterEach
    void cleanup() {
        MockBukkit.unmock();
    }

    @Test
    void batchAndReceiptRecoveryPreserveUnrelatedOriginalEncodings() throws Exception {
        ItemStack template = template();
        ItemStack first = historical(template, 21);
        ItemStack second = historical(template, 42);
        inventory.setItem(0, first);
        inventory.setItem(17, second);
        ItemStack unrelated = unrelated();
        byte[] encoding = reorderedEncoding(unrelated);
        assertFalse(Arrays.equals(encoding, ItemStack.deserializeBytes(encoding).serializeAsBytes()));
        for (int slot : new int[] {4, 36, 40}) {
            inventory.setItem(slot, new EncodedItemStack(unrelated, () -> encoding));
        }
        byte[][] original = rawSlots();
        UUID owner = UUID.randomUUID();
        var plan = DoctorLiveItemUpdate.preview(inventory, item -> template);
        assertEquals(2, plan.entries().size());

        var receipts = DoctorLiveItemUpdate.apply(inventory, plan, item -> template, data, owner);

        assertEquals(2, receipts.size());
        assertEquals(21, inventory.getItem(0).getAmount());
        assertEquals(42, inventory.getItem(17).getAmount());
        for (int slot = 0; slot < original.length; slot++) {
            if (slot != 0 && slot != 17) assertArrayEquals(original[slot], rawSlots()[slot]);
        }
        for (var receipt : receipts) {
            assertArrayEquals(
                    original[receipt.slot()],
                    DoctorHistoricalStackRepair.readVerifiedBackup(data, owner, receipt.id())
                            .serializeAsBytes());
            var restore = DoctorLiveInventoryRollback.preview(
                    inventory, data, owner, receipt.id(), receipt.slot(), item -> template, 1000);
            DoctorLiveInventoryRollback.confirm(inventory, data, owner, restore, item -> template, 1010);
        }
        for (int slot = 0; slot < original.length; slot++) assertArrayEquals(original[slot], rawSlots()[slot]);
    }

    @Test
    void changingUnrelatedOriginalEncodingStillRefusesBeforeWriting() throws Exception {
        ItemStack template = template();
        inventory.setItem(0, historical(template, 21));
        ItemStack unrelated = unrelated();
        byte[] first = reorderedEncoding(unrelated);
        byte[] second = unrelated.serializeAsBytes();
        var reads = new java.util.concurrent.atomic.AtomicInteger();
        inventory.setItem(4, new EncodedItemStack(unrelated, () -> reads.getAndIncrement() < 2 ? first : second));
        byte[] target = inventory.getItem(0).serializeAsBytes();
        var plan = DoctorLiveItemUpdate.preview(inventory, item -> template);
        reads.set(0);

        assertThrows(
                IOException.class,
                () -> DoctorLiveItemUpdate.apply(inventory, plan, item -> template, data, UUID.randomUUID()));

        assertArrayEquals(target, inventory.getItem(0).serializeAsBytes());
        assertFalse(java.nio.file.Files.exists(data.resolve("recovery/identity")));
    }

    @Test
    void everySelectedOriginalStillRequiresAnExactNativeRoundtrip() throws Exception {
        boolean[] selected = new boolean[36];
        selected[0] = true;
        selected[17] = true;
        ItemStack old = historical(template(), 21);
        byte[] changedEncoding = reorderedEncoding(old);
        for (int target : new int[] {0, 17}) {
            inventory.clear();
            inventory.setItem(target, new EncodedItemStack(old, () -> changedEncoding));
            assertThrows(
                    IOException.class, () -> DoctorLiveInventoryRollback.snapshotSelectedStorage(inventory, selected));
            assertArrayEquals(changedEncoding, inventory.getItem(target).serializeAsBytes());
        }
    }

    @Test
    void unrelatedDecodedMaterialQuantityAndMalformedBytesStillRefuse() throws Exception {
        boolean[] selected = new boolean[36];
        selected[0] = true;
        inventory.setItem(0, historical(template(), 21));
        ItemStack unrelated = unrelated();
        for (byte[] encoding : new byte[][] {
            new ItemStack(Material.DIAMOND, 32).serializeAsBytes(),
            new ItemStack(Material.IRON_INGOT, 31).serializeAsBytes(),
            {1, 2, 3}
        }) {
            inventory.setItem(4, new EncodedItemStack(unrelated, () -> encoding));
            assertThrows(
                    IOException.class, () -> DoctorLiveInventoryRollback.snapshotSelectedStorage(inventory, selected));
            assertArrayEquals(encoding, inventory.getItem(4).serializeAsBytes());
        }
        assertThrows(
                IOException.class,
                () -> DoctorLiveInventoryRollback.snapshotSelectedStorage(inventory, new boolean[41]));
    }

    @Test
    void failedSecondWriteRestoresBothTargetsWithoutReencodingUnrelatedItems() throws Exception {
        ItemStack template = template();
        inventory.setItem(0, historical(template, 21));
        inventory.setItem(17, historical(template, 42));
        ItemStack unrelated = unrelated();
        byte[] encoding = reorderedEncoding(unrelated);
        inventory.setItem(4, new EncodedItemStack(unrelated, () -> encoding));
        byte[][] original = rawSlots();
        AtomicInteger writes = new AtomicInteger();
        PlayerInventory failing = (PlayerInventory) Proxy.newProxyInstance(
                PlayerInventory.class.getClassLoader(),
                new Class<?>[] {PlayerInventory.class},
                (proxy, method, args) -> {
                    try {
                        Object result = method.invoke(inventory, args);
                        if (method.getName().equals("setItem") && writes.incrementAndGet() == 2) {
                            throw new IllegalStateException("Controlled failure after second target write");
                        }
                        return result;
                    } catch (InvocationTargetException failure) {
                        throw failure.getCause();
                    }
                });
        var plan = DoctorLiveItemUpdate.preview(failing, item -> template);
        UUID owner = UUID.randomUUID();

        assertThrows(IOException.class, () -> DoctorLiveItemUpdate.apply(failing, plan, item -> template, data, owner));

        assertEquals(4, writes.get());
        for (int slot = 0; slot < original.length; slot++) assertArrayEquals(original[slot], rawSlots()[slot]);
        try (var files = java.nio.file.Files.list(data.resolve("recovery/identity"))) {
            assertEquals(2, files.count());
        }
    }

    private static ItemStack template() {
        ItemStack item = new ItemStack(Material.PAPER);
        item.editMeta(meta -> {
            meta.displayName(Component.text("Carbonado").decoration(TextDecoration.BOLD, false));
            meta.getPersistentDataContainer()
                    .set(new NamespacedKey("slimefun", "slimefun_item"), PersistentDataType.STRING, "CARBONADO");
            meta.getPersistentDataContainer().set(new NamespacedKey("addon", "owner"), PersistentDataType.LONG, 12345L);
        });
        return item;
    }

    private static ItemStack historical(ItemStack template, int amount) {
        ItemStack old = ItemStack.deserializeBytes(template.serializeAsBytes());
        old.setAmount(amount);
        old.editMeta(meta -> meta.displayName(meta.displayName().decoration(TextDecoration.BOLD, true)));
        return old;
    }

    private static ItemStack unrelated() {
        ItemStack item = new ItemStack(Material.IRON_INGOT, 32);
        item.editMeta(meta -> {
            meta.displayName(Component.text("Unrelated stored item"));
            meta.getPersistentDataContainer().set(new NamespacedKey("addon", "owner"), PersistentDataType.LONG, 12345L);
            meta.getPersistentDataContainer()
                    .set(new NamespacedKey("addon", "opaque"), PersistentDataType.BYTE_ARRAY, new byte[] {0, -1, 42, 127
                    });
        });
        return item;
    }

    // MockBukkit serializes an object-stream map. This models a valid repeatable
    // encoding whose decode/re-encode changes only ordering; native NBT is tested separately.
    private static byte[] reorderedEncoding(ItemStack item) throws Exception {
        Map<?, ?> original;
        try (var input = new BukkitObjectInputStream(new ByteArrayInputStream(item.serializeAsBytes()))) {
            original = (Map<?, ?>) input.readObject();
        }
        var keys = new ArrayList<>(original.keySet());
        Collections.reverse(keys);
        Map<Object, Object> reordered = new LinkedHashMap<>();
        for (Object key : keys) reordered.put(key, original.get(key));
        try (var bytes = new ByteArrayOutputStream();
                var output = new BukkitObjectOutputStream(bytes)) {
            output.writeObject(reordered);
            output.flush();
            return bytes.toByteArray();
        }
    }

    private byte[][] rawSlots() {
        return Arrays.stream(inventory.getContents())
                .map(item -> item == null || item.getType().isAir() ? null : item.serializeAsBytes())
                .toArray(byte[][]::new);
    }

    private static final class EncodedItemStack extends ItemStack {
        private final Supplier<byte[]> encoding;

        private EncodedItemStack(ItemStack item, Supplier<byte[]> encoding) {
            super(item.getType(), item.getAmount());
            setItemMeta(item.getItemMeta());
            this.encoding = encoding;
        }

        @Override
        public byte[] serializeAsBytes() {
            return encoding.get().clone();
        }

        @Override
        public EncodedItemStack clone() {
            return new EncodedItemStack(this, encoding);
        }
    }
}
