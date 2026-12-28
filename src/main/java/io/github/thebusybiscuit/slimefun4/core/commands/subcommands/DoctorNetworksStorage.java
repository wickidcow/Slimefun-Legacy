package io.github.thebusybiscuit.slimefun4.core.commands.subcommands;

import io.github.thebusybiscuit.slimefun4.implementation.Slimefun;
import java.util.Arrays;
import org.bukkit.Bukkit;
import org.bukkit.command.CommandSender;
import org.bukkit.plugin.java.JavaPlugin;

/** Keep the catalog iterator, cache ownership, preview limits and one-use tokens in Networks. */
final class DoctorNetworksStorage {
    private DoctorNetworksStorage() {}

    static void preview(CommandSender sender) {
        run(sender, new String[] {"doctor", "items"});
    }

    static void quantum(CommandSender sender, String[] args) {
        if (sender != Bukkit.getConsoleSender()) {
            sender.sendMessage("Quantum updates require the local server console.");
            return;
        }
        var service = Slimefun.getItemDoctorService();
        if (service.isServerRunActive() || service.getResourcePackDoctor().isLegacyModelChangeBlocked()) {
            sender.sendMessage("Finish active Doctor work or recovery before a quantum operation.");
            return;
        }
        run(sender, quantumArguments(args));
    }

    static String[] quantumArguments(String[] args) {
        // Drop the 'update' or 'repair' subcommand. Never dispatch a command line or accept another action.
        var forwarded = Arrays.copyOfRange(args, 1, args.length);
        forwarded[0] = "doctor";
        forwarded[1] = "quantum";
        return forwarded;
    }

    private static void run(CommandSender sender, String[] args) {
        boolean preview = args[1].equals("items");
        var plugin = Bukkit.getPluginManager().getPlugin("Networks");
        if (plugin == null && preview) return;
        String unavailable =
                "Networks private storage unavailable. Check the installed Networks build and gameplay mode.";
        if (!(plugin instanceof JavaPlugin networks)
                || !networks.isEnabled()
                || !Bukkit.isPrimaryThread()
                || Slimefun.getSchedulerService().isFolia()) {
            sender.sendMessage(unavailable);
            return;
        }
        if (!sender.hasPermission("networks.commands.doctor") && !sender.hasPermission("networks.admin")) {
            sender.sendMessage("Networks private storage skipped. Missing networks.commands.doctor permission.");
            return;
        }
        try {
            var command = networks.getCommand("networks");
            String prefix = "io.github.sefiraat.networks.";
            var loader = networks.getClass().getClassLoader();
            if (command == null
                    || command.getPlugin() != networks
                    || !command.getExecutor().getClass().getName().equals(prefix + "commands.NetworksMain")
                    || command.getExecutor().getClass().getClassLoader() != loader
                    || Class.forName(
                                            prefix
                                                    + (preview
                                                            ? "diagnostics.StorageItemScan"
                                                            : "slimefun.network.QuantumItemDoctor"),
                                            false,
                                            loader)
                                    .getClassLoader()
                            != loader) {
                sender.sendMessage(unavailable);
                return;
            }
            if (preview)
                sender.sendMessage(
                        "Networks reports separately. Wait for its storage summary. Quantum repairs require a separate console preview and token.");
            if (!command.execute(sender, "networks", args)) sender.sendMessage(unavailable);
        } catch (ClassNotFoundException | RuntimeException | LinkageError unavailableOwner) {
            sender.sendMessage(unavailable);
        }
    }
}
