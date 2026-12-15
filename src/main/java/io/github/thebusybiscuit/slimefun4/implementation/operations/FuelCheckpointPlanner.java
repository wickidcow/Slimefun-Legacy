package io.github.thebusybiscuit.slimefun4.implementation.operations;

import static com.xzavier0722.mc.plugin.slimefun4.storage.common.FuelCheckpointBatch.*;

import com.xzavier0722.mc.plugin.slimefun4.storage.common.FuelCheckpointBatch;
import com.xzavier0722.mc.plugin.slimefun4.storage.common.NetworkSettlementBatch;
import com.xzavier0722.mc.plugin.slimefun4.storage.util.ItemStackDataCodec;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import javax.annotation.Nullable;
import org.bukkit.inventory.ItemStack;

/**
 * Detached semantic plans for an ordinary native fuel generator with fixed
 * input/output slots. All calls require a quiesced owner, independently
 * selected current native recipe and an exact durable before-state.
 *
 * <p>This class never changes a menu, installs an operation, pays energy or
 * commits storage. The controller must fence the live generation and all old
 * writers, account for actual paid ticks, commit the immutable plan and
 * acknowledge it on the owning thread. No reactor-specific state is supported.
 */
public final class FuelCheckpointPlanner {
    private static final byte[] NATIVE_HEADER = {'S', 'F', '2', 0};
    private static final int MAX_ITEM_BYTES = 1024 * 1024;

    private FuelCheckpointPlanner() {}

    public record Machine(
            String worldName, UUID worldId, int x, int y, int z,
            String slimefunId, UUID generationId, boolean base64Values, int energyPerTick,
            List<Integer> inputs, List<Integer> outputs) {
        public Machine {
            Objects.requireNonNull(worldName);
            Objects.requireNonNull(worldId);
            Objects.requireNonNull(slimefunId);
            Objects.requireNonNull(generationId);
            if (worldName.isBlank() || worldName.indexOf(';') >= 0 || slimefunId.isBlank()) {
                throw invalid("invalid machine identity");
            }
            if (energyPerTick <= 0) {
                throw invalid("invalid independently observed production rate");
            }
            inputs = List.copyOf(inputs);
            outputs = List.copyOf(outputs);
            var occupied = new HashSet<Integer>();
            for (var slots : List.of(inputs, outputs)) {
                for (int slot : slots) {
                    if (slot < 0 || slot >= 54 || !occupied.add(slot)) {
                        throw invalid("invalid or overlapping machine slots");
                    }
                }
            }
            if (inputs.isEmpty()) {
                throw invalid("missing machine input slots");
            }
        }

        String location() {
            return worldName + ";" + x + ":" + y + ":" + z;
        }

        String chunk() {
            return worldName + ";" + (x >> 4) + ":" + (z >> 4);
        }

        FuelOperationCheckpoint.Owner owner(UUID operation) {
            return new FuelOperationCheckpoint.Owner(worldId, x, y, z, slimefunId, generationId, operation);
        }

        String encode(String value) {
            return base64Values
                    ? Base64.getEncoder().encodeToString(value.getBytes(StandardCharsets.UTF_8))
                    : value;
        }

        String decode(String value) {
            if (value == null) {
                throw invalid("missing reserved checkpoint value");
            }
            return base64Values
                    ? new String(Base64.getDecoder().decode(value), StandardCharsets.UTF_8)
                    : value;
        }
    }

    /**
     * Stage a native fuel admission, with an exact canonical ingredient debit
     * in one registered input slot and a fresh, independently assigned operation ID.
     * Do not burn a variant that only loosely matches the recipe.
     */
    public static FuelCheckpointBatch start(
            Machine machine, State before, UUID revision, UUID operationId, int inputSlot, FuelOperation recipe) {
        requireRecipe(recipe);
        Metadata old = metadata(machine, before);
        requireFreshRevision(machine, old, revision);
        Objects.requireNonNull(operationId, "operationId");
        if (old.operation() != null || operationId.equals(machine.generationId())
                || operationId.equals(revision) || operationId.equals(old.revision())
                || !machine.inputs().contains(inputSlot)) {
            throw invalid("invalid idle fuel admission");
        }
        var inventory = before.inventory();
        ItemStack input = nativeItem(inventory.get(inputSlot));
        ItemStack required = recipe.getIngredient();
        if (input == null || !input.isSimilar(required) || input.getAmount() < required.getAmount()) {
            throw invalid("exact recipe ingredient unavailable");
        }
        int remaining = input.getAmount() - required.getAmount();
        if (remaining == 0) {
            inventory.remove(inputSlot);
        } else {
            input.setAmount(remaining);
            inventory.put(inputSlot, nativeBytes(input));
        }
        // Admission must not consume fuel when its eventual result cannot fit
        // right now. Do not stage the result until a paid operation is finished.
        stageResult(machine, new HashMap<>(inventory), recipe.getResult());
        return next(machine, before, revision, operationId, old.charge(), recipe, inventory);
    }

    /**
     * Decode the current checkpoint using independently known owner, recipe
     * and charge. Returned operation is detached and may not be installed until
     * the owning controller admits it. Idle returns null, invalid data throws.
     */
    @Nullable
    public static FuelOperation restore(Machine machine, State state, FuelOperation recipe) {
        requireRecipe(recipe);
        Metadata saved = metadata(machine, state);
        if (saved.operation() == null) {
            return null;
        }
        FuelOperation restored = FuelOperationCheckpoint.restoreRated(
                machine.owner(saved.operation()), saved.charge(), machine.decode(state.data().get(CHECKPOINT)),
                machine.energyPerTick());
        requireSameRecipe(recipe, restored);
        return restored;
    }

    /** Prepare the storage claim only after matching the full native operation and inventory. */
    public static FuelCheckpointBatch claimRestore(Machine machine, State state, FuelOperation recipe) {
        if (restore(machine, state, recipe) == null) {
            throw invalid("cannot claim idle fuel");
        }
        restoreInventory(state);
        return FuelCheckpointBatch.claimRestore(
                machine.location(), machine.chunk(), machine.slimefunId(), state, machine.base64Values());
    }

    /**
     * Stage an already-paid progress boundary. The caller supplies an
     * independently observed number of paid ticks and actual committed charge;
     * this is not an energy calculation or a method for advancing fuel.
     * No inventory changes are authorized by a progress-only checkpoint.
     */
    public static FuelCheckpointBatch progress(
            Machine machine, State before, UUID revision, FuelOperation recipe,
            FuelOperation observed, int paidTicks, long committedCharge) {
        Metadata old = metadata(machine, before);
        requireFreshRevision(machine, old, revision);
        FuelOperation saved = restore(machine, before, recipe);
        if (saved == null || observed == null || paidTicks < 0 || committedCharge < 0L) {
            throw invalid("no active operation or invalid observed progress");
        }
        requireSameRecipe(recipe, observed);
        long expected = (long) saved.getProgress() + paidTicks;
        if (expected > saved.getTotalTicks() || observed.getProgress() != expected) {
            throw invalid("paid fuel progress does not match the checkpoint");
        }
        return next(machine, before, revision, old.operation(), committedCharge, observed, before.inventory());
    }

    /**
     * A prequalified ordinary receiver in the same world and storage encoding.
     * Keep the exact original SQL value for the transaction's comparison.
     * The owner must independently establish live capacity and generation.
     */
    public record ReceiverCredit(
            int x, int y, int z, String slimefunId, UUID generationId, String storedCharge, long capacity, long joules) {
        private NetworkSettlementBatch.ChargeChange plan(Machine source) {
            String raw = source.decode(storedCharge);
            if (!raw.matches("[0-9]+") || capacity <= 0 || joules <= 0) {
                throw invalid("expected a positive, bounded receiver credit");
            }
            long before = Long.parseLong(raw);
            if (before > capacity || joules > capacity - before) {
                throw invalid("insufficient receiver capacity");
            }
            String world = source.worldName() + ";";
            return new NetworkSettlementBatch.ChargeChange(
                    world + x + ":" + y + ":" + z, world + (x >> 4) + ":" + (z >> 4), slimefunId,
                    generationId, source.base64Values(), storedCharge, source.encode(Long.toString(before + joules)));
        }
    }

    /**
     * Bind an observed interval of fixed-rate production to its original restore
     * claim and to exact receiver deposits. The source buffer and all inventory
     * bytes stay unchanged. A finished operation still owes its separate result.
     *
     * <p>This is a detached plan, never permission to tick, pay or publish. The
     * controller must own all participants and independently observe generation,
     * progress and available capacity. Partial allocation, withdrawals, variable
     * rates and a second fuel source are outside this path.
     */
    public static NetworkSettlementBatch settleClaimedProduction(
            Machine machine, FuelCheckpointBatch claim, UUID revision, FuelOperation recipe,
            FuelOperation observed, int paidTicks, long generatedJoules, List<ReceiverCredit> credits) {
        if (!claim.after().isRestoreClaimed() || paidTicks <= 0
                || generatedJoules != (long) paidTicks * machine.energyPerTick()
                || credits.isEmpty() || credits.size() > NetworkSettlementBatch.MAX_ACCOUNTS) {
            throw invalid("expected exact claimed fixed-rate production");
        }
        uuid(machine.decode(claim.after().data().get(REVISION)));
        var accounts = new ArrayList<NetworkSettlementBatch.ChargeChange>(credits.size());
        for (var credit : credits) {
            accounts.add(credit.plan(machine));
        }
        // progress validates the original rated checkpoint, recipe, independently
        // counted ticks, observed operation and fresh revision before settlement.
        State saved = claim.before();
        restoreInventory(saved);
        var advanced = progress(machine, saved, revision, recipe, observed, paidTicks, metadata(machine, saved).charge());
        return new NetworkSettlementBatch(
                claim.settleRestore(advanced), machine.base64Values(), generatedJoules, 0L, accounts);
    }

    /**
     * Stage exactly one finished result and remove the persisted operation in
     * the same SQL transaction. Blocked or opaque output slots fail closed;
     * no world drop, refund, output discard or partial plan is produced.
     */
    public static FuelCheckpointBatch complete(
            Machine machine, State before, UUID revision, FuelOperation recipe) {
        Metadata old = metadata(machine, before);
        requireFreshRevision(machine, old, revision);
        FuelOperation saved = restore(machine, before, recipe);
        if (saved == null || !saved.isFinished()) {
            throw invalid("fuel operation not ready for completion");
        }
        var inventory = before.inventory();
        stageResult(machine, inventory, saved.getResult());
        return next(machine, before, revision, null, old.charge(), null, inventory);
    }

    private static FuelCheckpointBatch next(
            Machine machine, State before, UUID revision, @Nullable UUID operation,
            long charge, @Nullable FuelOperation fuel, Map<Integer, byte[]> inventory) {
        var data = new HashMap<>(before.data());
        data.put(REVISION, machine.encode(revision.toString()));
        if (metadata(machine, before).charge() != charge) {
            data.put(CHARGE, machine.encode(Long.toString(charge)));
        }
        if (operation == null) {
            data.remove(OPERATION);
            data.remove(CHECKPOINT);
        } else {
            data.put(OPERATION, machine.encode(operation.toString()));
            data.put(CHECKPOINT, machine.encode(FuelOperationCheckpoint.captureRated(
                    machine.owner(operation), charge, Objects.requireNonNull(fuel), machine.energyPerTick())));
        }
        return new FuelCheckpointBatch(
                machine.location(), machine.chunk(), machine.slimefunId(), before, new State(data, inventory));
    }

    private record Metadata(UUID revision, @Nullable UUID operation, long charge) {}

    private static Metadata metadata(Machine machine, State before) {
        Objects.requireNonNull(machine);
        Objects.requireNonNull(before);
        if (before.isRestoreClaimed()) {
            throw invalid("claimed fuel requires reconciliation with the original restore transaction");
        }
        var data = before.data();
        if (!machine.generationId().equals(uuid(machine.decode(data.get(GENERATION))))) {
            throw invalid("checkpoint generation mismatch");
        }
        UUID revision = uuid(machine.decode(data.get(REVISION)));
        UUID operation = data.containsKey(OPERATION) ? uuid(machine.decode(data.get(OPERATION))) : null;
        String charge = machine.decode(data.get(CHARGE));
        if (!charge.matches("[0-9]+") || revision.equals(machine.generationId())
                || (operation != null && (operation.equals(revision) || operation.equals(machine.generationId())))
                || (operation == null) != !data.containsKey(CHECKPOINT)) {
            throw invalid("inconsistent reserved metadata");
        }
        return new Metadata(revision, operation, Long.parseLong(charge));
    }

    private static UUID uuid(String value) {
        UUID parsed = UUID.fromString(value);
        if (!parsed.toString().equals(value)) {
            throw invalid("noncanonical checkpoint UUID");
        }
        return parsed;
    }

    private static void requireFreshRevision(Machine machine, Metadata old, UUID revision) {
        Objects.requireNonNull(revision, "revision");
        if (revision.equals(old.revision()) || revision.equals(old.operation())
                || revision.equals(machine.generationId())) {
            throw invalid("checkpoint requires a fresh revision");
        }
    }

    private static void requireRecipe(FuelOperation recipe) {
        if (recipe == null || recipe.getClass() != FuelOperation.class || recipe.getProgress() != 0
                || recipe.getTotalTicks() <= 0) {
            throw invalid("expected a detached unstarted native recipe");
        }
        requireItem(recipe.getIngredient());
        if (recipe.getResult() != null) {
            requireItem(recipe.getResult());
        }
    }

    private static void requireSameRecipe(FuelOperation recipe, FuelOperation operation) {
        requireRecipe(recipe);
        if (operation.getClass() != FuelOperation.class || operation.getTotalTicks() != recipe.getTotalTicks()
                || !recipe.getIngredient().equals(operation.getIngredient())
                || !Objects.equals(recipe.getResult(), operation.getResult())
                || operation.getProgress() < 0 || operation.getProgress() > operation.getTotalTicks()) {
            throw invalid("checkpoint does not match the selected native recipe");
        }
    }

    private static void requireItem(ItemStack item) {
        if (item == null || item.getType().isAir() || item.getAmount() <= 0) {
            throw invalid("invalid native item");
        }
    }

    /** Decode a detached inventory before exposing any slot to a restoring owner. */
    public static ItemStack[] restoreInventory(State snapshot) {
        if (!snapshot.isProvisioned()) {
            throw invalid("untracked fuel inventory");
        }
        ItemStack[] contents = new ItemStack[54];
        snapshot.inventory().forEach((slot, bytes) -> {
            if (slot < 0 || slot >= contents.length) {
                throw invalid("fuel inventory slot out of bounds");
            }
            contents[slot] = nativeItem(bytes);
        });
        return contents;
    }

    @Nullable
    static ItemStack nativeItem(@Nullable byte[] bytes) {
        // Only an absent SQL row is empty. A present zero-byte BLOB is corrupt
        // and must not be treated as available output space or a matching empty slot.
        if (bytes == null) {
            return null;
        }
        if (bytes.length <= NATIVE_HEADER.length || bytes.length > MAX_ITEM_BYTES
                || !Arrays.equals(NATIVE_HEADER, 0, NATIVE_HEADER.length, bytes, 0, NATIVE_HEADER.length)) {
            throw invalid("slot requires a qualified current native item representation");
        }
        ItemStack item = ItemStack.deserializeBytes(Arrays.copyOfRange(bytes, NATIVE_HEADER.length, bytes.length));
        requireItem(item);
        return item;
    }

    private static byte[] nativeBytes(ItemStack item) {
        requireItem(item);
        byte[] bytes = ItemStackDataCodec.serialize(item);
        if (bytes.length > MAX_ITEM_BYTES) {
            throw invalid("staged item exceeds checkpoint bound");
        }
        return bytes;
    }

    private static void stageResult(Machine machine, Map<Integer, byte[]> inventory, @Nullable ItemStack result) {
        if (result == null) {
            return;
        }
        requireItem(result);
        int remaining = result.getAmount();
        int limit = Math.min(64, result.getMaxStackSize());
        if (limit <= 0) {
            throw invalid("invalid result stack limit");
        }
        // Fill compatible nonempty stacks before empty slots; only touch
        // registered output slots and preserve every unrelated byte array.
        var empty = new java.util.ArrayList<Integer>();
        for (int slot : machine.outputs()) {
            ItemStack existing = nativeItem(inventory.get(slot));
            if (existing == null) {
                empty.add(slot);
            } else if (existing.isSimilar(result) && remaining > 0) {
                int added = Math.min(remaining, Math.max(0, limit - existing.getAmount()));
                if (added > 0) {
                    existing.setAmount(existing.getAmount() + added);
                    inventory.put(slot, nativeBytes(existing));
                    remaining -= added;
                }
            }
        }
        for (int slot : empty) {
            if (remaining == 0) {
                break;
            }
            ItemStack inserted = result.clone();
            int added = Math.min(remaining, limit);
            inserted.setAmount(added);
            inventory.put(slot, nativeBytes(inserted));
            remaining -= added;
        }
        if (remaining != 0) {
            throw invalid("finished result cannot fit the registered output slots");
        }
    }

    private static IllegalArgumentException invalid(String detail) {
        return new IllegalArgumentException("Invalid fuel checkpoint transition: " + detail);
    }
}
