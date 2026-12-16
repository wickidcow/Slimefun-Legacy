package io.github.thebusybiscuit.slimefun4.core.services.stability;

import com.xzavier0722.mc.plugin.slimefun4.storage.util.StorageCacheUtils;
import io.github.thebusybiscuit.slimefun4.api.items.SlimefunItem;
import io.github.thebusybiscuit.slimefun4.implementation.Slimefun;
import java.util.Objects;
import javax.annotation.Nonnull;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer;
import org.bukkit.Location;
import org.bukkit.Nameable;
import org.bukkit.block.BlockState;
import org.bukkit.inventory.meta.ItemMeta;

/** Repairs stale translated names and diagnoses legacy identities on placed Slimefun block entities. */
final class BlockPresentationDoctor {

    /**
     * Inspects the block at a known Slimefun location and, when safe, replaces a stale CJK custom
     * name with the currently registered English Slimefun item name.
     *
     * <p>The stored Slimefun ID is also classified for migration diagnostics. Identity findings
     * are read-only here: actual addon block-ID/storage migrations remain owned by an addon
     * migration provider.
     *
     * <p>This intentionally changes only the block entity's visible custom name. Inventory
     * contents, Slimefun block data, PDC, ownership, machine progress and other functional state
     * are left untouched.
     */
    boolean inspectBlock(@Nonnull Location location, boolean repair, @Nonnull ItemDoctorReport report) {
        report.blockScanned();
        inspectStoredIdentity(location, report);

        SlimefunItem sfItem = StorageCacheUtils.getSlimefunItem(location);
        if (sfItem == null) {
            return false;
        }

        BlockState state = location.getBlock().getState(false);
        if (!(state instanceof Nameable nameable)) {
            return false;
        }

        Component currentNameComponent = nameable.customName();
        String currentName = legacyName(currentNameComponent);
        if (!ItemDoctorText.containsCjk(currentName)) {
            return false;
        }

        report.cjkBlockFound();

        ItemMeta canonicalMeta = sfItem.getItem().getItemMeta();
        if (!canonicalMeta.hasDisplayName()) {
            return false;
        }

        Component canonicalNameComponent = canonicalMeta.displayName();
        String canonicalName = legacyName(canonicalNameComponent);
        if (canonicalName == null
                || canonicalName.isBlank()
                || ItemDoctorText.containsCjk(canonicalName)
                || Objects.equals(currentName, canonicalName)) {
            return false;
        }

        if (!repair) {
            return false;
        }

        nameable.customName(canonicalNameComponent);
        if (!state.update(false, false)) {
            report.failure();
            return false;
        }

        report.blockRepaired();
        return true;
    }

    private static String legacyName(Component component) {
        return component == null
                ? null
                : LegacyComponentSerializer.legacySection().serialize(component);
    }

    private void inspectStoredIdentity(Location location, ItemDoctorReport report) {
        var data = StorageCacheUtils.getDataContainer(location);
        if (data == null) {
            return;
        }

        String storedId = data.getSfId();
        if (storedId == null || storedId.isBlank()) {
            return;
        }

        boolean declaredLegacy =
                Slimefun.getRegistry().getLegacySlimefunItemIdTarget(storedId).isPresent();
        SlimefunItem resolved = SlimefunItem.getById(storedId);

        // Declared mappings are authoritative migration evidence. A live alias is worth
        // diagnosing too, but remains non-authoritative until an addon publishes a mapping/provider.
        if (declaredLegacy || (resolved != null && !storedId.equals(resolved.getId()))) {
            report.legacyBlockIdFound(storedId);
        } else if (resolved == null) {
            report.unknownBlockIdFound(storedId);
        }
    }
}
