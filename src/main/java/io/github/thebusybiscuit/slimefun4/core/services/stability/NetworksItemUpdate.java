package io.github.thebusybiscuit.slimefun4.core.services.stability;

import io.github.thebusybiscuit.slimefun4.api.items.ItemState;
import io.github.thebusybiscuit.slimefun4.api.items.SlimefunItem;
import io.github.thebusybiscuit.slimefun4.implementation.Slimefun;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.UUID;
import java.util.regex.Pattern;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.BlockStateMeta;
import org.bukkit.inventory.meta.BundleMeta;

/** An explicit, owner-only update. It cannot consume or replace a resource-pack checkpoint. */
final class NetworksItemUpdate {
    private static final String PREFIX = "drawer-items-v1:";
    private static final Pattern MARKER =
            Pattern.compile(Pattern.quote(PREFIX) + "([0-9a-f]{8}-(?:[0-9a-f]{4}-){3}[0-9a-f]{12}):[0-9a-f]{64}");
    final ServerItemUpdate update;
    final String policy;

    NetworksItemUpdate(Path folder, NumericPackRefreshPlan plan, String builds) throws IOException {
        if (!NumericPackRefreshPlan.referencesCurrentMap("sync", plan.fingerprint()))
            throw new IOException("Invalid configured item map");
        update = ServerItemUpdate.automatic(folder);
        policy = hash(PREFIX + plan.fingerprint() + "\n" + builds + "\n" + update.ruleIdentity());
    }

    private static String hash(String value) {
        try {
            return HexFormat.of()
                    .formatHex(MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException failure) {
            throw new IllegalStateException(failure);
        }
    }

    String receipt(Path directory) {
        String name = directory.getFileName().toString();
        if (!UUID.fromString(name).toString().equals(name)) throw new IllegalArgumentException("Bad checkpoint");
        return hash(PREFIX + name + ":" + policy);
    }

    String marker(Path directory) {
        return PREFIX + directory.getFileName() + ":" + receipt(directory);
    }

    Path checkpoint(Path folder, Path pending, boolean resume) throws IOException {
        if (!resume) {
            if (!Files.notExists(pending, LinkOption.NOFOLLOW_LINKS)) throw new IOException("Drawer recovery pending");
            var directory =
                    ResourcePackDoctorBackup.create(folder, "networks-items").directory();
            ResourcePackDoctorBackup.atomicWrite(directory.resolve("networks-items.sha256"), policy);
            return directory;
        }
        if (!Files.isRegularFile(pending, LinkOption.NOFOLLOW_LINKS))
            throw new IOException("No drawer item checkpoint");
        String value;
        try (var input = Files.newInputStream(pending, LinkOption.NOFOLLOW_LINKS)) {
            value = new String(input.readNBytes(128), StandardCharsets.US_ASCII);
        }
        var match = MARKER.matcher(value);
        if (!match.matches())
            throw new IOException(
                    "Not a drawer item checkpoint. Preserve original receipts and check /sf doctor rp status.");
        Path directory = folder.resolve("backups/resource-pack-doctor").resolve(match.group(1));
        if (!marker(directory).equals(value))
            throw new IOException("Drawer update build, policy or checkpoint changed");
        return directory;
    }

    NetworksDrawerPreparation classify(
            ItemStack before, NumericPackRefreshPlan plan, ResourcePackDoctorService service) {
        var excluded = NetworksDrawerPreparation.withoutReplacement(NetworksDrawerPreparation.Disposition.NOT_TARGET);
        var failed = NetworksDrawerPreparation.withoutReplacement(NetworksDrawerPreparation.Disposition.FAILED);
        try {
            if (before == null || before.getType().isAir() || before.getAmount() <= 0) return failed;
            if (!before.hasItemMeta()
                    || before.getItemMeta() instanceof BlockStateMeta
                    || before.getItemMeta() instanceof BundleMeta) return excluded;
            String id = Slimefun.getItemDataService().getItemData(before).orElse(null);
            if (id == null || ServerItemUpdate.menuPlaceholder(id)) return excluded;
            SlimefunItem definition = SlimefunItem.getById(id);
            // Sterile maintenance definitions do not prove a gameplay recipe or grant.
            if (definition == null
                    || definition.getState() != ItemState.ENABLED
                    || service.isNetworksMaintenanceDefinition(definition)) return excluded;
            var after = before.clone();
            if (before == after || !ResourcePackModelExecutor.sameNumericSlot(before, after)) return failed;
            var report = new ItemDoctorReport(true);
            boolean changed = update.inspect(after, id, report, plan, true);
            if (report.getFailures() != 0) return failed;
            if (!changed) {
                if (!ResourcePackModelExecutor.sameNumericSlot(before, after)) return failed;
                if (report.getItemModelConflicts() != 0) return excluded;
                return NetworksDrawerPreparation.withoutReplacement(
                        NetworksDrawerPreparation.Disposition.ALREADY_CANONICAL);
            }
            if (report.getItemModelCandidates() != 1
                    || report.getItemModelRepairs() != 1
                    || report.getItemModelConflicts() != 0
                    || before.getAmount() != after.getAmount()
                    || before.getType() != after.getType()
                    || Arrays.equals(before.serializeAsBytes(), after.serializeAsBytes())) return failed;
            return new NetworksDrawerPreparation(NetworksDrawerPreparation.Disposition.REPLACEMENT, after);
        } catch (RuntimeException | LinkageError error) {
            return failed;
        }
    }
}
