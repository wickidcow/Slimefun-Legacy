package io.github.wickidcow.validation;

import static io.github.wickidcow.validation.ResourcePackDoctorProbe.require;

import io.github.thebusybiscuit.slimefun4.api.items.SlimefunItem;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;
import net.kyori.adventure.text.format.TextDecoration;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;

/** Real connected-player batch commands; only called in the disposable native fixture. */
final class DoctorBatchPlayerProbe {
    private static final int[] TARGETS = {4, 17};

    private DoctorBatchPlayerProbe() {}

    static void verify(ResourcePackDoctorProbe plugin, Player player, boolean restart) throws Exception {
        require(Bukkit.isOwnedByCurrentRegion(player), "Batch fixture is not on the player owner");
        var inventory = player.getInventory();
        byte[][] saved = rawSlots(player);
        ItemStack[] savedTargets = Arrays.stream(TARGETS).mapToObj(slot -> {
            ItemStack item = inventory.getItem(slot);
            return item == null ? null : item.clone();
        }).toArray(ItemStack[]::new);
        Path evidence = plugin.getDataFolder().toPath();
        Path backups = Bukkit.getPluginManager().getPlugin("Slimefun")
                .getDataFolder().toPath().resolve("recovery/identity");
        var registered = SlimefunItem.getById("SMALL_URANIUM");
        require(registered != null, "Batch registered template missing");
        byte[] templateBytes = registered.getItem().serializeAsBytes();
        boolean wasOp = player.isOp();
        var permission = player.addAttachment(plugin, "slimefun.command.doctor", true);
        try {
            player.setOp(true);
            if (restart) {
                for (int slot : TARGETS) {
                    inventory.setItem(slot, ItemStack.deserializeBytes(
                            Files.readAllBytes(evidence.resolve("doctor-batch-updated-" + slot + ".bin"))));
                }
            } else {
                for (int index = 0; index < TARGETS.length; index++) {
                    ItemStack old = ItemStack.deserializeBytes(templateBytes);
                    old.setAmount(index == 0 ? 21 : 42);
                    var name = old.getItemMeta().displayName();
                    require(name != null, "Batch fixture display name missing");
                    var opposite = name.decoration(TextDecoration.BOLD) == TextDecoration.State.TRUE
                            ? TextDecoration.State.FALSE : TextDecoration.State.TRUE;
                    old.editMeta(meta -> meta.displayName(meta.displayName().decoration(TextDecoration.BOLD, opposite)));
                    inventory.setItem(TARGETS[index], old);
                }
            }
            byte[][] before = rawSlots(player);
            require(Arrays.deepEquals(before, rawSlots(player)), "Batch original inventory encoding changes on reread");
            int comparisonOnly = 0;
            for (int slot = 0; slot < before.length; slot++) {
                if (slot != TARGETS[0] && slot != TARGETS[1] && before[slot] != null
                        && !Arrays.equals(before[slot], ItemStack.deserializeBytes(before[slot]).serializeAsBytes())) {
                    comparisonOnly++;
                }
            }
            require(comparisonOnly > 0, "Missing genuine unrelated native compound-order witness");
            plugin.getLogger().info("IDENTITY_DOCTOR_BATCH_ORIGINAL_ENCODING_WITNESS count=" + comparisonOnly
                    + " restart=" + restart + " runtime=" + Bukkit.getVersion());

            if (!restart) {
                Set<Path> existing = receipts(backups);
                require(player.performCommand("sf doctor identity live scan"), "Batch scan command rejected");
                require(Arrays.deepEquals(before, rawSlots(player)) && receipts(backups).equals(existing),
                        "Batch preview changed native inventory or wrote receipts");
                require(player.performCommand("sf doctor identity live confirm"), "Batch confirm command rejected");
                byte[][] after = rawSlots(player);
                for (int index = 0; index < TARGETS.length; index++) {
                    int slot = TARGETS[index];
                    ItemStack current = inventory.getItem(slot);
                    require(current != null && current.getAmount() == (index == 0 ? 21 : 42)
                                    && current.isSimilar(ItemStack.deserializeBytes(templateBytes)),
                            "Batch confirmation did not repair selected native slot " + slot);
                    Files.write(evidence.resolve("doctor-batch-original-" + slot + ".bin"), before[slot]);
                    Files.write(evidence.resolve("doctor-batch-updated-" + slot + ".bin"), after[slot]);
                    List<Path> matching = receipts(backups).stream().filter(path -> {
                        try {
                            return !existing.contains(path) && Arrays.equals(before[slot], Files.readAllBytes(path));
                        } catch (Exception failure) {
                            throw new IllegalStateException(failure);
                        }
                    }).toList();
                    require(matching.size() == 1, "Missing exact unique batch receipt for slot " + slot);
                    Files.write(evidence.resolve("doctor-batch-original-receipt-" + slot + ".bin"),
                            Files.readAllBytes(matching.getFirst()));
                    String filename = matching.getFirst().getFileName().toString();
                    String prefix = player.getUniqueId() + "-";
                    require(filename.startsWith(prefix) && filename.endsWith(".bin"), "Batch receipt owner differs");
                    Files.writeString(evidence.resolve("doctor-batch-receipt-" + slot + ".txt"),
                            filename.substring(prefix.length(), filename.length() - 4));
                }
                require(receipts(backups).size() == existing.size() + TARGETS.length,
                        "Batch wrote unexpected extra receipts");
                requireUnselected(before, after);
            }

            for (int slot : TARGETS) {
                String receipt = Files.readString(evidence.resolve("doctor-batch-receipt-" + slot + ".txt")).trim();
                byte[] original = Files.readAllBytes(evidence.resolve("doctor-batch-original-" + slot + ".bin"));
                byte[] updated = Files.readAllBytes(evidence.resolve("doctor-batch-updated-" + slot + ".bin"));
                Path originalReceipt = backups.resolve(player.getUniqueId() + "-" + receipt + ".bin");
                require(Arrays.equals(original, Files.readAllBytes(originalReceipt)), "Batch backup bytes changed");
                byte[][] recoveryBefore = rawSlots(player);
                Set<Path> recoveryReceiptsBefore = receipts(backups);
                require(player.performCommand("sf doctor identity live rollback-preview " + receipt + " " + slot),
                        "Batch receipt preview command rejected");
                require(Arrays.deepEquals(recoveryBefore, rawSlots(player))
                                && receipts(backups).equals(recoveryReceiptsBefore),
                        "Receipt preview changed inventory or wrote a backup");
                require(player.performCommand("sf doctor identity live rollback-confirm"),
                        "Batch receipt confirmation command rejected");
                byte[][] recoveryAfter = rawSlots(player);
                require(Arrays.equals(original, recoveryAfter[slot]), "Batch receipt did not restore exact original");
                for (int other = 0; other < recoveryBefore.length; other++) {
                    if (other != slot) require(Arrays.equals(recoveryBefore[other], recoveryAfter[other]),
                            "Batch receipt changed unrelated slot " + other);
                }
                Set<Path> recoveryReceiptsAfter = receipts(backups);
                List<Path> created = recoveryReceiptsAfter.stream()
                        .filter(path -> !recoveryReceiptsBefore.contains(path)).toList();
                require(recoveryReceiptsAfter.containsAll(recoveryReceiptsBefore) && created.size() == 1,
                        "Receipt restore did not create exactly one new backup while retaining prior receipts");
                Path updatedReceipt = created.getFirst();
                require(Arrays.equals(updated, Files.readAllBytes(updatedReceipt)),
                        "New receipt does not contain the exact repaired after-image");
                require(Arrays.equals(original, Files.readAllBytes(originalReceipt)),
                        "Receipt restore changed the original backup");
                String filename = updatedReceipt.getFileName().toString();
                String prefix = player.getUniqueId() + "-";
                require(filename.startsWith(prefix) && filename.endsWith(".bin"), "After-image receipt owner differs");
                String capture = "doctor-batch-after-receipt-" + (restart ? "restart-" : "join-") + slot;
                Files.write(evidence.resolve(capture + ".bin"), Files.readAllBytes(updatedReceipt));
                Files.writeString(evidence.resolve(capture + ".txt"),
                        filename.substring(prefix.length(), filename.length() - 4));
            }
            require(Arrays.equals(templateBytes, registered.getItem().serializeAsBytes()),
                    "Batch operation changed registered template");
        } finally {
            for (int index = 0; index < TARGETS.length; index++) inventory.setItem(TARGETS[index], savedTargets[index]);
            player.setOp(wasOp);
            player.removeAttachment(permission);
        }
        require(Arrays.deepEquals(saved, rawSlots(player)), "Batch fixture failed to restore exact original inventory");
        plugin.pass(restart ? "player-identity-batch-restart" : "player-identity-batch");
    }

    private static void requireUnselected(byte[][] before, byte[][] after) {
        require(before.length == after.length, "Batch changed inventory layout");
        for (int slot = 0; slot < before.length; slot++) {
            if (slot != TARGETS[0] && slot != TARGETS[1]) require(Arrays.equals(before[slot], after[slot]),
                    "Batch modified unrelated native bytes in slot " + slot);
        }
    }

    private static Set<Path> receipts(Path folder) throws Exception {
        if (!Files.exists(folder)) return Set.of();
        try (var files = Files.list(folder)) {
            return files.filter(Files::isRegularFile).collect(Collectors.toUnmodifiableSet());
        }
    }

    private static byte[][] rawSlots(Player player) {
        return Arrays.stream(player.getInventory().getContents())
                .map(item -> item == null || item.getType().isAir() ? null : item.serializeAsBytes())
                .toArray(byte[][]::new);
    }
}
