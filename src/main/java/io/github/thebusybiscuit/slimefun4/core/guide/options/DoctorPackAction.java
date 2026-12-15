package io.github.thebusybiscuit.slimefun4.core.guide.options;

import java.nio.file.Path;
import java.util.Objects;
import javax.annotation.Nullable;

/** Numeric texture commands. The server command checks permissions and the saved mapping fingerprint again. */
enum DoctorPackAction {
    SYNC(
            "Sync Stored Models",
            "slimefun doctor rp sync confirm",
            "&7Starts one pass with the loaded YAML.",
            "&7Disabled IDs and pack delivery stay unchanged."),
    REFRESH(
            "Adopt Official Models",
            "slimefun doctor rp refresh confirm",
            "&cCan enable mappings currently set to zero.",
            "&7Stop normally and restart for one pass."),
    LIVE(
            "Start Live Repair",
            "slimefun doctor rp live confirm",
            "&7Uses the saved upgrade for returning items.",
            "&7Ends with RP Off or a normal restart."),
    OFF(
            "Stop Live Repair",
            "slimefun doctor rp off",
            "&7Stops new live repairs for this session.",
            "&7Keeps saved repairs, backups and current passes.");

    final String label;
    final String command;
    final String effect;
    final String timing;

    DoctorPackAction(String label, String command, String effect, String timing) {
        this.label = label;
        this.command = command;
        this.effect = effect;
        this.timing = timing;
    }

    @Nullable
    String numericOperation() {
        return switch (this) {
            case SYNC -> "sync";
            case REFRESH -> "refresh";
            case LIVE, OFF -> null;
        };
    }

    // A second operator can replace the saved operation while the confirmation screen is open.
    boolean canConfirm(
            @Nullable Path displayedBackup,
            @Nullable Path currentBackup,
            boolean running,
            boolean numericAvailable,
            boolean liveReady,
            boolean liveActive) {
        if (!Objects.equals(displayedBackup, currentBackup)) return false;
        return switch (this) {
            case SYNC, REFRESH -> !running && numericAvailable;
            case LIVE -> currentBackup != null && !running && liveReady && !liveActive;
            case OFF -> currentBackup != null && liveActive;
        };
    }
}
