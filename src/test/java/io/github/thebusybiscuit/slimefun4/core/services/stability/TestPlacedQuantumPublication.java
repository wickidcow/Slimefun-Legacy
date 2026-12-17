package io.github.thebusybiscuit.slimefun4.core.services.stability;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.xzavier0722.mc.plugin.slimefun4.storage.controller.BlockDataController;
import com.xzavier0722.mc.plugin.slimefun4.storage.controller.SlimefunBlockData;
import com.xzavier0722.mc.plugin.slimefun4.storage.util.DataUtils;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Base64;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import me.mrCookieSlime.Slimefun.api.inventory.BlockMenu;
import me.mrCookieSlime.Slimefun.api.inventory.BlockMenuPreset;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;
import org.bukkit.persistence.PersistentDataType;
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
    @ValueSource(strings = {"alias", "loss", "policy-change", "valid"})
    @SuppressWarnings("deprecation") // MockBukkit 4.110 loses modern model components on clone.
    void placedRecheckRequiresIndependentInputAndUnchangedApproval(String fault, @TempDir Path directory)
            throws Exception {
        var bridge = mock(PortableQuantumUpdate.class);
        when(bridge.active()).thenReturn(true);
        var retained = new ItemStack(Material.DIAMOND) {
            @Override
            public ItemStack clone() {
                if (fault.equals("alias")) return this;
                var copy = super.clone();
                if (fault.equals("loss")) copy.setAmount(2);
                return copy;
            }
        };
        var template = new ItemStack(Material.DIAMOND) {
            @Override
            public ItemStack clone() {
                return retained;
            }
        };
        var approved = new ItemStack(Material.DIAMOND);
        approved.editMeta(meta -> meta.setCustomModelData(2200080));
        var decision = new NetworksDrawerPreparation(NetworksDrawerPreparation.Disposition.REPLACEMENT, approved);
        var calls = new AtomicInteger();
        var writes = new AtomicInteger();
        try (var models = mockStatic(ResourcePackDoctorService.class)) {
            models.when(() -> ResourcePackDoctorService.classifyDrawerTemplate(isNull(), any(ItemStack.class)))
                    .thenAnswer(invocation -> {
                        if (calls.incrementAndGet() > 1 && fault.equals("policy-change")) {
                            var changed = new ItemStack(Material.DIAMOND);
                            changed.editMeta(meta -> meta.setCustomModelData(123456));
                            return new NetworksDrawerPreparation(
                                    NetworksDrawerPreparation.Disposition.REPLACEMENT, changed);
                        }
                        return decision;
                    });
            var policy = bridge.new TemplatePolicy();
            assertNotNull(policy.applyPlaced(template));
            var publication = new PlacedQuantumJournal.Publication(
                    batch(ResourcePackDoctorBackup.create(directory, "server-update")),
                    () -> true,
                    policy::stillApproved,
                    () -> writes.incrementAndGet() == 1);
            var receipt = publication.force();
            boolean valid = fault.equals("valid");
            assertEquals(valid, publication.publish(receipt));
            assertEquals(valid || fault.equals("policy-change") ? 2 : 1, calls.get());
            assertEquals(valid ? 1 : 0, writes.get());
            assertThrows(IllegalStateException.class, () -> publication.publish(receipt));
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"wrong-model", "alias", "source-alias", "source-loss", "native", "oversized", "valid"})
    @SuppressWarnings("deprecation") // Exercise the numeric model that survives the MockBukkit round trip.
    void placedPolicyMustHandNetworksOnlyTheApprovedModel(String fault) {
        var bridge = mock(PortableQuantumUpdate.class);
        when(bridge.active()).thenReturn(true);
        var template = new ItemStack(Material.DIAMOND) {
            @Override
            public ItemStack clone() {
                if (fault.equals("source-alias")) return this;
                var copy = super.clone();
                if (fault.equals("source-loss")) copy.setAmount(2);
                return copy;
            }
        };
        var approved = new ItemStack(Material.DIAMOND) {
            @Override
            public byte[] serializeAsBytes() {
                if (fault.equals("oversized")) return new byte[32769];
                if (fault.equals("native")) return new byte[] {1};
                return super.serializeAsBytes();
            }

            @Override
            public ItemStack clone() {
                if (fault.equals("alias")) return this;
                var copy = new ItemStack(Material.DIAMOND);
                copy.setItemMeta(getItemMeta());
                if (fault.equals("wrong-model")) copy.editMeta(meta -> meta.setCustomModelData(123456));
                return copy;
            }
        };
        template.editMeta(meta -> meta.setCustomModelData(2305060));
        approved.editMeta(meta -> meta.setCustomModelData(2200080));
        var decision = new NetworksDrawerPreparation(NetworksDrawerPreparation.Disposition.REPLACEMENT, approved);
        try (var models = mockStatic(ResourcePackDoctorService.class)) {
            models.when(() -> ResourcePackDoctorService.classifyDrawerTemplate(null, template))
                    .thenReturn(decision);
            var policy = bridge.new TemplatePolicy();
            var proposed = policy.applyPlaced(template);
            if (fault.equals("valid")) {
                assertNotSame(approved, proposed);
                assertTrue(PortableQuantumUpdate.exact(approved, proposed));
            } else {
                assertNull(proposed);
                assertFalse(policy.stillApproved());
            }
            assertEquals(2305060, template.getItemMeta().getCustomModelData());
            assertEquals(2200080, approved.getItemMeta().getCustomModelData());
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void absentNativeImagesCannotProveAnExactMatch(boolean missing) {
        var item = new ItemStack(Material.DIAMOND) {
            @Override
            public byte[] serializeAsBytes() {
                return missing ? null : new byte[0];
            }
        };
        assertFalse(PortableQuantumUpdate.exact(item, item));
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void sharedEncoderCannotReplaceTheAuthorizedTemplate(boolean mismatch, @TempDir Path directory) throws Exception {
        var backup = ResourcePackDoctorBackup.create(directory, "server-update");
        var batch = new NumericPhysicalJournal(backup);
        var originals = new PlacedQuantumJournal();
        String tier = "NTW_QUANTUM_STORAGE_14";
        String ledger = tier + ":0:9000000009:false:";
        var template = new ItemStack(Material.DIAMOND);
        var image = template.serializeAsBytes();
        var scratch = new byte[image.length];
        // Both encoders reuse the same array. Only the authorization image differs.
        var authorized = new ItemStack(Material.DIAMOND) {
            @Override
            public byte[] serializeAsBytes() {
                System.arraycopy(image, 0, scratch, 0, image.length);
                if (mismatch) scratch[scratch.length - 1] ^= 1;
                return scratch;
            }
        };
        var retained = new ItemStack(Material.DIAMOND) {
            @Override
            public byte[] serializeAsBytes() {
                System.arraycopy(image, 0, scratch, 0, image.length);
                return scratch;
            }
        };
        originals.accept(ledger + "template", new ItemStack(Material.DIAMOND) {
            @Override
            public ItemStack clone() {
                return retained;
            }
        });
        originals.accept(ledger + "display", template.clone());
        originals.accept(ledger + "output", new ItemStack(Material.DIAMOND, 64));
        assertEquals(!mismatch, originals.stage(batch, "world;1:64:1", tier, authorized));
        if (mismatch) {
            assertTrue(batch.isEmpty());
            assertThrows(IllegalStateException.class, batch::seal);
            assertTrue(Files.notExists(backup.directory().resolve("items.tsv")));
        } else {
            var pending = batch.seal();
            pending.claim(pending.force());
            assertEquals(
                    3,
                    Files.readAllLines(backup.directory().resolve("items.tsv")).size());
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"lost-tag", "lost-flag", "valid", "matching-tag"})
    void outputNormalizationCannotHideDifferentStock(String change, @TempDir Path directory) throws Exception {
        var backup = ResourcePackDoctorBackup.create(directory, "server-update");
        var batch = new NumericPhysicalJournal(backup);
        var originals = new PlacedQuantumJournal();
        String tier = "NTW_QUANTUM_STORAGE_14";
        String ledger = tier + ":0:9000000009:false:";
        var template = new ItemStack(Material.DIAMOND);
        var retained = new ItemStack(Material.DIAMOND, 64) {
            @Override
            public ItemStack clone() {
                // The second clone made by asQuantity loses the paid stack's metadata.
                return change.equals("matching-tag") ? super.clone() : new ItemStack(Material.DIAMOND, getAmount());
            }
        };
        var paid = new ItemStack(Material.DIAMOND, 64) {
            @Override
            public ItemStack clone() {
                retained.setItemMeta(getItemMeta());
                return retained;
            }
        };
        if (change.equals("lost-tag") || change.equals("matching-tag")) {
            paid.editMeta(meta -> meta.getPersistentDataContainer()
                    .set(NamespacedKey.fromString("addon:capacity"), PersistentDataType.LONG, 7000000123L));
        }
        if (change.equals("matching-tag")) template.setItemMeta(paid.getItemMeta());
        if (change.equals("lost-flag")) paid.editMeta(meta -> meta.setUnbreakable(true));
        byte[] before = paid.serializeAsBytes();
        originals.accept(ledger + "template", template.clone());
        originals.accept(ledger + "display", template.clone());
        originals.accept(ledger + "output", paid);
        boolean staged = originals.stage(batch, "world;1:64:1", tier, template);
        assertArrayEquals(before, paid.serializeAsBytes());
        assertEquals(64, paid.getAmount());
        if (change.equals("valid") || change.equals("matching-tag")) {
            assertTrue(staged);
            var pending = batch.seal();
            pending.claim(pending.force());
            assertEquals(
                    3,
                    Files.readAllLines(backup.directory().resolve("items.tsv")).size());
        } else {
            assertFalse(staged);
            assertTrue(batch.isEmpty());
            assertThrows(IllegalStateException.class, batch::seal);
            assertTrue(Files.notExists(backup.directory().resolve("items.tsv")));
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"count", "metadata", "shared-bytes", "valid"})
    void journalMustMatchTheImageSuppliedBeforeEncoding(String change, @TempDir Path directory) throws Exception {
        var backup = ResourcePackDoctorBackup.create(directory, "server-update");
        var batch = new NumericPhysicalJournal(backup);
        var originals = new PlacedQuantumJournal();
        String tier = "NTW_QUANTUM_STORAGE_14";
        String ledger = tier + ":0:9000000009:false:";
        var template = new ItemStack(Material.DIAMOND);
        var paid = new ItemStack(Material.DIAMOND, 64);
        byte[] supplied = paid.serializeAsBytes();
        var retained = new ItemStack(Material.DIAMOND, 64) {
            private int encodes;

            @Override
            public ItemStack clone() {
                return new ItemStack(Material.DIAMOND, getAmount());
            }

            @Override
            public byte[] serializeAsBytes() {
                // The first read checks the snapshot. The storage codec reads it again.
                if (++encodes == 2) {
                    if (change.equals("count")) setAmount(1);
                    if (change.equals("metadata")) editMeta(meta -> meta.setUnbreakable(true));
                }
                return super.serializeAsBytes();
            }
        };
        originals.accept(ledger + "template", template);
        originals.accept(ledger + "display", template.clone());
        // A provider may reuse its serialization buffer after returning.
        if (change.equals("shared-bytes")) supplied[0] ^= 1;
        originals.accept(ledger + "output", new ItemStack(Material.DIAMOND, 64) {
            @Override
            public ItemStack clone() {
                return retained;
            }

            @Override
            public byte[] serializeAsBytes() {
                return supplied;
            }
        });
        if (change.equals("shared-bytes")) supplied[0] ^= 1;
        boolean staged = originals.stage(batch, "world;1:64:1", tier, template);
        if (change.equals("valid")) {
            assertTrue(staged);
            var pending = batch.seal();
            pending.claim(pending.force());
            var lines = Files.readAllLines(backup.directory().resolve("items.tsv"));
            assertEquals(3, lines.size());
            byte[] payload = Base64.getDecoder().decode(lines.getLast().split("\\t")[2]);
            assertArrayEquals(DataUtils.serializeItemStackBytesForStorage(paid), payload);
            assertEquals(64, DataUtils.deserializeItemStack(payload).getAmount());
        } else {
            assertFalse(staged);
            assertTrue(batch.isEmpty());
            assertThrows(IllegalStateException.class, batch::seal);
            assertTrue(Files.notExists(backup.directory().resolve("items.tsv")));
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"display-meta", "output-count", "self", "shared", "later-change", "native-bytes", "valid"})
    void placedCopyMustRetainTheProviderImage(String change, @TempDir Path directory) throws Exception {
        var backup = ResourcePackDoctorBackup.create(directory, "server-update");
        var batch = new NumericPhysicalJournal(backup);
        var originals = new PlacedQuantumJournal();
        String tier = "NTW_QUANTUM_STORAGE_14";
        String ledger = tier + ":0:9000000009:false:";
        var template = new ItemStack(Material.DIAMOND);
        var retained = template.clone();
        // A provider's copy can still pass the normal type and per-unit output checks.
        var display = new ItemStack(Material.DIAMOND) {
            @Override
            public ItemStack clone() {
                return switch (change) {
                    case "self" -> this;
                    case "shared", "later-change", "display-meta" -> retained;
                    default -> super.clone();
                };
            }

            @Override
            public byte[] serializeAsBytes() {
                return change.equals("native-bytes") ? new byte[] {1, 2, 3} : super.serializeAsBytes();
            }
        };
        if (change.equals("display-meta")) {
            display.editMeta(meta -> meta.getPersistentDataContainer()
                    .set(NamespacedKey.fromString("addon:capacity"), PersistentDataType.LONG, 9000000009L));
        }
        var output = new ItemStack(Material.DIAMOND, 64) {
            @Override
            public ItemStack clone() {
                return change.equals("output-count") ? template.clone() : super.clone();
            }
        };
        originals.accept(ledger + "template", new ItemStack(Material.DIAMOND) {
            @Override
            public ItemStack clone() {
                return change.equals("shared") ? retained : template.clone();
            }
        });
        originals.accept(ledger + "display", display);
        originals.accept(ledger + "output", output);
        if (change.equals("later-change")) retained.editMeta(meta -> meta.setUnbreakable(true));

        boolean staged = originals.stage(batch, "world;1:64:1", tier, template);
        assertEquals(64, output.getAmount());
        if (change.equals("valid")) {
            assertTrue(staged);
            var pending = batch.seal();
            pending.claim(pending.force());
            assertEquals(
                    3,
                    Files.readAllLines(backup.directory().resolve("items.tsv")).size());
            return;
        }
        assertFalse(staged);
        assertTrue(batch.isEmpty());
        assertThrows(IllegalStateException.class, batch::seal);
        assertTrue(Files.notExists(backup.directory().resolve("items.tsv")));
    }

    @ParameterizedTest
    @ValueSource(strings = {"clear", "restore", "policy", "last-lookup", "unchanged"})
    void placedBackupCannotAuthorizeRebuiltInventory(String change, @TempDir Path directory) throws Exception {
        var backup = ResourcePackDoctorBackup.create(directory, "server-update");
        var batch = batch(backup);
        var controller = mock(BlockDataController.class);
        var data = mock(SlimefunBlockData.class);
        var preset = mock(BlockMenuPreset.class);
        when(preset.getTitle()).thenReturn("Quantum");
        var menu = new BlockMenu(preset, null);
        // MockBukkit supplies a location for virtual chests and lacks getHolder(boolean).
        var inventory = spy(menu.toInventory());
        doReturn(null).when(inventory).getLocation();
        doReturn(menu).when(inventory).getHolder(false);
        menu.setInventory(inventory);
        var output = new ItemStack(Material.DIAMOND, 64);
        inventory.setItem(8, output.clone());
        var revision = menu.captureChangeSequence();
        when(data.getBlockMenu()).thenReturn(menu);
        when(controller.isCurrentDoctorInventoryOwner(data)).thenReturn(true);
        var current = PortableQuantumUpdate.placedMenuGuard(controller, data, batch, () -> true);
        assertTrue(current.getAsBoolean());
        Runnable rebuild = () -> {
            menu.reset(true);
            inventory.setItem(8, output.clone());
        };
        var edits = new AtomicInteger();
        var publication = new PlacedQuantumJournal.Publication(
                batch,
                current,
                () -> {
                    if (change.equals("policy")) rebuild.run();
                    return true;
                },
                () -> {
                    // Simulate the final guard under the Networks cache lock.
                    if (change.equals("last-lookup")) {
                        when(controller.isCurrentDoctorInventoryOwner(data)).thenAnswer(call -> {
                            rebuild.run();
                            return true;
                        });
                    }
                    if (!current.getAsBoolean()) return false;
                    edits.incrementAndGet();
                    return true;
                });
        var worker = new FutureTask<>(publication::force);
        Thread.startVirtualThread(worker);
        var receipt = worker.get(5, TimeUnit.SECONDS);
        switch (change) {
            case "clear" -> rebuild.run();
            case "restore" -> {
                menu.reset(false);
                assertNotSame(inventory, menu.toInventory());
                menu.setInventory(inventory);
            }
            case "unchanged" -> menu.setInventory(inventory);
            default -> {}
        }
        boolean published = publication.publish(receipt);
        assertSame(inventory, menu.toInventory());
        assertEquals(revision, menu.captureChangeSequence());
        assertEquals(output, inventory.getItem(8));
        assertEquals(change.equals("unchanged"), published);
        assertEquals(change.equals("unchanged") ? 1 : 0, edits.get());
        assertThrows(IllegalStateException.class, () -> publication.publish(receipt));
        assertEquals(
                3, Files.readAllLines(backup.directory().resolve("items.tsv")).size());
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "shutdown",
                "stop-in-policy",
                "transfer",
                "retirement",
                "denied",
                "transfer-in-guard",
                "shutdown-in-guard",
                "lock-in-guard",
                "swap-in-guard",
                "inventory-in-guard",
                "unchanged"
            })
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
                    // Networks asks again under the cache lock. Change ownership only
                    // during this last lookup, after both core checks have succeeded.
                    when(inventory.getHolder(false)).thenAnswer(invocation -> {
                        switch (change) {
                            case "transfer-in-guard" ->
                                when(menu.captureChangeSequence()).thenReturn(2L);
                            case "shutdown-in-guard" -> active.set(false);
                            case "lock-in-guard" -> when(menu.locked()).thenReturn(true);
                            case "swap-in-guard" -> when(data.getBlockMenu()).thenReturn(null);
                            case "inventory-in-guard" ->
                                when(menu.toInventory()).thenReturn(null);
                            default -> {}
                        }
                        return menu;
                    });
                    if (!current.getAsBoolean()) return false;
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
