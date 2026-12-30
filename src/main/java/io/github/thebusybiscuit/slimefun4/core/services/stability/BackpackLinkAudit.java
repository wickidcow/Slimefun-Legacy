package io.github.thebusybiscuit.slimefun4.core.services.stability;

import com.xzavier0722.mc.plugin.slimefun4.storage.adapter.StorageRecoveryReader.LinkVisitor;
import com.xzavier0722.mc.plugin.slimefun4.storage.adapter.StorageRecoveryReader.Report;
import com.xzavier0722.mc.plugin.slimefun4.storage.adapter.StorageRecoveryReader.SlotKind;
import com.xzavier0722.mc.plugin.slimefun4.storage.util.Ie2DisplayCheck;
import com.xzavier0722.mc.plugin.slimefun4.storage.util.ItemStackDataCodec;
import io.github.thebusybiscuit.slimefun4.api.player.PlayerBackpack;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.bukkit.NamespacedKey;
import org.bukkit.block.Container;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.BlockStateMeta;
import org.bukkit.inventory.meta.BundleMeta;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.persistence.PersistentDataType;

/** One sequential, read-only pass over saved links. Never resolve a PlayerBackpack or register a live inventory. */
public final class BackpackLinkAudit implements LinkVisitor {
    private static final NamespacedKey SF_ITEM = new NamespacedKey("slimefun", "slimefun_item");
    private static final NamespacedKey ID = new NamespacedKey("slimefun", "b_uuid");
    private static final NamespacedKey OWNER = new NamespacedKey("slimefun", "owner_uuid");
    private static final int MAX_LAYERS = 4;
    private final Map<String, String> owners = new HashMap<>();
    private final Map<String, String> legacy = new HashMap<>();
    private final Map<String, Set<String>> children = new HashMap<>();
    private final Map<String, String> sources = new HashMap<>();
    private final List<String> examples = new ArrayList<>();
    private long slots;
    private long references;
    private long findings;
    private int remaining;

    public record Summary(Report report, long references, int layers) {}

    @Override
    public void profile(String id, String owner, int number) {
        if (!canonical(id) || !canonical(owner) || number < 0) {
            unverifiedProfile(id, owner, number);
            return;
        }
        if (owners.putIfAbsent(id, owner) != null) {
            owners.put(id, "");
            flag("ambiguous backpack profile " + id);
        }
        String key = owner + ":" + number;
        if (legacy.putIfAbsent(key, id) != null) {
            legacy.put(key, "");
            flag("ambiguous legacy number " + key);
        }
    }

    @Override
    public void unverifiedProfile(String id, String owner, int number) {
        // Even an unusable row can make an otherwise valid UUID or historical number ambiguous.
        if (canonical(id)) owners.put(id, "");
        if (canonical(owner) && number >= 0) legacy.put(owner + ":" + number, "");
        flag("invalid backpack profile " + id);
    }

    @Override
    public void slot(String parent, int slot, SlotKind kind, long reserve, byte[] bytes) {
        slots++;
        String source = parent + " slot " + slot;
        if (bytes == null || bytes.length == 0) {
            flag("empty or oversized row at " + source);
            return;
        }
        try {
            // Read native and text-wrapped native data. Do not run legacy Java object streams during a link scan.
            if (ItemStackDataCodec.isLegacy(bytes)) {
                bytes = Base64.getMimeDecoder().decode(bytes);
                if (bytes.length == 0 || ItemStackDataCodec.isLegacy(bytes)) {
                    flag("unverified legacy row at " + source);
                    return;
                }
            }
            var stack = ItemStackDataCodec.deserialize(bytes);
            if (stack == null || stack.getType().isAir() || stack.getAmount() <= 0) {
                flag("invalid saved stack at " + source);
                return;
            }
            inspectSlot(stack, parent, slot, kind, reserve, source);
        } catch (Exception | LinkageError unreadable) {
            flag("unreadable row at " + source);
        }
    }

    void inspectSlot(ItemStack stack, String parent, int slot, SlotKind kind, long reserve, String source) {
        if (kind == SlotKind.DISPLAY) {
            if (reserve < 0 || (slot == 13 && reserve > 0 && !Ie2DisplayCheck.valid(stack))) {
                flag("unverified storage display at " + source);
                reserve = -1;
            }
            // Only the ledger owns stock. A GUI stack may show an arbitrary amount.
            walk(stack, null, source, reserve, 0, slot == 13);
        } else if (kind == SlotKind.BUFFER && reserve < 0) {
            flag("ambiguous storage buffer at " + source);
            inspect(stack, null, source, -1);
        } else if (kind == SlotKind.BACKPACK && (!validProfile(parent) || reserve < 0 || slot < 0)) {
            flag((validProfile(parent) ? "unverified backpack slot at " : "orphaned backpack slot at ") + source);
            // Read identities, but never add a nesting edge or a second physical copy from an uncertain row.
            inspect(stack, null, source, -1);
        } else {
            inspect(stack, kind == SlotKind.BACKPACK ? parent : null, source, stack.getAmount());
        }
    }

    private boolean validProfile(String id) {
        return !owners.getOrDefault(id, "").isEmpty();
    }

    void inspect(ItemStack stack, String parent, String source, long copies) {
        walk(stack, parent, source, copies, 0, false);
    }

    private void walk(ItemStack stack, String parent, String source, long copies, int depth, boolean ie2Display) {
        if (depth == 0) remaining = 512;
        if (stack == null || stack.getType().isAir()) return;
        if (--remaining < 0) {
            if (remaining == -1) flag("nested item budget exceeded at " + source);
            return;
        }
        if (!stack.hasItemMeta()) return;
        var meta = stack.getItemMeta();
        // A private template outside the owning display can still identify a missing bag.
        // Its contents cannot establish physical copies or links, even with a mistyped marker.
        if (!ie2Display && meta.getPersistentDataContainer().has(ItemModelEnableExecutor.IE2_STORAGE_DISPLAY)) {
            flag("misplaced private IE2 display at " + source);
            copies = -1;
        }
        if (depth > 0 && copies == 1 && stack.getAmount() > 1) copies = stack.getAmount();
        link(meta, parent, source, copies);
        if (meta instanceof BundleMeta bundle && bundle.hasItems()) {
            if (depth == MAX_LAYERS) {
                flag("nested bundle beyond four levels at " + source);
                return;
            }
            int index = 0;
            for (var child : bundle.getItems()) {
                if (remaining < 0) break;
                walk(child, parent, source + "/" + index++, copies, depth + 1, false);
            }
        } else if (meta instanceof BlockStateMeta state
                && state.hasBlockState()
                && state.getBlockState() instanceof Container container) {
            if (DoctorPhysicalInventoryAccess.hasAttachedLootTable(container)) {
                flag("unresolved loot at " + source);
                return;
            }
            var inventory = container.getSnapshotInventory();
            if (depth == MAX_LAYERS) {
                if (!inventory.isEmpty()) flag("nested container beyond four levels at " + source);
                return;
            }
            for (int i = 0; remaining >= 0 && i < inventory.getSize(); i++) {
                walk(inventory.getItem(i), parent, source + "/" + i, copies, depth + 1, false);
            }
        }
    }

    /** An unrelated registered item may carry opaque historical UUID strings. Keep those fields untouched. */
    static String repairHold(PersistentDataContainer data) {
        if (!data.has(ID)) return null;
        if (data.has(SF_ITEM, PersistentDataType.STRING)) {
            var itemId = data.get(SF_ITEM, PersistentDataType.STRING);
            if (itemId != null && !itemId.contains("BACKPACK") && !itemId.equals("COOLER")) return null;
        }
        return identityProblem(data);
    }

    static boolean hasBindingKey(PersistentDataContainer data) {
        return data.has(ID) || data.has(OWNER);
    }

    private static String identityProblem(PersistentDataContainer data) {
        if (!data.has(ID)) return null;
        if (!data.has(ID, PersistentDataType.STRING) || !data.has(OWNER, PersistentDataType.STRING)) {
            return "incomplete or mistyped backpack identity";
        }
        if (!canonical(data.get(ID, PersistentDataType.STRING))
                || !canonical(data.get(OWNER, PersistentDataType.STRING))) {
            return "invalid backpack UUID";
        }
        return null;
    }

    private void link(ItemMeta meta, String parent, String source, long copies) {
        var data = meta.getPersistentDataContainer();
        var old = PlayerBackpack.getLegacyBackpackIdentity(meta);
        String target;
        if (data.has(ID)) {
            references++;
            String problem = identityProblem(data);
            if (problem != null) {
                flag(problem + " at " + source);
                return;
            }
            target = data.get(ID, PersistentDataType.STRING);
            String owner = data.get(OWNER, PersistentDataType.STRING);
            if (!validProfile(target)) {
                flag("missing profile " + target + " from " + source);
                return;
            }
            if (!owner.equals(owners.get(target))) {
                flag("owner mismatch for " + target + " at " + source);
                return;
            }
            if (old.isPresent() && !target.equals(legacy.get(old.get()))) {
                flag("conflicting legacy identity for " + target + " at " + source);
                return;
            }
        } else {
            if (old.isEmpty()) return;
            references++;
            target = legacy.get(old.get());
            if (target == null || !validProfile(target)) {
                flag("unresolved legacy backpack " + old.get() + " at " + source);
                return;
            }
            if (data.has(OWNER)
                    && (!data.has(OWNER, PersistentDataType.STRING)
                            || !owners.get(target).equals(data.get(OWNER, PersistentDataType.STRING)))) {
                flag("conflicting legacy owner at " + source);
                return;
            }
        }

        // Empty templates and unreadable reserves are identity evidence only. Never count a GUI item as stock.
        if (copies <= 0) return;
        if (copies > 1) flag("multiple copies of " + target + " at " + source);
        String previous = sources.putIfAbsent(target, source);
        if (previous != null) flag("repeated link " + target + " at " + previous + " and " + source);
        if (parent != null && validProfile(parent)) {
            children.computeIfAbsent(parent, unused -> new HashSet<>()).add(target);
        }
    }

    /** Process each edge once. A second parent must never hide a cycle or a longer path. */
    public Summary finish() {
        int layers = owners.values().stream().anyMatch(owner -> !owner.isEmpty()) ? 1 : 0;
        var incoming = new HashMap<String, Integer>();
        for (var links : children.values()) {
            for (var child : links) incoming.merge(child, 1, Integer::sum);
        }
        var queue = new ArrayDeque<String>();
        var levels = new HashMap<String, Integer>();
        for (var parent : children.keySet()) {
            if (!incoming.containsKey(parent)) queue.addLast(parent);
        }
        while (!queue.isEmpty()) {
            String parent = queue.removeFirst();
            int level = levels.getOrDefault(parent, 1);
            layers = Math.max(layers, Math.min(level, MAX_LAYERS));
            if (level > MAX_LAYERS) flag("backpack nesting exceeds four layers at " + parent);
            for (var child : children.getOrDefault(parent, Set.of())) {
                levels.merge(child, level + 1, Math::max);
                if (incoming.merge(child, -1, Integer::sum) == 0) queue.addLast(child);
            }
        }
        incoming.forEach((id, count) -> {
            if (count > 0) flag("backpack cycle or descendant at " + id);
        });
        return new Summary(new Report(slots, findings, examples), references, layers);
    }

    private static boolean canonical(String id) {
        try {
            return id != null && UUID.fromString(id).toString().equals(id);
        } catch (IllegalArgumentException invalid) {
            return false;
        }
    }

    private void flag(String problem) {
        findings++;
        if (examples.size() < 10) examples.add(problem);
    }
}
