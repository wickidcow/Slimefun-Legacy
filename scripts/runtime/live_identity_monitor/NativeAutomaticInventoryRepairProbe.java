package io.github.wickidcow.validation;

import io.github.thebusybiscuit.slimefun4.api.items.SlimefunItem;
import io.github.thebusybiscuit.slimefun4.implementation.Slimefun;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.block.Chest;
import org.bukkit.entity.Player;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;
import org.bukkit.persistence.PersistentDataType;

/** Native automatic repair runs only after the independent read-only monitor assertions. */
final class NativeAutomaticInventoryRepairProbe {
    private static final String ENABLED = "stability.item-doctor.enabled";
    private static final String OPENED = "stability.item-doctor.repair-opened-inventories";
    private static final NamespacedKey OWNER = new NamespacedKey("automaticrepairprobe", "typed_owner");
    private static final NamespacedKey PAYLOAD = new NamespacedKey("automaticrepairprobe", "payload");

    private final Player player;
    private final Location first;
    private final Location second;
    private final Map<String, Object> receipt = new LinkedHashMap<>();
    private boolean enabledBefore;
    private boolean openedBefore;
    private boolean configured;
    private long failuresBefore;
    private ItemStack translated;
    private ItemStack repaired;
    private byte[] templateBytes;

    private NativeAutomaticInventoryRepairProbe(Player player, Location home) {
        this.player = player;
        first = home.clone().add(6, 0, 0);
        second = home.clone().add(0, 0, 6);
    }

    static CompletableFuture<Map<String, Object>> exercise(Player player, Location home) {
        var probe = new NativeAutomaticInventoryRepairProbe(player, home);
        CompletableFuture<Map<String, Object>> result = new CompletableFuture<>();
        probe.run().whenComplete((receipt, failure) -> probe.owned(() -> {
            if (probe.configured) {
                Slimefun.getCfg().setValue(ENABLED, probe.enabledBefore);
                Slimefun.getCfg().setValue(OPENED, probe.openedBefore);
                player.closeInventory();
            }
            return null;
        }, 1).whenComplete((ignored, restoreFailure) -> {
            if (failure != null) result.completeExceptionally(failure);
            else if (restoreFailure != null) result.completeExceptionally(restoreFailure);
            else result.complete(receipt);
        }));
        return result;
    }

    private CompletableFuture<Map<String, Object>> run() {
        return owned(() -> {
            require(!Slimefun.getItemDoctorService().getLiveIdentityMonitor().snapshot().running(),
                    "Automatic repair phase requires stopped read-only monitor");
            enabledBefore = Slimefun.getCfg().getBoolean(ENABLED);
            openedBefore = Slimefun.getCfg().getBoolean(OPENED);
            require(!enabledBefore, "Native automatic repair must begin disabled");
            configured = true;
            failuresBefore = Slimefun.getItemDoctorService().getAutomaticReport().getFailures();
            var template = SlimefunItem.getById("COPPER_INGOT");
            require(template != null, "Native repair template is missing");
            templateBytes = template.getItem().serializeAsBytes();
            translated = ItemStack.deserializeBytes(templateBytes);
            translated.setAmount(37);
            translated.editMeta(meta -> {
                meta.displayName(Component.text("铜锭", NamedTextColor.GOLD));
                meta.lore(List.of(Component.text("Keep this exact English lore", NamedTextColor.AQUA)
                        .insertion("native-owner-lore")));
                meta.getPersistentDataContainer().set(OWNER, PersistentDataType.LONG, 9007199254740989L);
                meta.getPersistentDataContainer().set(PAYLOAD, PersistentDataType.BYTE_ARRAY,
                        new byte[] {7, 0, -1, 33});
            });
            repaired = translated.clone();
            repaired.editMeta(meta -> meta.displayName(template.getItem().getItemMeta().displayName()));
            require(!Arrays.equals(bytes(translated), bytes(repaired)), "Repair fixture has no presentation drift");
            for (Location point : List.of(first, second)) {
                require(Bukkit.isOwnedByCurrentRegion(point) && point.isChunkLoaded(),
                        "Native repair chest is not loaded and owned");
                point.getBlock().setType(Material.CHEST, false);
                chest(point).clear();
            }
            seed(first);
            enable();
            require(player.openInventory(chest(first)) != null, "Native closed-view open was cancelled");
            player.closeInventory();
            return null;
        }, 1).thenCompose(ignored -> owned(() -> {
            unchanged(first, "A closed chest was repaired by a stale callback");
            receipt.put("closed_view_bytes_preserved", true);
            seed(second);
            require(player.openInventory(chest(first)) != null, "Native first view open was cancelled");
            require(player.openInventory(chest(second)) != null, "Native replacement view open was cancelled");
            return null;
        }, 4)).thenCompose(ignored -> owned(() -> {
            unchanged(first, "A replaced view was repaired by a stale callback");
            canonical(second);
            receipt.put("replaced_view_bytes_preserved", true);
            receipt.put("replacement_view_repaired", true);
            player.closeInventory();
            seed(first);
            require(player.openInventory(chest(first)) != null, "Native disabled-service open was cancelled");
            Slimefun.getCfg().setValue(ENABLED, false);
            return null;
        }, 4)).thenCompose(ignored -> owned(() -> {
            unchanged(first, "A callback repaired a chest after Doctor was disabled");
            receipt.put("disabled_service_bytes_preserved", true);
            player.closeInventory();
            enable();
            require(player.openInventory(chest(first)) != null, "Native disabled-setting open was cancelled");
            Slimefun.getCfg().setValue(OPENED, false);
            return null;
        }, 4)).thenCompose(ignored -> owned(() -> {
            unchanged(first, "A callback repaired a chest after automatic open repair was disabled");
            receipt.put("disabled_open_setting_bytes_preserved", true);
            player.closeInventory();
            enable();
            require(player.openInventory(chest(first)) != null, "Native permitted open was cancelled");
            return null;
        }, 4)).thenCompose(ignored -> owned(() -> {
            canonical(first);
            receipt.put("current_view_presentation_repaired", true);
            receipt.put("exact_nonpresentation_bytes_and_quantity_preserved", true);
            require(Arrays.equals(templateBytes, SlimefunItem.getById("COPPER_INGOT").getItem().serializeAsBytes()),
                    "Automatic repair mutated the registered template");
            require(Slimefun.getItemDoctorService().getAutomaticReport().getFailures() == failuresBefore,
                    "Automatic repair reported a swallowed native failure");
            receipt.put("registered_template_bytes_preserved", true);
            receipt.put("zero_repair_failures", true);
            return Map.copyOf(receipt);
        }, 4));
    }

    private void enable() {
        Slimefun.getCfg().setValue(ENABLED, true);
        Slimefun.getCfg().setValue(OPENED, true);
    }

    private void seed(Location point) {
        chest(point).setItem(0, translated.clone());
        require(Arrays.equals(bytes(translated), bytes(chest(point).getItem(0))),
                "Native chest seeding changed the translated fixture bytes");
    }

    private void unchanged(Location point, String message) {
        ItemStack actual = chest(point).getItem(0);
        require(Arrays.equals(bytes(translated), bytes(actual)), message
                + "; canonical_presentation_applied=" + Arrays.equals(bytes(repaired), bytes(actual)));
    }

    private void canonical(Location point) {
        ItemStack actual = chest(point).getItem(0);
        require(actual != null && actual.getAmount() == 37
                && Arrays.equals(bytes(repaired), bytes(actual)),
                "Permitted automatic repair did not preserve exact expected item bytes and amount");
    }

    private Inventory chest(Location point) {
        require(Bukkit.isOwnedByCurrentRegion(point) && point.isChunkLoaded(),
                "Native repair attempted a foreign or unloaded chest read");
        require(point.getBlock().getState() instanceof Chest, "Native repair chest disappeared");
        Chest state = (Chest) point.getBlock().getState();
        require(state.getLootTable() == null, "Native repair chest has pending loot");
        return state.getBlockInventory();
    }

    private <T> CompletableFuture<T> owned(Callable<T> action, long delay) {
        CompletableFuture<T> result = new CompletableFuture<>();
        try {
            var task = Slimefun.getSchedulerService().runForLater(player, () -> {
                try {
                    require(player.isOnline() && Bukkit.isOwnedByCurrentRegion(player),
                            "Native automatic repair callback lost the player owner");
                    result.complete(action.call());
                } catch (Throwable failure) { result.completeExceptionally(failure); }
            }, () -> result.completeExceptionally(new IllegalStateException("Native repair player retired")), delay);
            if (task.isCancelled()) result.completeExceptionally(new IllegalStateException("Native owner task rejected"));
        } catch (Throwable failure) { result.completeExceptionally(failure); }
        return result;
    }

    private static byte[] bytes(ItemStack item) { return item == null ? new byte[0] : item.serializeAsBytes(); }
    private static void require(boolean condition, String message) {
        if (!condition) throw new IllegalStateException(message);
    }
}
