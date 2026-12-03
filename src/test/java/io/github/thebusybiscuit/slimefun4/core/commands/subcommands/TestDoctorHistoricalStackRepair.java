package io.github.thebusybiscuit.slimefun4.core.commands.subcommands;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.when;

import io.github.thebusybiscuit.slimefun4.api.items.SlimefunItem;
import io.github.thebusybiscuit.slimefun4.api.items.SlimefunItemStack;
import io.github.thebusybiscuit.slimefun4.implementation.Slimefun;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.util.io.BukkitObjectInputStream;
import org.bukkit.util.io.BukkitObjectOutputStream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.mockbukkit.mockbukkit.MockBukkit;
import org.mockito.MockedStatic;

class TestDoctorHistoricalStackRepair {

    @TempDir
    Path folder;

    @BeforeEach
    void setup() {
        MockBukkit.mock();
    }

    @AfterEach
    void cleanup() {
        MockBukkit.unmock();
    }

    private static ItemStack current() {
        ItemStack item = new ItemStack(Material.PAPER, 1);
        item.editMeta(meta -> {
            meta.displayName(Component.text("Small Uranium", NamedTextColor.RED)
                    .decoration(TextDecoration.ITALIC, false)
                    .decoration(TextDecoration.BOLD, true));
            meta.lore(List.of(Component.text("Radioactive", NamedTextColor.YELLOW)));
            meta.getPersistentDataContainer()
                    .set(new NamespacedKey("slimefun", "slimefun_item"), PersistentDataType.STRING, "SMALL_URANIUM");
            meta.getPersistentDataContainer().set(new NamespacedKey("addon", "owner"), PersistentDataType.LONG, 12345L);
        });
        return item;
    }

    private static ItemStack historical(ItemStack template) {
        ItemStack old = new ItemStack(template);
        old.editMeta(meta -> {
            meta.displayName(Component.text("Small Uranium", NamedTextColor.RED)
                    .decoration(TextDecoration.ITALIC, false)
                    .decoration(TextDecoration.BOLD, false));
            meta.lore(List.of(
                    Component.text("Radioactive", NamedTextColor.YELLOW).decoration(TextDecoration.ITALIC, false)));
        });
        old.setAmount(37);
        return old;
    }

    /**
     * Old Carbonado sold by a saved QuickShop template can retain different plain
     * blank lore-line layout than a fresh Slimefun cheat stack. Default
     * Doctor refuses it; explicit OP recovery is possible only if every
     * nonblank text line is identical and full original bytes are backed up.
     */
    @Test
    void historicalCarbonadoPlainLoreRequiresExplicitOptInAndPreservesEveryOtherByte() {
        ItemStack fresh = current();
        fresh.editMeta(meta -> meta.getPersistentDataContainer()
                .set(new NamespacedKey("slimefun", "slimefun_item"), PersistentDataType.STRING, "CARBONADO"));
        fresh.editMeta(
                meta -> meta.lore(List.of(Component.text(" "), Component.text("Radioactive", NamedTextColor.YELLOW))));
        ItemStack old = new ItemStack(fresh);
        old.setAmount(63);
        old.editMeta(meta -> meta.lore(List.of(Component.text("Radioactive", NamedTextColor.YELLOW))));

        byte[] oldBytes = old.serializeAsBytes();
        byte[] freshBytes = fresh.serializeAsBytes();
        var observed = DoctorIdentityCommand.inspectHistoricalPresentation(old, fresh);
        assertFalse(observed.plainTextSame());
        assertTrue(observed.nonPresentationSame());
        assertFalse(observed.candidate());
        assertTrue(DoctorIdentityCommand.sameNonblankPlainLore(old, fresh));
        assertNull(DoctorHistoricalStackRepair.prepare(old, fresh, fresh));

        ItemStack candidate = DoctorHistoricalStackRepair.prepareStaticLore(old, fresh, fresh);
        assertNotNull(candidate);
        assertTrue(candidate.isSimilar(fresh));
        assertEquals(63, candidate.getAmount());
        assertTrue(DoctorHistoricalStackRepair.sameNativeBytesIgnoringAmount(candidate, fresh));
        assertTrue(DoctorHistoricalStackRepair.preservesNonPresentationBytes(old, candidate));
        assertTrue(DoctorHistoricalStackRepair.matchesSavedBackup(old, candidate, fresh, fresh));
        assertArrayEquals(oldBytes, old.serializeAsBytes());
        assertArrayEquals(freshBytes, fresh.serializeAsBytes());
    }

    @Test
    void staticLoreRecoveryRefusesOtherItemsChangedNamesAndTypedPdc() {
        for (String itemId : List.of("RAW_CARBONADO", "CARBON_CHUNK", "SMALL_URANIUM", "OTHER_ITEM")) {
            ItemStack fresh = current();
            fresh.editMeta(meta -> meta.getPersistentDataContainer()
                    .set(new NamespacedKey("slimefun", "slimefun_item"), PersistentDataType.STRING, itemId));
            ItemStack old = new ItemStack(fresh);
            fresh.editMeta(meta ->
                    meta.lore(List.of(Component.text(" "), Component.text("Radioactive", NamedTextColor.YELLOW))));
            old.editMeta(meta -> meta.lore(List.of(Component.text("Radioactive", NamedTextColor.YELLOW))));
            assertNull(DoctorHistoricalStackRepair.prepareStaticLore(old, fresh, fresh), itemId);
        }

        ItemStack fresh = current();
        fresh.editMeta(meta -> meta.getPersistentDataContainer()
                .set(new NamespacedKey("slimefun", "slimefun_item"), PersistentDataType.STRING, "CARBONADO"));
        fresh.editMeta(
                meta -> meta.lore(List.of(Component.text(" "), Component.text("Radioactive", NamedTextColor.YELLOW))));
        ItemStack nameChanged = new ItemStack(fresh);
        nameChanged.editMeta(meta -> {
            meta.displayName(Component.text("Private player-renamed item"));
            meta.lore(List.of(Component.text("Radioactive", NamedTextColor.YELLOW)));
        });
        assertNull(DoctorHistoricalStackRepair.prepareStaticLore(nameChanged, fresh, fresh));

        ItemStack differentOwner = new ItemStack(fresh);
        differentOwner.editMeta(meta -> {
            meta.lore(List.of(Component.text("Radioactive", NamedTextColor.YELLOW)));
            meta.getPersistentDataContainer().set(new NamespacedKey("addon", "owner"), PersistentDataType.LONG, 99999L);
        });
        assertNull(DoctorHistoricalStackRepair.prepareStaticLore(differentOwner, fresh, fresh));

        ItemStack modifiedMeaningfulLore = new ItemStack(fresh);
        modifiedMeaningfulLore.editMeta(meta -> meta.lore(List.of(Component.text("Private shop owner note"))));
        assertFalse(DoctorIdentityCommand.sameNonblankPlainLore(modifiedMeaningfulLore, fresh));
        assertNull(DoctorHistoricalStackRepair.prepareStaticLore(modifiedMeaningfulLore, fresh, fresh));
    }

    @Test
    void rawCarbonadoAndCarbonChunkMockHistoryPreservesSixtyThreePlusOneAndBackupIdentity() throws Exception {
        for (String id : List.of("RAW_CARBONADO", "CARBON_CHUNK")) {
            ItemStack template = current();
            template.editMeta(meta -> meta.getPersistentDataContainer()
                    .set(new NamespacedKey("slimefun", "slimefun_item"), PersistentDataType.STRING, id));
            ItemStack reference = new ItemStack(template);
            reference.setAmount(1);
            ItemStack old = historical(template);
            old.setAmount(63);
            byte[] exactOriginal = old.serializeAsBytes();
            byte[] exactReference = reference.serializeAsBytes();
            ItemStack candidate = DoctorHistoricalStackRepair.prepare(old, reference, template);
            assertNotNull(candidate, id + " synthetic presentation-only candidate");
            assertEquals(63, candidate.getAmount());
            assertTrue(candidate.isSimilar(reference));
            assertTrue(DoctorHistoricalStackRepair.sameNativeBytesIgnoringAmount(candidate, reference));
            assertEquals(64, candidate.getAmount() + reference.getAmount());
            assertArrayEquals(exactOriginal, old.serializeAsBytes());
            assertArrayEquals(exactReference, reference.serializeAsBytes());

            UUID owner = UUID.randomUUID();
            Path saved = DoctorHistoricalStackRepair.backup(folder, owner, exactOriginal);
            String file = saved.getFileName().toString();
            UUID receipt = UUID.fromString(file.substring(owner.toString().length() + 1, file.length() - 4));
            ItemStack original = DoctorHistoricalStackRepair.readVerifiedBackup(folder, owner, receipt);
            ItemStack rebooted = ItemStack.deserializeBytes(candidate.serializeAsBytes());
            assertArrayEquals(exactOriginal, original.serializeAsBytes());
            assertTrue(DoctorHistoricalStackRepair.matchesSavedBackup(original, rebooted, reference, template));
            ItemStack merged = new ItemStack(rebooted);
            merged.setAmount(64);
            assertFalse(DoctorHistoricalStackRepair.matchesSavedBackup(original, merged, reference, template));
            assertEquals(
                    id,
                    original.getItemMeta()
                            .getPersistentDataContainer()
                            .get(new NamespacedKey("slimefun", "slimefun_item"), PersistentDataType.STRING));
            assertArrayEquals(exactOriginal, Files.readAllBytes(saved));
        }
    }

    @Test
    void nativeIdentityComparisonIgnoresOnlyStackQuantityNeverTypedMetadata() {
        ItemStack template = current();
        ItemStack changedAmount = new ItemStack(template);
        changedAmount.setAmount(63);
        assertTrue(DoctorHistoricalStackRepair.sameNativeBytesIgnoringAmount(template, changedAmount));
        assertEquals(1, template.getAmount());
        assertEquals(63, changedAmount.getAmount());
        changedAmount.editMeta(meta -> meta.getPersistentDataContainer()
                .set(new NamespacedKey("addon", "owner"), PersistentDataType.INTEGER, 12345));
        assertFalse(DoctorHistoricalStackRepair.sameNativeBytesIgnoringAmount(template, changedAmount));
        assertEquals(63, changedAmount.getAmount());
    }

    @Test
    void createsOnlyNewDetachedPresentationAndPreservesAmountTypedPdc() {
        ItemStack template = current();
        ItemStack reference = new ItemStack(template);
        ItemStack old = historical(template);
        byte[] originalBytes = old.serializeAsBytes();
        byte[] referenceBytes = reference.serializeAsBytes();

        ItemStack repaired = DoctorHistoricalStackRepair.prepare(old, reference, template);

        assertNotNull(repaired);
        assertTrue(repaired.isSimilar(reference));
        assertEquals(37, repaired.getAmount());
        assertFalse(old.isSimilar(reference));
        assertArrayEquals(originalBytes, old.serializeAsBytes());
        assertArrayEquals(referenceBytes, reference.serializeAsBytes());
        assertEquals(
                12345L,
                repaired.getItemMeta()
                        .getPersistentDataContainer()
                        .get(new NamespacedKey("addon", "owner"), PersistentDataType.LONG));
        assertNotEquals(
                DoctorHistoricalStackRepair.fingerprint(old), DoctorHistoricalStackRepair.fingerprint(repaired));
    }

    @Test
    void doesNotRepairTypedPdcDifferencesOrDifferentLoreText() {
        ItemStack template = current();
        ItemStack reference = new ItemStack(template);
        ItemStack old = historical(template);
        old.editMeta(meta -> meta.getPersistentDataContainer()
                .set(new NamespacedKey("addon", "owner"), PersistentDataType.INTEGER, 12345));
        assertNull(DoctorHistoricalStackRepair.prepare(old, reference, template));

        old = historical(template);
        old.editMeta(meta -> meta.lore(List.of(Component.text("Stored charge: 17"))));
        assertNull(DoctorHistoricalStackRepair.prepare(old, reference, template));
    }

    @Test
    void specializedTemplateCloneIsNeverUsedOrReliedUponForComparison() {
        ItemStack normal = current();
        ItemStack registered = new ItemStack(normal) {
            @Override
            public ItemStack clone() {
                throw new AssertionError("Doctor must not invoke registered item clone hooks");
            }
        };
        ItemStack old = historical(normal);
        ItemStack candidate = DoctorHistoricalStackRepair.prepare(old, normal, registered);
        assertNotNull(candidate);
        assertEquals(37, candidate.getAmount());
        assertTrue(candidate.isSimilar(normal));
    }

    @Test
    void presentationRepairRequiresExactNonPresentationSerializedBytes() {
        ItemStack reference = current();
        ItemStack old = historical(reference);
        ItemStack candidate = DoctorHistoricalStackRepair.prepare(old, reference, reference);
        assertNotNull(candidate);
        assertTrue(DoctorHistoricalStackRepair.preservesNonPresentationBytes(old, candidate));

        // Equal visible text cannot justify losing or rewriting typed addon data.
        ItemStack changed = new ItemStack(candidate);
        changed.editMeta(meta -> meta.getPersistentDataContainer()
                .set(new NamespacedKey("addon", "owner"), PersistentDataType.INTEGER, 12345));
        assertFalse(DoctorHistoricalStackRepair.preservesNonPresentationBytes(old, changed));

        changed = new ItemStack(candidate);
        changed.setAmount(old.getAmount() - 1);
        assertFalse(DoctorHistoricalStackRepair.preservesNonPresentationBytes(old, changed));
        assertNotEquals(
                DoctorHistoricalStackRepair.fingerprint(old), DoctorHistoricalStackRepair.fingerprint(candidate));
    }

    @Test
    void refusesReferenceWhichDoesNotMatchTheRegisteredTemplate() {
        ItemStack template = current();
        ItemStack old = historical(template);
        ItemStack wrongReference = historical(template);
        wrongReference.setAmount(1);
        assertNull(DoctorHistoricalStackRepair.prepare(old, wrongReference, template));
    }

    @Test
    void doesNotApplyOrRetryARepairForAlreadyIdenticalItems() {
        ItemStack template = current();
        ItemStack reference = new ItemStack(template);
        assertNull(DoctorHistoricalStackRepair.prepare(reference, template, template));
    }

    @Test
    void doesNotInvokeHistoricalAddonCloneOverride() {
        ItemStack template = current();
        ItemStack legacy = historical(template);
        ItemStack old = new ItemStack(legacy) {
            @Override
            public ItemStack clone() {
                throw new AssertionError("Repair must not trigger addon clone hook");
            }
        };
        ItemStack result = DoctorHistoricalStackRepair.prepare(old, template, template);
        assertNotNull(result);
        assertTrue(result.isSimilar(template));
        assertEquals(37, result.getAmount());
    }

    @Test
    void backupIsExclusiveAndPreservesByteExactOriginal() throws Exception {
        ItemStack old = historical(current());
        byte[] originalBytes = old.serializeAsBytes();
        Path saved = DoctorHistoricalStackRepair.backup(folder, UUID.randomUUID(), originalBytes);
        assertTrue(Files.isRegularFile(saved));
        assertArrayEquals(originalBytes, Files.readAllBytes(saved));
        ItemStack recovered = ItemStack.deserializeBytes(Files.readAllBytes(saved));
        assertTrue(recovered.isSimilar(old));
        assertEquals(37, recovered.getAmount());
        assertEquals(DoctorHistoricalStackRepair.fingerprint(old), DoctorHistoricalStackRepair.fingerprint(recovered));
    }

    @Test
    void backupFailureNeverCreatesOrModifiesOriginalItem() throws Exception {
        ItemStack old = historical(current());
        byte[] original = old.serializeAsBytes();
        Files.write(folder.resolve("recovery"), new byte[] {0x21});
        assertThrows(
                java.io.IOException.class,
                () -> DoctorHistoricalStackRepair.backup(folder, UUID.randomUUID(), original));
        assertArrayEquals(original, old.serializeAsBytes());
        assertArrayEquals(new byte[] {0x21}, Files.readAllBytes(folder.resolve("recovery")));
    }

    @Test
    void refusesSymlinkedIdentityBackupDirectoryWithoutEscapingPluginData() throws Exception {
        ItemStack old = historical(current());
        byte[] original = old.serializeAsBytes();
        Path external = folder.resolve("external");
        Files.createDirectories(external);
        Files.createDirectories(folder.resolve("recovery"));
        try {
            Files.createSymbolicLink(folder.resolve("recovery/identity"), external);
        } catch (UnsupportedOperationException | java.io.IOException | SecurityException exception) {
            Assumptions.abort("Test environment does not support creating symbolic links");
        }
        assertThrows(
                java.io.IOException.class,
                () -> DoctorHistoricalStackRepair.backup(folder, UUID.randomUUID(), original));
        try (var entries = Files.list(external)) {
            assertEquals(0L, entries.count());
        }
        assertArrayEquals(original, old.serializeAsBytes());
    }

    @Test
    void persistedOwnerScopedReceiptVerifiesExactCandidateAcrossRestartWithoutItemMutation() throws Exception {
        ItemStack reference = current();
        ItemStack old = historical(reference);
        ItemStack repaired = DoctorHistoricalStackRepair.prepare(old, reference, reference);
        assertNotNull(repaired);
        UUID owner = UUID.randomUUID();
        Path saved = DoctorHistoricalStackRepair.backup(folder, owner, old.serializeAsBytes());
        String name = saved.getFileName().toString();
        UUID receipt = UUID.fromString(name.substring(owner.toString().length() + 1, name.length() - 4));

        ItemStack persisted = ItemStack.deserializeBytes(repaired.serializeAsBytes());
        ItemStack original = DoctorHistoricalStackRepair.readVerifiedBackup(folder, owner, receipt);
        assertArrayEquals(old.serializeAsBytes(), original.serializeAsBytes());
        assertTrue(DoctorHistoricalStackRepair.matchesSavedBackup(original, persisted, reference, reference));
        assertEquals(37, original.getAmount());
        assertEquals(37, persisted.getAmount());
        assertTrue(persisted.isSimilar(reference));
        assertFalse(original.isSimilar(reference));
        assertArrayEquals(old.serializeAsBytes(), Files.readAllBytes(saved));
    }

    @Test
    void persistedReceiptRejectsOtherPlayerChangedQuantityOrTypedMetadata() throws Exception {
        ItemStack reference = current();
        ItemStack original = historical(reference);
        ItemStack repaired = DoctorHistoricalStackRepair.prepare(original, reference, reference);
        assertNotNull(repaired);
        UUID owner = UUID.randomUUID();
        Path saved = DoctorHistoricalStackRepair.backup(folder, owner, original.serializeAsBytes());
        String name = saved.getFileName().toString();
        UUID receipt = UUID.fromString(name.substring(owner.toString().length() + 1, name.length() - 4));

        assertThrows(
                java.io.IOException.class,
                () -> DoctorHistoricalStackRepair.readVerifiedBackup(folder, UUID.randomUUID(), receipt));
        assertThrows(
                java.io.IOException.class,
                () -> DoctorHistoricalStackRepair.readVerifiedBackup(folder, owner, UUID.randomUUID()));
        ItemStack backed = DoctorHistoricalStackRepair.readVerifiedBackup(folder, owner, receipt);
        ItemStack altered = new ItemStack(repaired);
        altered.setAmount(repaired.getAmount() - 1);
        assertFalse(DoctorHistoricalStackRepair.matchesSavedBackup(backed, altered, reference, reference));
        altered = new ItemStack(repaired);
        altered.editMeta(meta -> meta.getPersistentDataContainer()
                .set(new NamespacedKey("addon", "owner"), PersistentDataType.INTEGER, 12345));
        assertFalse(DoctorHistoricalStackRepair.matchesSavedBackup(backed, altered, reference, reference));
        ItemStack changedReference = historical(reference);
        changedReference.setAmount(1);
        assertFalse(DoctorHistoricalStackRepair.matchesSavedBackup(backed, repaired, changedReference, reference));
        assertArrayEquals(original.serializeAsBytes(), Files.readAllBytes(saved));
    }

    @Test
    void persistedReceiptRejectsCorruptBackupBytesAndLinkedBackupFiles() throws Exception {
        ItemStack old = historical(current());
        UUID owner = UUID.randomUUID();
        Path saved = DoctorHistoricalStackRepair.backup(folder, owner, old.serializeAsBytes());
        String name = saved.getFileName().toString();
        UUID receipt = UUID.fromString(name.substring(owner.toString().length() + 1, name.length() - 4));
        Files.write(saved, new byte[] {0x21, 0x22, 0x23});
        assertThrows(
                java.io.IOException.class,
                () -> DoctorHistoricalStackRepair.readVerifiedBackup(folder, owner, receipt));

        Path unrelated = folder.resolve("outside-original.bin");
        Files.write(unrelated, old.serializeAsBytes());
        Files.delete(saved);
        try {
            Files.createSymbolicLink(saved, unrelated);
        } catch (UnsupportedOperationException | java.io.IOException | SecurityException exception) {
            Assumptions.abort("Test environment does not permit symbolic links");
        }
        assertThrows(
                java.io.IOException.class,
                () -> DoctorHistoricalStackRepair.readVerifiedBackup(folder, owner, receipt));
        assertArrayEquals(old.serializeAsBytes(), Files.readAllBytes(unrelated));
    }

    @Test
    void refusesOversizedSavedBackupBeforeWritingAndDuringReadback() throws Exception {
        UUID owner = UUID.randomUUID();
        byte[] oversized = new byte[16 * 1024 * 1024 + 1];
        assertThrows(java.io.IOException.class, () -> DoctorHistoricalStackRepair.backup(folder, owner, oversized));
        assertFalse(Files.exists(folder.resolve("recovery")));

        ItemStack old = historical(current());
        byte[] originalBytes = old.serializeAsBytes();
        Path saved = DoctorHistoricalStackRepair.backup(folder, owner, originalBytes);
        String name = saved.getFileName().toString();
        UUID receipt = UUID.fromString(name.substring(owner.toString().length() + 1, name.length() - 4));
        // Extending a disposable backup with a sparse tail must be refused
        // before any unbounded allocation or parsing of unknown NBT data.
        try (var channel = java.nio.channels.FileChannel.open(saved, java.nio.file.StandardOpenOption.WRITE)) {
            channel.position(16L * 1024 * 1024);
            channel.write(java.nio.ByteBuffer.wrap(new byte[] {0x00}));
        }
        assertThrows(
                java.io.IOException.class,
                () -> DoctorHistoricalStackRepair.readVerifiedBackup(folder, owner, receipt));
        assertArrayEquals(originalBytes, old.serializeAsBytes());
    }

    @Test
    void fingerprintIncludesAmountAndAllSerializedIdentity() {
        ItemStack item = historical(current());
        String prior = DoctorHistoricalStackRepair.fingerprint(item);
        item.setAmount(36);
        assertNotEquals(prior, DoctorHistoricalStackRepair.fingerprint(item));
        item.setAmount(37);
        assertEquals(prior, DoctorHistoricalStackRepair.fingerprint(item));
        item.editMeta(meta -> meta.getPersistentDataContainer()
                .set(new NamespacedKey("addon", "owner"), PersistentDataType.INTEGER, 12345));
        assertNotEquals(prior, DoctorHistoricalStackRepair.fingerprint(item));
    }

    enum HeldWrite {
        REPAIR,
        SESSION_ROLLBACK,
        RECEIPT_ROLLBACK
    }

    @ParameterizedTest
    @EnumSource(HeldWrite.class)
    void heldCommandsPreserveExactSuccessfulWriteAndOriginalReceipt(HeldWrite operation) throws Exception {
        try (HeldRepairFixture fixture = new HeldRepairFixture()) {
            fixture.prepare(operation);
            byte[] expected = operation == HeldWrite.REPAIR ? fixture.updatedBytes : fixture.originalBytes;
            byte[] offhand = fixture.backing.getItemInOffHand().serializeAsBytes();
            fixture.execute(operation);
            assertArrayEquals(expected, fixture.backing.getItem(0).serializeAsBytes());
            assertArrayEquals(offhand, fixture.backing.getItemInOffHand().serializeAsBytes());
            assertArrayEquals(fixture.templateBytes, fixture.template.serializeAsBytes());
            fixture.assertOriginalReceipt();
            assertEquals(1, fixture.writes.get());
        }
    }

    @ParameterizedTest
    @EnumSource(HeldWrite.class)
    void heldCommandsPreserveUnrelatedRepeatableBytesWhenReencodingChangesRepresentation(HeldWrite operation)
            throws Exception {
        try (HeldRepairFixture fixture = new HeldRepairFixture()) {
            fixture.prepare(operation);
            ItemStack unrelated = comparisonOnlyItem();
            byte[] originalEncoding = reorderedEncoding(unrelated);
            ItemStack decoded = ItemStack.deserializeBytes(originalEncoding);
            assertDecodedFieldsEqual(unrelated, decoded);
            assertFalse(Arrays.equals(originalEncoding, decoded.serializeAsBytes()));
            for (int slot : List.of(1, 2)) {
                fixture.backing.setItem(slot, new EncodedItemStack(unrelated, () -> originalEncoding));
                assertArrayEquals(
                        originalEncoding, fixture.backing.getItem(slot).serializeAsBytes());
                assertArrayEquals(
                        originalEncoding, fixture.backing.getItem(slot).serializeAsBytes());
            }
            byte[][] expected = inventoryNativeBytes(fixture.backing);
            expected[0] = operation == HeldWrite.REPAIR ? fixture.updatedBytes : fixture.originalBytes;

            fixture.execute(operation);

            assertArrayEquals(expected[0], fixture.backing.getItem(0).serializeAsBytes());
            assertTrue(
                    Arrays.deepEquals(expected, inventoryNativeBytes(fixture.backing)),
                    "Compare unrelated original bytes without normalizing or rewriting their representation");
            assertEquals(1, fixture.writes.get(), "Only the held target may be written");
            assertArrayEquals(fixture.templateBytes, fixture.template.serializeAsBytes());
            fixture.assertOriginalReceipt();
        }
    }

    @ParameterizedTest
    @EnumSource(HeldWrite.class)
    void changingUnrelatedNativeBytesDuringCaptureRefusesEveryHeldWrite(HeldWrite operation) throws Exception {
        try (HeldRepairFixture fixture = new HeldRepairFixture()) {
            fixture.prepare(operation);
            byte[] target = fixture.backing.getItem(0).serializeAsBytes();
            ItemStack unrelated = comparisonOnlyItem();
            byte[] first = unrelated.serializeAsBytes();
            byte[] changed = reorderedEncoding(unrelated);
            assertFalse(Arrays.equals(first, changed));
            AtomicReference<byte[]> observed = new AtomicReference<>(first);
            fixture.backing.setItem(1, new EncodedItemStack(unrelated, observed::get));
            AtomicInteger reads = new AtomicInteger();
            fixture.afterContentsRead = () -> {
                if (reads.incrementAndGet() == 2) observed.set(changed);
            };

            fixture.execute(operation);

            assertEquals(2, reads.get(), "The unrelated bytes change between complete inventory observations");
            assertArrayEquals(target, fixture.backing.getItem(0).serializeAsBytes());
            assertArrayEquals(changed, fixture.backing.getItem(1).serializeAsBytes());
            assertEquals(0, fixture.writes.get(), "Never write while unrelated native bytes are changing");
            if (operation == HeldWrite.REPAIR) {
                assertFalse(Files.exists(folder.resolve("recovery/identity")));
            } else {
                fixture.assertOriginalReceipt();
            }
        }
    }

    @Test
    void heldSnapshotStillRequiresExactNativeRoundtripForItsTarget() throws Exception {
        try (HeldRepairFixture fixture = new HeldRepairFixture()) {
            byte[] originalEncoding = reorderedEncoding(fixture.original);
            assertDecodedFieldsEqual(fixture.original, ItemStack.deserializeBytes(originalEncoding));
            assertFalse(Arrays.equals(
                    originalEncoding,
                    ItemStack.deserializeBytes(originalEncoding).serializeAsBytes()));
            fixture.backing.setItem(0, new EncodedItemStack(fixture.original, () -> originalEncoding));

            assertHeldSnapshotRefused(fixture.backing);

            assertArrayEquals(originalEncoding, fixture.backing.getItem(0).serializeAsBytes());
            assertEquals(0, fixture.writes.get());
        }
    }

    @Test
    void existingBatchSnapshotStillRequiresExactNativeRoundtripForEverySlot() throws Exception {
        try (HeldRepairFixture fixture = new HeldRepairFixture()) {
            ItemStack unrelated = comparisonOnlyItem();
            byte[] originalEncoding = reorderedEncoding(unrelated);
            assertDecodedFieldsEqual(unrelated, ItemStack.deserializeBytes(originalEncoding));
            assertFalse(Arrays.equals(
                    originalEncoding,
                    ItemStack.deserializeBytes(originalEncoding).serializeAsBytes()));
            fixture.backing.setItem(1, new EncodedItemStack(unrelated, () -> originalEncoding));

            assertThrows(IOException.class, () -> DoctorLiveInventoryRollback.snapshotStorage(fixture.backing));

            assertArrayEquals(originalEncoding, fixture.backing.getItem(1).serializeAsBytes());
            assertEquals(0, fixture.writes.get());
        }
    }

    @Test
    void heldSnapshotRejectsUnrelatedDecodedMaterialOrQuantityChanges() throws Exception {
        try (HeldRepairFixture fixture = new HeldRepairFixture()) {
            ItemStack unrelated = comparisonOnlyItem();
            for (ItemStack changed :
                    List.of(new ItemStack(Material.DIAMOND, 32), new ItemStack(Material.IRON_INGOT, 31))) {
                byte[] wrongIdentity = changed.serializeAsBytes();
                fixture.backing.setItem(1, new EncodedItemStack(unrelated, () -> wrongIdentity));
                assertHeldSnapshotRefused(fixture.backing);
                assertArrayEquals(wrongIdentity, fixture.backing.getItem(1).serializeAsBytes());
            }
            assertArrayEquals(fixture.originalBytes, fixture.backing.getItem(0).serializeAsBytes());
            assertEquals(0, fixture.writes.get());
        }
    }

    private static void assertHeldSnapshotRefused(PlayerInventory inventory) throws Exception {
        var capture =
                DoctorHistoricalStackRepair.class.getDeclaredMethod("captureHeldInventory", PlayerInventory.class);
        capture.setAccessible(true);
        InvocationTargetException failure =
                assertThrows(InvocationTargetException.class, () -> capture.invoke(null, inventory));
        assertTrue(failure.getCause() instanceof IOException);
    }

    private static ItemStack comparisonOnlyItem() {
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

    private static void assertDecodedFieldsEqual(ItemStack expected, ItemStack decoded) {
        assertEquals(expected.getType(), decoded.getType());
        assertEquals(expected.getAmount(), decoded.getAmount());
        var expectedMeta = expected.getItemMeta();
        var decodedMeta = decoded.getItemMeta();
        assertEquals(expectedMeta.displayName(), decodedMeta.displayName());
        assertEquals(expectedMeta.lore(), decodedMeta.lore());
        var expectedData = expectedMeta.getPersistentDataContainer();
        var decodedData = decodedMeta.getPersistentDataContainer();
        assertEquals(expectedData.getKeys(), decodedData.getKeys());
        NamespacedKey owner = new NamespacedKey("addon", "owner");
        NamespacedKey opaque = new NamespacedKey("addon", "opaque");
        NamespacedKey id = new NamespacedKey("slimefun", "slimefun_item");
        assertEquals(expectedData.get(owner, PersistentDataType.LONG), decodedData.get(owner, PersistentDataType.LONG));
        assertArrayEquals(
                expectedData.get(opaque, PersistentDataType.BYTE_ARRAY),
                decodedData.get(opaque, PersistentDataType.BYTE_ARRAY));
        assertEquals(expectedData.get(id, PersistentDataType.STRING), decodedData.get(id, PersistentDataType.STRING));
    }

    /**
     * MockBukkit uses a Bukkit object-stream map rather than native NBT. Reorder that valid map to model
     * repeatable original bytes which decode to identical typed data but re-encode differently. The actual
     * Paper/Folia compound-key-order case is established separately by the unchanged native fixture.
     */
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

    private static byte[][] inventoryNativeBytes(PlayerInventory inventory) {
        ItemStack[] contents = inventory.getContents();
        byte[][] bytes = new byte[contents.length][];
        for (int slot = 0; slot < contents.length; slot++) {
            if (contents[slot] != null && !contents[slot].getType().isAir()) {
                bytes[slot] = contents[slot].serializeAsBytes();
            }
        }
        return bytes;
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

    @ParameterizedTest
    @EnumSource(HeldWrite.class)
    void foreignTargetAfterHeldWriteIsNeverOverwrittenByRecovery(HeldWrite operation) throws Exception {
        verifyForeignTarget(operation, false);
    }

    @ParameterizedTest
    @EnumSource(HeldWrite.class)
    void throwingHeldWriteNeverOverwritesForeignTargetDuringRecovery(HeldWrite operation) throws Exception {
        verifyForeignTarget(operation, true);
    }

    private void verifyForeignTarget(HeldWrite operation, boolean failAfterWrite) throws Exception {
        try (HeldRepairFixture fixture = new HeldRepairFixture()) {
            fixture.prepare(operation);
            ItemStack foreign = new ItemStack(Material.DIAMOND, 7);
            fixture.afterWrite = () -> {
                fixture.backing.setItem(0, foreign);
                if (failAfterWrite) {
                    throw new IllegalStateException("Controlled failure after another writer replaced the target");
                }
            };
            fixture.execute(operation);
            assertArrayEquals(
                    foreign.serializeAsBytes(),
                    fixture.backing.getItem(0).serializeAsBytes(),
                    "Failure recovery must preserve a foreign replacement in the held slot");
            assertEquals(1, fixture.writes.get(), "Never issue a second write over the foreign target");
            fixture.assertOriginalReceipt();

            // An interrupted session rollback must keep its receipt available for an explicit retry.
            if (operation == HeldWrite.SESSION_ROLLBACK) {
                fixture.backing.setItem(0, ItemStack.deserializeBytes(fixture.updatedBytes));
                fixture.execute(operation);
                assertArrayEquals(
                        fixture.originalBytes, fixture.backing.getItem(0).serializeAsBytes());
            }
        }
    }

    @ParameterizedTest
    @EnumSource(HeldWrite.class)
    void unrelatedOffhandMutationAbortsHeldWriteWithoutOverwritingForeignChange(HeldWrite operation) throws Exception {
        try (HeldRepairFixture fixture = new HeldRepairFixture()) {
            fixture.prepare(operation);
            byte[] before = fixture.backing.getItem(0).serializeAsBytes();
            ItemStack foreign = new ItemStack(Material.EMERALD, 11);
            fixture.afterWrite = () -> fixture.backing.setItemInOffHand(foreign);
            fixture.execute(operation);
            assertArrayEquals(
                    before,
                    fixture.backing.getItem(0).serializeAsBytes(),
                    "Only Doctor's own selected-slot write should be undone");
            assertArrayEquals(
                    foreign.serializeAsBytes(),
                    fixture.backing.getItemInOffHand().serializeAsBytes());
            assertEquals(2, fixture.writes.get());
            fixture.assertOriginalReceipt();
        }
    }

    @ParameterizedTest
    @EnumSource(HeldWrite.class)
    void failedSetterUndoesOnlyItsOwnHeldWriteAndLeavesReceiptRetryable(HeldWrite operation) throws Exception {
        try (HeldRepairFixture fixture = new HeldRepairFixture()) {
            fixture.prepare(operation);
            byte[] before = fixture.backing.getItem(0).serializeAsBytes();
            fixture.afterWrite = () -> {
                throw new IllegalStateException("Controlled failure after the Doctor-owned write");
            };
            fixture.execute(operation);
            assertArrayEquals(before, fixture.backing.getItem(0).serializeAsBytes());
            assertEquals(2, fixture.writes.get());
            fixture.assertOriginalReceipt();
            fixture.execute(operation);
            if (operation == HeldWrite.REPAIR) {
                assertArrayEquals(
                        before,
                        fixture.backing.getItem(0).serializeAsBytes(),
                        "A failed confirmation consumes its preview; it must not retry without a new scan");
                assertEquals(2, fixture.writes.get());
            } else {
                assertArrayEquals(
                        fixture.originalBytes, fixture.backing.getItem(0).serializeAsBytes());
                assertEquals(3, fixture.writes.get(), "A failed restore must leave explicit recovery available");
            }
        }
    }

    @ParameterizedTest
    @EnumSource(HeldWrite.class)
    void hotbarSelectionChangeDuringWriteCannotRedirectConditionalUndo(HeldWrite operation) throws Exception {
        try (HeldRepairFixture fixture = new HeldRepairFixture()) {
            ItemStack foreign = new ItemStack(Material.DIAMOND, 5);
            fixture.backing.setItem(1, foreign);
            fixture.prepare(operation);
            byte[] before = fixture.backing.getItem(0).serializeAsBytes();
            fixture.afterWrite = () -> fixture.backing.setHeldItemSlot(1);
            fixture.execute(operation);
            assertArrayEquals(before, fixture.backing.getItem(0).serializeAsBytes());
            assertArrayEquals(
                    foreign.serializeAsBytes(), fixture.backing.getItem(1).serializeAsBytes());
            assertEquals(1, fixture.backing.getHeldItemSlot());
            assertEquals(2, fixture.writes.get(), "Undo the original physical slot, never the newly selected hand");
            fixture.assertOriginalReceipt();
        }
    }

    @Test
    void sessionRollbackStillAcceptsExactRepairedItemWithoutFreshReferenceOrTemplate() throws Exception {
        try (HeldRepairFixture fixture = new HeldRepairFixture()) {
            fixture.prepare(HeldWrite.SESSION_ROLLBACK);
            ItemStack unrelated = new ItemStack(Material.DIAMOND, 4);
            fixture.backing.setItemInOffHand(unrelated);
            fixture.template.editMeta(meta -> meta.getPersistentDataContainer()
                    .set(new NamespacedKey("addon", "owner"), PersistentDataType.INTEGER, 98765));
            byte[] changedTemplate = fixture.template.serializeAsBytes();
            fixture.execute(HeldWrite.SESSION_ROLLBACK);
            assertArrayEquals(fixture.originalBytes, fixture.backing.getItem(0).serializeAsBytes());
            assertArrayEquals(
                    unrelated.serializeAsBytes(),
                    fixture.backing.getItemInOffHand().serializeAsBytes());
            assertArrayEquals(changedTemplate, fixture.template.serializeAsBytes());
            assertEquals(1, fixture.writes.get());
            fixture.assertOriginalReceipt();
        }
    }

    @Test
    void changedTargetDuringBackupIsRefusedBeforeHeldRepairWrite() throws Exception {
        try (HeldRepairFixture fixture = new HeldRepairFixture()) {
            fixture.prepare(HeldWrite.REPAIR);
            ItemStack foreign = new ItemStack(Material.DIAMOND, 7);
            fixture.atBackup = () -> fixture.backing.setItem(0, foreign);
            fixture.execute(HeldWrite.REPAIR);
            assertArrayEquals(
                    foreign.serializeAsBytes(), fixture.backing.getItem(0).serializeAsBytes());
            assertEquals(0, fixture.writes.get(), "Recheck the selected slot after backup I/O");
            fixture.assertOriginalReceipt();
        }
    }

    @Test
    void changedOffhandDuringBackupRefusesHeldRepairAndPreservesBothHands() throws Exception {
        try (HeldRepairFixture fixture = new HeldRepairFixture()) {
            fixture.prepare(HeldWrite.REPAIR);
            ItemStack foreign = new ItemStack(Material.EMERALD, 9);
            fixture.atBackup = () -> fixture.backing.setItemInOffHand(foreign);
            fixture.execute(HeldWrite.REPAIR);
            assertArrayEquals(fixture.originalBytes, fixture.backing.getItem(0).serializeAsBytes());
            assertArrayEquals(
                    foreign.serializeAsBytes(),
                    fixture.backing.getItemInOffHand().serializeAsBytes());
            assertEquals(0, fixture.writes.get());
            fixture.assertOriginalReceipt();
        }
    }

    @Test
    void changedRegisteredTemplateDuringBackupRefusesHeldRepair() throws Exception {
        try (HeldRepairFixture fixture = new HeldRepairFixture()) {
            fixture.prepare(HeldWrite.REPAIR);
            fixture.atBackup = () -> fixture.template.editMeta(meta -> meta.getPersistentDataContainer()
                    .set(new NamespacedKey("addon", "owner"), PersistentDataType.INTEGER, 12345));
            fixture.execute(HeldWrite.REPAIR);
            assertArrayEquals(fixture.originalBytes, fixture.backing.getItem(0).serializeAsBytes());
            assertEquals(0, fixture.writes.get(), "Recheck actual registration after retaining the original");
            fixture.assertOriginalReceipt();
        }
    }

    @Test
    void changedSelectedHotbarSlotDuringBackupDoesNotRedirectHeldRepair() throws Exception {
        try (HeldRepairFixture fixture = new HeldRepairFixture()) {
            ItemStack foreign = new ItemStack(Material.DIAMOND, 5);
            fixture.backing.setItem(1, foreign);
            fixture.prepare(HeldWrite.REPAIR);
            fixture.atBackup = () -> fixture.backing.setHeldItemSlot(1);
            fixture.execute(HeldWrite.REPAIR);
            assertArrayEquals(fixture.originalBytes, fixture.backing.getItem(0).serializeAsBytes());
            assertArrayEquals(
                    foreign.serializeAsBytes(), fixture.backing.getItem(1).serializeAsBytes());
            assertEquals(1, fixture.backing.getHeldItemSlot());
            assertEquals(0, fixture.writes.get(), "A changed selected slot cannot redirect the mutation");
            fixture.assertOriginalReceipt();
        }
    }

    /**
     * Real MockBukkit inventory/native-byte fixtures, with only registration and command ownership supplied.
     * The inventory proxy injects controlled synchronous faults; it is not a claim about native server callbacks.
     */
    private final class HeldRepairFixture implements AutoCloseable {
        private final UUID owner = UUID.randomUUID();
        private final PlayerInventory backing = MockBukkit.getMock().addPlayer().getInventory();
        private final ItemStack template = current();
        private final byte[] templateBytes = template.serializeAsBytes();
        private final ItemStack original = historical(template);
        private final byte[] originalBytes = original.serializeAsBytes();
        private final byte[] updatedBytes = DoctorHistoricalStackRepair.prepare(original, template, template)
                .serializeAsBytes();
        private final Slimefun plugin = mock(Slimefun.class);
        private final Player player = mock(Player.class);
        private final MockedStatic<SlimefunItem> registry = mockStatic(SlimefunItem.class);
        private final AtomicInteger writes = new AtomicInteger();
        private Runnable afterWrite;
        private Runnable afterContentsRead;
        private Runnable atBackup;
        private UUID receipt;

        private HeldRepairFixture() {
            backing.setHeldItemSlot(0);
            backing.setItem(0, original);
            backing.setItemInOffHand(template.clone());
            SlimefunItem item = mock(SlimefunItem.class);
            SlimefunItemStack registered = mock(SlimefunItemStack.class);
            when(registered.getType()).thenAnswer(ignored -> template.getType());
            when(registered.getAmount()).thenAnswer(ignored -> template.getAmount());
            when(registered.serializeAsBytes()).thenAnswer(ignored -> template.serializeAsBytes());
            when(item.getId()).thenReturn("SMALL_URANIUM");
            when(item.getItem()).thenReturn(registered);
            registry.when(() -> SlimefunItem.getByItem(any(ItemStack.class))).thenAnswer(invocation -> {
                ItemStack stack = invocation.getArgument(0);
                return stack != null
                                && stack.getType() == Material.PAPER
                                && stack.hasItemMeta()
                                && "SMALL_URANIUM"
                                        .equals(stack.getItemMeta()
                                                .getPersistentDataContainer()
                                                .get(
                                                        new NamespacedKey("slimefun", "slimefun_item"),
                                                        PersistentDataType.STRING))
                        ? item
                        : null;
            });
            PlayerInventory hooked = (PlayerInventory) Proxy.newProxyInstance(
                    PlayerInventory.class.getClassLoader(),
                    new Class<?>[] {PlayerInventory.class},
                    (proxy, method, args) -> {
                        try {
                            Object result = method.invoke(backing, args);
                            if (method.getName().equals("getContents") && afterContentsRead != null) {
                                afterContentsRead.run();
                            }
                            if (method.getName().equals("setItemInMainHand")
                                    || (method.getName().equals("setItem") && args[0] instanceof Integer)) {
                                writes.incrementAndGet();
                                Runnable fault = afterWrite;
                                afterWrite = null;
                                if (fault != null) fault.run();
                            }
                            return result;
                        } catch (InvocationTargetException exception) {
                            throw exception.getCause();
                        }
                    });
            when(player.getUniqueId()).thenReturn(owner);
            when(player.getInventory()).thenReturn(hooked);
            when(player.isOp()).thenReturn(true);
            when(plugin.getDataFolder()).thenAnswer(ignored -> {
                Runnable fault = atBackup;
                atBackup = null;
                if (fault != null) fault.run();
                return folder.toFile();
            });
        }

        private void command(String... actions) {
            String[] args = new String[actions.length + 3];
            args[0] = "doctor";
            args[1] = "identity";
            args[2] = "repair";
            System.arraycopy(actions, 0, args, 3, actions.length);
            DoctorHistoricalStackRepair.run(plugin, player, args);
        }

        private void prepare(HeldWrite operation) throws Exception {
            command("scan");
            assertEquals(0, writes.get(), "Preview is read-only");
            if (operation != HeldWrite.REPAIR) {
                command("confirm");
                assertArrayEquals(updatedBytes, backing.getItem(0).serializeAsBytes());
                receipt = assertOriginalReceipt();
                writes.set(0);
            }
        }

        private void execute(HeldWrite operation) {
            switch (operation) {
                case REPAIR -> command("confirm");
                case SESSION_ROLLBACK -> command("rollback", "confirm");
                case RECEIPT_ROLLBACK -> command("rollback", receipt.toString(), "confirm");
            }
        }

        private UUID assertOriginalReceipt() throws Exception {
            try (var files = Files.list(folder.resolve("recovery/identity"))) {
                var originals = files.filter(Files::isRegularFile).toList();
                assertEquals(1, originals.size(), "Retain the same immutable owner-scoped original receipt");
                Path path = originals.getFirst();
                assertArrayEquals(originalBytes, Files.readAllBytes(path));
                String filename = path.getFileName().toString();
                assertTrue(filename.startsWith(owner + "-"));
                UUID id = UUID.fromString(filename.substring(owner.toString().length() + 1, filename.length() - 4));
                assertArrayEquals(
                        originalBytes,
                        DoctorHistoricalStackRepair.readVerifiedBackup(folder, owner, id)
                                .serializeAsBytes());
                return id;
            }
        }

        @Override
        public void close() throws Exception {
            registry.close();
            for (String name : List.of("PLANS", "RESTORATIONS")) {
                var field = DoctorHistoricalStackRepair.class.getDeclaredField(name);
                field.setAccessible(true);
                ((Map<?, ?>) field.get(null)).remove(owner);
            }
        }
    }
}
