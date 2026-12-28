package io.github.thebusybiscuit.slimefun4.core.services.stability;

import com.xzavier0722.mc.plugin.slimefun4.storage.controller.SlimefunBlockData;
import io.github.thebusybiscuit.slimefun4.api.items.ItemState;
import io.github.thebusybiscuit.slimefun4.api.items.SlimefunItem;
import io.github.thebusybiscuit.slimefun4.core.services.stability.StorageInspection.Kind;
import io.github.thebusybiscuit.slimefun4.implementation.Slimefun;
import java.io.IOException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;
import java.util.Base64;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Supplier;
import java.util.logging.Level;
import me.mrCookieSlime.Slimefun.api.inventory.BlockMenu;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.NamespacedKey;
import org.bukkit.block.Block;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;
import org.bukkit.persistence.PersistentDataType;

/** Loaded, owner-specific storage. Never treat a display, ledger or cargo offer as ordinary slots. */
final class ManagedStorageDoctor {
    private static final String BARREL = "io.ncbpfluffybear.fluffymachines.items.Barrel";
    private static final String MINI = "io.ncbpfluffybear.fluffymachines.items.MiniBarrel";
    private static final String DRAWER = "me.mmmjjkx.betterChests.items.chests.SimpleDrawer";
    private static final String IE = "me.mmmjjkx.betterChests.items.chests.ie.IEStorageUnit";
    private static final NamespacedKey FLUFFY = ItemModelEnableExecutor.FLUFFY_STORAGE_DISPLAY;
    private static final NamespacedKey DISPLAY = new NamespacedKey("betterchests", "display");
    private static final String KEY = "bc_drawer_item_v2";
    private static final String COUNT = "bc_drawer_count_v2";
    private static final String VERSION = "bc_drawer_data_version";
    private static final int MAX_BYTES = 786432;

    private ManagedStorageDoctor() {}

    static Kind kind(String type) {
        return switch (type) {
            case BARREL, MINI -> Kind.BARREL;
            case DRAWER -> Kind.DRAWER;
            case IE -> Kind.IE;
            default -> null;
        };
    }

    static void unavailable(SlimefunBlockData data, ItemDoctorReport report, String reason) {
        var owner = SlimefunItem.getById(data.getSfId());
        if (owner == null) return;
        Kind kind = kind(owner.getClass().getName());
        if (kind != null) report.storage.defer(kind, data.getKey(), reason);
    }

    static boolean visit(
            SlimefunBlockData data,
            Inventory inventory,
            ItemDoctorTraversalExecutor executor,
            ItemDoctorReport report,
            BooleanSupplier running,
            Supplier<CompletableFuture<Void>> save,
            Consumer<CompletableFuture<Void>> track) {
        var item = SlimefunItem.getById(data.getSfId());
        if (item == null) return false;
        Kind kind = kind(item.getClass().getName());
        if (kind == null) {
            // Legacy presentation repair must also leave private buffers and filters to their owner.
            if (executor == null) {
                for (Class<?> type = item.getClass(); type != null; type = type.getSuperclass()) {
                    if (NumericRefreshInventoryOwners.isManagedClassName(type.getName())) {
                        report.itemModelOwnerDeferred(true);
                        if (type.getName()
                                .equals("io.github.sefiraat.networks.slimefun.network.NetworkQuantumStorage")) {
                            report.storage.observeQuantum(inventory, data.getKey());
                        }
                        return true;
                    }
                }
            }
            return false;
        }
        String where = data.getKey();
        var storage = report.storage;
        try {
            var owner = new Owner(kind, data, data.getBlockMenu(), item, inventory, running);
            owner.check();
            long sequence = owner.menu().captureChangeSequence();
            Snapshot state = owner.read();
            if (state == null) {
                storage.empty(kind);
                return true;
            }
            var pack = executor instanceof ResourcePackModelExecutor p ? p : null;
            var models = pack == null ? null : pack.storageModels();
            String id =
                    Slimefun.getItemDataService().getItemData(state.template).orElse(null);
            var registered = id == null ? null : SlimefunItem.getById(id);
            boolean different = id != null
                    && (registered == null
                            || !registered.getId().equals(id)
                            || !state.template.isSimilar(registered.getItem())
                            || !registered.getItem().isSimilar(state.template));
            if (models == null || kind == Kind.IE || !state.writable || save == null || !different) {
                storage.inspect(kind, where, id, state.quantity, different, false);
                if (kind == Kind.IE || !state.writable || different) {
                    defer(
                            report,
                            kind,
                            where,
                            kind == Kind.IE
                                    ? "cache inspection only"
                                    : !state.writable ? "owner adapter or idle buffers required" : "use update scan");
                }
                return true;
            }
            String identity = data.getSfId() + "@" + where;
            ItemStack candidate = copy(state.template);
            if (!report.isRepairMode()) {
                var staged = new ItemDoctorReport(false);
                models.inspectItem(candidate, staged);
                boolean eligible = staged.getItemModelCandidates() == 1;
                if (eligible) {
                    String fingerprint = state.fingerprint();
                    require(owner.menu().captureChangeSequence() == sequence, "menu changed during preview");
                    if (!models.storageUpdate()
                            .acceptStorage(identity, fingerprint, data, owner.menu(), inventory, false)) {
                        storage.inspect(kind, where, id, state.quantity, true, false);
                        defer(report, kind, where, "duplicate owner or storage review limit");
                        return true;
                    }
                }
                report.mergeItemModels(staged, false);
                storage.inspect(kind, where, id, state.quantity, true, eligible);
                return true;
            }
            if (!models.storageUpdate()
                    .acceptStorage(identity, state.fingerprint(), data, owner.menu(), inventory, true)) {
                storage.inspect(kind, where, id, state.quantity, true, false);
                defer(report, kind, where, "unreviewed or changed stock");
                return true;
            }
            var pending = NumericInventorySave.inspect(
                    report,
                    staged -> {
                        boolean changed = models.inspectItem(candidate, staged);
                        storage.inspect(kind, where, id, state.quantity, different, changed);
                        if (!changed) return false;
                        if (staged.getFailures() != 0
                                || staged.getItemModelRepairs() != 1
                                || staged.getItemModelCandidates() != 1
                                || staged.getItemModelConflicts() != 0
                                || candidate.getAmount() != 1
                                || candidate.getType() != state.template.getType()) {
                            throw new IllegalStateException("Unexpected storage projection");
                        }
                        try {
                            owner.publish(state, copy(candidate), pack.physicalBackup(), identity, sequence);
                            return true;
                        } catch (IOException | ReflectiveOperationException e) {
                            throw new IllegalStateException("Storage publication failed", e);
                        }
                    },
                    owner::current,
                    save);
            if (pending != null) track.accept(pending.thenRun(() -> storage.saved(kind)));
        } catch (Deferred unavailable) {
            defer(report, kind, where, unavailable.getMessage());
        } catch (NoSuchMethodException missingAdapter) {
            defer(report, kind, where, "addon build lacks the required storage adapter");
        } catch (ReflectiveOperationException | RuntimeException | LinkageError failure) {
            report.failure();
            storage.defer(kind, where, "inspection or publication failed");
            Slimefun.logger().log(Level.WARNING, "Check Doctor backup and storage at " + where, failure);
        }
        return true;
    }

    private static void defer(ItemDoctorReport report, Kind kind, String where, String reason) {
        report.storage.defer(kind, where, reason);
        report.itemModelReadinessDeferred(kind.label + " " + reason);
    }

    private static final class Deferred extends RuntimeException {
        Deferred(String reason) {
            super(reason);
        }
    }

    static long count(String raw, long maximum) {
        if (raw != null && raw.matches("0|[1-9][0-9]{0,18}")) {
            try {
                long value = Long.parseLong(raw);
                if (value <= maximum) return value;
            } catch (NumberFormatException overflow) {
                // Preserve the original text for investigation.
            }
        }
        throw new Deferred("unverified balance");
    }

    private static void require(boolean ok, String reason) {
        if (!ok) throw new Deferred(reason);
    }

    private static boolean empty(ItemStack item) {
        return item == null || item.getType().isAir();
    }

    private static ItemStack copy(ItemStack stack) {
        byte[] bytes = stack.serializeAsBytes();
        require(
                bytes.length <= MAX_BYTES && stack.getAmount() > 0 && stack.getAmount() <= stack.getMaxStackSize(),
                "invalid stack");
        ItemStack detached = ItemStack.deserializeBytes(bytes);
        require(stack != detached && same(stack, detached), "unsafe template copy");
        return detached;
    }

    static boolean same(ItemStack a, ItemStack b) {
        return a != null
                && b != null
                && a.getAmount() == b.getAmount()
                && a.isSimilar(b)
                && b.isSimilar(a)
                && Arrays.equals(a.serializeAsBytes(), b.serializeAsBytes());
    }

    private static String encode(ItemStack stack) {
        return Base64.getEncoder().encodeToString(stack.serializeAsBytes());
    }

    private record Snapshot(
            ItemStack template, long quantity, String balance, Map<Integer, ItemStack> slots, boolean writable) {
        String fingerprint() {
            try {
                var hash = MessageDigest.getInstance("SHA-256");
                hash.update(
                        (balance + ":" + quantity + ":" + writable).getBytes(java.nio.charset.StandardCharsets.UTF_8));
                var payload = MessageDigest.getInstance("SHA-256");
                hash.update(payload.digest(template.serializeAsBytes()));
                for (var slot : slots.entrySet()) {
                    hash.update(slot.getKey().byteValue());
                    hash.update(payload.digest(slot.getValue().serializeAsBytes()));
                }
                return HexFormat.of().formatHex(hash.digest());
            } catch (NoSuchAlgorithmException impossible) {
                throw new IllegalStateException(impossible);
            }
        }
    }

    private record Owner(
            Kind kind,
            SlimefunBlockData data,
            BlockMenu menu,
            SlimefunItem item,
            Inventory inventory,
            BooleanSupplier running) {
        boolean current() {
            Location location = data.getLocation();
            if (!running.getAsBoolean()
                    || menu == null
                    || Slimefun.getSchedulerService().isFolia()
                    || !Bukkit.isPrimaryThread()
                    || !location.isWorldLoaded()
                    || !location.getWorld().isChunkLoaded(location.getBlockX() >> 4, location.getBlockZ() >> 4)
                    || !Slimefun.getSchedulerService().isOwnedByCurrentRegion(location)) return false;
            var controller = Slimefun.getDatabaseManager().getBlockDataController();
            var plugin = Bukkit.getPluginManager().getPlugin(kind == Kind.BARREL ? "FluffyMachines" : "BetterChests");
            return plugin != null
                    && plugin.isEnabled()
                    && item.getAddon().getJavaPlugin() == plugin
                    && controller.getBlockDataFromCache(location) == data
                    && data.isDataLoaded()
                    && !data.isPendingRemove()
                    && !controller.isInventoryMutationBlocked(location)
                    && item.getState() == ItemState.ENABLED
                    && location.getBlock().getType() == item.getItem().getType()
                    && data.getSfId().equals(item.getId())
                    && SlimefunItem.getById(data.getSfId()) == item
                    && data.getBlockMenu() == menu
                    && menu.getLocation().equals(location)
                    && menu.toInventory() == inventory
                    && !menu.locked()
                    && inventory.getViewers().isEmpty();
        }

        void check() {
            require(current(), "unavailable, busy or unowned");
        }

        Snapshot read() throws ReflectiveOperationException {
            return switch (kind) {
                case BARREL -> barrel();
                case DRAWER -> drawer();
                case IE -> ie();
            };
        }

        private Snapshot drawer() throws ReflectiveOperationException {
            String raw = data.getData(KEY);
            require("2".equals(data.getData(VERSION)) && raw != null, "legacy or unknown drawer");
            String balance = data.getData(COUNT);
            long capacity = ((Number) item.getClass().getMethod("getCapacity").invoke(item)).longValue();
            long amount = count(balance, capacity);
            ItemStack offer = menu.getItemInSlot(1);
            boolean idle = empty(menu.getItemInSlot(0));
            if (amount == 0) {
                require(raw.isEmpty() && empty(offer) && idle, "inconsistent empty drawer");
                return null;
            }
            require(!raw.isEmpty() && raw.length() <= 1048576, "invalid drawer payload");
            ItemStack template;
            try {
                template = ItemStack.deserializeBytes(Base64.getDecoder().decode(raw));
            } catch (IllegalArgumentException invalidPayload) {
                throw new Deferred("unreadable drawer payload");
            }
            require(
                    !empty(template) && template.getAmount() == 1 && raw.equals(encode(template)),
                    "drawer payload changed on decode");
            boolean mirror = !empty(offer)
                    && same(template.asQuantity((int) Math.min(amount, template.getMaxStackSize())), offer);
            boolean paired;
            try {
                paired = drawerMethod().getReturnType() == boolean.class;
            } catch (NoSuchMethodException oldBuild) {
                paired = false;
            }
            return new Snapshot(
                    template, amount, balance, mirror ? Map.of(1, copy(offer)) : Map.of(), idle && mirror && paired);
        }

        private java.lang.reflect.Method drawerMethod() throws NoSuchMethodException {
            return item.getClass()
                    .getMethod("replaceDoctorTemplate", BlockMenu.class, String.class, String.class, String.class);
        }

        private Snapshot ie() throws ReflectiveOperationException {
            Object cache = item.getClass().getMethod("getCache", Location.class).invoke(item, data.getLocation());
            require(
                    cache != null
                            && Boolean.TRUE.equals(cache.getClass()
                                    .getMethod("isPersistentStateSafe")
                                    .invoke(cache)),
                    "cache unavailable or unsafe");
            String balance = data.getData("stored");
            long capacity = ((Number) item.getClass().getMethod("getCapacity").invoke(item)).longValue();
            long amount = count(balance, capacity);
            require(
                    amount == ((Number) cache.getClass().getMethod("getStored").invoke(cache)).longValue(),
                    "cache balance mismatch");
            ItemStack display = menu.getItemInSlot(13);
            if (amount == 0) {
                require(
                        empty(menu.getItemInSlot(10))
                                && empty(menu.getItemInSlot(16))
                                && (empty(display)
                                        || display.getItemMeta()
                                                .getPersistentDataContainer()
                                                .has(
                                                        new NamespacedKey("betterchests", "empty"),
                                                        PersistentDataType.BYTE)),
                        "buffers or display require review");
                return null;
            }
            require(!empty(display) && display.getAmount() == 1, "missing IE display");
            ItemStack template = copy(display);
            var meta = template.getItemMeta();
            require(
                    Byte.valueOf((byte) 1)
                            .equals(meta.getPersistentDataContainer().get(DISPLAY, PersistentDataType.BYTE)),
                    "IE display marker missing");
            meta.getPersistentDataContainer().remove(DISPLAY);
            require(template.setItemMeta(meta), "IE display decode failed");
            return new Snapshot(template, amount, balance, Map.of(), false);
        }

        private Snapshot barrel() throws ReflectiveOperationException {
            String balance = data.getData("stored");
            long capacity = item.getClass().getName().equals(MINI)
                    ? count(data.getData("max-size"), Integer.MAX_VALUE)
                    : ((Number) item.getClass()
                                    .getMethod("getCapacity", Block.class)
                                    .invoke(item, data.getLocation().getBlock()))
                            .longValue();
            require(capacity > 0, "invalid capacity");
            long stored = count(balance, capacity);
            Object contents = item.getClass()
                    .getMethod("inspectForDoctor", BlockMenu.class, int.class)
                    .invoke(item, menu, (int) stored);
            require(Boolean.TRUE.equals(contents.getClass().getMethod("safe").invoke(contents)), "inconsistent barrel");
            long total = ((Number) contents.getClass().getMethod("amount").invoke(contents)).longValue();
            boolean idle = empty(menu.getItemInSlot(19)) && empty(menu.getItemInSlot(20));
            ItemStack display = menu.getItemInSlot(31);
            if (total == 0) {
                require(
                        idle && (empty(display) || display.getType() == org.bukkit.Material.BARRIER),
                        "pending input or stale display");
                return null;
            }
            var template = copy((ItemStack)
                            contents.getClass().getMethod("item").invoke(contents))
                    .asQuantity(1);
            var slots = new LinkedHashMap<Integer, ItemStack>();
            long quantity = stored;
            for (int index : new int[] {24, 25}) {
                ItemStack stack = menu.getItemInSlot(index);
                if (empty(stack)) continue;
                slots.put(index, copy(stack));
                quantity += stack.getAmount();
                idle &= same(template.asQuantity(stack.getAmount()), stack);
            }
            require(quantity == total, "barrel balance mismatch");
            if (empty(display) || !same(keyed(template), display)) idle = false;
            else slots.put(31, copy(display));
            return new Snapshot(template, quantity, balance, slots, idle);
        }

        private ItemStack keyed(ItemStack template) {
            ItemStack keyed = copy(template);
            var meta = keyed.getItemMeta();
            require(!meta.getPersistentDataContainer().has(FLUFFY), "already keyed");
            meta.getPersistentDataContainer().set(FLUFFY, PersistentDataType.INTEGER, 1);
            require(keyed.setItemMeta(meta), "key refused");
            return keyed;
        }

        void publish(Snapshot state, ItemStack after, ResourcePackDoctorBackup journal, String identity, long sequence)
                throws IOException, ReflectiveOperationException {
            require(menu.captureChangeSequence() == sequence, "menu changed before backup");
            var originals = new LinkedHashMap<String, ItemStack>();
            originals.put(identity + ":template", state.template);
            state.slots.forEach((slot, stack) -> originals.put(identity + ":slot:" + slot, stack));
            journal.items(originals);
            journal.storageBalance(identity, state.balance, kind == Kind.DRAWER ? encode(state.template) : "");
            check();
            Snapshot now = read();
            require(
                    now != null
                            && now.writable
                            && state.fingerprint().equals(now.fingerprint())
                            && menu.captureChangeSequence() == sequence,
                    "changed during backup");
            if (kind == Kind.DRAWER) {
                require(
                        Boolean.TRUE.equals(drawerMethod()
                                .invoke(item, menu, encode(state.template), state.balance, encode(after))),
                        "drawer owner refused");
            } else if (kind == Kind.BARREL) {
                var replacements = new LinkedHashMap<Integer, ItemStack>();
                state.slots.forEach((slot, stack) ->
                        replacements.put(slot, slot == 31 ? keyed(after) : after.asQuantity(stack.getAmount())));
                publishBarrel(
                        menu,
                        state.slots,
                        replacements,
                        () -> current()
                                && state.balance.equals(data.getData("stored"))
                                && empty(menu.getItemInSlot(19))
                                && empty(menu.getItemInSlot(20)));
            } else throw new IllegalStateException("Unsupported storage publication");
            try {
                check();
                Snapshot verified = read();
                if (verified == null
                        || !verified.writable
                        || !verified.balance.equals(state.balance)
                        || verified.quantity != state.quantity
                        || !same(verified.template, after))
                    throw new IOException("Storage readback differs at " + identity);
            } catch (Deferred changed) {
                throw new IOException("Unable to verify updated storage at " + identity, changed);
            }
        }
    }

    static void publishBarrel(
            BlockMenu menu, Map<Integer, ItemStack> before, Map<Integer, ItemStack> after, BooleanSupplier owned) {
        var written = new LinkedHashMap<Integer, ItemStack>();
        try {
            for (var slot : after.entrySet()) {
                if (!owned.getAsBoolean() || !matches(menu, before, written))
                    throw new IllegalStateException("Barrel changed");
                written.put(slot.getKey(), slot.getValue());
                menu.replaceExistingItem(slot.getKey(), copy(slot.getValue()));
            }
            if (!owned.getAsBoolean() || !matches(menu, before, written))
                throw new IllegalStateException("Barrel readback differs");
        } catch (RuntimeException | LinkageError failure) {
            for (var slot : written.entrySet()) {
                if (owned.getAsBoolean() && same(slot.getValue(), menu.getItemInSlot(slot.getKey())))
                    menu.replaceExistingItem(slot.getKey(), copy(before.get(slot.getKey())));
            }
            throw new IllegalStateException("Barrel publication failed. Check journal and slots.", failure);
        }
    }

    private static boolean matches(BlockMenu menu, Map<Integer, ItemStack> before, Map<Integer, ItemStack> written) {
        for (int index : new int[] {24, 25, 31}) {
            ItemStack expected = written.getOrDefault(index, before.get(index));
            ItemStack actual = menu.getItemInSlot(index);
            if (expected == null ? !empty(actual) : !same(expected, actual)) return false;
        }
        return true;
    }
}
