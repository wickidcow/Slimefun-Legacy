package io.github.thebusybiscuit.slimefun4.core.services.stability;

import static io.papermc.paper.datacomponent.DataComponentTypes.CUSTOM_MODEL_DATA;
import static io.papermc.paper.datacomponent.DataComponentTypes.CUSTOM_NAME;
import static io.papermc.paper.datacomponent.DataComponentTypes.ITEM_NAME;
import static io.papermc.paper.datacomponent.DataComponentTypes.LORE;

import com.xzavier0722.mc.plugin.slimefun4.storage.controller.SlimefunBlockData;
import io.github.thebusybiscuit.slimefun4.api.items.SlimefunItem;
import io.papermc.paper.datacomponent.item.CustomModelData;
import java.io.IOException;
import java.lang.ref.WeakReference;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import me.mrCookieSlime.Slimefun.api.inventory.BlockMenu;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.TextComponent;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.NamespacedKey;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;
import org.bukkit.persistence.PersistentDataType;

/** A reviewed preview or an independent one-shot repair. Automatic runs never read an editable file. */
final class ServerItemUpdate {
    private static final NamespacedKey KEY = new NamespacedKey("slimefun", "slimefun_item");
    private final TreeMap<String, String> variants = new TreeMap<>();
    private final String token = UUID.randomUUID().toString().substring(0, 12);
    private final Path review;
    private long issued;
    private int size;
    private Set<String> approved;

    private final Set<String> automaticRules;

    ServerItemUpdate(Path directory) {
        this(directory, null);
    }

    private ServerItemUpdate(Path directory, Set<String> automaticRules) {
        this.automaticRules = automaticRules;
        review = directory.resolve("update-" + token + ".txt");
    }

    static ServerItemUpdate automatic(Path directory) throws IOException {
        try (var source = ServerItemUpdate.class.getResourceAsStream("/doctor-legacy-presentation.txt")) {
            if (source == null) throw new IOException("Missing bundled historical presentation rules");
            var lines = new String(source.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8)
                    .lines()
                    .toList();
            if (lines.isEmpty()) throw new IOException("Empty historical presentation rules");
            return new ServerItemUpdate(directory, Set.copyOf(lines));
        }
    }

    String ruleIdentity() {
        return String.join("\n", new java.util.TreeSet<>(automaticRules));
    }

    // No general language detection or arbitrary lore replacement. Only the packaged
    // historical text pair, or the same FluffyMachines capacity with an English suffix.
    boolean eligible(String id, List<String> before, List<String> after) {
        if (automaticRules == null || id.equals("TOME_OF_KNOWLEDGE_SHARING") || id.equals("DYNATECH_ANGEL_GEM"))
            return false;
        if (before.equals(after)) return true;
        if (automaticRules.contains(id + " " + before + " -> " + after)) return true;
        return switch (id) {
            case "AUTO_CRAFTING_TABLE",
                    "AUTO_ANCIENT_ALTAR",
                    "AUTO_TABLE_SAW",
                    "WATER_SPRINKLER",
                    "CRANK_GENERATOR",
                    "BACKPACK_UNLOADER",
                    "BACKPACK_LOADER",
                    "AUTO_ENHANCED_CRAFTING_TABLE",
                    "AUTO_MAGIC_WORKBENCH",
                    "AUTO_ARMOR_FORGE",
                    "ADVANCED_AUTO_DISENCHANTER",
                    "ELECTRIC_DUST_FABRICATOR",
                    "ELECTRIC_DUST_RECYCLER",
                    "SMART_FACTORY" -> bufferOnly(before, after);
            default -> false;
        };
    }

    private boolean bufferOnly(List<String> before, List<String> after) {
        if (before.size() != after.size()) return false;
        boolean seen = false;
        for (int i = 0; i < before.size(); i++) {
            String old = before.get(i);
            if (old.equals(after.get(i))) continue;
            String current = after.get(i);
            if (i < 2 || seen || !current.matches("\"⇨ ⚡ [0-9,.]+ J Buffer\"")) return false;
            String prefix = current.substring(0, current.length() - "Buffer\"".length());
            if (!old.startsWith(prefix)
                    || !old.endsWith("\"")
                    || old.length() <= prefix.length() + 1
                    || !automaticRules.contains(
                            "FLUFFY_BUFFER_SUFFIX " + old.substring(prefix.length(), old.length() - 1))) return false;
            seen = true;
        }
        return seen;
    }

    // A review can wait for 30 minutes. Never keep an unloaded block or its inventory alive for it.
    private record StorageReview(
            String fingerprint,
            long menuSequence,
            WeakReference<SlimefunBlockData> block,
            WeakReference<BlockMenu> menu,
            WeakReference<Inventory> inventory) {}

    private final TreeMap<String, StorageReview> storageSnapshots = new TreeMap<>();

    synchronized boolean acceptStorage(
            String identity,
            String snapshot,
            SlimefunBlockData block,
            BlockMenu menu,
            Inventory inventory,
            boolean repair) {
        if (automaticRules != null) return repair;
        if (repair) {
            if (approved == null) return false;
            // Consume even a mismatch. Identical stock at the same coordinates can belong to a new owner.
            var prior = storageSnapshots.remove(identity);
            return prior != null
                    && block != null
                    && prior.block.refersTo(block)
                    && menu != null
                    && prior.menu.refersTo(menu)
                    && inventory != null
                    && prior.inventory.refersTo(inventory)
                    // A withdrawal and refill can restore identical bytes, even on a clean, saved menu.
                    && prior.menuSequence == menu.captureChangeSequence()
                    && prior.fingerprint.equals(snapshot);
        }
        if (issued != 0 || storageSnapshots.size() >= 4096) return false;
        var entry = new StorageReview(
                snapshot,
                menu.captureChangeSequence(),
                new WeakReference<>(block),
                new WeakReference<>(menu),
                new WeakReference<>(inventory));
        return storageSnapshots.putIfAbsent(identity, entry) == null;
    }

    synchronized boolean observe(String key, String description) {
        if (approved != null) return approved.contains(key);
        if (!variants.containsKey(key)) {
            if (variants.size() >= 4096 || size + description.length() > 1_000_000) return false;
            variants.put(key, description);
            size += description.length();
        }
        return true;
    }

    String publish() throws IOException {
        Files.createDirectories(review.getParent());
        var lines = new ArrayList<String>();
        lines.add(
                "# Keep YES for approved variants. Change NO to YES only for verified legacy wording. Preserve player renames.");
        variants.forEach(
                (key, value) -> lines.add(value.substring(0, 3).trim() + " " + key + " " + value.substring(3)));
        Files.write(review, lines, StandardOpenOption.CREATE_NEW);
        issued = System.nanoTime();
        return token;
    }

    Path review() {
        return review;
    }

    synchronized boolean authorize(String code) throws IOException {
        if (approved != null
                || issued == 0
                || !token.equals(code)
                || System.nanoTime() - issued > TimeUnit.MINUTES.toNanos(30)
                || Files.size(review) > 6_000_000) return false;
        Set<String> selected = new HashSet<>();
        Set<String> reviewed = new HashSet<>();
        for (String line : Files.readAllLines(review)) {
            if (line.startsWith("#") || line.isBlank()) continue;
            boolean accept = line.startsWith("YES ");
            if (!accept && !line.startsWith("NO ")) return false;
            int start = accept ? 4 : 3;
            int end = start + 64;
            if (line.length() <= end) return false;
            String key = line.substring(start, end);
            String description = variants.get(key);
            // A second decision for one variant makes the review ambiguous, regardless of line order.
            if (description == null
                    || !reviewed.add(key)
                    || !line.substring(end).equals(" " + description.substring(3))) return false;
            if (accept) selected.add(key);
        }
        if (selected.isEmpty()) return false;
        approved = Set.copyOf(selected);
        return true;
    }

    // Only reserved ChestMenuUtils identities. Unknown addon items stay visible in the conflict report.
    static boolean menuPlaceholder(String id) {
        return switch (id) {
            case "_UI_OUTPUT_SLOT", "_UI_INPUT_SLOT", "_UI_BACKGROUND" -> true;
            default -> false;
        };
    }

    static java.util.Map<String, Long> protectedCounts(ItemDoctorReport live, ItemDoctorReport saved) {
        var counts = new TreeMap<>(live.getItemModelConflictCounts());
        saved.getItemModelConflictCounts().forEach((reason, n) -> counts.merge(reason, n, Long::sum));
        return counts;
    }

    boolean inspect(ItemStack item, String id, ItemDoctorReport report, NumericPackRefreshPlan plan, boolean repair) {
        if (!id.matches("[A-Z0-9_]{1,120}") || !id.equals(id(item))) return conflict(report, "invalid identity");
        if (menuPlaceholder(id)) {
            report.menuPlaceholderSkipped();
            return false;
        }
        SlimefunItem registered = SlimefunItem.getById(id);
        if (registered == null || registered.isDisabled() || !id.equals(registered.getId()))
            return conflict(report, id + " (unavailable)");
        ItemStack template = registered.getItem();
        if (item.isSimilar(template) && template.isSimilar(item)) return false;
        if (item.getType() != template.getType()
                || item.getAmount() < 1
                || item.getAmount() > item.getMaxStackSize()
                || item.getAmount() > template.getMaxStackSize()
                || id.startsWith("DK2_")
                || id.startsWith("IE_MOB_DATA_CARD")
                || id.contains("BACKPACK")
                || id.startsWith("NTW_REMOTE")
                || id.contains("QUANTUM_STORAGE")) return conflict(report, id + " (identity or private)");
        var old = item.asQuantity(1);
        var fresh = ItemStack.deserializeBytes(template.clone().serializeAsBytes());
        fresh.setAmount(1);
        var recipe = registered.getRecipeOutput();
        if (!id.equals(id(fresh))
                || recipe == null
                || !same(
                        fresh,
                        ItemStack.deserializeBytes(recipe.serializeAsBytes()).asQuantity(1)))
            return conflict(report, id + " (recipe)");
        if (same(old, fresh)) return false;
        boolean model = !Objects.equals(old.getData(CUSTOM_MODEL_DATA), fresh.getData(CUSTOM_MODEL_DATA));
        if (model
                && (old.isDataOverridden(CUSTOM_MODEL_DATA) && !old.hasData(CUSTOM_MODEL_DATA)
                        || !approvedModel(plan, id, old.getData(CUSTOM_MODEL_DATA), fresh.getData(CUSTOM_MODEL_DATA))))
            return conflict(report, id + " (model)");
        var projected = old.clone();
        projected.copyDataFrom(
                fresh,
                key -> key.equals(CUSTOM_NAME)
                        || key.equals(LORE)
                        || key.equals(ITEM_NAME)
                        || model && key.equals(CUSTOM_MODEL_DATA));
        if (!same(projected, fresh)) return conflict(report, id + " (other metadata)");
        var check = old.clone();
        if (!check.setItemMeta(projected.getItemMeta()) || !same(check, fresh))
            return conflict(report, id + " (round trip)");
        List<String> before = plain(old, fresh), after = plain(fresh, old);
        if (before.contains(null) || after.contains(null)) return conflict(report, id + " (rich text)");
        String description =
                (before.equals(after) ? "YES" : "NO ") + id + (model ? " model " : " ") + before + " -> " + after;
        if (description.length() > 8192) return conflict(report, id + " (long description)");
        if (automaticRules != null) {
            if (!eligible(id, before, after)) return conflict(report, id + " (unrecognized wording or dynamic state)");
        } else if (!observe(fingerprint(old, fresh), description)) return conflict(report, id + " (unapproved)");
        report.itemModelCandidateFound(id);
        if (!repair) return false;
        if (automaticRules == null && approved == null) {
            report.failure();
            return false;
        }
        return applyPresentation(item, check, fresh, report);
    }

    static boolean applyPresentation(ItemStack item, ItemStack check, ItemStack fresh, ItemDoctorReport report) {
        // Both the server sweep and Networks classify detached candidates here. Compare the actual
        // result with the independent, recipe-verified template at the historical stack count.
        int amount = item.getAmount();
        fresh.setAmount(amount);
        if (!item.setItemMeta(check.getItemMeta()) || item.getAmount() != amount || !same(item, fresh)) {
            report.failure();
            return false;
        }
        report.itemModelRepaired();
        report.stackRepaired();
        return true;
    }

    private static String fingerprint(ItemStack old, ItemStack fresh) {
        try {
            var digest = MessageDigest.getInstance("SHA-256");
            digest.update(old.serializeAsBytes());
            return HexFormat.of().formatHex(digest.digest(fresh.serializeAsBytes()));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private static boolean conflict(ItemDoctorReport report, String id) {
        report.itemModelConflictFound(id);
        return false;
    }

    private static String id(ItemStack stack) {
        var data = stack.getItemMeta().getPersistentDataContainer();
        return data.has(KEY, PersistentDataType.STRING) ? data.get(KEY, PersistentDataType.STRING) : null;
    }

    private static boolean same(ItemStack a, ItemStack b) {
        return a.isSimilar(b) && b.isSimilar(a) && Arrays.equals(a.serializeAsBytes(), b.serializeAsBytes());
    }

    private static boolean approvedModel(
            NumericPackRefreshPlan plan, String id, CustomModelData previous, CustomModelData target) {
        int value = plan.targets().getOrDefault(id, 0);
        if (value <= 0
                || target == null
                || target.floats().size() != 1
                || target.floats().getFirst() != (float) value) return false;
        if (previous == null)
            return target.colors().isEmpty()
                    && target.strings().isEmpty()
                    && target.flags().isEmpty();
        return previous.floats().size() == 1
                && plan.replaceable(id, previous.floats().getFirst())
                && previous.colors().equals(target.colors())
                && previous.strings().equals(target.strings())
                && previous.flags().equals(target.flags());
    }

    private List<String> plain(ItemStack stack, ItemStack other) {
        // Reviewed lore pairs include the canonical name. Resolve it even when name style already matches.
        boolean namedLore = automaticRules != null && !Objects.equals(stack.getData(LORE), other.getData(LORE));
        var rows = new ArrayList<String>();
        rows.add(
                !namedLore && Objects.equals(stack.getData(CUSTOM_NAME), other.getData(CUSTOM_NAME))
                        ? "="
                        : stack.hasData(CUSTOM_NAME) ? text(stack.getData(CUSTOM_NAME)) : "-");
        rows.add(
                Objects.equals(stack.getData(ITEM_NAME), other.getData(ITEM_NAME))
                        ? "="
                        : stack.hasData(ITEM_NAME) ? text(stack.getData(ITEM_NAME)) : "-");
        if (Objects.equals(stack.getData(LORE), other.getData(LORE))) rows.add("=");
        else if (stack.hasData(LORE)) for (var line : stack.getData(LORE).lines()) rows.add(text(line));
        return rows;
    }

    private static String text(Component component) {
        for (var part : component.iterable(net.kyori.adventure.text.ComponentIteratorType.DEPTH_FIRST)) {
            if (!(part instanceof TextComponent)
                    || part.clickEvent() != null
                    || part.hoverEvent() != null
                    || part.insertion() != null
                    || part.font() != null) return null;
        }
        String value = PlainTextComponentSerializer.plainText().serialize(component);
        if (value.codePoints()
                .anyMatch(c -> Character.isISOControl(c)
                        || Character.getType(c) == Character.FORMAT
                        || c == 8232
                        || c == 8233)) return null;
        return "\"" + value.replace("\\", "\\\\").replace("\"", "\\\"") + "\"";
    }
}
