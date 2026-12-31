package io.github.thebusybiscuit.slimefun4.core.commands.subcommands;

import io.github.thebusybiscuit.slimefun4.core.services.ExternalResourcePackService;
import io.github.thebusybiscuit.slimefun4.core.services.stability.ItemDoctorReport;
import io.github.thebusybiscuit.slimefun4.implementation.Slimefun;
import javax.annotation.Nonnull;
import org.bukkit.command.CommandSender;

/** Prints actionable follow-up commands for findings from a completed Item Doctor traversal. */
final class DoctorNextSteps {

    private DoctorNextSteps() {}

    static void send(@Nonnull CommandSender sender, @Nonnull ItemDoctorReport report) {
        boolean any = false;
        send(sender, "&6Slimefun Doctor Next Steps");

        var pack = Slimefun.getItemDoctorService().getResourcePackDoctor();
        boolean packRunning = pack.isSweepActive();
        if (packRunning || !report.isComplete()) {
            send(sender, packRunning ? "&e  /sf doctor rp status" : "&e  /sf doctor status");
            return;
        }

        var delivery = new ExternalResourcePackService(Slimefun.instance());
        int packEnableMappings = Slimefun.getItemTextureService().getHostedPackEnableCandidateCount();
        if (!report.isRepairMode()
                && !report.hasModelCandidatesToReview()
                && delivery.isDeliveryEnabled()
                && !delivery.hasOwnershipContradiction()
                && packEnableMappings > 0) {
            send(sender, "&7Optional bundled mappings set to zero: &f" + packEnableMappings);
            send(sender, "&7Keep intentional zeros. Only to adopt the official pack, preview:");
            send(sender, "&6  /sf doctor rp refresh scan");
            any = true;
        }

        int v52Mappings = Slimefun.getItemTextureService().getHostedPackRollbackCandidateCount();
        if (Slimefun.getItemTextureService().wasHostedPackModelMigrationApplied() && v52Mappings > 0) {
            send(sender, "&eHistorical v4.1.52 bundled item-model mappings are still active: &f" + v52Mappings);
            send(
                    sender,
                    "&8  Active mappings may be intentional when a custom/combined pack still uses Slimefun models.");
            send(sender, "&8  Legacy's sender being disabled is not evidence that these mappings should be removed.");
            send(sender, "&7  Only if you intentionally want to unwind the bundled mappings, inspect:");
            send(sender, "&6  /sf doctor item-models remove-resourcepack-texture-ids");
            any = true;
        }

        boolean presentationFound = report.getCjkStacks() > 0 || report.getCjkBlocks() > 0;
        if (!report.isRepairMode() && presentationFound) {
            send(sender, "&eVerified name, lore and model repair is available:");
            send(sender, "&6  /sf doctor repair confirm");
            send(
                    sender,
                    "&8  This repairs only presentation Doctor can prove safe; specialized lanes below remain separate.");
            any = true;
        }

        if (!report.isRepairMode() && report.getIdentityPresentationCandidates() > 0) {
            send(
                    sender,
                    "&eRead-only historical presentation candidates: &f" + report.getIdentityPresentationCandidates());
            send(sender, "&6  /sf doctor identity compare");
            send(sender, "&8  Use a genuine old item in main hand and a current item in offhand.");
            send(sender, "&6  /sf doctor identity repair scan");
            send(sender, "&8  Single held-stack preview only. Confirm requires an exact backup and unchanged items.");
            send(sender, "&8  Stack repair only updates verified differences. Compare any remaining mismatches.");
            any = true;
        }

        if (!report.isRepairMode() && report.getIdentityBlankLoreVariants() > 0) {
            send(
                    sender,
                    "&eOld Slimefun items with only blank lore-line layout differences: &f"
                            + report.getIdentityBlankLoreVariants());
            send(sender, "&6  /sf doctor identity compare");
            send(sender, "&8  These are read-only diagnostics, not permission for an automatic chest repair.");
            send(sender, "&8  Test a genuine old/new pair on a backed-up staging clone before any conversion.");
            any = true;
        }

        if (report.getSchemaMigrationCandidates() > 0) {
            send(sender, "&eAddon-owned same-ID schema candidates: &f" + report.getSchemaMigrationCandidates());
            send(sender, "&6  /sf doctor migrations schemas scan");
            send(sender, "&8  Then run the exact schemas execute <plugin> <fingerprint> command it prints.");
            send(
                    sender,
                    "&8  Re-scan between providers. /sf doctor repair confirm does not run addon schema migrators.");
            any = true;
        }

        if (report.getItemModelCandidates() > 0) {
            send(
                    sender,
                    "&7Last traversal | model candidates &f" + report.getItemModelCandidates() + " &7| repairs &a"
                            + report.getItemModelRepairs());
            if (report.hasModelCandidatesToReview()) {
                send(sender, "&7Choose a preview according to the intended change:");
                send(sender, "&6  /sf doctor rp sync scan &7uses the loaded item-models.yml.");
                send(sender, "&6  /sf doctor rp refresh scan &7previews adopting official mappings.");
                send(sender, "&6  /sf doctor item-models scan &7is only for removing disabled bundled models.");
            } else {
                send(sender, "&7All counted candidates have a reported repair. Deferred storage is separate.");
            }
            send(sender, "&7For pack passes, review saved rows and deferrals with &f/sf doctor rp status&7.");
            any = true;
        }

        if (report.getLegacyMigrationCandidates() > 0) {
            send(sender, "&eDeclared legacy item-ID candidates: &f" + report.getLegacyMigrationCandidates());
            send(sender, "&6  /sf doctor migrations plan");
            send(sender, "&6  /sf doctor migrations providers");
            send(
                    sender,
                    "&8  Then run /sf doctor migrations scan <plugin> and its printed fingerprinted execute command.");
            any = true;
        }

        if (report.getLegacyBlockIds() > 0) {
            send(sender, "&eLegacy/alias placed-block IDs: &f" + report.getLegacyBlockIds());
            send(sender, "&6  /sf doctor upgrade plan");
            send(
                    sender,
                    "&8  The upgrade plan identifies the correct block/provider migration lane; core repair does not rewrite identity.");
            any = true;
        }

        if (report.getUnknownIds() > 0) {
            send(sender, "&eUnknown Slimefun item IDs: &f" + report.getUnknownIds());
            send(sender, "&6  /sf doctor migrations unknown");
            send(
                    sender,
                    "&8  Unknown IDs are not guessed or rewritten until an addon mapping/provider establishes ownership.");
            any = true;
        }

        if (report.getUnknownBlockIds() > 0) {
            send(sender, "&eUnknown placed-block IDs: &f" + report.getUnknownBlockIds());
            send(sender, "&6  /sf doctor upgrade plan");
            send(
                    sender,
                    "&8  Doctor will not guess a block identity; review the migration/provider lane shown by the plan.");
            any = true;
        }

        if (report.getItemModelReadinessDeferrals() > 0) {
            send(sender, "&eInventory readiness deferrals (encounters): &f" + report.getItemModelReadinessDeferrals());
            send(sender, "&7  " + report.getItemModelReadinessDeferralCounts());
            send(sender, "&8  These targets were protected, not repaired or counted as failures.");
            any = true;
        }

        long managed = report.getItemModelManagedOwnerDeferrals();
        long unresolved = report.getItemModelUnresolvedOwnerDeferrals();
        if (managed != 0 || unresolved != 0) {
            send(
                    sender,
                    "&eModel ownership deferrals (encounters) | managed &f" + managed + " &e| unresolved &f"
                            + unresolved);
            send(sender, "&7  Check each storage owner separately. For shops, compare listings and stock together.");
            any = true;
        }

        if (report.getFailures() > 0) {
            send(sender, "&eDoctor traversal failures: &f" + report.getFailures());
            send(sender, "&6  /sf doctor report");
            send(sender, "&8  Review the support report and console exception before attempting migration or repair.");
            any = true;
        }

        if (report.isRepairMode()) {
            long remainingItems = Math.max(0L, report.getCjkStacks() - report.getRepairedStacks());
            long remainingBlocks = Math.max(0L, report.getCjkBlocks() - report.getRepairedBlocks());
            if (remainingItems > 0
                    || remainingBlocks > 0
                    || report.getUnresolvedTemplates() > 0
                    || report.getUnknownIds() > 0) {
                send(sender, "&eCore repair left protected or unresolved data.");
                send(sender, "&6  /sf doctor scan");
                send(
                        sender,
                        "&8  Re-scan classifies what remains and prints the specialized command for each repair lane.");
                any = true;
            }
        } else if (report.getUnresolvedTemplates() > 0
                && report.getSchemaMigrationCandidates() == 0
                && report.getUnknownIds() == 0) {
            send(sender, "&eProtected presentation remains without an executable schema candidate.");
            send(sender, "&6  /sf doctor report");
            send(
                    sender,
                    "&8  Keep the item unchanged until its addon provides a safe Doctor migration/repair provider.");
            any = true;
        }

        if (!any) {
            send(sender, "&aNo follow-up repair command is required for the findings in this traversal.");
        }
    }

    private static void send(CommandSender sender, String message) {
        sender.sendMessage(message.replace('&', '\u00A7'));
    }
}
