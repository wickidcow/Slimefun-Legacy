package io.github.thebusybiscuit.slimefun4.core.services;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.io.IOException;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipOutputStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class TestBackupService {
    private static final byte[] PROFILE = {1, 2, 3};
    private static final byte[] BLOCKS = {4, 5, 6};

    @TempDir
    Path directory;

    @Test
    void incompleteSecondDatabaseLeavesNoArchiveAndAllowsSameMinuteRetry() throws Exception {
        Path target = directory.resolve("2026-12-11-23-25.zip");
        assertThrows(
                IOException.class,
                () -> BackupService.publishBackup(target, output -> {
                    writeEntry(output, "/profile.db", PROFILE);
                    output.putNextEntry(new ZipEntry("/block-storage.db"));
                    assertFalse(Files.exists(target));
                    throw new IOException("Database read failed");
                }));
        assertFiles(List.of());

        BackupService.publishBackup(target, output -> {
            writeEntry(output, "/profile.db", PROFILE);
            writeEntry(output, "/block-storage.db", BLOCKS);
            assertFalse(Files.exists(target));
        });
        assertFiles(List.of(target));
        try (var archive = new ZipFile(target.toFile())) {
            assertEquals(2, archive.size());
            assertEntry(archive, "/profile.db", PROFILE);
            assertEntry(archive, "/block-storage.db", BLOCKS);
        }
    }

    @Test
    void competingPublicationCannotBeOverwritten() throws Exception {
        Path target = directory.resolve("2026-12-11-23-25.zip");
        assertThrows(
                IOException.class,
                () -> BackupService.publishBackup(target, output -> {
                    writeEntry(output, "/profile.db", PROFILE);
                    BackupService.publishBackup(target, winner -> writeEntry(winner, "/block-storage.db", BLOCKS));
                }));
        assertFiles(List.of(target));
        try (var archive = new ZipFile(target.toFile())) {
            assertEquals(1, archive.size());
            assertEntry(archive, "/block-storage.db", BLOCKS);
        }
    }

    @Test
    void filesystemWithoutHardLinksPreservesCompletedFileOnCollision() throws Exception {
        try (var fs = FileSystems.newFileSystem(directory.resolve("store.zip"), Map.of("create", "true"))) {
            Path partial = fs.getPath("/backup.part");
            Path target = fs.getPath("/backup.zip");
            Files.write(partial, PROFILE);
            assertThrows(UnsupportedOperationException.class, () -> Files.createLink(target, partial));
            BackupService.publishClosedArchive(partial, target);
            assertFalse(Files.exists(partial));
            assertArrayEquals(PROFILE, Files.readAllBytes(target));

            Files.write(partial, BLOCKS);
            assertThrows(IOException.class, () -> BackupService.publishClosedArchive(partial, target));
            assertArrayEquals(PROFILE, Files.readAllBytes(target));
        }
    }

    private static void writeEntry(ZipOutputStream output, String name, byte[] bytes) throws IOException {
        output.putNextEntry(new ZipEntry(name));
        output.write(bytes);
        output.closeEntry();
    }

    private static void assertEntry(ZipFile archive, String name, byte[] bytes) throws IOException {
        try (var input = archive.getInputStream(archive.getEntry(name))) {
            assertArrayEquals(bytes, input.readAllBytes());
        }
    }

    private void assertFiles(List<Path> expected) throws IOException {
        try (var files = Files.list(directory)) {
            assertEquals(expected, files.toList());
        }
    }
}
