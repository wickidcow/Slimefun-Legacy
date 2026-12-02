package io.github.thebusybiscuit.slimefun4.core.commands.subcommands;

import io.github.thebusybiscuit.slimefun4.core.services.stability.LiveItemIdentityMonitor.Observation;
import io.github.thebusybiscuit.slimefun4.core.services.stability.LiveItemIdentityMonitor.Source;
import io.github.thebusybiscuit.slimefun4.implementation.Slimefun;
import java.util.Locale;
import java.util.Map;
import java.util.stream.Collectors;
import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer;
import org.bukkit.command.CommandSender;

/** Operator controls for aggregate, read-only inventory monitoring. */
final class DoctorLiveIdentityMonitorCommand {

    private DoctorLiveIdentityMonitorCommand() {}

    static void run(CommandSender sender, String[] args) {
        if (!sender.isOp()) {
            send(sender, "&cLive identity monitoring requires a server operator.");
            return;
        }
        if (args.length != 5) {
            send(sender, "&e/sf doctor identity live monitor <start|status|stop>");
            return;
        }
        var doctor = Slimefun.getItemDoctorService();
        var monitor = doctor.getLiveIdentityMonitor();
        switch (args[4].toLowerCase(Locale.ROOT)) {
            case "start" -> {
                if (doctor.startLiveIdentityMonitor()) {
                    send(sender, "&aStarted read-only identity monitoring for the configured sources. No repairs.");
                } else {
                    send(sender, "&eMonitor is already running or scheduling is unavailable.");
                }
            }
            case "stop" -> {
                monitor.stop();
                send(
                        sender,
                        "&aStopped live identity monitoring; observation counts are retained until the next start.");
            }
            case "status" -> {
                // Snapshot only: no player or world traversal on the command thread.
            }
            default -> {
                send(sender, "&e/sf doctor identity live monitor <start|status|stop>");
                return;
            }
        }
        var snapshot = monitor.snapshot();
        var counts = snapshot.observations();
        send(
                sender,
                "&6Read-only identity monitor &8| &7Running: &e" + snapshot.running() + " &8| &7Slots per slice: &e"
                        + snapshot.slotsPerSlice());
        send(
                sender,
                "&7Player storage passes: &e" + snapshot.completedPlayerPasses()
                        + " &8| &7Completed rounds: &e" + snapshot.completedRounds()
                        + " &8| &7Outside 128-player capacity: &e" + snapshot.playersOutsideCapacity());
        send(
                sender,
                "&7Matching observations: &a" + counts.getOrDefault(Observation.MATCH, 0L)
                        + " &8| &7Style-only candidates: &e"
                        + counts.getOrDefault(Observation.PRESENTATION_ONLY_CANDIDATE, 0L)
                        + " &8| &7Blank-lore differences: &e"
                        + counts.getOrDefault(Observation.BLANK_LORE_LAYOUT_DIFFERENCE, 0L));
        send(
                sender,
                "&7Other differences: &e" + counts.getOrDefault(Observation.OTHER_DIFFERENCE, 0L)
                        + " &8| &7Unknown IDs: &e" + counts.getOrDefault(Observation.UNKNOWN_ID, 0L)
                        + " &8| &7Unavailable observations: &e" + counts.getOrDefault(Observation.UNAVAILABLE, 0L));
        send(
                sender,
                "&7Unavailable player passes: &e" + snapshot.unavailablePlayers() + " &8| &7Scheduling failures: &e"
                        + snapshot.schedulingFailures());
        var sources = monitor.sourceSnapshot();
        for (Source source : Source.values()) {
            if (!sources.enabledSources().contains(source)) {
                continue;
            }
            var stats = sources.sources().get(source);
            send(
                    sender,
                    "&7" + sourceLabel(source) + ": &e" + stats.completedPasses()
                            + " passes &8| &7Retained: &e" + stats.retainedTargets()
                            + " &8| &7Unavailable: &e" + stats.unavailableTargets()
                            + " &8| &7Capacity refusals: &e" + stats.capacityRejections()
                            + " &8| &7Expired: &e" + stats.expiredTargets()
                            + " &8| &7Schedule failures: &e" + stats.schedulingFailures());
        }
        send(sender, "&7Registered item observations (up to 8 shown): &e" + top(sources.registeredItems()));
        send(sender, "&7Registered addon observations (up to 8 shown): &e" + top(sources.registeredAddons()));
        send(
                sender,
                "&7Observations outside retained label capacity: &e" + sources.itemsOutsideCapacity() + " item / "
                        + sources.addonsOutsideCapacity() + " addon");
        send(
                sender,
                "&8Counts are repeated observations, not unique items or repair approval. "
                        + "Addon labels identify current registrations, not historical producers. No item or shop writes.");
    }

    private static String sourceLabel(Source source) {
        return switch (source) {
            case PLAYER_STORAGE -> "Online player storage";
            case ACCESSED_CONTAINER -> "Accessed containers";
            case DROPPED_ITEM -> "Observed drops";
            case MACHINE_MENU -> "Accessed machine menus";
        };
    }

    private static String top(Map<String, Long> counts) {
        if (counts.isEmpty()) {
            return "none";
        }
        return counts.entrySet().stream()
                .sorted(Map.Entry.<String, Long>comparingByValue().reversed().thenComparing(Map.Entry.comparingByKey()))
                .limit(8)
                .map(entry -> entry.getKey() + "=" + entry.getValue())
                .collect(Collectors.joining(", "));
    }

    private static void send(CommandSender sender, String text) {
        sender.sendMessage(LegacyComponentSerializer.legacyAmpersand().deserialize(text));
    }
}
