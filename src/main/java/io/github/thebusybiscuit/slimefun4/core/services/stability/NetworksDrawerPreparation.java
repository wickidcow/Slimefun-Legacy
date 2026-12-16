package io.github.thebusybiscuit.slimefun4.core.services.stability;

import java.util.Objects;
import org.bukkit.inventory.ItemStack;

/**
 * Classification of one detached Networks template during an authorized numeric pass.
 * This is not a grant, database receipt, matcher proof or permission to admit the drawer.
 * Only REPLACEMENT supplies a candidate; every other result must leave the saved bytes alone.
 */
public record NetworksDrawerPreparation(Disposition disposition, ItemStack replacement) {
    public enum Disposition {
        REPLACEMENT,
        ALREADY_CANONICAL,
        NOT_TARGET,
        PRESERVED_NUMERIC_CONFLICT,
        DEFERRED,
        FAILED,
        UNAUTHORIZED
    }

    public NetworksDrawerPreparation {
        Objects.requireNonNull(disposition);
        if ((disposition == Disposition.REPLACEMENT) != (replacement != null)) {
            throw new IllegalArgumentException("Only a replacement result can carry an item");
        }
    }

    static NetworksDrawerPreparation withoutReplacement(Disposition disposition) {
        return new NetworksDrawerPreparation(disposition, null);
    }

    // A null candidate or zero repairs alone never establishes that a row is canonical.
    static Disposition classifyInspection(
            ItemDoctorReport report, boolean changed, boolean unchanged, boolean verifiedReplacement) {
        if (report.getFailures() != 0 || report.getScannedStacks() != 1) {
            return Disposition.FAILED;
        }
        if (report.getItemModelReadinessDeferrals() != 0
                || report.getItemModelManagedOwnerDeferrals() != 0
                || report.getItemModelUnresolvedOwnerDeferrals() != 0) {
            return Disposition.DEFERRED;
        }
        if (changed) {
            return verifiedReplacement
                            && !unchanged
                            && report.getItemModelCandidates() == 1
                            && report.getItemModelRepairs() == 1
                            && report.getItemModelConflicts() == 0
                            && report.exactModelMatches() == 0
                            && report.preservedNumericConflicts() == 0
                    ? Disposition.REPLACEMENT
                    : Disposition.FAILED;
        }
        if (!unchanged || report.getItemModelRepairs() != 0 || report.getItemModelCandidates() != 0) {
            return Disposition.FAILED;
        }
        if (report.getItemModelConflicts() == 0
                && report.exactModelMatches() == 1
                && report.preservedNumericConflicts() == 0) {
            return Disposition.ALREADY_CANONICAL;
        }
        if (report.getItemModelConflicts() == 1
                && report.preservedNumericConflicts() == 1
                && report.exactModelMatches() == 0) {
            return Disposition.PRESERVED_NUMERIC_CONFLICT;
        }
        return Disposition.DEFERRED;
    }
}
