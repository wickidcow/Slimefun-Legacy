package io.github.wickidcow.validation;

import static io.github.wickidcow.validation.ResourcePackDoctorProbe.require;

import com.xzavier0722.mc.plugin.slimefun4.storage.common.DataScope;
import com.xzavier0722.mc.plugin.slimefun4.storage.common.FieldKey;
import io.github.thebusybiscuit.slimefun4.api.player.PlayerBackpack;
import io.github.thebusybiscuit.slimefun4.api.items.SlimefunItem;
import io.github.thebusybiscuit.slimefun4.implementation.Slimefun;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.concurrent.TimeUnit;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.TextDecoration;
import org.bukkit.Bukkit;
import org.bukkit.entity.Item;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityPickupItemEvent;
import org.bukkit.event.inventory.InventoryOpenEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.inventory.ItemStack;

/** Real socket-connected player checks; does not synthesize Bukkit events. */
final class ResourcePackPlayerProbe implements Listener {
    private static final String NAME = "SFLDoctorBot";
    private final ResourcePackDoctorProbe plugin;
    private PlayerBackpack backpack;
    private Item pickup;
    private boolean opened;
    private boolean pickupObserved;
    private boolean cancelOpen;
    private boolean cancelledOpenObserved;
    private boolean cancelPickup;
    private volatile boolean disconnectedWorkSettled;
    private String stage;
    private ItemStack producedCarbon;
    private boolean craftProbeActive;
    private boolean compressorRejectActive;
    private int compressorRejectEvents;
    private boolean cancelCraft;
    private int craftEvents;
    private boolean paxelCraftActive;
    private int paxelCraftEvents;
    private ItemStack craftedForStorage;
    private ItemStack givenForStorage;

    ResourcePackPlayerProbe(ResourcePackDoctorProbe plugin) {
        this.plugin = plugin;
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onJoin(PlayerJoinEvent event) {
        Player player = event.getPlayer();
        if (!NAME.equals(player.getName())) return;
        try {
            owned(player);
            stage = Files.readString(plugin.getDataFolder().toPath().resolve("player-stage.txt"))
                    .trim();
            player.setInvulnerable(true);
            player.setAllowFlight(true);
            player.setFlying(true);
            if (!stage.equals("seed")) {
                // Arrival and post-cleanup validate different snapshots of the same connection.
                verifyStoredOutputs(player, stage.equals("retire") ? "retire" : stage + "-arrival");
            }
            if (stage.equals("join") || stage.equals("retire")) {
                verifySavedPlayer(player, false);
            } else if (stage.equals("restart")) {
                verifyPickedUp(player);
            }
            Files.writeString(
                    plugin.getDataFolder().toPath().resolve("player-connected.ready"),
                    player.getUniqueId().toString());
            if (stage.equals("retire")) {
                disconnectBeforeCleanup(player);
                return;
            }
            if (!stage.equals("seed")) {
                later(player, 60L, () -> {
                    if (stage.equals("join")) verifySavedPlayer(player, true);
                    else {
                        verifyPickedUp(player);
                        String id = Files.readString(
                                        plugin.getDataFolder().toPath().resolve("player-backpack.uuid"))
                                .trim();
                        require(
                                plugin.expected("clean-0")
                                        .equals(plugin.read(
                                                Slimefun.getDatabaseManager().getProfileDataController(),
                                                DataScope.BACKPACK_INVENTORY,
                                                FieldKey.BACKPACK_ID,
                                                id)),
                                "Opened backpack cleanup did not survive restart");
                        verifyBackpackOutputs(player, id, "restart");
                        verifyLoadedBackpack(player, id);
                    }
                    verifyStoredOutputs(player, stage);
                    if (stage.equals("join")) verifyHistoricalRepairRestart(player);
                    if (stage.equals("join") || stage.equals("restart")) {
                        DoctorBatchPlayerProbe.verify(plugin, player, stage.equals("restart"));
                    }
                    plugin.pass("player-" + stage);
                });
            }
        } catch (Throwable failure) {
            plugin.fail(failure);
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onQuit(PlayerQuitEvent event) {
        if (!NAME.equals(event.getPlayer().getName())) return;
        try {
            owned(event.getPlayer());
            Files.writeString(plugin.getDataFolder().toPath().resolve("player-disconnected.ready"), stage);
            if (stage.equals("retire")) {
                verifySavedPlayer(event.getPlayer(), false);
                var uuid = event.getPlayer().getUniqueId();
                Bukkit.getGlobalRegionScheduler()
                        .runDelayed(
                                plugin,
                                ignored -> {
                                    try {
                                        require(Bukkit.getPlayer(uuid) == null, "Retirement player is still connected");
                                        require(
                                                disconnectedWorkSettled,
                                                "Delayed player work did not settle after disconnect");
                                        plugin.pass("player-retire");
                                    } catch (Throwable failure) {
                                        plugin.fail(failure);
                                    }
                                },
                                40L);
            }
        } catch (Throwable failure) {
            plugin.fail(failure);
        }
    }

    boolean command(String action) {
        Player player = Bukkit.getPlayerExact(NAME);
        if (player == null) {
            plugin.fail(new IllegalStateException("Missing connected Doctor player"));
            return true;
        }
        later(player, 1L, () -> {
            switch (action) {
                case "player-identity-give" -> verifyGiveOutput(player);
                case "player-identity-repair" -> verifyHistoricalHeldRepair(player);
                case "player-identity-craft" -> verifyCraftOutput(player);
                case "player-paxel-craft" -> verifyPaxelCraft(player);
                case "player-paxel-guide" -> verifyPaxelGuide(player);
                case "player-identity-compressor" -> verifyCompressorOutput(player);
                case "player-identity-compressor-chain" -> verifyCompressorChain(player);
                case "player-identity-compressor-rejected" -> verifyCompressorRejection(player);
                case "player-seed" -> {
                    require(stage.equals("seed"), "Player seed requested after authorization");
                    require(craftedForStorage != null && givenForStorage != null,
                            "Missing actual producer outputs for ender storage");
                    player.getInventory().clear();
                    player.getEnderChest().clear();
                    player.getEnderChest().setItem(10, craftedForStorage);
                    player.getEnderChest().setItem(11, givenForStorage);
                    player.getInventory().setItem(0, plugin.expected("old-0"));
                    player.getInventory().setItem(1, plugin.expected("clean-1"));
                    player.getInventory().setItem(2, plugin.expected("clean-5"));
                    player.getEnderChest().setItem(0, plugin.expected("old-0"));
                    later(player, 40L, () -> {
                        verifySavedPlayer(player, false);
                        verifyStoredOutputs(player, "seed");
                        plugin.pass(action);
                    });
                }
                case "player-cancel-open" -> cancelledOpen(player);
                case "player-open" -> openBackpack(player);
                case "player-cancel-pickup" -> cancelledPickup(player);
                case "player-pickup" -> pickup(player);
                default -> throw new IllegalArgumentException("Unknown player probe phase: " + action);
            }
        });
        return true;
    }

    private void verifyGiveOutput(Player player) throws Exception {
        require(stage.equals("seed"), "Give probe requested outside disposable seed phase");
        var permission = player.addAttachment(plugin, "slimefun.cheat.items", true);
        try {
            for (String id : java.util.List.of("SMALL_URANIUM", "COPPER_DUST", "CARBONADO")) {
                owned(player);
                SlimefunItem registered = SlimefunItem.getById(id);
                require(registered != null, "Missing give fixture: " + id);
                ItemStack template = registered.getItem();
                byte[] before = template.serializeAsBytes();
                player.getInventory().clear();
                require(player.performCommand("sf give " + NAME + " " + id + " 17"), "Give command rejected");
                verifyGivenStack(player, template, 17);
                require(player.performCommand("sf give " + NAME + " " + id + " 31"), "Second give rejected");
                verifyGivenStack(player, template, 48);
                require(Arrays.equals(before, template.serializeAsBytes()), "Give mutated template: " + id);
                plugin.getLogger().info("IDENTITY_ACTUAL_GIVE_PASS " + id
                        + " amounts=17+31 merged=48 runtime=" + Bukkit.getVersion());
            }
        } finally {
            player.removeAttachment(permission);
            player.getInventory().clear();
        }
        // This proves only the give command for these three items on connected-player runtimes.
        // It does not promote cheat-menu, recipe, machine, cargo or restart coverage.
        plugin.pass("player-identity-give");
    }

    private void verifyHistoricalHeldRepair(Player player) throws Exception {
        require(stage.equals("seed"), "Historical repair only allowed in disposable connected-player seed phase");
        owned(player);
        SlimefunItem registered = SlimefunItem.getById("SMALL_URANIUM");
        require(registered != null, "Missing registered SMALL_URANIUM item for native Doctor repair");
        ItemStack template = registered.getItem();
        byte[] templateBytes = template.serializeAsBytes();
        // Native CraftItemStack snapshots avoid comparing Craft to the
        // specialized SlimefunItemStack registered as a template.
        ItemStack reference = ItemStack.deserializeBytes(templateBytes);
        reference.setAmount(1);
        ItemStack historical = ItemStack.deserializeBytes(templateBytes);
        historical.setAmount(63);

        var displayName = historical.getItemMeta().displayName();
        require(displayName != null, "Current uranium template is missing its expected display name");
        TextDecoration.State oppositeBold = displayName.decoration(TextDecoration.BOLD) == TextDecoration.State.TRUE
                ? TextDecoration.State.FALSE : TextDecoration.State.TRUE;
        historical.editMeta(meta -> meta.displayName(meta.displayName().decoration(TextDecoration.BOLD, oppositeBold)));
        require(!historical.isSimilar(reference), "Historical decoration control did not cause identity mismatch");
        byte[] originalBytes = historical.serializeAsBytes();
        byte[] referenceBytes = reference.serializeAsBytes();
        Path backupDirectory = Bukkit.getPluginManager().getPlugin("Slimefun")
                .getDataFolder().toPath().resolve("recovery/identity");
        require(!Files.exists(backupDirectory), "Historical repair fixture reused an existing backup directory");

        player.getInventory().clear();
        player.getInventory().setItemInMainHand(historical);
        player.getInventory().setItemInOffHand(reference);
        var deniedPermission = player.addAttachment(plugin, "slimefun.command.doctor", false);
        try {
            player.performCommand("sf doctor identity repair scan");
            require(Arrays.equals(originalBytes, player.getInventory().getItemInMainHand().serializeAsBytes())
                            && !Files.exists(backupDirectory),
                    "Unpermitted Doctor scan created a repair or modified the main-hand stack");
        } finally {
            player.removeAttachment(deniedPermission);
        }

        var doctorPermission = player.addAttachment(plugin, "slimefun.command.doctor", true);
        try {
            require(player.performCommand("sf doctor identity repair confirm"),
                    "Initial confirmation after denied preview command rejected");
            require(Arrays.equals(originalBytes, player.getInventory().getItemInMainHand().serializeAsBytes())
                            && !Files.exists(backupDirectory),
                    "Denied scan created a valid repair plan or an early backup");
            // Includes comparison of each held CraftItemStack against the
            // specialized registered SlimefunItemStack template.
            require(player.performCommand("sf doctor identity compare"), "Doctor identity compare command rejected");
            require(player.performCommand("sf doctor identity repair scan"), "Doctor repair scan command rejected");
            require(Arrays.equals(originalBytes, player.getInventory().getItemInMainHand().serializeAsBytes())
                            && Arrays.equals(referenceBytes, player.getInventory().getItemInOffHand().serializeAsBytes())
                            && !Files.exists(backupDirectory),
                    "Historical preview mutated items or created an early backup");

            ItemStack changedAmount = new ItemStack(historical);
            changedAmount.setAmount(62);
            player.getInventory().setItemInMainHand(changedAmount);
            require(player.performCommand("sf doctor identity repair confirm"),
                    "Doctor stale confirmation command rejected");
            require(Arrays.equals(changedAmount.serializeAsBytes(),
                            player.getInventory().getItemInMainHand().serializeAsBytes())
                            && !Files.exists(backupDirectory),
                    "Stale preview modified item or performed backup despite changed amount");

            player.getInventory().setItemInMainHand(historical);
            require(player.performCommand("sf doctor identity repair scan"),
                    "Blocked-backup Doctor repair preview rejected");
            Files.createDirectories(backupDirectory.getParent());
            Files.write(backupDirectory, new byte[] { 0x21 });
            try {
                require(player.performCommand("sf doctor identity repair confirm"),
                        "Blocked-backup Doctor confirmation command rejected");
                require(Arrays.equals(originalBytes, player.getInventory().getItemInMainHand().serializeAsBytes())
                                && Arrays.equals(referenceBytes,
                                        player.getInventory().getItemInOffHand().serializeAsBytes())
                                && Arrays.equals(new byte[] { 0x21 }, Files.readAllBytes(backupDirectory)),
                        "Failed backup modified items or overwritten the blocked recovery path");
            } finally {
                Files.delete(backupDirectory);
            }

            require(player.performCommand("sf doctor identity repair scan"), "Fresh Doctor repair preview rejected");
            require(player.performCommand("sf doctor identity repair confirm"),
                    "Native held Doctor repair confirmation rejected");
            ItemStack repaired = player.getInventory().getItemInMainHand();
            require(repaired.getAmount() == 63 && repaired.isSimilar(reference),
                    "Native confirmed historical repair lost amount or did not match the current template");
            require(Arrays.equals(referenceBytes, player.getInventory().getItemInOffHand().serializeAsBytes()),
                    "Native Doctor repair modified offhand reference");
            var storage = Bukkit.createInventory(null, 9);
            require(storage.addItem(
                            ItemStack.deserializeBytes(repaired.serializeAsBytes()),
                            ItemStack.deserializeBytes(reference.serializeAsBytes())).isEmpty()
                            && storage.getItem(0).getAmount() == 64 && storage.getItem(1) == null,
                    "Native confirmed historical repair failed actual vanilla 63+1 merge");

            String firstReceipt;
            try (var entries = Files.list(backupDirectory)) {
                var files = entries.filter(Files::isRegularFile).toList();
                require(files.size() == 1 && Arrays.equals(originalBytes, Files.readAllBytes(files.getFirst())),
                        "Doctor did not save exactly one original item backup before repair");
                require(ItemStack.deserializeBytes(Files.readAllBytes(files.getFirst())).isSimilar(historical),
                        "Native original Doctor backup lost item identity");
                String name = files.getFirst().getFileName().toString();
                String ownerPrefix = player.getUniqueId() + "-";
                require(name.startsWith(ownerPrefix) && name.endsWith(".bin"),
                        "Original Doctor backup did not use current player ownership");
                firstReceipt = name.substring(ownerPrefix.length(), name.length() - 4);
            }

            // A second historical stack with another amount must retain a
            // separate rollback token and a separate byte-exact disk backup.
            ItemStack secondOld = ItemStack.deserializeBytes(templateBytes);
            secondOld.setAmount(17);
            secondOld.editMeta(meta -> meta.displayName(meta.displayName().decoration(TextDecoration.BOLD, oppositeBold)));
            byte[] secondOriginalBytes = secondOld.serializeAsBytes();
            player.getInventory().setItemInMainHand(secondOld);
            player.getInventory().setItemInOffHand(reference);
            require(player.performCommand("sf doctor identity repair scan"),
                    "Second held item Doctor repair preview rejected");
            require(player.performCommand("sf doctor identity repair confirm"),
                    "Second held item Doctor repair confirm rejected");
            ItemStack secondRepaired = player.getInventory().getItemInMainHand();
            require(secondRepaired.getAmount() == 17 && secondRepaired.isSimilar(reference)
                            && Arrays.equals(referenceBytes,
                                    player.getInventory().getItemInOffHand().serializeAsBytes()),
                    "Second historical held repair changed quantity, reference, or item identity");
            try (var secondBackups = Files.list(backupDirectory)) {
                var stored = secondBackups.filter(Files::isRegularFile).toList();
                require(stored.size() == 2 && stored.stream().anyMatch(file -> {
                    try {
                        return Arrays.equals(secondOriginalBytes, Files.readAllBytes(file));
                    } catch (java.io.IOException exception) {
                        return false;
                    }
                }), "Both independent original item backups were not retained");
            }

            // A wrong held item must not consume either of the two rollback
            // tokens; then both should be restorable in either order.
            player.getInventory().setItemInMainHand(reference);
            require(player.performCommand("sf doctor identity repair rollback confirm"),
                    "Mismatched-stack rollback command rejected");
            require(Arrays.equals(referenceBytes, player.getInventory().getItemInMainHand().serializeAsBytes())
                            && Arrays.equals(referenceBytes,
                                    player.getInventory().getItemInOffHand().serializeAsBytes()),
                    "Mismatched-stack rollback overwrote an item instead of refusing");
            player.getInventory().setItemInMainHand(repaired);
            require(player.performCommand("sf doctor identity repair rollback confirm"),
                    "First Doctor rollback retry after mismatched main hand was rejected");
            require(Arrays.equals(originalBytes, player.getInventory().getItemInMainHand().serializeAsBytes())
                            && Arrays.equals(referenceBytes, player.getInventory().getItemInOffHand().serializeAsBytes())
                            && Arrays.equals(templateBytes, template.serializeAsBytes()),
                    "First native rollback failed to restore old item or modified reference/template");
            player.getInventory().setItemInMainHand(secondRepaired);
            require(player.performCommand("sf doctor identity repair rollback confirm"),
                    "Second native Doctor rollback was lost when first repair was rolled back");
            require(Arrays.equals(secondOriginalBytes,
                            player.getInventory().getItemInMainHand().serializeAsBytes())
                            && Arrays.equals(referenceBytes, player.getInventory().getItemInOffHand().serializeAsBytes())
                            && Arrays.equals(templateBytes, template.serializeAsBytes()),
                    "Second native rollback did not restore exact original bytes and quantities");

            // Exercise the distinct explicit receipt workflow with a real
            // connected player. Separate native boot checks persist the backup.
            player.getInventory().setItemInMainHand(repaired);
            require(player.performCommand("sf doctor identity repair verify " + firstReceipt),
                    "Native owner-scoped Doctor backup verify command rejected");
            require(Arrays.equals(repaired.serializeAsBytes(),
                            player.getInventory().getItemInMainHand().serializeAsBytes())
                            && Arrays.equals(referenceBytes, player.getInventory().getItemInOffHand().serializeAsBytes()),
                    "Read-only owner receipt verification mutated held stacks");
            ItemStack altered = ItemStack.deserializeBytes(repaired.serializeAsBytes());
            altered.setAmount(62);
            player.getInventory().setItemInMainHand(altered);
            require(player.performCommand("sf doctor identity repair rollback " + firstReceipt + " confirm"),
                    "Changed-quantity owner receipt rollback command rejected");
            require(Arrays.equals(altered.serializeAsBytes(),
                            player.getInventory().getItemInMainHand().serializeAsBytes()),
                    "Owner receipt rollback overwrote a changed-quantity stack");
            player.getInventory().setItemInMainHand(repaired);
            require(player.performCommand("sf doctor identity repair rollback " + firstReceipt + " confirm"),
                    "Owner receipt rollback command rejected");
            require(Arrays.equals(originalBytes, player.getInventory().getItemInMainHand().serializeAsBytes())
                            && Arrays.equals(referenceBytes, player.getInventory().getItemInOffHand().serializeAsBytes()),
                    "Owner receipt rollback changed original item count, typed data, or offhand");
            // Keep private synthetic snapshots and the actual receipt for the
            // next separate JVM boot. Never use a production player or old world.
            Path evidence = plugin.getDataFolder().toPath();
            Files.write(evidence.resolve("doctor-held-original.bin"), originalBytes);
            Files.write(evidence.resolve("doctor-held-repaired.bin"), repaired.serializeAsBytes());
            Files.write(evidence.resolve("doctor-held-reference.bin"), referenceBytes);
            Files.writeString(evidence.resolve("doctor-held-receipt.txt"), firstReceipt);
            plugin.getLogger().info("IDENTITY_DOCTOR_HELD_REPAIR_PASS SMALL_URANIUM old=63+17 fresh=1"
                    + " verified-backups=2 rollback-both=true runtime=" + Bukkit.getVersion());
        } finally {
            player.removeAttachment(doctorPermission);
            player.getInventory().clear();
        }
        plugin.pass("player-identity-repair");
    }

    /**
     * Prove the real player-facing receipt commands still work after the server
     * process has fully restarted. The historical sample is synthetic fixture
     * data; this never accepts or modifies an AlbionMC world.
     */
    private void verifyHistoricalRepairRestart(Player player) throws Exception {
        owned(player);
        require(stage.equals("join"), "Historical receipt restart outside second boot");
        Path evidence = plugin.getDataFolder().toPath();
        byte[] originalBytes = Files.readAllBytes(evidence.resolve("doctor-held-original.bin"));
        byte[] repairedBytes = Files.readAllBytes(evidence.resolve("doctor-held-repaired.bin"));
        byte[] referenceBytes = Files.readAllBytes(evidence.resolve("doctor-held-reference.bin"));
        String receipt = Files.readString(evidence.resolve("doctor-held-receipt.txt")).trim();
        ItemStack original = ItemStack.deserializeBytes(originalBytes);
        ItemStack repaired = ItemStack.deserializeBytes(repairedBytes);
        ItemStack reference = ItemStack.deserializeBytes(referenceBytes);
        require(original.getAmount() == 63 && repaired.getAmount() == 63 && reference.getAmount() == 1,
                "Restart receipt fixture quantities changed");
        Path backup = Bukkit.getPluginManager().getPlugin("Slimefun")
                .getDataFolder().toPath().resolve("recovery/identity")
                .resolve(player.getUniqueId() + "-" + receipt + ".bin");
        require(Files.isRegularFile(backup) && Arrays.equals(originalBytes, Files.readAllBytes(backup)),
                "Owner-scoped original Doctor backup was lost on server restart");

        byte[][] previousInventoryBytes = rawPlayerInventoryBytes(player);
        ItemStack previousMain = player.getInventory().getItemInMainHand().clone();
        ItemStack previousOff = player.getInventory().getItemInOffHand().clone();
        // Paper and Folia reject serializeAsBytes() on an empty held item.
        // A null byte snapshot explicitly represents AIR, preserving both
        // the item and empty-slot state without ever serializing an empty item.
        byte[] previousMainBytes = heldBytesOrNull(previousMain);
        byte[] previousOffBytes = heldBytesOrNull(previousOff);
        var registered = SlimefunItem.getById("SMALL_URANIUM");
        require(registered != null, "Restart Doctor registered template missing");
        byte[] templateBytes = registered.getItem().serializeAsBytes();
        var permission = player.addAttachment(plugin, "slimefun.command.doctor", true);
        try {
            player.getInventory().setItemInMainHand(repaired);
            player.getInventory().setItemInOffHand(reference);
            require(player.performCommand("sf doctor identity repair verify " + receipt),
                    "Postrestart owner-bound verify command rejected");
            require(Arrays.equals(repairedBytes, player.getInventory().getItemInMainHand().serializeAsBytes())
                            && Arrays.equals(referenceBytes,
                                    player.getInventory().getItemInOffHand().serializeAsBytes()),
                    "Postrestart verify changed either held item");

            ItemStack changedCount = ItemStack.deserializeBytes(repairedBytes);
            changedCount.setAmount(62);
            player.getInventory().setItemInMainHand(changedCount);
            require(player.performCommand("sf doctor identity repair rollback " + receipt + " confirm"),
                    "Postrestart changed-count rollback command rejected");
            require(Arrays.equals(changedCount.serializeAsBytes(),
                            player.getInventory().getItemInMainHand().serializeAsBytes()),
                    "Postrestart rollback overwrote an altered quantity");
            player.getInventory().setItemInMainHand(repaired);
            int repairedSlot = player.getInventory().getHeldItemSlot();
            byte[][] beforeRollback = rawPlayerInventoryBytes(player);
            require(repairedSlot >= 0 && repairedSlot < 9 && repairedSlot < beforeRollback.length,
                    "Postrestart selected hotbar slot is invalid");
            require(player.performCommand("sf doctor identity repair rollback " + receipt + " confirm"),
                    "Postrestart exact owner receipt rollback command rejected");
            require(Arrays.equals(originalBytes, player.getInventory().getItemInMainHand().serializeAsBytes())
                            && Arrays.equals(referenceBytes,
                                    player.getInventory().getItemInOffHand().serializeAsBytes()),
                    "Postrestart rollback lost original bytes, quantity or reference");
            byte[][] afterRollback = rawPlayerInventoryBytes(player);
            require(afterRollback.length == beforeRollback.length,
                    "Postrestart rollback changed player inventory layout");
            for (int slot = 0; slot < beforeRollback.length; slot++) {
                byte[] expectedBytes = slot == repairedSlot ? originalBytes : beforeRollback[slot];
                require(Arrays.equals(expectedBytes, afterRollback[slot]),
                        "Postrestart rollback changed native bytes in player inventory slot " + slot);
            }
            require(Arrays.equals(originalBytes, Files.readAllBytes(backup))
                            && Arrays.equals(templateBytes, registered.getItem().serializeAsBytes()),
                    "Postrestart receipt restore changed original backup or registered template");
            var merge = Bukkit.createInventory(null, 9);
            require(merge.addItem(ItemStack.deserializeBytes(repairedBytes),
                            ItemStack.deserializeBytes(referenceBytes)).isEmpty()
                            && merge.getItem(0).getAmount() == 64 && merge.getItem(1) == null,
                    "Postrestart repaired item failed physical 63+1 conservation");
        } finally {
            player.getInventory().setItemInMainHand(previousMain);
            player.getInventory().setItemInOffHand(previousOff);
            player.removeAttachment(permission);
        }
        require(Arrays.equals(previousMainBytes, heldBytesOrNull(player.getInventory().getItemInMainHand()))
                        && Arrays.equals(previousOffBytes, heldBytesOrNull(player.getInventory().getItemInOffHand())),
                "Postrestart Doctor receipt probe did not restore saved player inventory");
        require(Arrays.deepEquals(previousInventoryBytes, rawPlayerInventoryBytes(player)),
                "Postrestart Doctor receipt probe changed unrelated saved player inventory bytes");
        plugin.pass("player-identity-repair-postrestart");
    }

    private byte[][] rawPlayerInventoryBytes(Player player) {
        owned(player);
        return Arrays.stream(player.getInventory().getContents())
                .map(ResourcePackPlayerProbe::heldBytesOrNull)
                .toArray(byte[][]::new);
    }

    private static byte[] heldBytesOrNull(ItemStack item) {
        return item == null || item.getType().isAir() ? null : item.serializeAsBytes();
    }

    private void verifyCompressorRejection(Player player) throws Exception {
        require(stage.equals("seed"), "Compressor rejection outside disposable seed phase");
        owned(player);
        var machine = SlimefunItem.getById("COMPRESSOR");
        var carbon = SlimefunItem.getById("CARBON");
        require(carbon != null, "Missing Carbon registration");
        byte[] templateBefore = carbon.getItem().serializeAsBytes();
        require(machine instanceof io.github.thebusybiscuit.slimefun4.implementation.items.multiblocks.Compressor,
                "Missing compressor registration");
        var compressor = (io.github.thebusybiscuit.slimefun4.implementation.items.multiblocks.Compressor) machine;
        var dispenser = player.getLocation().getBlock().getRelative(0, 3, 0);
        var fence = dispenser.getRelative(0, 1, 0);
        require(Bukkit.isOwnedByCurrentRegion(dispenser) && Bukkit.isOwnedByCurrentRegion(fence),
                "Compressor rejection outside player region");
        require(dispenser.getType().isAir() && fence.getType().isAir(), "Compressor rejection space occupied");
        dispenser.setType(org.bukkit.Material.DISPENSER);
        fence.setType(org.bukkit.Material.NETHER_BRICK_FENCE);
        var inventory = ((org.bukkit.block.Dispenser) dispenser.getState(false)).getInventory();
        compressorRejectActive = true;
        compressorRejectEvents = 0;
        try {
            player.getInventory().clear();
            inventory.setItem(0, new ItemStack(org.bukkit.Material.COAL_BLOCK, 7));
            byte[][] insufficient = inventoryBytes(inventory);
            compressor.onInteract(player, fence);
            require(compressorRejectEvents == 0, "Insufficient Compressor input emitted craft event");
            require(Arrays.deepEquals(insufficient, inventoryBytes(inventory)), "Insufficient input mutated inventory");
            inventory.setItem(0, new ItemStack(org.bukkit.Material.COAL_BLOCK, 8));
            byte[][] cancelled = inventoryBytes(inventory);
            compressor.onInteract(player, fence);
            require(compressorRejectEvents == 1, "Cancelled Compressor craft event missing");
            require(Arrays.deepEquals(cancelled, inventoryBytes(inventory)), "Cancelled craft consumed ingredients");
            later(player, 100L, () -> {
                try {
                    require(Bukkit.isOwnedByCurrentRegion(dispenser), "Rejected completion outside player region");
                    require(compressorRejectEvents == 1 && Arrays.deepEquals(cancelled, inventoryBytes(inventory)),
                            "Rejected Compressor craft queued output or changed ingredients");
                    require(player.getInventory().isEmpty(), "Rejected Compressor craft leaked player output: " + inventorySummary(player.getInventory()));
                    require(Arrays.equals(templateBefore, carbon.getItem().serializeAsBytes()),
                            "Rejected Compressor craft mutated registered Carbon template");
                    plugin.pass("player-identity-compressor-rejected");
                } finally {
                    compressorRejectActive = false;
                    inventory.clear();
                    fence.setType(org.bukkit.Material.AIR, false);
                    dispenser.setType(org.bukkit.Material.AIR, false);
                }
            });
        } catch (Throwable failure) {
            compressorRejectActive = false;
            inventory.clear();
            fence.setType(org.bukkit.Material.AIR, false);
            dispenser.setType(org.bukkit.Material.AIR, false);
            throw failure;
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onRejectedCompressor(io.github.thebusybiscuit.slimefun4.api.events.MultiBlockCraftEvent event) {
        if (!compressorRejectActive || !NAME.equals(event.getPlayer().getName())) return;
        try {
            owned(event.getPlayer());
            require("COMPRESSOR".equals(event.getMachine().getId()), "Unexpected rejection machine");
            require(event.getOutput().getAmount() == 9
                            && SlimefunItem.getById("CARBON").getItem().isSimilar(event.getOutput()),
                    "Unexpected rejection output");
            require(!event.isCancelled(), "Compressor event already cancelled");
            compressorRejectEvents++;
            event.setCancelled(true);
        } catch (Throwable failure) {
            event.setCancelled(true);
            plugin.fail(failure);
        }
    }

    private void verifyCompressorOutput(Player player) throws Exception {
        require(stage.equals("seed"), "Compressor probe outside disposable seed phase");
        owned(player);
        var carbon = SlimefunItem.getById("CARBON");
        var machine = SlimefunItem.getById("COMPRESSOR");
        require(carbon != null && machine instanceof io.github.thebusybiscuit.slimefun4.implementation.items.multiblocks.Compressor,
                "Missing compressor fixture registrations");
        byte[] templateBefore = carbon.getItem().serializeAsBytes();
        var dispenser = player.getLocation().getBlock().getRelative(0, 3, 0);
        var fence = dispenser.getRelative(0, 1, 0);
        require(Bukkit.isOwnedByCurrentRegion(dispenser) && Bukkit.isOwnedByCurrentRegion(fence),
                "Compressor fixture outside player region");
        require(dispenser.getType().isAir() && fence.getType().isAir(), "Compressor fixture space occupied");
        dispenser.setType(org.bukkit.Material.DISPENSER);
        fence.setType(org.bukkit.Material.NETHER_BRICK_FENCE);
        var inventory = ((org.bukkit.block.Dispenser) dispenser.getState(false)).getInventory();
        try {
            inventory.setItem(0, new ItemStack(org.bukkit.Material.COAL_BLOCK, 8));
            player.getInventory().clear();
            // Real production handler and delayed output service; not multiblock discovery/network interaction.
            ((io.github.thebusybiscuit.slimefun4.implementation.items.multiblocks.Compressor) machine)
                    .onInteract(player, fence);
            require(inventory.isEmpty(), "Compressor did not consume exactly eight coal blocks");
            later(player, 100L, () -> {
                var permission = player.addAttachment(plugin, "slimefun.cheat.items", true);
                try {
                    require(Bukkit.isOwnedByCurrentRegion(dispenser), "Compressor completion outside player region");
                    var outputs = Arrays.stream(inventory.getContents())
                            .filter(item -> item != null && !item.getType().isAir()).toList();
                    require(outputs.size() == 1, "Compressor left unexpected outputs");
                    ItemStack actual = outputs.getFirst();
                    require(actual.getAmount() == 9 && actual.isSimilar(carbon.getItem())
                                    && carbon.getItem().isSimilar(actual), "Compressor output identity/quantity");
                    require(player.getInventory().isEmpty(), "Compressor leaked output to player: " + inventorySummary(player.getInventory()));
                    require(player.performCommand("sf give " + NAME + " CARBON 9"), "Carbon reference give rejected");
                    verifyGivenStack(player, carbon.getItem(), 9);
                    var given = player.getInventory().getItem(0);
                    require(actual.isSimilar(given) && given.isSimilar(actual)
                                    && actual.getItemMeta().equals(given.getItemMeta()), "Compressor/give metadata mismatch");
                    // Capture the genuine delayed machine-slot output before inventory transfer.
                    // The next JVM boot verifies its full native identity and exact count.
                    Files.write(plugin.getDataFolder().toPath().resolve("identity-produced-carbon.bin"),
                            actual.serializeAsBytes());
                    producedCarbon = actual.clone();
                    inventory.clear();
                    require(player.getInventory().addItem(actual).isEmpty(), "Compressor/give merge overflow");
                    verifyGivenStack(player, carbon.getItem(), 18);
                    require(Arrays.equals(templateBefore, carbon.getItem().serializeAsBytes()),
                            "Compressor mutated registered Carbon template");
                    plugin.pass("player-identity-compressor");
                } finally {
                    player.removeAttachment(permission);
                    player.getInventory().clear();
                    inventory.clear();
                    fence.setType(org.bukkit.Material.AIR, false);
                    dispenser.setType(org.bukkit.Material.AIR, false);
                }
            });
        } catch (Throwable failure) {
            inventory.clear();
            fence.setType(org.bukkit.Material.AIR, false);
            dispenser.setType(org.bukkit.Material.AIR, false);
            throw failure;
        }
    }

    private void verifyCompressorChain(Player player) throws Exception {
        require(stage.equals("seed"), "Compressor probe outside disposable seed phase");
        owned(player);
        var carbon = SlimefunItem.getById("COMPRESSED_CARBON");
        var machine = SlimefunItem.getById("COMPRESSOR");
        require(carbon != null && machine instanceof io.github.thebusybiscuit.slimefun4.implementation.items.multiblocks.Compressor,
                "Missing compressor fixture registrations");
        require(producedCarbon != null && producedCarbon.getAmount() == 9, "Missing actual upstream Carbon");
        byte[] upstreamBefore = producedCarbon.serializeAsBytes();
        byte[] carbonTemplateBefore = SlimefunItem.getById("CARBON").getItem().serializeAsBytes();
        byte[] templateBefore = carbon.getItem().serializeAsBytes();
        var dispenser = player.getLocation().getBlock().getRelative(0, 3, 0);
        var fence = dispenser.getRelative(0, 1, 0);
        require(Bukkit.isOwnedByCurrentRegion(dispenser) && Bukkit.isOwnedByCurrentRegion(fence),
                "Compressor fixture outside player region");
        require(dispenser.getType().isAir() && fence.getType().isAir(), "Compressor fixture space occupied");
        dispenser.setType(org.bukkit.Material.DISPENSER);
        fence.setType(org.bukkit.Material.NETHER_BRICK_FENCE);
        var inventory = ((org.bukkit.block.Dispenser) dispenser.getState(false)).getInventory();
        try {
            inventory.setItem(0, producedCarbon.clone());
            player.getInventory().clear();
            // Real production handler and delayed output service; not multiblock discovery/network interaction.
            ((io.github.thebusybiscuit.slimefun4.implementation.items.multiblocks.Compressor) machine)
                    .onInteract(player, fence);
            require(inventory.getItem(0) != null && inventory.getItem(0).getAmount() == 5
                            && inventory.getItem(0).isSimilar(producedCarbon), "Chain did not consume exactly four Carbon");
            later(player, 100L, () -> {
                var permission = player.addAttachment(plugin, "slimefun.cheat.items", true);
                try {
                    require(Bukkit.isOwnedByCurrentRegion(dispenser), "Compressor completion outside player region");
                    var outputs = Arrays.stream(inventory.getContents())
                            .filter(item -> item != null && !item.getType().isAir()).toList();
                    require(outputs.size() == 2, "Chain lost residual Carbon or added unexpected outputs");
                    var residual = outputs.stream().filter(item -> item.isSimilar(producedCarbon)).toList();
                    require(residual.size() == 1 && residual.getFirst().getAmount() == 5, "Chain residual Carbon mismatch");
                    ItemStack actual = outputs.stream().filter(item -> item.isSimilar(carbon.getItem())).findFirst().orElseThrow();
                    require(actual.getAmount() == 1 && actual.isSimilar(carbon.getItem())
                                    && carbon.getItem().isSimilar(actual), "Compressor output identity/quantity");
                    require(player.getInventory().isEmpty(), "Compressor leaked output to player: " + inventorySummary(player.getInventory()));
                    require(player.performCommand("sf give " + NAME + " COMPRESSED_CARBON 1"), "Carbon reference give rejected");
                    verifyGivenStack(player, carbon.getItem(), 1);
                    var given = player.getInventory().getItem(0);
                    require(actual.isSimilar(given) && given.isSimilar(actual)
                                    && actual.getItemMeta().equals(given.getItemMeta()), "Compressor/give metadata mismatch");
                    Files.write(plugin.getDataFolder().toPath().resolve("identity-produced-compressed-carbon.bin"),
                            actual.serializeAsBytes());
                    inventory.clear();
                    require(player.getInventory().addItem(actual).isEmpty(), "Compressor/give merge overflow");
                    verifyGivenStack(player, carbon.getItem(), 2);
                    require(Arrays.equals(templateBefore, carbon.getItem().serializeAsBytes()),
                            "Compressor mutated registered Carbon template");
                    require(Arrays.equals(upstreamBefore, producedCarbon.serializeAsBytes())
                                    && Arrays.equals(carbonTemplateBefore, SlimefunItem.getById("CARBON").getItem().serializeAsBytes()),
                            "Chain mutated captured upstream output or Carbon template");
                    plugin.pass("player-identity-compressor-chain");
                } finally {
                    player.removeAttachment(permission);
                    player.getInventory().clear();
                    inventory.clear();
                    fence.setType(org.bukkit.Material.AIR, false);
                    dispenser.setType(org.bukkit.Material.AIR, false);
                }
            });
        } catch (Throwable failure) {
            inventory.clear();
            fence.setType(org.bukkit.Material.AIR, false);
            dispenser.setType(org.bukkit.Material.AIR, false);
            throw failure;
        }
    }

    /** Exercise the actual guide copy helper on native custom-stack metadata and inventory admission. */
    private void verifyDetachedGuideDisplay() throws Exception {
        var texturesConfig = new io.github.thebusybiscuit.slimefun4.libraries.dough.config.Config(
                plugin.getDataFolder().toPath().resolve("guide-display-model-fixture.yml").toFile(),
                new org.bukkit.configuration.file.YamlConfiguration());
        texturesConfig.setValue("GPS_TRANSMITTER", 2200387);
        texturesConfig.setValue("IE_ADVANCED_NETHER_STAR_REACTOR", 2302008);
        var textures = new io.github.thebusybiscuit.slimefun4.core.services.CustomTextureService(texturesConfig);
        var itemData = Slimefun.getItemDataService();
        var copy = io.github.thebusybiscuit.slimefun4.implementation.guide.SurvivalSlimefunGuide.class
                .getDeclaredMethod(
                        "copyWithConfiguredTexture",
                        ItemStack.class,
                        io.github.thebusybiscuit.slimefun4.core.services.CustomItemDataService.class,
                        io.github.thebusybiscuit.slimefun4.core.services.CustomTextureService.class);
        copy.setAccessible(true);
        var inventory = Bukkit.createInventory(null, 9);
        int slot = 0;
        for (String id : java.util.List.of("GPS_TRANSMITTER", "IE_ADVANCED_NETHER_STAR_REACTOR")) {
            var source = new io.github.thebusybiscuit.slimefun4.api.items.SlimefunItemStack(
                    id, org.bukkit.Material.PLAYER_HEAD, meta -> {
                        meta.displayName(Component.text("Cached " + id));
                        meta.lore(java.util.List.of(Component.text("Retained lore")));
                        var model = meta.getCustomModelDataComponent();
                        model.setFloats(java.util.List.of(19F, 7F));
                        model.setStrings(java.util.List.of("external:retained"));
                        model.setFlags(java.util.List.of(true, false));
                        model.setColors(java.util.List.of(org.bukkit.Color.RED));
                        meta.setCustomModelDataComponent(model);
                    });
            var before = source.serializeAsBytes();
            var display = (ItemStack) copy.invoke(null, source, itemData, textures);
            require(display != source, "Guide reused the source stack");
            inventory.setItem(slot, display);
            var admitted = inventory.getItem(slot++);
            require(admitted != null && admitted.getType() == source.getType()
                            && admitted.getAmount() == source.getAmount(),
                    "Native guide display stack could not be admitted");
            require(id.equals(itemData.getItemData(admitted).orElse(null)),
                    "Guide lost exact stored identity: " + id);
            var actualMeta = admitted.getItemMeta();
            var model = actualMeta.getCustomModelDataComponent();
            require(model.getFloats().equals(java.util.List.of((float) textures.getModelData(id), 7F))
                            && model.getStrings().equals(java.util.List.of("external:retained"))
                            && model.getFlags().equals(java.util.List.of(true, false))
                            && model.getColors().equals(java.util.List.of(org.bukkit.Color.RED)),
                    "Guide did not retain external model data: " + id);
            require(java.util.Objects.equals(actualMeta.displayName(), source.getItemMeta().displayName())
                            && java.util.Objects.equals(actualMeta.lore(), source.getItemMeta().lore()),
                    "Guide lost original display metadata: " + id);
            require(Arrays.equals(before, source.serializeAsBytes()), "Guide mutated source identity: " + id);
        }
        // An unidentified item and an identified item with zero mapping must
        // preserve the full external model through the actual native inventory.
        texturesConfig.setValue("IE_UNMAPPED", 0);
        for (String id : new String[] {null, "IE_UNMAPPED"}) {
            ItemStack source = new ItemStack(org.bukkit.Material.PLAYER_HEAD, 1);
            var meta = source.getItemMeta();
            if (id != null) itemData.setItemData(meta, id);
            var external = meta.getCustomModelDataComponent();
            external.setFloats(java.util.List.of(9123F, 7F));
            external.setStrings(java.util.List.of("other:keep"));
            external.setFlags(java.util.List.of(false, true));
            external.setColors(java.util.List.of(org.bukkit.Color.BLUE));
            meta.setCustomModelDataComponent(external);
            require(source.setItemMeta(meta), "Native external-model fixture rejected metadata");
            byte[] before = source.serializeAsBytes();
            var display = (ItemStack) copy.invoke(null, source, itemData, textures);
            require(display != source, "Guide reused the unmapped source");
            inventory.setItem(slot, display);
            var admitted = inventory.getItem(slot++);
            require(admitted != null && source.equals(admitted), "Unmapped guide display changed metadata");
            var actual = admitted.getItemMeta().getCustomModelDataComponent();
            require(actual.getFloats().equals(external.getFloats())
                            && actual.getStrings().equals(external.getStrings())
                            && actual.getFlags().equals(external.getFlags())
                            && actual.getColors().equals(external.getColors()),
                    "Unmapped guide display changed model lanes");
            require(Arrays.equals(before, source.serializeAsBytes()), "Guide mutated unmapped source");
        }
        plugin.getLogger().info("Native detached guide model round-trip PASS (configured, unmapped, unidentified)");
    }

    /** Inspect the actual opened core survival guide, not a reconstructed recipe inventory. */
    private void verifyPaxelGuide(Player player) throws Exception {
        require(stage.equals("seed"), "Paxel guide outside disposable seed phase");
        owned(player);
        verifyDetachedGuideDisplay();
        var paxel = SlimefunItem.getById("ADVENTURERS_PAXEL");
        require(paxel != null, "Core Curios Paxel missing for guide");
        var profile = io.github.thebusybiscuit.slimefun4.api.player.PlayerProfile.find(player).orElseThrow();
        var recipe = paxel.getRecipe();
        byte[][] before = new byte[9][];
        for (int i = 0; i < 9; i++) before[i] = recipe[i].serializeAsBytes();
        byte[] template = paxel.getItem().serializeAsBytes();
        byte[][] playerBefore = inventoryBytes(player.getInventory());
        var unlocked = new java.util.HashSet<io.github.thebusybiscuit.slimefun4.api.researches.Research>();
        try {
            for (var ingredient : recipe) {
                var item = SlimefunItem.getByItem(ingredient);
                if (item == null) continue;
                var research = item.getResearch();
                if (research != null && !profile.hasUnlocked(research)) {
                    unlocked.add(research);
                    profile.setResearched(research, true);
                }
                require(item.canUse(player, false), "Guide ingredient remains unavailable: " + item.getId());
            }
            new io.github.thebusybiscuit.slimefun4.implementation.guide.SurvivalSlimefunGuide()
                    .displayItem(profile, paxel, false);
        } catch (Throwable failure) {
            for (var research : unlocked) profile.setResearched(research, false);
            player.closeInventory();
            throw failure;
        }
        later(player, 2L, () -> {
            try {
                owned(player);
                var menu = player.getOpenInventory().getTopInventory();
                require(menu.getSize() >= 27, "Paxel survival guide did not open");
                int[] slots = {3, 4, 5, 12, 13, 14, 21, 22, 23};
                for (int i = 0; i < 9; i++) {
                    var shown = menu.getItem(slots[i]);
                    require(shown != null && shown.getType() == recipe[i].getType()
                                    && shown.getAmount() == recipe[i].getAmount()
                                    && SlimefunItem.getByItem(shown) == SlimefunItem.getByItem(recipe[i]),
                            "Paxel guide ingredient identity/amount/slot mismatch: " + i + " shown=" + shown);
                    require(Arrays.equals(before[i], recipe[i].serializeAsBytes()),
                            "Paxel guide mutated registered ingredient: " + i);
                }
                require(menu.getItem(4).getType() == org.bukkit.Material.DIAMOND_SHOVEL
                                && menu.getItem(22).getType() == org.bukkit.Material.DIAMOND_PICKAXE,
                        "Paxel guide shows old conflicting tool positions");
                var output = menu.getItem(16);
                require(output != null && output.getAmount() == 1 && SlimefunItem.getByItem(output) == paxel,
                        "Paxel guide output identity/amount mismatch");
                require(Arrays.equals(template, paxel.getItem().serializeAsBytes()), "Guide mutated Paxel template");
                require(Arrays.deepEquals(playerBefore, inventoryBytes(player.getInventory())),
                        "Guide rendering changed player inventory");
            } finally {
                player.closeInventory();
                for (var research : unlocked) profile.setResearched(research, false);
            }
            plugin.pass("player-paxel-guide");
        });
    }

    /** Real handler and output delivery for core Curios only; no socket click or guide claim. */
    private void verifyPaxelCraft(Player player) throws Exception {
        require(stage.equals("seed"), "Paxel craft outside disposable seed phase");
        owned(player);
        var paxel = SlimefunItem.getById("ADVENTURERS_PAXEL");
        require(paxel != null, "Core Curios Paxel is not registered");
        var table = (io.github.thebusybiscuit.slimefun4.implementation.items.multiblocks.EnhancedCraftingTable)
                SlimefunItem.getById("ENHANCED_CRAFTING_TABLE");
        var profile = io.github.thebusybiscuit.slimefun4.api.player.PlayerProfile.find(player).orElseThrow();
        var research = paxel.getResearch();
        boolean researched = research == null || profile.hasUnlocked(research);
        byte[] templateBefore = paxel.getItem().serializeAsBytes();
        var recipe = paxel.getRecipe();
        byte[][] recipeBefore = new byte[9][];
        require(recipe.length == 9 && recipe[1].getType() == org.bukkit.Material.DIAMOND_SHOVEL
                        && recipe[7].getType() == org.bukkit.Material.DIAMOND_PICKAXE,
                "Paxel handler fixture has wrong tool positions");
        var dispenser = player.getLocation().getBlock().getRelative(0, 3, 0);
        var tableBlock = dispenser.getRelative(0, 1, 0);
        require(Bukkit.isOwnedByCurrentRegion(dispenser) && Bukkit.isOwnedByCurrentRegion(tableBlock),
                "Paxel fixture outside player region");
        require(dispenser.getType().isAir() && tableBlock.getType().isAir(), "Paxel fixture space occupied");
        var permission = player.addAttachment(plugin, "slimefun.cheat.items", true);
        try {
            if (!researched) profile.setResearched(research, true);
            player.getInventory().clear();
            dispenser.setType(org.bukkit.Material.DISPENSER);
            tableBlock.setType(org.bukkit.Material.CRAFTING_TABLE);
            var inventory = ((org.bukkit.block.Dispenser) dispenser.getState(false)).getInventory();
            for (int slot = 0; slot < 9; slot++) {
                recipeBefore[slot] = recipe[slot].serializeAsBytes();
                inventory.setItem(slot, recipe[slot].clone());
            }
            paxelCraftActive = true;
            paxelCraftEvents = 0;
            table.onInteract(player, tableBlock);
            require(paxelCraftEvents == 1, "Paxel did not produce exactly one real craft event");
            var outputs = Arrays.stream(inventory.getContents())
                    .filter(item -> item != null && !item.getType().isAir()).toList();
            require(outputs.size() == 1, "Paxel left ingredients or unexpected outputs");
            var crafted = outputs.getFirst();
            require(crafted.getAmount() == 1 && crafted.isSimilar(paxel.getItem())
                            && paxel.getItem().isSimilar(crafted)
                            && crafted.getItemMeta().equals(paxel.getItem().getItemMeta()),
                    "Paxel delivered output identity/quantity mismatch");
            require(player.getInventory().isEmpty(), "Paxel leaked extra output to player");
            require(player.performCommand("sf give " + NAME + " ADVENTURERS_PAXEL 1"), "Paxel reference give rejected");
            verifyGivenStack(player, paxel.getItem(), 1);
            var given = player.getInventory().getItem(0);
            require(crafted.isSimilar(given) && given.isSimilar(crafted), "Crafted/given Paxel differ");
            require(Arrays.equals(templateBefore, paxel.getItem().serializeAsBytes()), "Paxel template mutated");
            for (int slot = 0; slot < 9; slot++) {
                require(Arrays.equals(recipeBefore[slot], recipe[slot].serializeAsBytes()), "Paxel ingredient template mutated");
            }
        } finally {
            paxelCraftActive = false;
            // Remove disposable test contents before removing their container: otherwise
            // native block removal can drop the crafted Paxel into the next probe.
            if (dispenser.getState(false) instanceof org.bukkit.block.Dispenser state) {
                state.getInventory().clear();
            }
            dispenser.setType(org.bukkit.Material.AIR);
            tableBlock.setType(org.bukkit.Material.AIR);
            player.getInventory().clear();
            player.removeAttachment(permission);
            if (!researched) profile.setResearched(research, false);
        }
        plugin.pass("player-paxel-craft");
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onPaxelCraft(io.github.thebusybiscuit.slimefun4.api.events.MultiBlockCraftEvent event) {
        if (!paxelCraftActive || !NAME.equals(event.getPlayer().getName())) return;
        owned(event.getPlayer());
        require(!event.isCancelled() && "ENHANCED_CRAFTING_TABLE".equals(event.getMachine().getId()),
                "Paxel craft cancelled or wrong machine");
        require(SlimefunItem.getByItem(event.getOutput()) == SlimefunItem.getById("ADVENTURERS_PAXEL")
                        && event.getOutput().getAmount() == 1, "Paxel craft event output differs");
        paxelCraftEvents++;
    }

    private void verifyCraftOutput(Player player) throws Exception {
        require(stage.equals("seed"), "Craft probe outside disposable seed phase");
        owned(player);
        var wire = SlimefunItem.getById("COPPER_WIRE");
        var copper = SlimefunItem.getById("COPPER_INGOT");
        var machine = SlimefunItem.getById("ENHANCED_CRAFTING_TABLE");
        require(wire != null && copper != null
                        && machine instanceof io.github.thebusybiscuit.slimefun4.implementation.items.multiblocks.EnhancedCraftingTable,
                "Missing crafting fixture registrations");
        var profile = io.github.thebusybiscuit.slimefun4.api.player.PlayerProfile.find(player).orElseThrow();
        var research = wire.getResearch();
        boolean researched = research == null || profile.hasUnlocked(research);
        byte[] wireBefore = wire.getItem().serializeAsBytes();
        byte[] copperBefore = copper.getItem().serializeAsBytes();
        var dispenserBlock = player.getLocation().getBlock().getRelative(0, 3, 0);
        var tableBlock = dispenserBlock.getRelative(0, 1, 0);
        require(Bukkit.isOwnedByCurrentRegion(dispenserBlock) && Bukkit.isOwnedByCurrentRegion(tableBlock),
                "Craft fixture outside player region");
        require(dispenserBlock.getType().isAir() && tableBlock.getType().isAir(), "Craft fixture space occupied");
        var permission = player.addAttachment(plugin, "slimefun.cheat.items", true);
        try {
            if (!researched) profile.setResearched(research, true);
            dispenserBlock.setType(org.bukkit.Material.DISPENSER);
            tableBlock.setType(org.bukkit.Material.CRAFTING_TABLE);
            var inventory = ((org.bukkit.block.Dispenser) dispenserBlock.getState(false)).getInventory();
            player.getInventory().clear();
            require(player.performCommand("sf give " + NAME + " COPPER_INGOT 3"), "Ingredient give rejected");
            verifyGivenStack(player, copper.getItem(), 3);
            ItemStack ingredient = player.getInventory().getItem(0);
            require(ingredient != null, "Missing actual given ingredients");
            for (int slot = 3; slot <= 5; slot++) {
                ItemStack one = ingredient.clone();
                one.setAmount(1);
                inventory.setItem(slot, one);
            }
            player.getInventory().clear();
            // Invoke the real production handler, including matching, event, consumption and output service.
            // This does not simulate or claim network right-click/multiblock discovery coverage.
            var table = (io.github.thebusybiscuit.slimefun4.implementation.items.multiblocks.EnhancedCraftingTable) machine;
            craftProbeActive = true;
            craftEvents = 0;
            ItemStack middle = inventory.getItem(4);
            inventory.setItem(4, null);
            byte[][] incomplete = inventoryBytes(inventory);
            table.onInteract(player, tableBlock);
            require(craftEvents == 0, "Incomplete recipe emitted a craft event");
            require(Arrays.deepEquals(incomplete, inventoryBytes(inventory)),
                    "Incomplete recipe consumed or produced items");
            inventory.setItem(4, middle);
            byte[][] complete = inventoryBytes(inventory);
            cancelCraft = true;
            table.onInteract(player, tableBlock);
            require(craftEvents == 1, "Cancelled craft did not reach the native event");
            require(Arrays.deepEquals(complete, inventoryBytes(inventory)),
                    "Cancelled craft consumed or produced items");
            require(player.getInventory().isEmpty(), "Rejected craft leaked output to player");
            cancelCraft = false;
            table.onInteract(player, tableBlock);
            require(craftEvents == 2, "Successful craft did not reach the native event");
            var outputs = Arrays.stream(inventory.getContents())
                    .filter(item -> item != null && !item.getType().isAir()).toList();
            require(outputs.size() == 1, "Craft left ingredients or unexpected outputs");
            ItemStack crafted = outputs.getFirst();
            require(crafted.getAmount() == 8 && wire.getItem().isSimilar(crafted)
                            && crafted.isSimilar(wire.getItem()), "Craft output identity/quantity mismatch");
            require(player.performCommand("sf give " + NAME + " COPPER_WIRE 8"), "Reference give rejected");
            verifyGivenStack(player, wire.getItem(), 8);
            var folder = plugin.getDataFolder().toPath();
            Files.write(folder.resolve("identity-crafted-wire.bin"), crafted.serializeAsBytes());
            Files.write(folder.resolve("identity-given-wire.bin"),
                    player.getInventory().getItem(0).serializeAsBytes());
            craftedForStorage = crafted.clone();
            givenForStorage = player.getInventory().getItem(0).clone();
            inventory.clear();
            require(player.getInventory().addItem(crafted).isEmpty(), "Craft/give merge overflow");
            verifyGivenStack(player, wire.getItem(), 16);
            require(Arrays.equals(wireBefore, wire.getItem().serializeAsBytes())
                            && Arrays.equals(copperBefore, copper.getItem().serializeAsBytes()),
                    "Craft mutated registered template");
        } finally {
            craftProbeActive = false;
            cancelCraft = false;
            dispenserBlock.setType(org.bukkit.Material.AIR);
            tableBlock.setType(org.bukkit.Material.AIR);
            player.getInventory().clear();
            player.removeAttachment(permission);
            if (!researched) profile.setResearched(research, false);
        }
        plugin.pass("player-identity-craft");
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onIdentityCraft(io.github.thebusybiscuit.slimefun4.api.events.MultiBlockCraftEvent event) {
        if (!craftProbeActive || !NAME.equals(event.getPlayer().getName())) return;
        try {
            owned(event.getPlayer());
            require("ENHANCED_CRAFTING_TABLE".equals(event.getMachine().getId()), "Unexpected craft machine");
            require(SlimefunItem.getById("COPPER_WIRE").getItem().isSimilar(event.getOutput())
                            && event.getOutput().getAmount() == 8, "Unexpected craft event output");
            require(!event.isCancelled(), "Craft was cancelled before probe control");
            craftEvents++;
            if (cancelCraft) event.setCancelled(true);
        } catch (Throwable failure) {
            event.setCancelled(true);
            plugin.fail(failure);
        }
    }

    private void verifyStoredOutputs(Player player, String phase) throws Exception {
        owned(player);
        var folder = plugin.getDataFolder().toPath();
        ItemStack crafted = player.getEnderChest().getItem(10);
        ItemStack given = player.getEnderChest().getItem(11);
        require(crafted != null && given != null, "Actual producer outputs missing from saved ender chest");
        require(Arrays.equals(crafted.serializeAsBytes(), Files.readAllBytes(folder.resolve("identity-crafted-wire.bin")))
                        && Arrays.equals(given.serializeAsBytes(), Files.readAllBytes(folder.resolve("identity-given-wire.bin"))),
                "Saved ender outputs changed identity or quantity");
        byte[][] before = inventoryBytes(player.getEnderChest());
        var merge = Bukkit.createInventory(null, 9);
        require(crafted.getAmount() == 8 && given.getAmount() == 8
                        && crafted.isSimilar(given) && given.isSimilar(crafted), "Stored output identity/quantity");
        require(merge.addItem(crafted.clone(), given.clone()).isEmpty(), "Stored output merge overflow");
        var stacks = Arrays.stream(merge.getContents()).filter(item -> item != null && !item.getType().isAir()).toList();
        require(stacks.size() == 1 && stacks.getFirst().getAmount() == 16, "Stored outputs lost or duplicated on merge");
        require(Arrays.deepEquals(before, inventoryBytes(player.getEnderChest())), "Storage inspection mutated ender chest");
        plugin.pass("player-identity-ender-" + phase);
    }

    private String inventorySummary(org.bukkit.inventory.Inventory inventory) {
        // Report only slot/material/quantity, never player identifiers or metadata/PDC values.
        var entries = new java.util.ArrayList<String>();
        for (int slot = 0; slot < inventory.getSize(); slot++) {
            var item = inventory.getItem(slot);
            if (item != null && !item.getType().isAir()) {
                entries.add(slot + ":" + item.getType() + "x" + item.getAmount());
            }
        }
        return entries.toString();
    }

    private byte[][] inventoryBytes(org.bukkit.inventory.Inventory inventory) {
        return Arrays.stream(inventory.getContents())
                .map(item -> item == null ? null : item.serializeAsBytes())
                .toArray(byte[][]::new);
    }

    private void verifyGivenStack(Player player, ItemStack template, int amount) {
        var stacks = Arrays.stream(player.getInventory().getStorageContents())
                .filter(item -> item != null && !item.getType().isAir())
                .toList();
        require(stacks.size() == 1, "Give output did not form exactly one stack");
        ItemStack actual = stacks.getFirst();
        require(actual.getAmount() == amount, "Give output lost or duplicated items");
        require(template.isSimilar(actual) && actual.isSimilar(template), "Give output differs from template");
        require(template.getItemMeta().equals(actual.getItemMeta()), "Give metadata differs from template");
    }

    private void disconnectBeforeCleanup(Player player) {
        // Exercise the same delayed entity scheduling contract as the join listener.
        // Folia retires this task; ordinary Paper executes it with the player offline.
        var task = Slimefun.getSchedulerService()
                .runForLater(
                        player,
                        () -> {
                            try {
                                require(
                                        !Slimefun.getSchedulerService().isFolia(),
                                        "Retired Folia player task executed");
                                require(!player.isOnline(), "Disconnect did not beat the cleanup delay");
                                disconnectedWorkSettled = true;
                            } catch (Throwable failure) {
                                plugin.fail(failure);
                            }
                        },
                        () -> disconnectedWorkSettled = true,
                        20L);
        require(!task.isCancelled(), "Could not queue the retirement probe");
        later(player, 2L, () -> {
            verifySavedPlayer(player, false);
            player.kick(Component.text("Doctor retirement probe"));
        });
    }

    private void verifySavedPlayer(Player player, boolean cleaned) throws Exception {
        ItemStack expected = plugin.expected(cleaned ? "clean-0" : "old-0");
        require(expected.equals(player.getInventory().getItem(0)), "Saved player inventory mismatch");
        require(expected.equals(player.getEnderChest().getItem(0)), "Saved ender chest mismatch");
        require(plugin.expected("clean-1").equals(player.getInventory().getItem(1)), "External model changed on join");
        require(
                plugin.expected("clean-5").equals(player.getInventory().getItem(2)),
                "Unknown addon item changed on join");
    }

    private void prepareBackpack(Player player) throws Exception {
        var profiles = Slimefun.getDatabaseManager().getProfileDataController();
        backpack = profiles.createBackpack(player, "Connected Doctor fixture", 77, 9);
        backpack.getInventory().setItem(0, plugin.expected("old-0"));
        verifyStoredOutputs(player, "before-backpack");
        backpack.getInventory().setItem(1, player.getEnderChest().getItem(10).clone());
        backpack.getInventory().setItem(2, player.getEnderChest().getItem(11).clone());
        profiles.saveBackpackInventoryAsync(backpack).get(10, TimeUnit.SECONDS);
        verifyBackpackOutputs(player, backpack.getUniqueId().toString(), "saved");
        Files.writeString(
                plugin.getDataFolder().toPath().resolve("player-backpack.uuid"),
                backpack.getUniqueId().toString());
    }

    private void verifyBackpackOutputs(Player player, String id, String phase) throws Exception {
        owned(player);
        var profiles = Slimefun.getDatabaseManager().getProfileDataController();
        var folder = plugin.getDataFolder().toPath();
        ItemStack[] actual = new ItemStack[2];
        String[] captures = {"identity-crafted-wire.bin", "identity-given-wire.bin"};
        byte[][] rowsBefore = new byte[2][];
        for (int index = 0; index < 2; index++) {
            var row = plugin.readSlot(profiles, DataScope.BACKPACK_INVENTORY, FieldKey.BACKPACK_ID, id, index + 1);
            Object raw = row.getValue(FieldKey.INVENTORY_ITEM);
            require(raw instanceof byte[], "Expected native backpack producer payload");
            rowsBefore[index] = ((byte[]) raw).clone();
            actual[index] = row.getItemStack(FieldKey.INVENTORY_ITEM);
            require(actual[index] != null && actual[index].getAmount() == 8
                            && Arrays.equals(actual[index].serializeAsBytes(), Files.readAllBytes(folder.resolve(captures[index]))),
                    "Backpack producer row identity/quantity changed");
        }
        require(actual[0].isSimilar(actual[1]) && actual[1].isSimilar(actual[0]), "Backpack cross-source identity");
        var merge = Bukkit.createInventory(null, 9);
        require(merge.addItem(actual).isEmpty(), "Backpack producer merge overflow");
        var stacks = Arrays.stream(merge.getContents()).filter(item -> item != null && !item.getType().isAir()).toList();
        require(stacks.size() == 1 && stacks.getFirst().getAmount() == 16, "Backpack producer merge lost or duplicated items");
        for (int index = 0; index < 2; index++) {
            Object after = plugin.readSlot(profiles, DataScope.BACKPACK_INVENTORY, FieldKey.BACKPACK_ID, id, index + 1)
                    .getValue(FieldKey.INVENTORY_ITEM);
            require(after instanceof byte[] && Arrays.equals(rowsBefore[index], (byte[]) after),
                    "Backpack verification rewrote producer row");
        }
        plugin.pass("player-identity-backpack-" + phase);
    }

    private void verifyLoadedBackpack(Player player, String id) throws Exception {
        owned(player);
        require(backpack == null, "Restart probe retained a backpack from an earlier process");
        var profiles = Slimefun.getDatabaseManager().getProfileDataController();
        var loaded = profiles.getBackpack(id);
        require(loaded != null && loaded.getUniqueId().toString().equals(id), "Backpack UUID reload mismatch");
        require(loaded.getOwner().getUniqueId().equals(player.getUniqueId()) && loaded.getId() == 77,
                "Backpack owner/number reload mismatch");
        require(loaded.getSize() == 9 && loaded.getName().equals("Connected Doctor fixture"),
                "Backpack size/name reload mismatch");
        var inventory = loaded.getInventory();
        require(inventory.getSize() == 9 && inventory.getHolder() == loaded, "Loaded backpack inventory holder/size");
        require(plugin.expected("clean-0").equals(inventory.getItem(0)), "Loaded backpack control slot changed");
        for (int slot = 3; slot < inventory.getSize(); slot++) {
            require(inventory.getItem(slot) == null, "Unexpected item in loaded backpack");
        }
        byte[][] before = inventoryBytes(inventory);
        var folder = plugin.getDataFolder().toPath();
        var crafted = inventory.getItem(1);
        var given = inventory.getItem(2);
        require(crafted != null && given != null && crafted.getAmount() == 8 && given.getAmount() == 8,
                "Loaded backpack output quantities");
        require(Arrays.equals(crafted.serializeAsBytes(), Files.readAllBytes(folder.resolve("identity-crafted-wire.bin")))
                        && Arrays.equals(given.serializeAsBytes(), Files.readAllBytes(folder.resolve("identity-given-wire.bin"))),
                "Loaded backpack output identity changed");
        require(crafted.isSimilar(given) && given.isSimilar(crafted), "Loaded backpack cross-source similarity");
        var merge = Bukkit.createInventory(null, 9);
        require(merge.addItem(crafted.clone(), given.clone()).isEmpty(), "Loaded backpack merge overflow");
        var stacks = Arrays.stream(merge.getContents()).filter(item -> item != null && !item.getType().isAir()).toList();
        require(stacks.size() == 1 && stacks.getFirst().getAmount() == 16, "Loaded backpack merge conservation");
        require(Arrays.deepEquals(before, inventoryBytes(inventory)), "Inspection mutated loaded backpack");
        verifyBackpackOutputs(player, id, "loaded");
    }

    private byte[] backpackBytes() throws Exception {
        Object value = plugin.readSlot(
                        Slimefun.getDatabaseManager().getProfileDataController(),
                        DataScope.BACKPACK_INVENTORY,
                        FieldKey.BACKPACK_ID,
                        backpack.getUniqueId().toString(),
                        0)
                .getValue(FieldKey.INVENTORY_ITEM);
        require(value instanceof byte[], "Expected the native backpack payload");
        return ((byte[]) value).clone();
    }

    private void cancelledOpen(Player player) throws Exception {
        prepareBackpack(player);
        byte[] original = backpackBytes();
        cancelOpen = true;
        require(player.openInventory(backpack.getInventory()) == null, "Cancelled backpack unexpectedly opened");
        player.getInventory().setItem(0, plugin.expected("old-0"));
        player.setItemOnCursor(plugin.expected("old-0"));
        later(player, 40L, () -> {
            require(cancelledOpenObserved && !opened, "Backpack open did not remain cancelled");
            require(
                    !player.getOpenInventory().getTopInventory().equals(backpack.getInventory()),
                    "Cancelled menu is visible");
            ItemStack expected = plugin.expected("old-0");
            require(expected.equals(backpack.getInventory().getItem(0)), "Cancelled open changed the backpack");
            require(expected.equals(player.getInventory().getItem(0)), "Cancelled open changed the player inventory");
            require(expected.equals(player.getItemOnCursor()), "Cancelled open changed the cursor");
            require(Arrays.equals(original, backpackBytes()), "Cancelled open rewrote the backpack row");
            player.setItemOnCursor(null);
            cancelOpen = false;
            plugin.pass("player-cancel-open");
        });
    }

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
    public void cancelOpen(InventoryOpenEvent event) {
        if (cancelOpen && backpack != null && event.getInventory().getHolder() == backpack) {
            event.setCancelled(true);
            cancelledOpenObserved = true;
        }
    }

    private void openBackpack(Player player) throws Exception {
        require(backpack != null && cancelledOpenObserved, "Missing cancelled backpack fixture");
        var profiles = Slimefun.getDatabaseManager().getProfileDataController();
        require(player.openInventory(backpack.getInventory()) != null, "Backpack open was cancelled");
        player.getInventory().setItem(0, plugin.expected("old-0"));
        player.setItemOnCursor(plugin.expected("old-0"));
        later(player, 40L, () -> {
            require(opened, "Native inventory-open event was not observed");
            require(
                    player.getOpenInventory().getTopInventory().equals(backpack.getInventory()),
                    "Backpack is not open");
            ItemStack expected = plugin.expected("clean-0");
            require(expected.equals(backpack.getInventory().getItem(0)), "Open backpack was not cleaned");
            require(expected.equals(player.getInventory().getItem(0)), "Inventory-open player stack was not cleaned");
            require(expected.equals(player.getItemOnCursor()), "Inventory-open cursor was not cleaned");
            require(
                    expected.equals(plugin.read(
                            profiles,
                            DataScope.BACKPACK_INVENTORY,
                            FieldKey.BACKPACK_ID,
                            backpack.getUniqueId().toString())),
                    "Open backpack cleanup was not saved");
            player.setItemOnCursor(null);
            player.closeInventory();
            verifyBackpackOutputs(player, backpack.getUniqueId().toString(), "opened");
            plugin.pass("player-open");
        });
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onOpen(InventoryOpenEvent event) {
        if (backpack == null || event.getInventory().getHolder() != backpack) return;
        try {
            owned((Player) event.getPlayer());
            opened = true;
        } catch (Throwable failure) {
            plugin.fail(failure);
        }
    }

    private void cancelledPickup(Player player) throws Exception {
        player.getInventory().clear();
        pickup = player.getWorld().dropItem(player.getLocation(), plugin.expected("old-0"));
        pickup.setGravity(false);
        pickup.setVelocity(new org.bukkit.util.Vector());
        cancelPickup = true;
        pickup.setPickupDelay(0);
        later(player, 40L, () -> {
            require(pickupObserved, "Cancelled native pickup was not observed");
            require(pickup.isValid() && Bukkit.isOwnedByCurrentRegion(pickup), "Cancelled pickup lost its item entity");
            require(
                    plugin.expected("old-0").equals(pickup.getItemStack()),
                    "Cancelled pickup changed the dropped stack");
            require(
                    Arrays.stream(player.getInventory().getStorageContents())
                            .allMatch(item -> item == null || item.getType().isAir()),
                    "Cancelled pickup moved an item into the inventory");
            // Keep the same entity out of reach until the positive-control phase.
            pickup.setPickupDelay(32767);
            plugin.pass("player-cancel-pickup");
        });
    }

    private void pickup(Player player) throws Exception {
        require(pickup != null && pickup.isValid() && cancelPickup, "Missing cancelled pickup fixture");
        cancelPickup = false;
        pickupObserved = false;
        pickup.setPickupDelay(0);
        later(player, 60L, () -> {
            require(pickupObserved, "Native player pickup event was not observed");
            require(!pickup.isValid(), "Picked-up entity is still alive");
            verifyPickedUp(player);
            plugin.pass("player-pickup");
        });
    }

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
    public void onPickup(EntityPickupItemEvent event) {
        if (pickup == null || !event.getItem().getUniqueId().equals(pickup.getUniqueId())) return;
        try {
            require(
                    event.getEntity() instanceof Player player && NAME.equals(player.getName()),
                    "Unexpected pickup owner");
            owned((Player) event.getEntity());
            require(Bukkit.isOwnedByCurrentRegion(pickup), "Pickup event ran outside item owner");
            require(
                    plugin.expected("old-0").equals(pickup.getItemStack()),
                    "Pickup fixture was cleaned before its event");
            pickupObserved = true;
            if (cancelPickup) event.setCancelled(true);
        } catch (Throwable failure) {
            plugin.fail(failure);
        }
    }

    private void verifyPickedUp(Player player) throws Exception {
        var stacks = Arrays.stream(player.getInventory().getStorageContents())
                .filter(item -> item != null && !item.getType().isAir())
                .toList();
        require(
                stacks.size() == 1 && plugin.expected("clean-0").equals(stacks.getFirst()),
                "Pickup lost, duplicated, or changed the stack");
        require(
                plugin.expected("clean-0").equals(player.getEnderChest().getItem(0)),
                "Ender chest cleanup did not persist");
    }

    private void owned(Player player) {
        require(
                player.isOnline() && Bukkit.isOwnedByCurrentRegion(player),
                "Player assertion ran outside its entity owner");
        if (Slimefun.getSchedulerService().isFolia())
            require(!Bukkit.isGlobalTickThread(), "Player probe ran globally on Folia");
    }

    private void later(Player player, long ticks, ProbeAction action) {
        var task = player.getScheduler()
                .runDelayed(
                        plugin,
                        ignored -> {
                            try {
                                owned(player);
                                action.run();
                            } catch (Throwable failure) {
                                plugin.fail(failure);
                            }
                        },
                        () -> plugin.fail(new IllegalStateException("Player retired before its probe completed")),
                        ticks);
        if (task == null) plugin.fail(new IllegalStateException("Could not schedule the connected-player probe"));
    }

    @FunctionalInterface
    private interface ProbeAction {
        void run() throws Exception;
    }
}
