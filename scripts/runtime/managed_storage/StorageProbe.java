package checks;

import com.xzavier0722.mc.plugin.slimefun4.storage.controller.SlimefunBlockData;
import io.github.sefiraat.networks.slimefun.network.NetworkQuantumStorage;
import io.github.thebusybiscuit.slimefun4.api.items.SlimefunItem;
import io.github.thebusybiscuit.slimefun4.implementation.Slimefun;
import io.ncbpfluffybear.fluffymachines.utils.Utils;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Base64;
import me.mmmjjkx.betterChests.items.chests.SimpleDrawer;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.java.JavaPlugin;

public final class StorageProbe extends JavaPlugin {
    private SlimefunBlockData barrel, drawer, quantum;
    private ItemStack old, fresh;
    private String code;
    private int waits;

    private static void require(boolean ok, String why) {
        if (!ok) throw new AssertionError(why);
    }

    @Override
    public void onEnable() {
        if (!"drawer-doctor-disposable".equals(Bukkit.getWorlds().getFirst().getName())
                || !"127.0.0.1".equals(Bukkit.getIp())
                || !java.util.Set.of("full", "verify", "legacy").contains(System.getProperty("probe.phase", ""))
                || !Bukkit.getOnlinePlayers().isEmpty()) {
            throw new IllegalStateException("Only for a disposable loopback test world");
        }
        later(this::setup, 100);
    }

    private void later(Runnable action, long ticks) {
        Bukkit.getScheduler()
                .runTaskLater(
                        this,
                        () -> {
                            try {
                                var doctor = Slimefun.getItemDoctorService();
                                require(++waits < 300, "timeout");
                                if (doctor.isServerRunActive()
                                        || doctor.getResourcePackDoctor().isSweepActive()) {
                                    later(action, 10);
                                } else action.run();
                            } catch (Throwable failure) {
                                failure.printStackTrace();
                                Bukkit.shutdown();
                            }
                        },
                        ticks);
    }

    private void command(String str) {
        require(Bukkit.dispatchCommand(Bukkit.getConsoleSender(), "sf doctor " + str), str);
    }

    private SlimefunBlockData create(Location loc, String id) {
        var item = SlimefunItem.getById(id);
        require(item != null, id + " missing");
        loc.getBlock().setType(item.getItem().getType(), false);
        return Slimefun.getDatabaseManager().getBlockDataController().createBlock(loc, id);
    }

    private void setup() {
        var world = Bukkit.getWorlds().getFirst();
        var a = new Location(world, 4096, 112, 4096);
        var b = a.clone().add(2, 0, 0);
        var q = a.clone().add(4, 0, 0);
        var chunk = a.getChunk();
        chunk.addPluginChunkTicket(this);
        var blocks = Slimefun.getDatabaseManager().getBlockDataController();
        blocks.getChunkData(chunk);
        Slimefun.getTickerTask().pauseItemTicker("SMALL_FLUFFY_BARREL");
        Slimefun.getTickerTask().pauseItemTicker("NTW_QUANTUM_STORAGE_1");
        fresh = ItemStack.deserializeBytes(
                        SlimefunItem.getById("STEEL_INGOT").getItem().serializeAsBytes())
                .asQuantity(1);
        require(fresh.getItemMeta().hasCustomModelData(), "fixture needs configured models");
        old = fresh.clone();
        old.editMeta(meta -> meta.setCustomModelData(null));
        require(!old.isSimilar(fresh), "invalid fixture");
        if ("verify".equals(System.getProperty("probe.phase"))) {
            later(
                    () -> {
                        barrel = blocks.getBlockDataFromCache(a);
                        drawer = blocks.getBlockDataFromCache(b);
                        quantum = blocks.getBlockDataFromCache(q);
                        checkQuantum(fresh);
                        check(fresh, fresh, 100);
                        update("scan");
                        later(this::finish, 20);
                    },
                    40);
            return;
        }
        require(
                blocks.getBlockDataFromCache(a) == null && blocks.getBlockDataFromCache(b) == null,
                "fresh fixture please");
        require(blocks.getBlockDataFromCache(q) == null, "quantum fixture already exists");
        quantum = create(q, "NTW_QUANTUM_STORAGE_1");
        if (!NetworkQuantumStorage.getCaches().containsKey(q))
            quantum.getBlockMenu().getPreset().newInstance(quantum.getBlockMenu(), q.getBlock());
        NetworkQuantumStorage.setItem(quantum.getBlockMenu(), old.clone(), 43L);
        checkQuantum(old);
        barrel = create(a, "SMALL_FLUFFY_BARREL");
        barrel.setData("stored", "100");
        var menu = barrel.getBlockMenu();
        menu.replaceExistingItem(31, Utils.keyItem(old.clone()));
        menu.replaceExistingItem(24, old.asQuantity(37));
        menu.replaceExistingItem(25, old.asQuantity(64));
        drawer = create(b, "BC_DRAWER_1");
        ((SimpleDrawer) SlimefunItem.getById("BC_DRAWER_1")).addItem(b, old.asQuantity(37));
        drawer.getBlockMenu().getPreset().newInstance(drawer.getBlockMenu(), b);
        later(
                () -> {
                    check(old, old, 100);
                    if ("legacy".equals(System.getProperty("probe.phase"))) {
                        command("update scan");
                        later(
                                () -> {
                                    check(old, old, 100);
                                    command("update auto storage");
                                    later(
                                            () -> {
                                                check(fresh, old, 100);
                                                checkQuantum(old);
                                                getLogger().info("PROBE PASS");
                                                Bukkit.shutdown();
                                            },
                                            30);
                                },
                                40);
                        return;
                    }
                    var owner = (SimpleDrawer) SlimefunItem.getById("BC_DRAWER_1");
                    ItemStack extra = fresh.clone();
                    extra.editMeta(meta -> meta.getPersistentDataContainer()
                            .set(
                                    new org.bukkit.NamespacedKey(this, "owner"),
                                    org.bukkit.persistence.PersistentDataType.STRING,
                                    "custom"));
                    String ledger = drawer.getData("bc_drawer_item_v2");
                    require(
                            !owner.replaceDoctorTemplate(
                                    drawer.getBlockMenu(),
                                    ledger,
                                    "37",
                                    Base64.getEncoder().encodeToString(extra.serializeAsBytes())),
                            "accepted extra state");
                    require(
                            !owner.replaceDoctorTemplate(
                                    drawer.getBlockMenu(),
                                    ledger,
                                    "38",
                                    Base64.getEncoder().encodeToString(fresh.serializeAsBytes())),
                            "accepted stale count");
                    check(old, old, 100);
                    command("scan");
                    later(
                            () -> {
                                check(old, old, 100);
                                command("rp sync scan");
                                later(
                                        () -> {
                                            check(old, old, 100);
                                            command("update quantum bulk");
                                            later(this::confirmQuantum, 20);
                                        },
                                        40);
                            },
                            40);
                },
                20);
    }

    private void checkQuantum(ItemStack expected) {
        var cache = NetworkQuantumStorage.getCaches().get(quantum.getLocation());
        require(
                cache != null && cache.getAmountLong() == 43 && "43".equals(quantum.getData("stored_amount")),
                "quantum balance");
        require(expected.equals(cache.getItemStack()), "quantum template");
    }

    private void confirmQuantum() {
        checkQuantum(old);
        String prefix = "networks doctor quantum confirm ";
        try (var lines = Files.lines(Path.of("logs/latest.log"))) {
            var line = lines.filter(s -> s.contains(prefix)).reduce((a, b) -> b).orElseThrow();
            String token = java.util
                    .UUID
                    .fromString(line.substring(line.indexOf(prefix) + prefix.length())
                            .trim())
                    .toString();
            command("update quantum confirm " + token);
        } catch (java.io.IOException e) {
            throw new IllegalStateException(e);
        }
        later(
                () -> {
                    checkQuantum(fresh);
                    command("update scan");
                    later(
                            () -> {
                                check(old, old, 100);
                                try (var reviews = Files.list(Path.of("plugins/Slimefun/doctor-updates"))) {
                                    String file = reviews.filter(f ->
                                                    f.getFileName().toString().startsWith("update-"))
                                            .findFirst()
                                            .orElseThrow()
                                            .getFileName()
                                            .toString();
                                    command("update confirm " + file.substring(7, file.length() - 4));
                                } catch (java.io.IOException e) {
                                    throw new IllegalStateException(e);
                                }
                                later(
                                        () -> {
                                            check(old, old, 100);
                                            update("scan");
                                            later(this::confirm, 20);
                                        },
                                        25);
                            },
                            35);
                },
                20);
    }

    private void update(String args) {
        Slimefun.getItemDoctorService()
                .getResourcePackDoctor()
                .serverUpdate(("doctor update " + args).split(" "), line -> {
                    getLogger().info(line);
                    if (line.contains("update confirm "))
                        code = line.split("update confirm ")[1].split(" ")[0];
                });
    }

    private void confirm() {
        check(old, old, 100);
        require(code != null, "missing review");
        barrel.setData("stored", "101");
        command("update confirm " + code + " storage");
        later(
                () -> {
                    check(old, fresh, 101);
                    barrel.setData("stored", "100");
                    code = null;
                    update("scan");
                    later(
                            () -> {
                                require(code != null, "missing second preview");
                                var menu = barrel.getBlockMenu();
                                menu.replaceExistingItem(24, old.asQuantity(38));
                                menu.replaceExistingItem(25, old.asQuantity(63));
                                command("update confirm " + code + " storage");
                                later(
                                        () -> {
                                            require(
                                                    menu.getItemInSlot(24).equals(old.asQuantity(38)),
                                                    "slot drift accepted");
                                            require(
                                                    menu.getItemInSlot(25).equals(old.asQuantity(63)),
                                                    "slot drift accepted");
                                            menu.replaceExistingItem(24, old.asQuantity(37));
                                            menu.replaceExistingItem(25, old.asQuantity(64));
                                            command("update auto storage");
                                            later(this::finish, 30);
                                        },
                                        25);
                            },
                            25);
                },
                30);
    }

    private void check(ItemStack expectedBarrel, ItemStack expectedDrawer, int reserve) {
        require(Integer.toString(reserve).equals(barrel.getData("stored")), "reserve");
        var menu = barrel.getBlockMenu();
        require(menu.getItemInSlot(24).equals(expectedBarrel.asQuantity(37)), "output 24");
        require(menu.getItemInSlot(25).equals(expectedBarrel.asQuantity(64)), "output 25");
        require(menu.getItemInSlot(31).equals(Utils.keyItem(expectedBarrel.clone())), "keyed display");
        require("37".equals(drawer.getData("bc_drawer_count_v2")), "ledger");
        require(
                ItemStack.deserializeBytes(Base64.getDecoder().decode(drawer.getData("bc_drawer_item_v2")))
                        .equals(expectedDrawer),
                "ledger identity");
        require(drawer.getBlockMenu().getItemInSlot(1).equals(expectedDrawer.asQuantity(37)), "mirror");
    }

    private void finish() {
        check(fresh, fresh, 100);
        checkQuantum(fresh);
        getLogger().info("PROBE PASS");
        Bukkit.shutdown();
    }
}
