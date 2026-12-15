package io.github.thebusybiscuit.slimefun4.core.config;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayDeque;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

/**
 * Bounded one-use proofs for dormant, cleanly saved burns. The file contains no items or energy.
 * Each record binds the exact rated payload to its original lineage and this directory's epoch.
 * Before the first restored tick, a worker destroys the matching proof and forces that change.
 * After an interrupted process only untouched records can cross a lineage change.
 */
final class FuelStandby {
    private static final int MAX = 65536;
    private static final int HEADER = 20;
    private static final int ROW = 80;
    private static final int MAGIC = 0x53465331;
    private static final int BATCH = 256;

    private record Proof(UUID origin, int offset) {}
    private record Claim(Proof proof, String hash, boolean publish, CompletableFuture<UUID> receipt) {}

    // Only a successfully revoked slot from this epoch can be reused. No index growth on ticks.
    private UUID epoch;
    private final Map<String, Proof> spent = new LinkedHashMap<>();

    private final Path path;
    private final Map<String, Proof> unused = new LinkedHashMap<>();
    private final Map<String, UUID> staged = new LinkedHashMap<>();
    private final Map<String, CompletableFuture<UUID>> claiming = new LinkedHashMap<>();
    private final ArrayDeque<Claim> pending = new ArrayDeque<>();
    private final ExecutorService writer = Executors.newSingleThreadExecutor(
            Thread.ofPlatform().daemon().name("Slimefun-Fuel-Standby").factory());
    private boolean running;
    private boolean closed;
    private volatile boolean failed;

    private FuelStandby(Path path) {
        this.path = path;
    }

    static FuelStandby open(Path path, UUID previous) throws IOException {
        var state = new FuelStandby(path);
        if (previous == null || Files.notExists(path)) return state;
        long length = Files.size(path);
        if (length < HEADER || length > HEADER + MAX * ROW || (length - HEADER) % ROW != 0) {
            throw new IOException("Invalid standby file size");
        }
        byte[] bytes = new byte[(int) length];
        try (var input = Files.newInputStream(path)) {
            if (input.readNBytes(bytes, 0, bytes.length) != bytes.length || input.read() != -1) {
                throw new IOException("Fuel standby changed during startup");
            }
        }
        var buffer = ByteBuffer.wrap(bytes);
        if (buffer.getInt() != MAGIC) throw new IOException("Unknown fuel standby format");
        var epoch = new UUID(buffer.getLong(), buffer.getLong());
        if (!previous.equals(epoch)) return state;
        state.epoch = epoch;
        while (buffer.hasRemaining()) {
            int offset = buffer.position();
            byte[] key = new byte[32];
            buffer.get(key);
            var origin = new UUID(buffer.getLong(), buffer.getLong());
            byte[] checksum = new byte[32];
            buffer.get(checksum);
            if (!MessageDigest.isEqual(checksum, digest(bytes, offset))) continue;
            if (state.unused.put(HexFormat.of().formatHex(key), new Proof(origin, offset)) != null) {
                throw new IOException("Duplicate standby proof");
            }
        }
        return state;
    }

    // Include the epoch and row position. A torn or copied row grants no authority.
    private static byte[] digest(byte[] bytes, int offset) {
        return digest(bytes, offset, bytes, offset);
    }

    private static byte[] digest(byte[] header, int offset, byte[] record, int start) {
        var md = sha256();
        md.update(header, 0, HEADER);
        md.update(ByteBuffer.allocate(4).putInt(offset).array());
        md.update(record, start, 48);
        return md.digest();
    }

    private static MessageDigest sha256() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException impossible) {
            throw new AssertionError(impossible);
        }
    }

    private static String key(String encoded) {
        return HexFormat.of().formatHex(sha256().digest(encoded.getBytes(StandardCharsets.UTF_8)));
    }

    synchronized void stage(String encoded, UUID current) {
        if (closed) throw new IllegalStateException("Standby already closed");
        if (staged.size() < MAX) staged.put(key(encoded), current);
    }

    synchronized CompletableFuture<UUID> claim(String encoded, UUID current) {
        if (closed || failed) throw new IllegalStateException("Fuel standby unavailable");
        if (encoded.length() > 3 * 1024 * 1024) throw new IllegalArgumentException("Oversized fuel payload");
        String hash = key(encoded);
        if (claiming.containsKey(hash)) throw new IllegalStateException("Restoration already pending");
        var proof = unused.remove(hash);
        // Legacy and same-session eviction snapshots still require the current lineage.
        if (proof == null) return CompletableFuture.completedFuture(current);
        return enqueue(proof, hash, false);
    }

    synchronized boolean canRenew(String previous, UUID current) {
        if (closed || failed || !current.equals(epoch)) return false;
        var proof = spent.get(key(previous));
        return proof != null && current.equals(proof.origin());
    }

    synchronized CompletableFuture<UUID> renew(String previous, String updated, UUID current) {
        if (closed || failed) throw new IllegalStateException("Fuel standby unavailable");
        if (previous.equals(updated) || !canRenew(previous, current)) return CompletableFuture.completedFuture(null);
        String hash = key(updated);
        if (claiming.containsKey(hash) || unused.containsKey(hash) || spent.containsKey(hash)) {
            throw new IllegalStateException("Repeated fuel checkpoint");
        }
        var proof = spent.remove(key(previous));
        if (proof == null) return CompletableFuture.completedFuture(null);
        return enqueue(new Proof(current, proof.offset()), hash, true);
    }

    private CompletableFuture<UUID> enqueue(Proof proof, String hash, boolean publish) {
        var receipt = new CompletableFuture<UUID>();
        claiming.put(hash, receipt);
        pending.addLast(new Claim(proof, hash, publish, receipt));
        if (!running) {
            running = true;
            writer.execute(this::drain);
        }
        return receipt.copy();
    }

    private void drain() {
        while (true) {
            var batch = new ArrayDeque<Claim>();
            synchronized (this) {
                if (pending.isEmpty()) {
                    running = false;
                    return;
                }
                while (!pending.isEmpty() && batch.size() < BATCH) batch.addLast(pending.removeFirst());
            }
            try (var out = FileChannel.open(path, StandardOpenOption.WRITE)) {
                for (var claim : batch) {
                    int offset = claim.proof().offset();
                    if (out.size() < offset + ROW) throw new IOException("Missing standby slot");
                    ByteBuffer change;
                    if (claim.publish()) {
                        byte[] header = ByteBuffer.allocate(HEADER).putInt(MAGIC)
                                .putLong(epoch.getMostSignificantBits()).putLong(epoch.getLeastSignificantBits()).array();
                        change = ByteBuffer.allocate(ROW);
                        change.put(HexFormat.of().parseHex(claim.hash()));
                        change.putLong(epoch.getMostSignificantBits()).putLong(epoch.getLeastSignificantBits());
                        change.put(digest(header, offset, change.array(), 0)).flip();
                        out.position(offset);
                    } else {
                        change = ByteBuffer.allocate(32);
                        out.position(offset + 48L);
                    }
                    while (change.hasRemaining()) out.write(change);
                }
                out.force(true);
            } catch (IOException | RuntimeException failure) {
                synchronized (this) {
                    failed = true;
                    batch.addAll(pending);
                    pending.clear();
                }
                batch.forEach(c -> c.receipt().completeExceptionally(failure));
                return;
            }
            synchronized (this) {
                for (var entry : batch) {
                    (entry.publish() ? unused : spent).put(entry.hash(), entry.proof());
                    claiming.remove(entry.hash());
                }
            }
            batch.forEach(c -> c.receipt().complete(c.proof().origin()));
        }
    }

    void finish(boolean clean, UUID epoch) throws IOException {
        synchronized (this) {
            closed = true;
            writer.shutdown();
        }
        try {
            if (!writer.awaitTermination(30, TimeUnit.SECONDS)) throw new IOException("Standby drain timed out");
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new IOException(interrupted);
        }
        if (failed) throw new IOException("Standby claim failure");
        if (!clean) return;
        for (var entry : unused.entrySet()) {
            if (staged.size() >= MAX) break;
            staged.putIfAbsent(entry.getKey(), entry.getValue().origin());
        }
        var buffer = ByteBuffer.allocate(HEADER + ROW * staged.size());
        buffer.putInt(MAGIC).putLong(epoch.getMostSignificantBits()).putLong(epoch.getLeastSignificantBits());
        for (var entry : staged.entrySet()) {
            int offset = buffer.position();
            var origin = entry.getValue();
            buffer.put(HexFormat.of().parseHex(entry.getKey()));
            buffer.putLong(origin.getMostSignificantBits()).putLong(origin.getLeastSignificantBits());
            buffer.put(digest(buffer.array(), offset));
        }
        Path temp = Files.createTempFile(path.getParent(), ".fuel-standby-", ".tmp");
        try {
            try (var out = FileChannel.open(temp, StandardOpenOption.WRITE)) {
                buffer.flip();
                while (buffer.hasRemaining()) out.write(buffer);
                out.force(true);
            }
            Files.move(temp, path, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } finally {
            Files.deleteIfExists(temp);
        }
    }
}
