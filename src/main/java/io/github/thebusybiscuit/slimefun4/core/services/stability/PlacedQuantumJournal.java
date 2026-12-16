package io.github.thebusybiscuit.slimefun4.core.services.stability;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.function.BiConsumer;
import java.util.function.BooleanSupplier;
import org.bukkit.inventory.ItemStack;

/** One detached set of Networks originals. Never infer physical stock from the reserve. */
final class PlacedQuantumJournal implements BiConsumer<String, ItemStack> {
    // Same per-stack native image limit as the paired Networks bridge.
    private static final int MAX_IMAGE_BYTES = 32 * 1024;
    private static final List<String> ROLES = List.of("template", "display", "output");
    private final List<Entry> originals = new ArrayList<>(ROLES.size());
    private boolean rejected;

    private record Entry(String key, ItemStack item, byte[] image) {}

    @Override
    public void accept(String key, ItemStack item) {
        if (rejected || originals.size() == ROLES.size() || key == null || item == null) {
            rejected = true;
            return;
        }
        // The storage codec only proves a round trip of the copy. Keep the provider's
        // original native image as well, especially the paid count before normalization.
        byte[] image = item.serializeAsBytes();
        if (image.length == 0 || image.length > MAX_IMAGE_BYTES) {
            rejected = true;
            return;
        }
        // Freeze the provider buffer before clone or any subsequent callback can reuse it.
        image = image.clone();
        var copy = item.clone();
        if (copy == item || !ResourcePackModelExecutor.sameNumericSlot(item, copy)) {
            rejected = true;
            return;
        }
        for (var previous : originals) {
            if (previous.item() == copy || previous.item() == item) {
                rejected = true;
                return;
            }
        }
        originals.add(new Entry(key, copy, image));
    }

    boolean isEmpty() {
        return !rejected && originals.isEmpty();
    }

    boolean stage(NumericPhysicalJournal batch, String block, String tier, ItemStack authorized) throws IOException {
        if (rejected || originals.size() < 2 || !sameLedger(tier)) return false;
        var template = originals.getFirst().item();
        var display = originals.get(1).item();
        if (template.getAmount() != 1
                || !PortableQuantumUpdate.exact(authorized, template)
                || display.getAmount() != 1
                || display.getType() != template.getType()) return false;

        // Networks strips its own display status and checks the live slots under its cache lock.
        // Paid output may still be present at zero reserve. Only compare its per-item identity.
        if (originals.size() == 3) {
            var output = originals.getLast().item();
            // asQuantity clones the stack. A lossy clone could make different paid stock look
            // identical to the template even while the journal faithfully preserves the mismatch.
            if (output.getAmount() <= 0
                    || output.getAmount() > output.getMaxStackSize()
                    || !template.isSimilar(output)
                    || !ResourcePackModelExecutor.sameNumericMeta(template.getItemMeta(), output.getItemMeta(), 0)
                    || !PortableQuantumUpdate.exact(template, output.asQuantity(1))) return false;
        }
        // Unlike independent inventory slots, these rows cannot be split across ticks.
        // Never leave a sealable prefix on a budget veto or a later serialization failure.
        if (!batch.isEmpty()) return false;
        boolean complete = false;
        try {
            for (int i = 0; i < originals.size(); i++) {
                var entry = originals.get(i);
                // A later callback or quantity comparison may have changed a retained copy.
                if (!Arrays.equals(entry.image(), entry.item().serializeAsBytes())) return false;
                batch.stagePlaced(i, "PLACED_QUANTUM:" + block + ":" + entry.key(), entry.item(), entry.image());
                if (batch.full()) return false;
            }
            complete = true;
            return true;
        } catch (NumericPhysicalJournal.SlotChanged changed) {
            return false;
        } finally {
            if (!complete) batch.discard();
        }
    }

    /** Bind one sealed set of originals to the only action it may authorize. */
    static final class Publication {
        private final NumericPhysicalJournal.Pending pending;
        private final BooleanSupplier current;
        private final BooleanSupplier policy;
        private final BooleanSupplier apply;

        Publication(
                NumericPhysicalJournal batch, BooleanSupplier current, BooleanSupplier policy, BooleanSupplier apply) {
            this.pending = batch.seal();
            this.current = current;
            this.policy = policy;
            this.apply = apply;
        }

        // Worker thread. Only immutable journal rows are accessed here.
        NumericPhysicalJournal.Receipt force() throws IOException {
            return pending.force();
        }

        // Owner thread. Consume even on a veto. Model resolution can itself retire
        // the run or menu. Networks repeats the same guard under its cache lock.
        boolean publish(NumericPhysicalJournal.Receipt receipt) {
            pending.claim(receipt);
            return current.getAsBoolean() && policy.getAsBoolean() && current.getAsBoolean() && apply.getAsBoolean();
        }
    }

    private boolean sameLedger(String tier) {
        String[] fields = originals.getFirst().key().split(":", 5);
        if (fields.length != 5 || !("true".equals(fields[3]) || "false".equals(fields[3]))) return false;
        try {
            long reserve = Long.parseLong(fields[1]);
            long limit = Long.parseLong(fields[2]);
            if (reserve < 0 || limit <= 0 || reserve > limit) return false;
            String ledger = tier + ":" + reserve + ":" + limit + ":" + fields[3] + ":";
            for (int i = 0; i < originals.size(); i++) {
                if (!originals.get(i).key().equals(ledger + ROLES.get(i))) return false;
            }
            return true;
        } catch (NumberFormatException invalid) {
            return false;
        }
    }
}
