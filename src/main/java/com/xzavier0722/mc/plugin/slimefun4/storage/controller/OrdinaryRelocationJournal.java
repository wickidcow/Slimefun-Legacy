package com.xzavier0722.mc.plugin.slimefun4.storage.controller;

import com.xzavier0722.mc.plugin.slimefun4.storage.common.OrdinaryRelocationIntent;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.UUID;

/** Durable pre-write intent evidence. Recovery scans never execute a database or world mutation. */
final class OrdinaryRelocationJournal {

    private static final int MAGIC = 0x5346524A;
    private static final int VERSION = 1;
    private static final int MAX_BYTES = 32 * 1024;
    private static final int DIGEST_BYTES = 32;

    private OrdinaryRelocationJournal() {}

    /**
     * An unforgeable-by-caller witness of a successfully forced, read-back journal entry.
     * Its existence does not prove endpoint ownership or permit world publication.
     */
    static final class PreparedIntent {
        private final Path file;
        private final OrdinaryRelocationIntent intent;

        private PreparedIntent(Path file, OrdinaryRelocationIntent intent) {
            this.file = file;
            this.intent = intent;
        }

        OrdinaryRelocationIntent intent() {
            return intent;
        }

        /** Read-only validation. A missing or changed entry must stop database execution. */
        void requireStillPresent() throws IOException {
            if (!intent.equals(read(file))) {
                throw new IOException("Relocation intent changed before database execution");
            }
        }
    }

    /** The caller must supply an existing private directory on a verified durable filesystem. */
    static PreparedIntent prepare(Path directory, OrdinaryRelocationIntent intent) throws IOException {
        requireDirectory(directory);
        byte[] body = encode(intent);
        Path destination = directory.resolve(intent.id() + ".intent");
        try (var channel = FileChannel.open(
                destination, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS)) {
            writeAll(channel, body);
            writeAll(channel, digest(body));
            channel.force(true);
        }
        // If directory durability cannot be established (including on some Windows providers),
        // keep the evidence and refuse admission. Do not proceed to SQL on this failure.
        try (var channel = FileChannel.open(directory, StandardOpenOption.READ, LinkOption.NOFOLLOW_LINKS)) {
            channel.force(true);
        }
        if (!intent.equals(read(destination))) throw new IOException("Relocation intent readback changed");
        return new PreparedIntent(destination, intent);
    }

    /** Any malformed, overlapping or unreadable intent fails the whole scan closed. */
    static List<OrdinaryRelocationIntent> pending(Path directory) throws IOException {
        requireDirectory(directory);
        var intents = new ArrayList<OrdinaryRelocationIntent>();
        var locations = new HashSet<String>();
        try (var files = Files.newDirectoryStream(directory, "*.intent")) {
            for (Path file : files) {
                var intent = read(file);
                if (!locations.add(intent.source()) || !locations.add(intent.target())) {
                    throw new IOException("Overlapping persisted relocation intents");
                }
                intents.add(intent);
            }
        }
        // No auto-expiry or deletion. Until a separately verified settlement protocol exists,
        // every intent represents a hold, even if a matching destination is observed after restart.
        return List.copyOf(intents);
    }

    private static OrdinaryRelocationIntent read(Path file) throws IOException {
        if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS))
            throw new IOException("Invalid relocation intent file");
        byte[] all;
        try (var channel = FileChannel.open(file, StandardOpenOption.READ, LinkOption.NOFOLLOW_LINKS)) {
            long size = channel.size();
            if (size <= DIGEST_BYTES || size > MAX_BYTES) throw new IOException("Invalid relocation intent length");
            var buffer = ByteBuffer.allocate((int) size);
            while (buffer.hasRemaining()) {
                if (channel.read(buffer) < 0) throw new IOException("Truncated relocation intent");
            }
            if (channel.read(ByteBuffer.allocate(1)) != -1) throw new IOException("Relocation intent grew during read");
            all = buffer.array();
        }
        byte[] body = Arrays.copyOf(all, all.length - DIGEST_BYTES);
        if (!MessageDigest.isEqual(digest(body), Arrays.copyOfRange(all, body.length, all.length))) {
            throw new IOException("Relocation intent checksum mismatch");
        }
        try (var in = new DataInputStream(new ByteArrayInputStream(body))) {
            if (in.readInt() != MAGIC || in.readInt() != VERSION)
                throw new IOException("Unknown relocation intent format");
            var id = new UUID(in.readLong(), in.readLong());
            var intent = new OrdinaryRelocationIntent(
                    id, in.readUTF(), in.readUTF(), in.readUTF(), in.readUTF(), in.readUTF(), in.readUTF());
            if (!file.getFileName().toString().equals(id + ".intent") || in.read() != -1) {
                throw new IOException("Relocation intent filename or contents do not match");
            }
            return intent;
        } catch (IllegalArgumentException malformed) {
            throw new IOException("Invalid relocation intent identity", malformed);
        }
    }

    private static byte[] encode(OrdinaryRelocationIntent intent) throws IOException {
        var bytes = new ByteArrayOutputStream();
        try (var out = new DataOutputStream(bytes)) {
            out.writeInt(MAGIC);
            out.writeInt(VERSION);
            out.writeLong(intent.id().getMostSignificantBits());
            out.writeLong(intent.id().getLeastSignificantBits());
            out.writeUTF(intent.source());
            out.writeUTF(intent.target());
            out.writeUTF(intent.sourceChunk());
            out.writeUTF(intent.targetChunk());
            out.writeUTF(intent.slimefunId());
            out.writeUTF(intent.childrenSha256());
        }
        if (bytes.size() + DIGEST_BYTES > MAX_BYTES) throw new IOException("Relocation intent is too large");
        return bytes.toByteArray();
    }

    private static void requireDirectory(Path directory) throws IOException {
        if (!Files.isDirectory(directory, LinkOption.NOFOLLOW_LINKS)) {
            throw new IOException("Private relocation journal directory is unavailable");
        }
    }

    private static byte[] digest(byte[] body) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(body);
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    private static void writeAll(FileChannel channel, byte[] bytes) throws IOException {
        var buffer = ByteBuffer.wrap(bytes);
        while (buffer.hasRemaining()) channel.write(buffer);
    }
}
