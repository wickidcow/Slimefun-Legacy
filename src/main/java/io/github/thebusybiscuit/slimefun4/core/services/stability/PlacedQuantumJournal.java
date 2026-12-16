package io.github.thebusybiscuit.slimefun4.core.services.stability;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.function.BiConsumer;
import org.bukkit.inventory.ItemStack;

/** One detached set of Networks originals. Never infer physical stock from the reserve. */
final class PlacedQuantumJournal implements BiConsumer<String, ItemStack> {
    private static final List<String> ROLES = List.of("template", "display", "output");
    private final List<Entry> originals = new ArrayList<>(ROLES.size());
    private boolean rejected;

    private record Entry(String key, ItemStack item) {}

    @Override
    public void accept(String key, ItemStack item) {
        if (rejected || originals.size() == ROLES.size() || key == null || item == null) {
            rejected = true;
            return;
        }
        originals.add(new Entry(key, item.clone()));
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
            if (output.getAmount() <= 0
                    || output.getAmount() > output.getMaxStackSize()
                    || !PortableQuantumUpdate.exact(template, output.asQuantity(1))) return false;
        }
        for (int i = 0; i < originals.size(); i++) {
            var entry = originals.get(i);
            batch.stage(i, "PLACED_QUANTUM:" + block + ":" + entry.key(), entry.item());
        }
        return true;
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
