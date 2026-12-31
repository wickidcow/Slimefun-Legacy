package io.github.thebusybiscuit.slimefun4.core.commands.subcommands;

import io.github.thebusybiscuit.slimefun4.core.services.ExternalResourcePackService;
import io.github.thebusybiscuit.slimefun4.core.services.stability.ResourcePackDoctorService;
import io.github.thebusybiscuit.slimefun4.implementation.Slimefun;
import java.util.Locale;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;

/** Defaults to read-only preview; confirm authorizes persistent install/uninstall maintenance. */
final class DoctorResourcePackCommand {
    private DoctorResourcePackCommand() {}

    static void run(Slimefun plugin, CommandSender sender, String[] args) {
        String mode;
        String action;
        ResourcePackDoctorService service = Slimefun.getItemDoctorService().getResourcePackDoctor();
        String string = action = args.length > 2 ? args[2].toLowerCase(Locale.ROOT) : "status";
        if (action.equals("status")) {
            DoctorResourcePackCommand.send(sender, "&6Slimefun Resource-Pack Doctor");
            showProgress(sender, service);
            ExternalResourcePackService delivery = new ExternalResourcePackService(plugin);
            DoctorResourcePackCommand.send(
                    sender,
                    "&7Delivery owner: &e" + delivery.getOwnershipMode().configValue() + " &8| &7Legacy sender: &e"
                            + delivery.isDeliveryEnabled());
            if (service.backupPath() != null) {
                DoctorResourcePackCommand.send(sender, "&7Backup: &f" + String.valueOf(service.backupPath()));
            }
            DoctorResourcePackCommand.usage(sender);
            return;
        }
        if (action.equals("live") || action.equals("off") || action.equals("clear")) {
            if (action.equals("off") && args.length == 3) {
                showBegin(sender, service.disableLiveRefresh());
            } else if (action.equals("live") && args.length == 4 && args[3].equalsIgnoreCase("confirm")) {
                var live = service.enableLiveRefresh();
                showBegin(sender, live);
                if (!live.accepted() && service.isSweepActive()) showProgress(sender, service);
            } else if (action.equals("clear") && args.length == 4 && args[3].equalsIgnoreCase("confirm")) {
                showBegin(sender, service.disableLiveRefresh());
            } else {
                send(
                        sender,
                        "&eNo changes. Live repair only covers deferred join/load items after a completed sync or refresh.");
                send(
                        sender,
                        "&7For existing items use /sf doctor rp sync scan. If new items look wrong, check the client pack and item-models.yml.");
                send(
                        sender,
                        "&7Live repair does not send textures. Without Networks, use /sf doctor rp live confirm after the pass.");
                send(sender, "&7/sf doctor rp off stops live repair and keeps the backup. Restart also turns it off.");
            }
            return;
        }
        if (action.equals("resume")) {
            if (args.length != 3) {
                usage(sender);
                return;
            }
            DoctorResourcePackCommand.showBegin(
                    sender, service.resume(result -> DoctorResourcePackCommand.showResult(sender, result)));
            return;
        }
        if (!action.equals("install")
                && !action.equals("uninstall")
                && !action.equals("refresh")
                && !action.equals("sync")) {
            DoctorResourcePackCommand.usage(sender);
            if (action.equals("scan") || action.equals("repair")) {
                send(
                        sender,
                        "&eTo preview existing items against your loaded item-models.yml, use /sf doctor rp sync scan.");
                send(sender, "&7This only scans. No items or settings were changed by this command.");
            }
            return;
        }
        String string2 = mode = args.length > 3 ? args[3].toLowerCase(Locale.ROOT) : "scan";
        if (args.length > 4 || (!mode.equals("scan") && !mode.equals("confirm"))) {
            DoctorResourcePackCommand.usage(sender);
            return;
        }
        DoctorResourcePackCommand.send(sender, "&6Resource-pack " + action + " using existing Slimefun IDs");
        if (action.equals("sync")) {
            send(sender, "&7Uses the loaded item-models.yml. Restart first if you edited the file.");
            send(sender, "&7Only enabled mappings with matching templates qualify. Disabled mappings stay off.");
            send(sender, "&7Updates missing, zero or recognized older values. Other nonzero values are preserved.");
            send(sender, "&eConfirmation starts one pass immediately. Back up first. Pack delivery stays unchanged.");
        } else if (action.equals("refresh")) {
            send(sender, "&7Missing, zero and recognized older models are updated to the paired v84 map.");
            DoctorResourcePackCommand.send(
                    sender,
                    "&eUnknown custom mappings and models are not overwritten. Confirm prepares mappings; restart before migration.");
            send(sender, "&7Use the matching v84 pack. Confirmation schedules one upgrade pass after restart.");
            send(
                    sender,
                    "&7New servers need no repair. Live repair is a separate upgrade option and expires on restart.");
        } else {
            send(sender, "&7Exact bundled mappings reset to 0 and known stale first model floats are removed.");
        }
        send(sender, "&7IDs, quantities, charge, backpack identities, names and lore are preserved.");
        if (action.equals("install")) {
            DoctorResourcePackCommand.send(
                    sender,
                    "&7Pack: &ehttps://github.com/wickidcow/SFL_RP_Official/releases/download/v4.1.0-id-preview.1/SlimefunLegacyRP.zip");
            DoctorResourcePackCommand.send(
                    sender, "&eThis is the ID-pack preview release. Test your client and combined ItemsAdder pack.");
            DoctorResourcePackCommand.send(
                    sender, "&7An external pack owner stays external; merge the ID pack through that manager.");
        }
        DoctorResourcePackCommand.coverage(sender);
        if (mode.equals("confirm")) {
            DoctorResourcePackCommand.showBegin(
                    sender, service.begin(action, result -> DoctorResourcePackCommand.showResult(sender, result)));
        } else if (!service.scan(action, result -> {
            DoctorResourcePackCommand.showResult(sender, result);
            DoctorResourcePackCommand.send(
                    sender, "&7Review the results and make a full server backup before confirming this operation.");
            if (action.equals("sync")) {
                showSyncCandidates(sender, result);
                send(sender, "&7During maintenance, use /sf doctor rp sync confirm for one pass.");
            }
        })) {
            DoctorResourcePackCommand.send(
                    sender,
                    "&eDoctor is busy, stopping, or the required model plan is unavailable. Check the log and resource-pack status.");
            if (service.isSweepActive()) showProgress(sender, service);
        } else {
            if (action.equals("sync") || action.equals("refresh")) DoctorNetworksStorage.preview(sender);
            DoctorResourcePackCommand.send(
                    sender, "&aStarted a read-only preview; pack settings and items are unchanged.");
        }
    }

    static void showProgress(CommandSender sender, ResourcePackDoctorService service) {
        for (String line : service.statusLines()) {
            send(sender, (line.startsWith("Running |") || line.startsWith("Last pass |") ? "&e" : "&7") + line);
        }
    }

    private static void showSyncCandidates(CommandSender sender, ResourcePackDoctorService.SweepResult result) {
        var counts = new java.util.HashMap<>(result.loaded().getItemModelCandidateCounts());
        result.persisted().getItemModelCandidateCounts().forEach((id, count) -> counts.merge(id, count, Long::sum));
        counts.entrySet().stream()
                .sorted(java.util.Map.Entry.<String, Long>comparingByValue()
                        .reversed()
                        .thenComparing(java.util.Map.Entry.comparingByKey()))
                .limit(12)
                .forEach(entry ->
                        send(sender, "&7  Sync candidate: &f" + entry.getKey() + " &8x &e" + entry.getValue()));
        if (counts.size() > 12) {
            send(sender, "&7Additional candidate model IDs: " + (counts.size() - 12));
        }
    }

    private static void showBegin(CommandSender sender, ResourcePackDoctorService.BeginResult result) {
        DoctorResourcePackCommand.send(sender, (result.accepted() ? "&a" : "&c") + result.message());
        if (result.backup() != null) {
            DoctorResourcePackCommand.send(
                    sender, "&7Configuration and affected-item backup: &f" + String.valueOf(result.backup()));
        }
    }

    private static void showResult(CommandSender sender, ResourcePackDoctorService.SweepResult result) {
        result.loaded().storageSummary().forEach(line -> send(sender, line));
        DoctorResourcePackCommand.send(sender, "&7" + result.description());
        DoctorResourcePackCommand.send(
                sender,
                "&7Model update candidates: loaded/backpacks &e"
                        + result.loaded().getItemModelCandidates() + " &8| &7unloaded Slimefun inventories &e"
                        + result.persisted().getItemModelCandidates());
        DoctorResourcePackCommand.send(
                sender,
                "&7Template/model conflicts preserved: &e"
                        + (result.loaded().getItemModelConflicts()
                                + result.persisted().getItemModelConflicts()));
        long readiness = result.loaded().getItemModelReadinessDeferrals()
                + result.persisted().getItemModelReadinessDeferrals();
        if (readiness != 0L) {
            java.util.Map<String, Long> reasons =
                    new java.util.TreeMap<>(result.loaded().getItemModelReadinessDeferralCounts());
            result.persisted()
                    .getItemModelReadinessDeferralCounts()
                    .forEach((reason, count) -> reasons.merge(reason, count, Long::sum));
            DoctorResourcePackCommand.send(sender, "&eInventory readiness deferrals: " + readiness + " | " + reasons);
            DoctorResourcePackCommand.send(
                    sender, "&7Unready cached inventories are protected and are not included in unloaded-row totals.");
        }
        if (result.coldCachedRows() != 0L) {
            DoctorResourcePackCommand.send(
                    sender,
                    "&eProtected saved rows: " + result.coldCachedRows() + " across " + result.coldCachedOwners()
                            + " cached owners not yet loaded.");
            if (result.loaded().isRepairMode()) {
                send(
                        sender,
                        "&7Check /sf doctor rp status before resuming. Networks menus stay offline during maintenance.");
            } else {
                send(sender, "&7A preview leaves these rows unchanged. Run another preview after the menus load.");
            }
        }
        java.util.Map<String, Long> conflicts =
                new java.util.HashMap<>(result.loaded().getItemModelConflictCounts());
        result.persisted().getItemModelConflictCounts().forEach((id, count) -> conflicts.merge(id, count, Long::sum));
        conflicts.entrySet().stream()
                .sorted(java.util.Map.Entry.<String, Long>comparingByValue()
                        .reversed()
                        .thenComparing(java.util.Map.Entry.comparingByKey()))
                .limit(12)
                .forEach(entry -> DoctorResourcePackCommand.send(
                        sender, "&7  Preserved model conflict: &f" + entry.getKey() + " &8x &e" + entry.getValue()));
        if (conflicts.size() > 12) {
            DoctorResourcePackCommand.send(sender, "&7Additional conflicting item IDs: " + (conflicts.size() - 12));
        }
        long managed = result.loaded().getItemModelManagedOwnerDeferrals()
                + result.persisted().getItemModelManagedOwnerDeferrals();
        long unresolved = result.loaded().getItemModelUnresolvedOwnerDeferrals()
                + result.persisted().getItemModelUnresolvedOwnerDeferrals();
        if (managed != 0L || unresolved != 0L) {
            DoctorResourcePackCommand.send(
                    sender,
                    "&eOwner-managed targets deferred: " + managed
                            + " | Unresolved-owner targets deferred: " + unresolved
                            + " (inventory/row encounters, not item counts)");
        }
        if (result.storageBusy()
                || readiness != 0L
                || result.coldCachedRows() != 0L
                || managed != 0L
                || unresolved != 0L
                || result.deferredRows() != 0L
                || result.loaded().getFailures() != 0L
                || result.persisted().getFailures() != 0L
                || result.loaded().getItemModelConflicts() != 0L
                || result.persisted().getItemModelConflicts() != 0L) {
            DoctorResourcePackCommand.send(
                    sender,
                    "&eSome targets or models remain deferred or conflicting. Review the findings before confirming or resuming.");
        }
        DoctorResourcePackCommand.coverage(sender);
        send(sender, "&7Use /sf doctor rp status to review the saved operation and live repair setting.");
    }

    private static void coverage(CommandSender sender) {
        DoctorResourcePackCommand.send(
                sender, "&7Visits online inventories/ender chests, loaded containers/drops, and database backpacks.");
        DoctorResourcePackCommand.send(
                sender, "&7Also visits eligible unloaded Slimefun rows and regular/glow item frames.");
        DoctorResourcePackCommand.send(
                sender, "&eNested bundles/shulkers: depth 4; deeper storage is not fully inspected.");
        DoctorResourcePackCommand.send(
                sender,
                "&eOffline players and unloaded vanilla storage require a later pass or temporary live repair.");
        DoctorResourcePackCommand.send(
                sender, "&ePrivate bags, shops, addon storage and unavailable IDs require qualified owner adapters.");
        DoctorResourcePackCommand.send(
                sender, "&7This pass is not proof that every stored item in the world is updated.");
    }

    private static void usage(CommandSender sender) {
        DoctorResourcePackCommand.send(
                sender,
                "&e/sf doctor resource-pack <status|install [scan|confirm]|uninstall [scan|confirm]|refresh [scan|confirm]|sync [scan|confirm]|resume|live confirm|off>");
    }

    private static void send(CommandSender sender, String message) {
        Runnable send = () -> sender.sendMessage(
                (Component) LegacyComponentSerializer.legacyAmpersand().deserialize("&6[Slimefun Doctor] " + message));
        if (sender instanceof Player) {
            Player player = (Player) sender;
            Slimefun.getSchedulerService().runFor((Entity) player, send);
        } else {
            send.run();
        }
    }
}
