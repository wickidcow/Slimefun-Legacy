package io.github.thebusybiscuit.slimefun4.implementation.operations;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;
import java.util.Base64;
import java.util.Objects;
import java.util.UUID;
import javax.annotation.Nonnull;
import javax.annotation.Nullable;
import org.bukkit.inventory.ItemStack;

/**
 * Internal versioned payload for a native fuel operation checkpoint.
 *
 * <p>The caller must capture at a quiesced, owning-thread lifecycle boundary and
 * atomically associate the checkpoint with the independently persisted owner,
 * operation identity, inventory and energy state. This codec alone does not
 * authorize replay or install an operation, consume inventory, emit energy or
 * complete a byproduct. In particular, it does not establish crash durability.
 */
public final class FuelOperationCheckpoint {
    private static final int MAGIC = 0x53464643; // SFFC
    private static final int VERSION = 1;
    private static final int RATED_VERSION = 2;
    private static final int DIGEST_BYTES = 32;
    private static final int MAX_ID_CHARS = 512;
    private static final int MAX_ITEM_BYTES = 1024 * 1024;
    private static final int MAX_RECORD_BYTES = 2 * MAX_ITEM_BYTES + 8192;
    private static final int MAX_ENCODED_CHARS = 4 * ((MAX_RECORD_BYTES + 2) / 3);

    private FuelOperationCheckpoint() {}

    /**
     * Identity supplied by the persistence coordinator, never invented from
     * checkpoint contents at restore time. A location and item ID alone cannot
     * distinguish same-coordinate replacements or successive fuel cycles.
     */
    public record Owner(
            @Nonnull UUID worldId,
            int x,
            int y,
            int z,
            @Nonnull String slimefunId,
            @Nonnull UUID generationId,
            @Nonnull UUID operationId) {

        public Owner {
            Objects.requireNonNull(worldId, "worldId");
            Objects.requireNonNull(slimefunId, "slimefunId");
            Objects.requireNonNull(generationId, "generationId");
            Objects.requireNonNull(operationId, "operationId");
            if (slimefunId.isBlank() || slimefunId.length() > MAX_ID_CHARS) {
                throw invalid("invalid machine ID");
            }
        }
    }

    /**
     * Capture a detached version-one payload. Native item bytes preserve the
     * consumed ingredient and pending result, including metadata and quantity.
     * An unsupported operation subclass must not silently lose private state.
     *
     * @param owner independently managed lifecycle identity
     * @param charge committed stored energy at the same persistence boundary
     * @param operation the quiesced native operation
     * @return bounded Base64 checkpoint, including an integrity digest
     */
    @Nonnull
    public static String capture(@Nonnull Owner owner, long charge, @Nonnull FuelOperation operation) {
        return captureInternal(owner, charge, operation, 0);
    }

    /**
     * Capture a rate-bound checkpoint. The rate is observed independently
     * at the same quiesced boundary as the fuel and charge.
     */
    @Nonnull
    public static String captureRated(
            @Nonnull Owner owner, long charge, @Nonnull FuelOperation operation, int energyPerTick) {
        requireRate(energyPerTick);
        return captureInternal(owner, charge, operation, energyPerTick);
    }

    private static String captureInternal(Owner owner, long charge, FuelOperation operation, int energyPerTick) {
        Objects.requireNonNull(owner, "owner");
        Objects.requireNonNull(operation, "operation");
        if (operation.getClass() != FuelOperation.class) {
            throw invalid("unsupported fuel operation subtype");
        }
        int total = operation.getTotalTicks();
        int progress = operation.getProgress();
        validateState(charge, total, progress);
        byte[] ingredient = itemBytes(operation.getIngredient());
        ItemStack result = operation.getResult();
        byte[] byproduct = result == null ? new byte[0] : itemBytes(result);
        try {
            var bytes = new ByteArrayOutputStream();
            try (var out = new DataOutputStream(bytes)) {
                out.writeInt(MAGIC);
                out.writeByte(energyPerTick == 0 ? VERSION : RATED_VERSION);
                writeOwner(out, owner);
                out.writeLong(charge);
                out.writeInt(total);
                out.writeInt(progress);
                if (energyPerTick != 0) {
                    out.writeInt(energyPerTick);
                }
                writeItem(out, ingredient);
                writeItem(out, byproduct);
            }
            byte[] payload = bytes.toByteArray();
            byte[] digest = checksum(payload, payload.length);
            bytes.write(digest);
            if (bytes.size() > MAX_RECORD_BYTES) {
                throw invalid("checkpoint is too large");
            }
            return Base64.getEncoder().encodeToString(bytes.toByteArray());
        } catch (IOException failure) {
            throw new IllegalStateException("Could not encode fuel checkpoint", failure);
        }
    }

    /**
     * Validate and reconstruct a detached operation, without adding it to any
     * processor. Progress equal to total means finished awaiting completion,
     * not a new burn. The caller is responsible for transaction-backed,
     * exactly-once admission of the expected operation and result delivery.
     */
    @Nonnull
    public static FuelOperation restoreDetached(
            @Nonnull Owner expectedOwner, long expectedCharge, @Nonnull String encoded) {
        return restoreInternal(expectedOwner, expectedCharge, encoded, 0);
    }

    /**
     * Reconstruct only a rate-bound checkpoint matching the independently
     * observed current configuration. Version one is never implicitly upgraded.
     */
    @Nonnull
    public static FuelOperation restoreRated(
            @Nonnull Owner expectedOwner, long expectedCharge, @Nonnull String encoded, int expectedEnergyPerTick) {
        requireRate(expectedEnergyPerTick);
        return restoreInternal(expectedOwner, expectedCharge, encoded, expectedEnergyPerTick);
    }

    private static FuelOperation restoreInternal(
            Owner expectedOwner, long expectedCharge, String encoded, int expectedEnergyPerTick) {
        Objects.requireNonNull(expectedOwner, "expectedOwner");
        Objects.requireNonNull(encoded, "encoded");
        if (expectedCharge < 0L || encoded.isEmpty() || encoded.length() > MAX_ENCODED_CHARS) {
            throw invalid("invalid checkpoint size or expected charge");
        }

        byte[] bytes = Base64.getDecoder().decode(encoded);
        if (bytes.length <= DIGEST_BYTES || bytes.length > MAX_RECORD_BYTES) {
            throw invalid("invalid checkpoint size");
        }
        int payloadSize = bytes.length - DIGEST_BYTES;
        byte[] expectedDigest = Arrays.copyOfRange(bytes, payloadSize, bytes.length);
        if (!MessageDigest.isEqual(checksum(bytes, payloadSize), expectedDigest)) {
            throw invalid("checkpoint integrity mismatch");
        }
        try (var in = new DataInputStream(new ByteArrayInputStream(bytes, 0, payloadSize))) {
            if (in.readInt() != MAGIC || in.readUnsignedByte() != (expectedEnergyPerTick == 0 ? VERSION : RATED_VERSION)) {
                throw invalid("unsupported checkpoint format");
            }
            Owner owner = readOwner(in);
            if (!expectedOwner.equals(owner)) {
                throw invalid("checkpoint owner or operation mismatch");
            }
            long charge = in.readLong();
            int total = in.readInt();
            int progress = in.readInt();
            validateState(charge, total, progress);
            if (charge != expectedCharge) {
                throw invalid("checkpoint charge mismatch");
            }
            if (expectedEnergyPerTick != 0 && in.readInt() != expectedEnergyPerTick) {
                throw invalid("checkpoint production rate mismatch");
            }
            byte[] ingredient = readItem(in, false);
            byte[] result = readItem(in, true);
            if (in.available() != 0) {
                throw invalid("trailing checkpoint data");
            }

            // Only the modern Paper item codec. There is no object-stream,
            // historical Base64 fallback, reflection or unknown class loading.
            ItemStack input = decodeItem(ingredient);
            ItemStack byproduct = result.length == 0 ? null : decodeItem(result);
            var operation = new FuelOperation(input, byproduct, total);
            if (progress > 0) {
                operation.addProgress(progress);
            }
            return operation;
        } catch (IOException failure) {
            throw new IllegalArgumentException("Truncated or invalid fuel checkpoint", failure);
        }
    }

    private static void requireRate(int rate) {
        if (rate <= 0) {
            throw invalid("invalid fuel production rate");
        }
    }

    private static void validateState(long charge, int total, int progress) {
        if (charge < 0L || total <= 0 || progress < 0 || progress > total) {
            throw invalid("invalid fuel progress or charge");
        }
    }

    private static void writeOwner(DataOutputStream out, Owner owner) throws IOException {
        writeUuid(out, owner.worldId());
        out.writeInt(owner.x());
        out.writeInt(owner.y());
        out.writeInt(owner.z());
        out.writeUTF(owner.slimefunId());
        writeUuid(out, owner.generationId());
        writeUuid(out, owner.operationId());
    }

    private static Owner readOwner(DataInputStream in) throws IOException {
        return new Owner(readUuid(in), in.readInt(), in.readInt(), in.readInt(),
                in.readUTF(), readUuid(in), readUuid(in));
    }

    private static void writeUuid(DataOutputStream out, UUID uuid) throws IOException {
        out.writeLong(uuid.getMostSignificantBits());
        out.writeLong(uuid.getLeastSignificantBits());
    }

    private static UUID readUuid(DataInputStream in) throws IOException {
        return new UUID(in.readLong(), in.readLong());
    }

    private static void writeItem(DataOutputStream out, byte[] item) throws IOException {
        out.writeInt(item.length);
        out.write(item);
    }

    private static byte[] readItem(DataInputStream in, boolean optional) throws IOException {
        int size = in.readInt();
        if (size < 0 || (!optional && size == 0) || size > MAX_ITEM_BYTES || size > in.available()) {
            throw invalid("invalid checkpoint item size");
        }
        return in.readNBytes(size);
    }

    private static byte[] itemBytes(ItemStack item) {
        requireItem(item);
        byte[] bytes = item.serializeAsBytes();
        if (bytes.length == 0 || bytes.length > MAX_ITEM_BYTES) {
            throw invalid("invalid native item size");
        }
        return bytes;
    }

    private static ItemStack decodeItem(byte[] bytes) {
        ItemStack item = ItemStack.deserializeBytes(bytes);
        requireItem(item);
        return item;
    }

    private static void requireItem(@Nullable ItemStack item) {
        if (item == null || item.getType().isAir() || item.getAmount() <= 0) {
            throw invalid("empty checkpoint item");
        }
    }

    private static byte[] checksum(byte[] bytes, int size) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            digest.update(bytes, 0, size);
            return digest.digest();
        } catch (NoSuchAlgorithmException failure) {
            throw new IllegalStateException("SHA-256 unavailable", failure);
        }
    }

    private static IllegalArgumentException invalid(String detail) {
        return new IllegalArgumentException("Invalid fuel checkpoint: " + detail);
    }
}
