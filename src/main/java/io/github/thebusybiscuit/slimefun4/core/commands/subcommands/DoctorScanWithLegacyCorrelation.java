package io.github.thebusybiscuit.slimefun4.core.commands.subcommands;

import io.github.thebusybiscuit.slimefun4.core.services.stability.ItemDoctorReport;
import io.github.thebusybiscuit.slimefun4.core.services.stability.ItemDoctorService;
import io.github.thebusybiscuit.slimefun4.core.services.stability.LegacyItemSchemaValidationRunner;
import io.github.thebusybiscuit.slimefun4.implementation.Slimefun;
import java.util.logging.Level;
import javax.annotation.Nonnull;
import org.bukkit.command.CommandSender;

/** Runs the read-only Item Doctor scan with legacy ID and same-ID schema correlation enabled. */
final class DoctorScanWithLegacyCorrelation {

    private DoctorScanWithLegacyCorrelation() {}

    static void run(@Nonnull Slimefun plugin, @Nonnull CommandSender sender) {
        if (!sender.hasPermission("slimefun.command.doctor")) {
            Slimefun.getLocalization().sendMessage(sender, "messages.no-permission", true);
            return;
        }

        ItemDoctorService service = Slimefun.getItemDoctorService();
        if (!service.isEnabled()) {
            send(sender, "&cThe item doctor is disabled in config.yml.");
            return;
        }

        boolean started = service.startMigrationAwareServerRun(report -> {
            send(sender, "&7Item traversal complete. Validating addon-owned persistent-state claims...");
            LegacyItemSchemaValidationRunner.validate(report)
                    .whenComplete((ignored, error) -> Slimefun.getSchedulerService()
                            .run(() -> {
                                if (error != null) {
                                    plugin.getLogger()
                                            .log(
                                                    Level.WARNING,
                                                    "Legacy schema validation phase ended unexpectedly; no migration was authorized.",
                                                    error);
                                    send(
                                            sender,
                                            "&cSchema validation ended unexpectedly. Treat validation-required candidates as manual-only.");
                                }
                                send(sender, "&aSlimefun item doctor migration scan completed. Phase 1 of 2.");
                                sendProgress(sender, report);
                                DoctorLegacyIdCorrelation.send(sender, report);
                                DoctorSchemaMigrationCorrelation.send(sender, report);
                                DoctorNextSteps.send(sender, report);
                                if (error == null) checkStacks(sender, service, report);
                                if (report.getUnknownIds() > 0
                                        || report.getUnresolvedTemplates() > 0
                                        || report.getUnknownBlockIds() > 0) {
                                    send(
                                            sender,
                                            "&eSome old or unknown data remains protected because Doctor cannot prove a safe rewrite.");
                                }
                            }));
        });

        if (!started) {
            send(sender, "&eA server-wide item doctor run is already active. Use /sf doctor status.");
            return;
        }

        send(sender, "&aStarted a batched server-wide Slimefun Doctor migration scan.");
        DoctorNetworksStorage.preview(sender);
        send(
                sender,
                "&7Private barrel and drawer checks cover supported loaded owners only. Use /sf doctor update scan to review eligible changes.");
        send(
                sender,
                "&7This is a dry run. It reports legacy IDs, placed-block identity and addon-owned schema candidates without changing data.");
        send(
                sender,
                "&7It covers online inventories, loaded Slimefun blocks/machines, nested containers, and all backpacks.");
        send(
                sender,
                "&7Schema probes receive cloned items; persistent-state validators are read-only and run after traversal.");
        send(
                sender,
                "&7Bounded read-only identity comparisons use registered templates; candidates never authorize repair.");
        send(
                sender,
                "&7The scan does not force-load the world. Offline/unloaded data is handled only when loaded normally.");
    }

    static void checkStacks(CommandSender sender, ItemDoctorService service, ItemDoctorReport report) {
        if (report.getFailures() != 0) {
            send(sender, "&cStack comparison skipped after failures. Resolve them before scanning again.");
            return;
        }
        Slimefun.getSchedulerService().run(() -> {
            if (!service.isEnabled() || service.getLastReport() != report) {
                send(sender, "&eStack comparison skipped. The Doctor run changed or Doctor is disabled.");
                return;
            }
            send(
                    sender,
                    "&6Phase 2 of 2. Checking lore, loaded models and stack metadata. See /sf doctor update status.");
            service.getResourcePackDoctor().checkStackCompatibility(report.isRepairMode(), line -> send(sender, line));
        });
    }

    private static void sendProgress(CommandSender sender, ItemDoctorReport report) {
        report.storageSummary().forEach(line -> send(sender, line));
        send(sender, "&7Inventories: &e" + report.getInventories() + " &8| &7Backpacks: &e" + report.getBackpacks());
        send(
                sender,
                "&7Stacks scanned: &e" + report.getScannedStacks() + " &8| &7Slimefun: &e"
                        + report.getSlimefunStacks());
        send(
                sender,
                "&7Chinese item presentation: &e" + report.getCjkStacks() + " &8| &7Item repairs: &a"
                        + report.getRepairedStacks());
        send(
                sender,
                "&7Placed Slimefun blocks: &e" + report.getScannedBlocks() + " &8| &7Chinese names: &e"
                        + report.getCjkBlocks() + " &8| &7Block-name repairs: &a" + report.getRepairedBlocks());
        send(
                sender,
                "&7Stored block IDs: legacy/alias &e" + report.getLegacyBlockIds() + " &8| &7unknown &c"
                        + report.getUnknownBlockIds());
        send(
                sender,
                "&7Declared legacy-ID item candidates: &e" + report.getLegacyMigrationCandidates()
                        + " &8| &7Distinct IDs: &e"
                        + report.getLegacyMigrationCandidateCounts().size());
        send(
                sender,
                "&7Same-ID schema candidates: &e" + report.getSchemaMigrationCandidates()
                        + " &8| &7Validated candidate stacks: &e" + report.getSchemaValidatedCandidates());
        send(sender, "&6Historical item identity vs registered template &8(read-only, bounded)");
        send(
                sender,
                "&7Registered stacks encountered: &e" + report.getIdentityObserved()
                        + " &8| &7Compared: &e" + report.getIdentityCompared()
                        + " &8| &7Deferred (safety budget): &e" + report.getIdentityDeferred());
        send(
                sender,
                "&7Exact template match: &a" + report.getIdentityTemplateMatches()
                        + " &8| &7Presentation-only candidates: &e" + report.getIdentityPresentationCandidates()
                        + " &8| &7Other differences: &c" + report.getIdentityOtherDifferences()
                        + " &8| &7Unavailable: &e" + report.getIdentityUnavailable());
        send(sender, "&7Blank-lore layout variants (diagnostic only): &e" + report.getIdentityBlankLoreVariants());
        if (!report.getIdentityBlankLoreVariantIds().isEmpty()) {
            send(
                    sender,
                    "&7Blank-lore item ID samples: &e" + String.join(", ", report.getIdentityBlankLoreVariantIds()));
        }
        if (!report.getIdentityPresentationCandidateIds().isEmpty()) {
            send(
                    sender,
                    "&7Presentation candidate item ID samples: &e"
                            + String.join(", ", report.getIdentityPresentationCandidateIds()));
        }
        send(sender, "&8A template difference can be intentional addon state. This is NOT a repair plan");
        send(sender, "&8or validation of every machine producer. Compare actual old/new held items with");
        send(sender, "&e/sf doctor identity compare &8before considering a backed-up, opt-in repair.");
        send(sender, "&7Item-model candidates: &e" + report.getItemModelCandidates());
        send(
                sender,
                "&7Unknown item IDs: &e" + report.getUnknownIds() + " &8| &7No English template: &e"
                        + report.getUnresolvedTemplates() + " &8| &7Failures: &c" + report.getFailures());
        if (!report.getUnknownIdSamples().isEmpty()) {
            send(sender, "&7Unknown item-ID samples: &e" + String.join(", ", report.getUnknownIdSamples()));
        }
        if (!report.getLegacyBlockIdSamples().isEmpty()) {
            send(sender, "&7Legacy/alias block-ID samples: &e" + String.join(", ", report.getLegacyBlockIdSamples()));
        }
        if (!report.getUnknownBlockIdSamples().isEmpty()) {
            send(sender, "&7Unknown block-ID samples: &e" + String.join(", ", report.getUnknownBlockIdSamples()));
        }
        if (!report.getUnresolvedTemplateSamples().isEmpty()) {
            send(
                    sender,
                    "&7Unresolved template samples: &e" + String.join(", ", report.getUnresolvedTemplateSamples()));
        }
        if (report.isComplete()) {
            send(sender, "&7Traversal duration: &e" + Math.max(1L, report.getDurationMillis() / 1000L) + " second(s)");
        }
    }

    private static void send(CommandSender sender, String message) {
        sender.sendMessage(message.replace('&', '\u00A7'));
    }
}
