package io.github.thebusybiscuit.slimefun4.core.services.stability;

import com.xzavier0722.mc.plugin.slimefun4.storage.controller.PersistedItemStorageMaintenance;
import com.xzavier0722.mc.plugin.slimefun4.storage.util.DataUtils;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.CopyOption;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.FileAttribute;
import java.util.Arrays;
import java.util.Base64;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import javax.annotation.Nullable;
import org.bukkit.inventory.ItemStack;

/** Append-only before-images; a failed backup prevents the corresponding mutation. */
final class ResourcePackDoctorBackup {
    private final Path directory;
    private final JournalFile items;
    private final JournalFile rows;

    ResourcePackDoctorBackup(Path directory) throws IOException {
        this.directory = directory;
        items = new JournalFile(directory.resolve("items.tsv"));
        rows = new JournalFile(directory.resolve("rows.tsv"));
        if (!Files.isDirectory(directory, new LinkOption[0])) {
            throw new IOException("Resource-pack Doctor backup directory is missing: " + String.valueOf(directory));
        }
    }

    static ResourcePackDoctorBackup create(Path pluginDirectory, String operation) throws IOException {
        Path directory = pluginDirectory.resolve("backups/resource-pack-doctor/" + String.valueOf(UUID.randomUUID()));
        Files.createDirectories(directory, new FileAttribute[0]);
        for (String name : new String[] {"item-models.yml", "configSFLAddons.yml", "resource-pack-doctor.yml"}) {
            Path source = pluginDirectory.resolve(name);
            if (!Files.isRegularFile(source, new LinkOption[0])) continue;
            Files.copy(source, directory.resolve(name), new CopyOption[0]);
        }
        ResourcePackDoctorBackup.atomicWrite(
                directory.resolve("README.txt"),
                "Slimefun resource-pack Doctor " + operation
                        + "\nitems.tsv contains original item payloads before live inventory changes.\nrows.tsv contains exact original database values before guarded rewrites.\nFields are tab-separated; identities and payloads use Base64. B = binary, T = UTF-8 text.\nRestore individual records only while the server is stopped, with a full server backup.\nThis journal is not an automatic rollback command or a complete world backup.\n");
        return new ResourcePackDoctorBackup(directory);
    }

    Path directory() {
        return this.directory;
    }

    void item(String identity, ItemStack original) throws IOException {
        items.append(itemLine(identity, original));
    }

    /** Validate every before-image before appending the bounded owner group in one forced write. */
    void items(Map<String, ItemStack> originals) throws IOException {
        if (originals.isEmpty() || originals.size() > 5) {
            throw new IOException("Invalid resource-pack owner group size");
        }
        StringBuilder lines = new StringBuilder();
        for (var entry : originals.entrySet()) {
            lines.append(itemLine(entry.getKey(), entry.getValue()));
        }
        items.append(lines.toString());
    }

    static String itemLine(String identity, ItemStack original) throws IOException {
        return itemLine(identity, original, null);
    }

    static String itemLine(String identity, ItemStack original, @Nullable byte[] expectedImage) throws IOException {
        byte[] bytes = DataUtils.serializeItemStackBytesForStorage(original);
        ItemStack roundTrip = DataUtils.deserializeItemStack(bytes);
        if (bytes.length == 0 || roundTrip == null || !preservesItem(identity, original, roundTrip, bytes)) {
            throw new IOException("Item backup did not preserve the original stack: " + identity);
        }
        // The codec may have observed a different stack than the preceding native image check.
        // Compare the decoded row with the frozen provider bytes before admitting it to the batch.
        if (expectedImage != null && !Arrays.equals(expectedImage, roundTrip.serializeAsBytes())) {
            throw new NumericPhysicalJournal.SlotChanged();
        }
        return ResourcePackDoctorBackup.encode(identity.getBytes(StandardCharsets.UTF_8)) + "\tB\t"
                + ResourcePackDoctorBackup.encode(bytes) + "\n";
    }

    private static boolean preservesItem(String identity, ItemStack original, ItemStack decoded, byte[] bytes) {
        if (!identity.startsWith("PLACED_QUANTUM:")) return original.equals(decoded);
        // Bukkit equality can miss model loss. Verify each of the at most three
        // ledger rows against both the original model lanes and the encoded image.
        return ResourcePackModelExecutor.sameNumericSlot(original, decoded)
                && Arrays.equals(bytes, DataUtils.serializeItemStackBytesForStorage(decoded));
    }

    void row(String identity, PersistedItemStorageMaintenance.StoredItemValue original) throws IOException {
        byte[] payload = original.isBinary()
                ? original.binaryCopy()
                : original.textValue().getBytes(StandardCharsets.UTF_8);
        rows.append(ResourcePackDoctorBackup.encode(identity.getBytes(StandardCharsets.UTF_8)) + "\t"
                + (original.isBinary() ? "B" : "T") + "\t" + ResourcePackDoctorBackup.encode(payload) + "\n");
    }

    void appendPhysical(String lines) throws IOException {
        items.append(lines);
    }

    // Owner callbacks must not wait on the worker's file lock or perform disk reads.
    boolean itemJournalFailed() {
        return items.failed;
    }

    /** One active writer per file. A newly opened backup starts from the existing complete-line boundary. */
    private static final class JournalFile {
        private static final int TAIL_BYTES = 64;
        private final Path file;
        private Object key;
        private long end;
        private byte[] tail;
        private volatile boolean failed;

        private JournalFile(Path file) {
            this.file = file;
        }

        private synchronized void append(String record) throws IOException {
            if (failed) throw interrupted();
            try {
                appendChecked(record.getBytes(StandardCharsets.UTF_8));
            } catch (IOException | RuntimeException failure) {
                failed = true;
                throw failure;
            }
        }

        private void appendChecked(byte[] bytes) throws IOException {
            if (bytes.length == 0 || bytes[bytes.length - 1] != '\n') throw interrupted();
            BasicFileAttributes prior = null;
            try {
                prior = attributes();
            } catch (NoSuchFileException missing) {
                if (tail != null) throw interrupted();
            }
            if (prior != null) {
                if (tail != null && (prior.size() != end || !Objects.equals(prior.fileKey(), key))) {
                    throw interrupted();
                }
                end = prior.size();
                if (end > 0) checkTail(tail == null ? new byte[] {'\n'} : tail);
            }

            var mode = prior == null ? StandardOpenOption.CREATE_NEW : StandardOpenOption.WRITE;
            try (var channel = FileChannel.open(file, mode, StandardOpenOption.APPEND, LinkOption.NOFOLLOW_LINKS)) {
                if (channel.size() != end) throw interrupted();
                var buffer = ByteBuffer.wrap(bytes);
                while (buffer.hasRemaining()) {
                    if (channel.write(buffer) <= 0) throw interrupted();
                }
                channel.force(true);
            }
            var saved = attributes();
            if (saved.size() != end + bytes.length
                    || (prior != null && !Objects.equals(prior.fileKey(), saved.fileKey()))) throw interrupted();
            key = saved.fileKey();
            end = saved.size();
            tail = Arrays.copyOfRange(bytes, Math.max(0, bytes.length - TAIL_BYTES), bytes.length);
        }

        private BasicFileAttributes attributes() throws IOException {
            var attributes = Files.readAttributes(file, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
            if (!attributes.isRegularFile()) throw interrupted();
            return attributes;
        }

        private void checkTail(byte[] expected) throws IOException {
            try (var channel = FileChannel.open(file, StandardOpenOption.READ, LinkOption.NOFOLLOW_LINKS)) {
                var buffer = ByteBuffer.allocate(expected.length);
                channel.position(end - expected.length);
                while (buffer.hasRemaining()) {
                    if (channel.read(buffer) <= 0) throw interrupted();
                }
                if (!Arrays.equals(buffer.array(), expected)) throw interrupted();
            }
        }

        private IOException interrupted() {
            return new IOException("Backup journal changed or incomplete. Preserve for review: " + file);
        }
    }

    static void atomicWrite(Path file, String text) throws IOException {
        Path temporary =
                Files.createTempFile(file.getParent(), file.getFileName().toString(), ".tmp", new FileAttribute[0]);
        try {
            try (FileChannel channel = FileChannel.open(temporary, StandardOpenOption.WRITE); ) {
                ByteBuffer buffer = StandardCharsets.UTF_8.encode(text);
                while (buffer.hasRemaining()) {
                    channel.write(buffer);
                }
                channel.force(true);
            }
            Files.move(temporary, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } finally {
            Files.deleteIfExists(temporary);
        }
    }

    private static String encode(byte[] bytes) {
        return Base64.getEncoder().encodeToString(bytes);
    }
}
