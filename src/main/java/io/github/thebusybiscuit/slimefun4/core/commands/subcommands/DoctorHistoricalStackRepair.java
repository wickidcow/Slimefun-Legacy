package io.github.thebusybiscuit.slimefun4.core.commands.subcommands;

import io.github.thebusybiscuit.slimefun4.api.items.SlimefunItem;
import io.github.thebusybiscuit.slimefun4.implementation.Slimefun;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer;
import org.bukkit.NamespacedKey;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataType;

/**
 * Opt-in single held-stack repair of presentation-only historical differences.
 * Does not iterate saved inventories, modify templates or loosen item matching.
 */
final class DoctorHistoricalStackRepair {

    private static final long PLAN_TTL_MILLIS = 5L * 60L * 1000L;
    private static final NamespacedKey SLIMEFUN_ID_KEY = new NamespacedKey("slimefun", "slimefun_item");
    private static final String STATIC_LORE_ITEM = "CARBONADO";
    private static final int MAX_PLANS = 128;
    private static final int MAX_RESTORATIONS_PER_PLAYER = 32;
    private static final long MAX_BACKUP_BYTES = 16L * 1024L * 1024L;
    private static final Map<UUID, Plan> PLANS = new ConcurrentHashMap<>();
    // Track independent recent repairs by the complete repaired item fingerprint.
    private static final Map<UUID, Map<String, Restoration>> RESTORATIONS = new ConcurrentHashMap<>();

    private DoctorHistoricalStackRepair() {}

    static void run(Slimefun plugin, CommandSender sender, String[] args) {
        if (!(sender instanceof Player player)) {
            send(sender, "&cHistorical item repair requires a player holding both item versions.");
            return;
        }

        long now = System.currentTimeMillis();
        PLANS.entrySet().removeIf(entry -> entry.getValue().expiresAt() < now);
        RESTORATIONS.forEach((playerId, records) -> {
            records.entrySet().removeIf(entry -> entry.getValue().expiresAt() < now);
            if (records.isEmpty()) {
                RESTORATIONS.remove(playerId, records);
            }
        });

        String action = args.length > 3 ? args[3].toLowerCase(java.util.Locale.ROOT) : "help";
        switch (action) {
            case "scan" -> {
                boolean staticLore = args.length == 5 && args[4].equalsIgnoreCase("static-lore");
                if (args.length > 4 && !staticLore) {
                    send(player, "&eUsage: /sf doctor identity repair scan [static-lore]");
                } else if (staticLore && !player.isOp()) {
                    send(player, "&cStatic-lore recovery requires a server operator.");
                } else {
                    scan(player, now, staticLore);
                }
            }
            case "confirm" -> confirm(plugin, player, now, args.length == 5 && args[4].equalsIgnoreCase("static-lore"));
            case "verify" -> {
                if (args.length == 5) {
                    verifySavedBackup(plugin, player, args[4], false);
                } else {
                    send(sender, "&eUsage: /sf doctor identity repair verify <backup-uuid>");
                }
            }
            case "rollback" -> {
                if (args.length == 5 && args[4].equalsIgnoreCase("confirm")) {
                    rollback(plugin, player, now);
                } else if (args.length == 6 && args[5].equalsIgnoreCase("confirm")) {
                    verifySavedBackup(plugin, player, args[4], true);
                } else {
                    send(sender, "&eUsage: /sf doctor identity repair rollback confirm");
                    send(sender, "&eAfter restart: /sf doctor identity repair rollback <backup-uuid> confirm");
                }
            }
            default -> {
                send(sender, "&eHistorical styling repair is opt-in, one held stack at a time.");
                send(sender, "&eHold the OLD item in your main hand, a matching NEW item in your offhand.");
                send(sender, "&eRun /sf doctor identity repair scan then /sf doctor identity repair confirm.");
                send(sender, "&eAfter restart: /sf doctor identity repair verify <backup-uuid>.");
                send(sender, "&8Advanced, OP-only single-stack CARBONADO lore recovery:");
                send(sender, "&e/sf doctor identity repair scan static-lore");
                send(sender, "&e/sf doctor identity repair confirm static-lore");
                send(sender, "&cOnly blank-line layout may change; nonblank lore text must match exactly.");
                send(sender, "&cNo barrel, backpack, machine or other inventory is rewritten by this command.");
            }
        }
    }

    private static void scan(Player player, long now, boolean staticLore) {
        PLANS.remove(player.getUniqueId());
        if (PLANS.size() >= MAX_PLANS) {
            send(player, "&cToo many pending item repair scans. Try again after they expire.");
            return;
        }

        var pair = eligiblePair(player);
        if (pair == null) {
            send(player, "&cRepair refused: both hands must have the same registered Slimefun ID,");
            send(player, "&cand the offhand must match the current registered item template exactly.");
            return;
        }

        try {
            ItemStack candidate = prepare(pair.old(), pair.fresh(), pair.template(), staticLore);
            if (candidate == null) {
                send(player, "&eNo safe presentation-only repair is proven for these items.");
                send(player, "&eUse /sf doctor identity compare for read-only mismatch details.");
                return;
            }

            PLANS.put(
                    player.getUniqueId(),
                    new Plan(
                            fingerprint(pair.old()),
                            fingerprint(pair.fresh()),
                            fingerprint(pair.template()),
                            fingerprint(candidate),
                            now + PLAN_TTL_MILLIS,
                            staticLore));
            send(
                    player,
                    staticLore
                            ? "&eCARBONADO blank-lore preview: every nonblank lore line matches."
                            : "&aHistorical item preview passed: only Adventure name/lore presentation would change.");
            if (staticLore) {
                send(player, "&cOnly blank lore lines differ; original item byte backup is required.");
                send(player, "&cOnly the held CARBONADO stack can change; chests and shop records remain untouched.");
            }
            send(player, "&7Original amount: &e" + pair.old().getAmount() + " &7| New stack capacity unchanged.");
            send(player, "&7Item ID: &e" + pair.itemId() + " &7| PDC, model, skull and other metadata MATCH.");
            send(player, "&cMake a server backup first. This plan expires in five minutes.");
            send(player, "&eTo back up and convert only the main-hand stack:");
            send(
                    player,
                    staticLore
                            ? "&6/sf doctor identity repair confirm static-lore"
                            : "&6/sf doctor identity repair confirm");
        } catch (RuntimeException exception) {
            PLANS.remove(player.getUniqueId());
            send(player, "&cRepair preview cannot safely serialize these items. Nothing was changed.");
        }
    }

    private static void confirm(Slimefun plugin, Player player, long now, boolean staticLore) {
        Plan plan = PLANS.remove(player.getUniqueId());
        if (plan == null
                || plan.expiresAt() < now
                || plan.staticLore() != staticLore
                || (staticLore && !player.isOp())) {
            send(player, "&cNo matching repair preview or operator permission. Nothing changed.");
            return;
        }
        boolean backupVerified = false;
        try {
            HeldInventoryState before = captureHeldInventory(player.getInventory());
            var pair = eligiblePair(player);
            if (pair == null) {
                send(player, "&cItem registration or reference changed; no repair was made.");
                return;
            }
            ItemStack candidate = prepare(pair.old(), pair.fresh(), pair.template(), staticLore);
            if (candidate == null || !matches(plan, pair, candidate)) {
                send(player, "&cHeld item, amount, template or metadata changed since preview. No repair.");
                return;
            }
            requireUnchanged(before);
            // Identical repaired stacks cannot safely map to two different
            // historical originals. Refuse rather than pick an ambiguous backup.
            Map<String, Restoration> records =
                    RESTORATIONS.computeIfAbsent(player.getUniqueId(), ignored -> new ConcurrentHashMap<>());
            if (records.containsKey(plan.repairedHash())) {
                send(player, "&cA rollback for an identical repaired stack is already pending. No repair made.");
                return;
            }
            if (records.size() >= MAX_RESTORATIONS_PER_PLAYER) {
                send(player, "&cToo many active rollback records. Let one expire or undo it first.");
                return;
            }

            // Write and verify a full original native ItemStack snapshot BEFORE the first mutation.
            byte[] originalBytes = pair.old().serializeAsBytes();
            Path backup = backup(plugin.getDataFolder().toPath(), player.getUniqueId(), originalBytes);
            String backupName = backup.getFileName().toString();
            String ownerPrefix = player.getUniqueId().toString() + "-";
            UUID backupId = UUID.fromString(backupName.substring(ownerPrefix.length(), backupName.length() - 4));
            ItemStack original = readVerifiedBackup(plugin.getDataFolder().toPath(), player.getUniqueId(), backupId);
            if (!Arrays.equals(originalBytes, original.serializeAsBytes())
                    || original.getAmount() != pair.old().getAmount()
                    || !fingerprint(original).equals(plan.oldHash())) {
                send(player, "&cBackup readback did not preserve item identity. No repair was made.");
                return;
            }

            backupVerified = true;
            // Backup I/O and registration lookups cannot authorize a changed
            // player slot, offhand, selected hotbar position or template.
            requireUnchanged(before);
            requirePair(player, plan.oldHash(), plan.referenceHash(), plan.templateHash());
            byte[] written = writeHeld(
                    before,
                    candidate,
                    () -> requirePair(player, plan.repairedHash(), plan.referenceHash(), plan.templateHash()));

            Restoration saved = new Restoration(backupId, plan.oldHash(), plan.repairedHash(), now + PLAN_TTL_MILLIS);
            if (records.putIfAbsent(plan.repairedHash(), saved) != null) {
                restoreOwnWrite(before, written);
                send(player, "&cAn identical rollback was registered during confirmation; inspect the held stack.");
                send(player, "&cThe verified original backup remains on disk; foreign items are not overwritten.");
                return;
            }
            send(
                    player,
                    staticLore
                            ? "&aCARBONADO blank-line layout updated; original bytes and amount safely retained."
                            : "&aOnly the historical name/lore styling was updated; amount and functional data retained.");
            send(player, "&7Original serialized item saved under plugins/Slimefun/recovery/identity.");
            send(player, "&7Private rollback receipt: &e" + backupId);
            send(player, "&eUndo within five minutes while still holding this stack:");
            send(player, "&6/sf doctor identity repair rollback confirm");
            send(player, "&eAfter restart keep a fresh reference in the offhand and use:");
            send(player, "&6/sf doctor identity repair verify " + backupId);
        } catch (IOException | RuntimeException exception) {
            send(player, "&cRepair aborted due to backup or item verification failure.");
            if (backupVerified) {
                send(player, "&cVerified original backup is retained under Slimefun/recovery/identity.");
            } else {
                send(player, "&cNo verified disk backup was produced. Check your original stack before retrying.");
            }
        }
    }

    private static void rollback(Slimefun plugin, Player player, long now) {
        Map<String, Restoration> records = RESTORATIONS.get(player.getUniqueId());
        if (records == null || records.isEmpty()) {
            send(player, "&cNo recent repair can be rolled back in this session.");
            return;
        }
        try {
            HeldInventoryState before = captureHeldInventory(player.getInventory());
            ItemStack current = before.inventory().getItem(before.slot());
            String currentHash = fingerprint(current);
            Restoration restore = records.get(currentHash);
            if (restore == null || restore.expiresAt() < now) {
                send(player, "&cNo rollback matches the item in your main hand. Other backups remain available.");
                return;
            }
            ItemStack original =
                    readVerifiedBackup(plugin.getDataFolder().toPath(), player.getUniqueId(), restore.receipt());
            if (!fingerprint(original).equals(restore.originalHash())) {
                send(player, "&cOriginal backup failed verification. No change made.");
                return;
            }
            // Session rollback still needs only the exact repaired held item
            // and its verified original receipt, not a fresh offhand/template.
            writeHeld(before, original, () -> {});
            records.remove(currentHash, restore);
            if (records.isEmpty()) {
                RESTORATIONS.remove(player.getUniqueId(), records);
            }
            send(player, "&aOriginal historical item restored exactly from the saved backup.");
        } catch (IOException | RuntimeException exception) {
            send(player, "&cRollback failed. The original saved-item backup was not deleted.");
        }
    }

    /**
     * Deliberately explicit post-restart verification/rollback: the in-memory
     * five-minute plan is lost on reboot, but the original native item bytes
     * remain on disk. No automatic inventory search or restoration is allowed.
     */
    private static void verifySavedBackup(Slimefun plugin, Player player, String receiptText, boolean restore) {
        UUID receipt;
        try {
            receipt = UUID.fromString(receiptText);
        } catch (IllegalArgumentException exception) {
            send(player, "&cInvalid backup UUID. No item was changed.");
            return;
        }
        try {
            HeldInventoryState before = captureHeldInventory(player.getInventory());
            ItemStack original = readVerifiedBackup(plugin.getDataFolder().toPath(), player.getUniqueId(), receipt);
            Pair pair = eligiblePair(player);
            if (pair == null || !matchesSavedBackup(original, pair.old(), pair.fresh(), pair.template())) {
                send(player, "&cBackup and held item/reference do not match exactly; no change made.");
                send(player, "&eKeep the unchanged repaired stack in main hand and a fresh template in offhand.");
                return;
            }

            String repairedHash = fingerprint(pair.old());
            String referenceHash = fingerprint(pair.fresh());
            String templateHash = fingerprint(pair.template());
            requireUnchanged(before);
            requirePair(player, repairedHash, referenceHash, templateHash);
            requireUnchanged(before);

            if (!restore) {
                send(
                        player,
                        "&aOriginal backup verified after reload; candidate bytes, typed metadata and amount match.");
                send(player, "&7Only the original held-stack presentation differs; no item was changed.");
                send(player, "&eRestore on an isolated server clone only:");
                send(player, "&6/sf doctor identity repair rollback " + receipt + " confirm");
                return;
            }

            String originalHash = fingerprint(original);
            writeHeld(before, original, () -> requirePair(player, originalHash, referenceHash, templateHash));
            Map<String, Restoration> recent = RESTORATIONS.get(player.getUniqueId());
            if (recent != null) {
                Restoration saved = recent.get(repairedHash);
                if (saved != null && saved.receipt().equals(receipt)) {
                    recent.remove(repairedHash, saved);
                }
            }
            send(player, "&aOriginal item presentation and exact quantity restored from the verified backup.");
            send(player, "&7Backup remains on disk. No other inventory was modified.");
        } catch (IOException | RuntimeException exception) {
            send(
                    player,
                    restore
                            ? "&cReceipt rollback refused or interrupted. Inspect your inventory and retain the original backup."
                            : "&cBackup verification refused. Doctor did not write to your inventory.");
        }
    }

    /**
     * Owner-scoped receipt lookup, with no path strings supplied by callers and
     * no symlinks or oversized/unreadable serialized stacks accepted.
     */
    static ItemStack readVerifiedBackup(Path pluginFolder, UUID playerId, UUID receipt) throws IOException {
        Path recovery = pluginFolder.resolve("recovery");
        Path directory = recovery.resolve("identity");
        if (!Files.isDirectory(pluginFolder, LinkOption.NOFOLLOW_LINKS)
                || !Files.isDirectory(recovery, LinkOption.NOFOLLOW_LINKS)
                || !Files.isDirectory(directory, LinkOption.NOFOLLOW_LINKS)) {
            throw new IOException("Doctor identity backup folder is missing or redirected");
        }
        Path source = directory.resolve(playerId + "-" + receipt + ".bin");
        if (!Files.isRegularFile(source, LinkOption.NOFOLLOW_LINKS)) {
            throw new IOException("Doctor identity backup is not a regular file");
        }
        // Open the backing file once, refusing symlinks at open time. Size and
        // data must come from the same descriptor; never trust a prior
        // path-based size check followed by a separate unbounded read.
        byte[] data;
        try (FileChannel channel = FileChannel.open(source, StandardOpenOption.READ, LinkOption.NOFOLLOW_LINKS)) {
            long size = channel.size();
            if (size <= 0 || size > MAX_BACKUP_BYTES) {
                throw new IOException("Doctor identity backup is empty or oversized");
            }
            ByteBuffer bytes = ByteBuffer.allocate((int) size);
            while (bytes.hasRemaining()) {
                if (channel.read(bytes) <= 0) {
                    throw new IOException("Doctor identity backup ended or stalled during verification");
                }
            }
            if (channel.read(ByteBuffer.allocate(1)) != -1) {
                throw new IOException("Doctor identity backup grew during verification");
            }
            data = bytes.array();
        }
        try {
            ItemStack original = ItemStack.deserializeBytes(data);
            if (original.getType().isAir()
                    || original.getAmount() <= 0
                    || !Arrays.equals(data, original.serializeAsBytes())) {
                throw new IOException("Doctor identity backup failed exact native serialization");
            }
            return original;
        } catch (RuntimeException exception) {
            throw new IOException("Doctor identity backup cannot be deserialized safely", exception);
        }
    }

    /** Only exact original styling may be restored, never a different typed item. */
    static boolean matchesSavedBackup(ItemStack original, ItemStack held, ItemStack fresh, ItemStack template) {
        ItemStack candidate = prepare(original, fresh, template);
        if (candidate == null) {
            candidate = prepare(original, fresh, template, true);
        }
        return candidate != null
                && fingerprint(candidate).equals(fingerprint(held))
                && original.getAmount() == held.getAmount()
                && preservesNonPresentationBytes(original, held);
    }

    /**
     * Produces a detached candidate, or refuses if any functional field would
     * be lost. The replacement must be strictly stack-compatible with the
     * current registered template reference, never just visually equivalent.
     */
    static ItemStack prepare(ItemStack old, ItemStack fresh, ItemStack template) {
        return prepare(old, fresh, template, false);
    }

    /** OP-only, preview-bound special case; never called by bulk or automatic inventory repair. */
    static ItemStack prepareStaticLore(ItemStack old, ItemStack fresh, ItemStack template) {
        return prepare(old, fresh, template, true);
    }

    private static ItemStack prepare(ItemStack old, ItemStack fresh, ItemStack template, boolean staticLore) {
        if (old == null
                || fresh == null
                || template == null
                || old.getType().isAir()
                || fresh.getType().isAir()) {
            return null;
        }
        // A registered SlimefunItemStack is not a CraftItemStack. Comparing it
        // directly with a Paper inventory stack can throw ClassCastException.
        // Round-trip all three to verified native bytes BEFORE strict matching.
        ItemStack oldNative = nativeSnapshot(old);
        ItemStack freshNative = nativeSnapshot(fresh);
        ItemStack templateNative = nativeSnapshot(template);
        if (oldNative == null
                || freshNative == null
                || templateNative == null
                || oldNative.isSimilar(freshNative)
                || !freshNative.isSimilar(templateNative)
                || !sameNativeBytesIgnoringAmount(freshNative, templateNative)) {
            return null;
        }
        DoctorIdentityCommand.HistoricalPresentation presentation =
                DoctorIdentityCommand.inspectHistoricalPresentation(oldNative, freshNative);
        if (staticLore) {
            if (!eligibleStaticLore(oldNative, freshNative, templateNative, presentation)) {
                return null;
            }
        } else if (!presentation.candidate()) {
            return null;
        }
        ItemMeta referenceMeta = freshNative.getItemMeta();
        if (oldNative.getItemMeta() == null || referenceMeta == null) {
            return null;
        }
        oldNative.editMeta(meta -> {
            meta.displayName(referenceMeta.displayName());
            meta.lore(referenceMeta.lore());
        });
        // ItemStack.isSimilar is necessary for vanilla stacking but can ignore
        // opaque data components. After removing ONLY display name and lore from
        // both copies, the complete serialized bytes must still be identical.
        return oldNative.getAmount() == old.getAmount()
                        && oldNative.isSimilar(freshNative)
                        && sameNativeBytesIgnoringAmount(oldNative, freshNative)
                        && preservesNonPresentationBytes(old, oldNative)
                ? oldNative
                : null;
    }

    /**
     * Strictly one registered Slimefun core resource with an unchanged plain display
     * name and the same nonblank lore lines, differing ONLY in blank-line
     * placement. Unknown items, custom text, aliases, PDC changes, and custom
     * names are ineligible even in explicit static-lore mode.
     * The operator knowingly replaces the original lore only after preview and
     * an independently verified native-byte backup.
     */
    private static boolean eligibleStaticLore(
            ItemStack old,
            ItemStack fresh,
            ItemStack template,
            DoctorIdentityCommand.HistoricalPresentation presentation) {
        if (presentation.plainTextSame() || !presentation.nonPresentationSame()) {
            return false;
        }
        ItemMeta oldMeta = old.getItemMeta();
        ItemMeta freshMeta = fresh.getItemMeta();
        ItemMeta templateMeta = template.getItemMeta();
        if (oldMeta == null || freshMeta == null || templateMeta == null) {
            return false;
        }
        String oldId = oldMeta.getPersistentDataContainer().get(SLIMEFUN_ID_KEY, PersistentDataType.STRING);
        String freshId = freshMeta.getPersistentDataContainer().get(SLIMEFUN_ID_KEY, PersistentDataType.STRING);
        String templateId = templateMeta.getPersistentDataContainer().get(SLIMEFUN_ID_KEY, PersistentDataType.STRING);
        if (!STATIC_LORE_ITEM.equals(oldId) || !Objects.equals(oldId, freshId) || !Objects.equals(oldId, templateId)) {
            return false;
        }
        DoctorIdentityCommand.PlainPresentation parts = DoctorIdentityCommand.inspectPlainPresentation(old, fresh);
        return parts.nameSame() && !parts.loreSame() && DoctorIdentityCommand.sameNonblankPlainLore(old, fresh);
    }

    /**
     * Fail closed if updating visible text would change any other stored bytes,
     * including opaque future Minecraft or addon item components.
     */
    static boolean preservesNonPresentationBytes(ItemStack original, ItemStack repaired) {
        ItemStack oldCopy = nativeSnapshot(original);
        ItemStack repairedCopy = nativeSnapshot(repaired);
        if (oldCopy == null || repairedCopy == null) {
            return false;
        }
        oldCopy.editMeta(meta -> {
            meta.displayName(null);
            meta.lore(null);
        });
        repairedCopy.editMeta(meta -> {
            meta.displayName(null);
            meta.lore(null);
        });
        return Arrays.equals(oldCopy.serializeAsBytes(), repairedCopy.serializeAsBytes());
    }

    private record HeldInventoryState(PlayerInventory inventory, int slot, byte[][] slots) {}

    @FunctionalInterface
    private interface HeldValidation {
        void verify() throws IOException;
    }

    private static HeldInventoryState captureHeldInventory(PlayerInventory inventory) throws IOException {
        int slot = inventory.getHeldItemSlot();
        if (slot < 0 || slot >= 9) {
            throw new IOException("Unsupported selected player hotbar slot");
        }
        // Use the same conservative size/layout bounds as manual batch recovery.
        // Oversized or unstable inventories are refused without a write; legacy
        // receipt formats and the independent receipt-reader limit are unchanged.
        byte[][] slots = DoctorLiveInventoryRollback.snapshotHeldStorage(inventory, slot);
        if (inventory.getHeldItemSlot() != slot || slots[slot] == null) {
            throw new IOException("Selected player slot changed or became empty during capture");
        }
        return new HeldInventoryState(inventory, slot, slots);
    }

    private static void requireUnchanged(HeldInventoryState before) throws IOException {
        if (before.inventory().getHeldItemSlot() != before.slot()
                || !Arrays.deepEquals(
                        before.slots(),
                        DoctorLiveInventoryRollback.snapshotHeldStorage(before.inventory(), before.slot()))
                || before.inventory().getHeldItemSlot() != before.slot()) {
            throw new IOException("Player inventory or selected hotbar slot changed during held-item operation");
        }
    }

    private static void requirePair(Player player, String oldHash, String referenceHash, String templateHash)
            throws IOException {
        Pair actual = eligiblePair(player);
        if (actual == null
                || !oldHash.equals(fingerprint(actual.old()))
                || !referenceHash.equals(fingerprint(actual.fresh()))
                || !templateHash.equals(fingerprint(actual.template()))) {
            throw new IOException("Held item, offhand or registered template changed during held-item operation");
        }
    }

    private static byte[] writeHeld(HeldInventoryState before, ItemStack replacement, HeldValidation validation)
            throws IOException {
        ItemStack detached = nativeSnapshot(replacement);
        if (detached == null) {
            throw new IOException("Held-item replacement cannot retain its exact native bytes");
        }
        byte[] written = detached.serializeAsBytes();
        requireUnchanged(before);
        boolean attempted = false;
        try {
            attempted = true;
            // Bind the mutation to the original physical slot, not whichever
            // slot a callback may select while the write is in progress.
            before.inventory().setItem(before.slot(), detached);
            validation.verify();
            byte[][] observed = DoctorLiveInventoryRollback.snapshotHeldStorage(before.inventory(), before.slot());
            if (observed.length != before.slots().length || before.inventory().getHeldItemSlot() != before.slot()) {
                throw new IOException("Selected hotbar slot changed during held-item write");
            }
            for (int slot = 0; slot < before.slots().length; slot++) {
                byte[] expected = slot == before.slot() ? written : before.slots()[slot];
                if (!Arrays.equals(expected, observed[slot])) {
                    throw new IOException("Held-item write changed or failed to preserve player inventory bytes");
                }
            }
            return written;
        } catch (IOException | RuntimeException exception) {
            if (attempted) {
                restoreOwnWrite(before, written);
            }
            throw new IOException("Held-item operation interrupted; original receipt retained", exception);
        }
    }

    private static void restoreOwnWrite(HeldInventoryState before, byte[] written) {
        try {
            ItemStack observed = before.inventory().getItem(before.slot());
            if (observed != null && Arrays.equals(written, observed.serializeAsBytes())) {
                before.inventory().setItem(before.slot(), ItemStack.deserializeBytes(before.slots()[before.slot()]));
            }
        } catch (RuntimeException ignored) {
            // Never overwrite a foreign target. The independently verified
            // original receipt remains available for explicit recovery.
        }
    }

    private static Pair eligiblePair(Player player) {
        try {
            ItemStack old = player.getInventory().getItemInMainHand();
            ItemStack fresh = player.getInventory().getItemInOffHand();
            if (old.getType().isAir() || fresh.getType().isAir()) {
                return null;
            }
            SlimefunItem oldItem = SlimefunItem.getByItem(old);
            SlimefunItem newItem = SlimefunItem.getByItem(fresh);
            if (oldItem == null || oldItem != newItem || !Objects.equals(oldItem.getId(), newItem.getId())) {
                return null;
            }
            // The source may be an addon SlimefunItemStack subclass; never pass
            // it directly to CraftItemStack.isSimilar.
            ItemStack template = nativeSnapshot(oldItem.getItem());
            ItemStack freshNative = nativeSnapshot(fresh);
            return template != null
                            && freshNative != null
                            && freshNative.isSimilar(template)
                            && sameNativeBytesIgnoringAmount(freshNative, template)
                    ? new Pair(old, fresh, template, oldItem.getId())
                    : null;
        } catch (RuntimeException exception) {
            // Unknown addon/native serialization must not authorize any repair.
            return null;
        }
    }

    /**
     * Full native byte round trip, not ItemStack's polymorphic clone hook.
     * Reject snapshots which lose even a non-comparing serialized component.
     */
    private static ItemStack nativeSnapshot(ItemStack original) {
        try {
            byte[] bytes = original.serializeAsBytes();
            ItemStack copy = ItemStack.deserializeBytes(bytes);
            return original.getType() == copy.getType()
                            && original.getAmount() == copy.getAmount()
                            && Arrays.equals(bytes, copy.serializeAsBytes())
                    ? copy
                    : null;
        } catch (RuntimeException exception) {
            return null;
        }
    }

    /**
     * Bukkit similarity can ignore opaque future item components and the
     * original stack quantity. A safe repair must have the exact registered
     * source bytes after normalizing only the count, with zero mutation of
     * either player hand or the registered template.
     */
    static boolean sameNativeBytesIgnoringAmount(ItemStack first, ItemStack second) {
        ItemStack left = nativeSnapshot(first);
        ItemStack right = nativeSnapshot(second);
        if (left == null || right == null || left.getAmount() <= 0 || right.getAmount() <= 0) {
            return false;
        }
        left.setAmount(1);
        right.setAmount(1);
        return Arrays.equals(left.serializeAsBytes(), right.serializeAsBytes());
    }

    static String fingerprint(ItemStack item) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            digest.update(
                    ByteBuffer.allocate(Integer.BYTES).putInt(item.getAmount()).array());
            digest.update(item.serializeAsBytes());
            return HexFormat.of().formatHex(digest.digest());
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 must be present", exception);
        }
    }

    private static boolean matches(Plan plan, Pair pair, ItemStack candidate) {
        return plan.oldHash().equals(fingerprint(pair.old()))
                && plan.referenceHash().equals(fingerprint(pair.fresh()))
                && plan.templateHash().equals(fingerprint(pair.template()))
                && plan.repairedHash().equals(fingerprint(candidate));
    }

    static Path backup(Path pluginFolder, UUID playerId, byte[] originalBytes) throws IOException {
        if (originalBytes == null || originalBytes.length == 0 || originalBytes.length > MAX_BACKUP_BYTES) {
            throw new IOException("Doctor identity original bytes must be nonempty and bounded");
        }
        Path recovery = pluginFolder.resolve("recovery");
        Path directory = recovery.resolve("identity");
        // Backup paths are owner-controlled plugin storage. Refuse symlinked
        // components instead of silently writing original PDC outside this tree.
        if (!Files.isDirectory(pluginFolder, LinkOption.NOFOLLOW_LINKS)
                || (Files.exists(recovery, LinkOption.NOFOLLOW_LINKS)
                        && !Files.isDirectory(recovery, LinkOption.NOFOLLOW_LINKS))
                || (Files.exists(directory, LinkOption.NOFOLLOW_LINKS)
                        && !Files.isDirectory(directory, LinkOption.NOFOLLOW_LINKS))) {
            throw new IOException("Doctor identity backup path is not a real local directory");
        }
        Files.createDirectories(directory);
        if (!Files.isDirectory(recovery, LinkOption.NOFOLLOW_LINKS)
                || !Files.isDirectory(directory, LinkOption.NOFOLLOW_LINKS)) {
            throw new IOException("Doctor identity backup directory must not be a symlink");
        }
        Path destination = directory.resolve(playerId + "-" + UUID.randomUUID() + ".bin");
        // CREATE_NEW refuses overwrites; force() makes the original item bytes
        // durable before the held inventory is even considered for mutation.
        try (FileChannel channel = FileChannel.open(
                destination, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS)) {
            ByteBuffer bytes = ByteBuffer.wrap(originalBytes);
            while (bytes.hasRemaining()) {
                channel.write(bytes);
            }
            channel.force(true);
        }
        return destination;
    }

    private static void send(CommandSender sender, String text) {
        sender.sendMessage(LegacyComponentSerializer.legacyAmpersand().deserialize(text));
    }

    private record Pair(ItemStack old, ItemStack fresh, ItemStack template, String itemId) {}

    private record Plan(
            String oldHash,
            String referenceHash,
            String templateHash,
            String repairedHash,
            long expiresAt,
            boolean staticLore) {}

    private record Restoration(UUID receipt, String originalHash, String repairedHash, long expiresAt) {}
}
