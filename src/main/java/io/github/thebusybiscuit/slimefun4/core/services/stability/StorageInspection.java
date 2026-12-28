package io.github.thebusybiscuit.slimefun4.core.services.stability;

import io.github.thebusybiscuit.slimefun4.api.items.ItemState;
import io.github.thebusybiscuit.slimefun4.api.items.SlimefunItem;
import io.github.thebusybiscuit.slimefun4.implementation.Slimefun;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;

/** One template per loaded owner. A virtual cargo offer is never an additional balance. */
final class StorageInspection {
    enum Kind {
        BARREL("Fluffy barrels"),
        DRAWER("BetterChests drawers"),
        IE("BetterChests IE units");

        final String label;

        Kind(String label) {
            this.label = label;
        }
    }

    private static final class Counts {
        long inspected, empty, different, candidates, updated, deferred;
        final List<String> samples = new ArrayList<>();
    }

    private final EnumMap<Kind, Counts> counts = new EnumMap<>(Kind.class);

    private boolean presentationReview;
    private final java.util.Set<String> modelSamples = new java.util.LinkedHashSet<>();
    private final List<String> quantumSamples = new ArrayList<>();
    private long modelUnreadable, modelDifferences, quantumMenus, quantumDifferences, quantumUnreadable;

    void startPresentationReview() {
        presentationReview = true;
    }

    private static boolean singularity(String id) {
        return id.startsWith("IE_") && id.endsWith("_SINGULARITY");
    }

    // Advice only. Never authorize a change from a mismatched number or a GUI's display amount.
    void observeModel(ItemStack item, String id) {
        if (!presentationReview || (!singularity(id) && !MobCardModels.isCard(id))) return;
        try {
            var definition = singularity(id) ? SlimefunItem.getById(id) : MobCardModels.resolve(item, id);
            if (definition == null
                    || definition.getState() != ItemState.ENABLED
                    || (singularity(id) && !id.equals(definition.getId()))) {
                synchronized (this) {
                    modelUnreadable++;
                }
                return;
            }
            String modelId = definition.getId();
            int target = Slimefun.getItemTextureService().getModelData(modelId);
            if (target <= 0) return;
            var values = item.getItemMeta().getCustomModelDataComponent().getFloats();
            if (!values.isEmpty() && values.getFirst() == (float) target) return;
            synchronized (this) {
                modelDifferences++;
                if (modelSamples.size() < 4)
                    modelSamples.add(modelId + " " + (values.isEmpty() ? "missing" : values.getFirst())
                            + " / configured " + target);
            }
        } catch (RuntimeException | LinkageError unavailable) {
            synchronized (this) {
                modelUnreadable++;
            }
        }
    }

    // Read only a loaded Quantum menu on its owner's thread. Slot 4 contains extra status lore.
    // Only the output is a physical stack. No cache, reserve, input, or save path is touched.
    void observeQuantum(Inventory inventory, String location) {
        if (!presentationReview) return;
        try {
            var display = inventory.getItem(4);
            var output = inventory.getItem(7);
            String model = difference(display, false);
            String stack = difference(output, true);
            synchronized (this) {
                quantumMenus++;
                if (model != null || stack != null) {
                    quantumDifferences++;
                    if (quantumSamples.size() < 4)
                        quantumSamples.add(location
                                + (model == null ? "" : " display model " + model)
                                + (stack == null ? "" : " output x" + output.getAmount() + " metadata " + stack));
                }
            }
        } catch (RuntimeException | LinkageError unavailable) {
            synchronized (this) {
                quantumUnreadable++;
            }
        }
    }

    private static String difference(ItemStack item, boolean output) {
        if (item == null || item.getType().isAir()) return null;
        String id = Slimefun.getItemDataService().getItemData(item).orElse(null);
        if (id == null || !singularity(id)) return null;
        var definition = SlimefunItem.getById(id);
        if (definition == null || definition.getState() != ItemState.ENABLED || !id.equals(definition.getId()))
            return null;
        ItemStack template = definition.getItem();
        boolean same = template.getType() == item.getType()
                && template.getItemMeta()
                        .getCustomModelDataComponent()
                        .getFloats()
                        .equals(item.getItemMeta().getCustomModelDataComponent().getFloats())
                && (!output || (template.isSimilar(item) && item.isSimilar(template)));
        return same ? null : id;
    }

    private Counts forKind(Kind kind) {
        return counts.computeIfAbsent(kind, ignored -> new Counts());
    }

    synchronized void empty(Kind kind) {
        forKind(kind).empty++;
    }

    synchronized void inspect(Kind kind, String where, String id, long quantity, boolean different, boolean candidate) {
        var c = forKind(kind);
        c.inspected++;
        if (candidate) c.candidates++;
        if (different) {
            c.different++;
            if (c.samples.size() < 4)
                c.samples.add(where + " " + id + " x" + quantity + (candidate ? " (review)" : " (protected)"));
        }
    }

    synchronized void defer(Kind kind, String where, String reason) {
        var c = forKind(kind);
        c.deferred++;
        if (c.samples.size() < 4) c.samples.add(where + " deferred (" + reason + ")");
    }

    synchronized void saved(Kind kind) {
        forKind(kind).updated++;
    }

    synchronized boolean hasCandidates() {
        return counts.values().stream().anyMatch(c -> c.candidates != 0);
    }

    synchronized List<String> summary() {
        List<String> lines = new ArrayList<>();
        counts.forEach((kind, c) -> {
            lines.add(kind.label + " (loaded) | templates " + c.inspected + " | empty " + c.empty
                    + " | different " + c.different + " | eligible " + c.candidates + " | saved " + c.updated
                    + " | deferred " + c.deferred + (kind == Kind.IE ? " | read-only" : ""));
            for (String sample : c.samples) lines.add(kind.label + " | " + sample);
        });
        if (modelUnreadable > 0) lines.add("IE2 model checks unavailable | " + modelUnreadable);
        if (modelDifferences > 0) {
            lines.add("IE2 cards and singularities with a different numeric model | " + modelDifferences);
            lines.addAll(modelSamples);
            lines.add(
                    "Name and lore repair leaves models alone. Preview eligible changes with /sf doctor rp sync scan.");
        }
        if (quantumMenus + quantumUnreadable > 0) {
            lines.add("Networks Quantum menus (read-only) | checked " + quantumMenus + " | IE2 singularity differences "
                    + quantumDifferences + " | unavailable " + quantumUnreadable);
            lines.addAll(quantumSamples);
            lines.add(
                    "Preview reserves with sf doctor update quantum bulk [world] in the console. This leaves physical outputs unchanged.");
        }
        return List.copyOf(lines);
    }
}
