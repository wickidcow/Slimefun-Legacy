package checks;

import io.github.thebusybiscuit.slimefun4.api.player.PlayerBackpack;
import io.github.thebusybiscuit.slimefun4.api.player.PlayerProfile;
import io.github.thebusybiscuit.slimefun4.implementation.Slimefun;
import io.github.thebusybiscuit.slimefun4.implementation.SlimefunItems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import net.kyori.adventure.text.Component;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.BundleMeta;
import org.bukkit.plugin.java.JavaPlugin;

/** Disposable, isolated test server only. Exercise the real profile database over three JVMs. */
public final class BackpackDoctorProbe extends JavaPlugin {
    private static final UUID OWNER = UUID.nameUUIDFromBytes("OfflinePlayer:DoctorProbeA".getBytes(java.nio.charset.StandardCharsets.UTF_8));
    private static final Path MANIFEST = Path.of("backpack-probe.ids");

    @Override
    public void onEnable() {
        if (!Boolean.getBoolean("probe.disposable") || !Bukkit.getIp().equals("127.0.0.1")) {
            throw new IllegalStateException("Disposable loopback server required");
        }
        later(() -> {
            require(Bukkit.getOnlinePlayers().isEmpty(), "Unexpected players");
            switch (System.getProperty("probe.phase", "")) {
                case "seed" -> seed();
                case "doctor" -> verify(false, this::scan);
                case "verify" -> verify(true, this::previewModels);
                default -> throw new IllegalStateException("Missing phase");
            }
        });
    }

    private void later(Runnable task) {
        Bukkit.getScheduler().runTaskLater(this, task, 25);
    }

    private static void require(boolean ok, String message) {
        if (!ok) throw new IllegalStateException("BACKPACK FAIL " + message);
    }

    private void passed(String phase) {
        getLogger().info("BACKPACK PASS " + phase);
    }

    private static ItemStack payload(boolean repaired) {
        var item = SlimefunItems.STEEL_INGOT.clone();
        item.setAmount(7);
        if (!repaired) item.editMeta(meta -> meta.displayName(Component.text("旧钢锭")));
        return item;
    }

    private static ItemStack wrap(ItemStack item, int depth) {
        for (int i = 0; i < depth; i++) {
            var bundle = new ItemStack(Material.BUNDLE);
            var meta = (BundleMeta) bundle.getItemMeta();
            meta.setItems(List.of(item));
            require(bundle.setItemMeta(meta), "Bundle construction");
            item = bundle;
        }
        return item;
    }

    private void seed() {
        var db = Slimefun.getDatabaseManager().getProfileDataController();
        require(!Files.exists(MANIFEST) && db.getAllBackpackIdsAsync().join().isEmpty(), "Expected an empty database");
        var owner = Bukkit.getOfflinePlayer("DoctorProbeA");
        require(OWNER.equals(owner.getUniqueId()), "Use a disposable offline server");
        var profile = db.getOrCreateProfileAsync(owner).join();
        var ids = new ArrayList<String>();
        var saves = new ArrayList<CompletableFuture<Void>>();
        ItemStack previous = null;
        for (int level = 0; level < 4; level++) {
            int number = level == 0 ? profile.nextBackpackNum()
                    : PlayerProfile.find(owner).orElseThrow().tryNextBackpackNum().orElseThrow();
            require(number == level + 1 && number == profile.getBackpackCount(), "Owner counter");
            var pack = db.createBackpack(owner, "Fixture " + level, number, 36);
            ids.add(pack.getUniqueId().toString());
            var inv = pack.getInventory();
            inv.setItem(2, new ItemStack(Material.EMERALD, 37 + level));
            inv.setItem(35, payload(false));
            if (previous != null) {
                inv.setItem(4, previous);
            } else {
                inv.setItem(7, wrap(payload(false), 4));
                inv.setItem(8, wrap(payload(false), 5));
            }
            saves.add(db.saveBackpackInventoryAsync(pack));
            previous = SlimefunItems.BOUND_BACKPACK.clone();
            PlayerBackpack.bindItem(previous, pack);
        }
        CompletableFuture.allOf(saves.toArray(CompletableFuture[]::new)).whenComplete((ignored, error) -> later(() -> {
            if (error != null) throw new IllegalStateException(error);
            try {
                Files.write(MANIFEST, ids, StandardOpenOption.CREATE_NEW);
            } catch (Exception ex) {
                throw new IllegalStateException(ex);
            }
            passed("seed");
        }));
    }

    private void verify(boolean repaired, Runnable next) {
        var db = Slimefun.getDatabaseManager().getProfileDataController();
        try {
            var ids = Files.readAllLines(MANIFEST);
            var stored = db.getAllBackpackIdsAsync().join();
            require(stored.size() == 4 && ids.size() == 4 && stored.containsAll(ids), "Unexpected profiles");
            for (int level = 0; level < 4; level++) {
                var lease = db.getBackpackForMaintenanceAsync(ids.get(level)).join();
                require(lease != null && lease.maintenanceOwned(), "Expected exclusive maintenance access");
                var pack = lease.backpack();
                try {
                    require(pack.getUniqueId().toString().equals(ids.get(level)), "Profile identity");
                    require(OWNER.equals(pack.getOwner().getUniqueId()), "Profile owner");
                    require(pack.getId() == level + 1, "Backpack number");
                    var inv = pack.getInventory();
                    require(new ItemStack(Material.EMERALD, 37 + level).equals(inv.getItem(2)), "Count");
                    require(payload(repaired).equals(inv.getItem(35)), "Steel at layer " + level);
                    if (level == 0) {
                        require(wrap(payload(repaired), 4).equals(inv.getItem(7)), "Fourth layer");
                        require(wrap(payload(false), 5).equals(inv.getItem(8)), "Fifth layer must be unchanged");
                    } else {
                        var link = inv.getItem(4);
                        require(link.getAmount() == 1 && Slimefun.getItemDataService().getItemData(link)
                                .equals(Slimefun.getItemDataService().getItemData(SlimefunItems.BOUND_BACKPACK)), "Link type");
                        require(PlayerBackpack.getOwnerUUID(link.getItemMeta()).orElseThrow().equals(OWNER.toString()), "Link owner");
                        require(PlayerBackpack.getBackpackUUID(link.getItemMeta()).orElseThrow().equals(ids.get(level - 1)), "Link identity");
                    }
                    for (int slot = 0; slot < 36; slot++) {
                        if (slot != 2 && slot != 35 && !(level == 0 ? slot == 7 || slot == 8 : slot == 4))
                            require(inv.getItem(slot) == null, "Extra item at " + slot);
                    }
                } finally {
                    db.releaseMaintenanceBackpack(pack);
                }
            }
        } catch (Exception failure) {
            throw new IllegalStateException("BACKPACK FAIL verify", failure);
        }
        later(next);
    }

    private void scan() {
        require(Slimefun.getItemDoctorService().startMigrationAwareServerRun(report -> later(() -> {
            getLogger().info("BACKPACK scan profiles=" + report.getBackpacks() + " failures=" + report.getFailures());
            require(report.getBackpacks() == 4 && report.getFailures() == 0 && report.getRepairedStacks() == 0, "Preview");
            verify(false, this::repair);
        })), "Could not start preview");
    }

    private void previewModels() {
        require(Slimefun.getItemDoctorService().getResourcePackDoctor().scan("sync", result -> later(() -> {
            getLogger().info("BACKPACK rp sync profiles=" + result.loaded().getBackpacks()
                    + " rewritten=" + result.rewrittenRows() + " failures=" + result.loaded().getFailures());
            require(result.loaded().getBackpacks() == 4 && result.loaded().getFailures() == 0
                    && result.loaded().getRepairedStacks() == 0 && result.persisted().getFailures() == 0
                    && result.rewrittenRows() == 0 && !result.storageBusy(), "Resource pack preview");
            verify(true, () -> passed("verify"));
        })), "Could not start resource pack preview");
    }

    private void repair() {
        require(Slimefun.getItemDoctorService().startServerRun(true, report -> later(() -> {
            getLogger().info("BACKPACK repair profiles=" + report.getBackpacks() + " repairs=" + report.getRepairedStacks()
                    + " failures=" + report.getFailures());
            require(report.getBackpacks() == 4 && report.getFailures() == 0 && report.getRepairedStacks() == 5, "Repairs");
            verify(true, () -> passed("doctor"));
        })), "Could not start repair");
    }
}
