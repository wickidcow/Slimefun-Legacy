package audit;

import com.github.relativobr.supreme.machine.tech.SafeTechGenerator;
import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import io.github.thebusybiscuit.slimefun4.api.items.SlimefunItem;
import io.github.thebusybiscuit.slimefun4.api.items.SlimefunItemStack;
import io.github.thebusybiscuit.slimefun4.api.items.virtual.VirtualItemHandler.InventoryContext;
import io.github.thebusybiscuit.slimefun4.api.items.virtual.VirtualItemHandler.MatchContext;
import io.github.thebusybiscuit.slimefun4.core.services.ItemStackService;
import io.github.thebusybiscuit.slimefun4.implementation.Slimefun;
import io.github.thebusybiscuit.slimefun4.utils.itemstack.ItemStackWrapper;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.UUID;
import java.util.jar.JarFile;
import me.mrCookieSlime.Slimefun.api.inventory.BlockMenuPreset;
import me.mrCookieSlime.Slimefun.api.inventory.DirtyChestMenu;
import me.mrCookieSlime.Slimefun.api.item_transport.ItemTransportFlow;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.event.HoverEvent;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.block.Block;
import org.bukkit.entity.Player;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitRunnable;

/**
 * Independent source/runtime receipts and native physical-stack guards.
 * The separately compiled SupremeNativeTechProbe is retained verbatim.
 */
public final class SupremeCandidateBindings extends JavaPlugin {
    private static final Gson JSON = new GsonBuilder().setPrettyPrinting().create();
    private static final String[] VARIANTS = {"rich_name", "rich_lore", "pdc_value", "pdc_type", "identical"};
    private final Map<String, String> captures = new LinkedHashMap<>();
    private String token;
    private String phase;
    private String mode;
    private boolean started;

    @Override
    public void onEnable() {
        try {
            token = property("token");
            UUID.fromString(token);
            phase = property("phase");
            mode = property("mode");
            require(phase.equals("seed") || phase.equals("verify"), "Unknown phase");
            require(mode.equals("candidate") || mode.equals("baseline"), "Unknown mode");
            require(Bukkit.getName().equals("Paper"), "Fixture requires native Paper");
            require(Bukkit.isPrimaryThread(), "Fixture did not start on the Paper owner");
            started = true;
            Bukkit.getScheduler().runTaskLater(this, () -> {
                try {
                    record();
                    awaitShutdownReadiness();
                } catch (Throwable failure) {
                    fail(failure);
                }
            }, 80L);
        } catch (Throwable failure) {
            fail(failure);
        }
    }

    private void record() throws Exception {
        require(Bukkit.isPrimaryThread(), "Live metadata guard outside the Paper owner");
        require(Bukkit.getPluginManager().isPluginEnabled("Slimefun")
                && Bukkit.getPluginManager().isPluginEnabled("Supreme")
                && Bukkit.getPluginManager().isPluginEnabled("SupremeNativeTechProbe"), "Required plugin disabled");
        var addon = Bukkit.getPluginManager().getPlugin("Supreme");
        require(addon.getPluginMeta().getVersion().equals("1.0.22"), "Unexpected Supreme version");
        Properties git = new Properties();
        Path corePath = codePath(Slimefun.class);
        try (JarFile archive = new JarFile(corePath.toFile());
                var input = archive.getInputStream(archive.getJarEntry("git.properties"))) {
            git.load(input);
        }
        String source = property("source");
        require(source.matches("[0-9a-f]{40}")
                && source.equals(git.getProperty("git.source.commit"))
                && source.equals(git.getProperty("git.commit.id")), "Loaded core source mismatch");
        require(property("version").equals(Slimefun.instance().getPluginMeta().getVersion()),
                "Loaded core version mismatch");
        Map<String, Object> binaries = new LinkedHashMap<>();
        binaries.put("core", loadedSource(Slimefun.class));
        binaries.put("menu", loadedSource(DirtyChestMenu.class));
        binaries.put("service", loadedSource(ItemStackService.class));
        binaries.put("wrapper", loadedSource(ItemStackWrapper.class));
        binaries.put("addon", loadedSource(SafeTechGenerator.class));
        binaries.put("producer_probe", loadedSource(
                Bukkit.getPluginManager().getPlugin("SupremeNativeTechProbe").getClass()));
        binaries.put("binding_probe", loadedSource(getClass()));
        var registered = SlimefunItem.getById("CARBONADO");
        require(registered != null, "Registered CARBONADO missing");
        byte[] originalTemplate = registered.getItem().serializeAsBytes();
        List<Map<String, Object>> representations = representations(registered.getItem());
        List<Map<String, Object>> guards = new ArrayList<>();
        if (mode.equals("candidate")) {
            var preset = new GuardPreset();
            for (String variant : VARIANTS) {
                guards.add(guard(registered.getItem(), variant, false, preset));
                guards.add(guard(registered.getItem(), variant, true, preset));
            }
        }
        require(Arrays.equals(originalTemplate, registered.getItem().serializeAsBytes()),
                "Native guards changed the registered template");
        Map<String, Object> result = identity();
        result.put("status", "PASS");
        result.put("software", Bukkit.getName());
        result.put("minecraft", Bukkit.getMinecraftVersion());
        result.put("server_version", Bukkit.getVersion());
        result.put("java_version", System.getProperty("java.version"));
        result.put("core_source", source);
        result.put("core_version", property("version"));
        result.put("addon_version", addon.getPluginMeta().getVersion());
        result.put("loaded_binaries", binaries);
        result.put("representations", representations);
        result.put("guards", guards);
        result.put("captures", captures);
        write(phase + "-bindings.json", result);
        getLogger().info("SUPREME_CANDIDATE_BINDINGS_PASS " + phase);
    }

    private Map<String, Object> guard(ItemStack template, String variant, boolean menuPath,
            BlockMenuPreset preset) throws Exception {
        String name = (menuPath ? "menu_" : "service_") + variant;
        boolean same = variant.equals("identical");
        ItemStack existing = template.clone();
        existing.setAmount(3);
        ItemStack incoming = template.clone();
        incoming.setAmount(5);
        NamespacedKey owner = new NamespacedKey(this, "owner");
        NamespacedKey ledger = new NamespacedKey(this, "ledger");
        for (ItemStack stack : List.of(existing, incoming)) {
            var meta = stack.getItemMeta();
            meta.getPersistentDataContainer().set(owner, PersistentDataType.STRING, "kept-owner");
            meta.getPersistentDataContainer().set(ledger, PersistentDataType.LONG, 7311123456L);
            require(stack.setItemMeta(meta), "Cannot seed typed sentinel");
        }
        var meta = existing.getItemMeta();
        if (variant.equals("rich_name")) {
            meta.displayName(Component.text("Distinct native name", NamedTextColor.GOLD)
                    .hoverEvent(HoverEvent.showText(Component.text("preserve exact metadata"))));
        } else if (variant.equals("rich_lore")) {
            meta.lore(List.of(Component.text("Distinct native lore", NamedTextColor.AQUA)
                    .hoverEvent(HoverEvent.showText(Component.text("preserve exact lore")))));
        } else if (variant.equals("pdc_value")) {
            meta.getPersistentDataContainer().set(owner, PersistentDataType.STRING, "different-owner");
        } else if (variant.equals("pdc_type")) {
            meta.getPersistentDataContainer().set(owner, PersistentDataType.LONG, 7L);
        }
        require(existing.setItemMeta(meta), "Cannot seed distinct native fixture");
        require(existing.isSimilar(incoming) == same && incoming.isSimilar(existing) == same,
                "Native distinctness precondition failed: " + name);
        require(SlimefunItem.getByItem(existing) == SlimefunItem.getById("CARBONADO")
                && SlimefunItem.getByItem(incoming) == SlimefunItem.getById("CARBONADO"),
                "Fixture lost registered identity");
        byte[] incomingBefore = incoming.serializeAsBytes();
        DirtyChestMenu menu = menuPath ? new DirtyChestMenu(preset) : null;
        if (menu != null) menu.setSize(9);
        Inventory inventory = menuPath ? menu.toInventory() : Bukkit.createInventory(null, 9);
        for (int i = 1; i < inventory.getSize(); i++) inventory.setItem(i, new ItemStack(Material.STONE, 64));
        inventory.setItem(0, existing.clone());
        byte[] existingBefore = inventory.getItem(0).serializeAsBytes();
        if (menu != null) menu.acknowledgeChanges(menu.captureChangeSequence());
        long sequence = menu == null ? -1 : menu.captureChangeSequence();
        var service = Slimefun.getItemStackService();
        var wrapped = ItemStackWrapper.wrap(incoming);
        boolean wrapperForward = service.isSimilar(inventory.getItem(0), wrapped,
                MatchContext.STACK_MERGE, true, false);
        boolean wrapperReverse = service.isSimilar(wrapped, inventory.getItem(0),
                MatchContext.STACK_MERGE, true, false);
        require(wrapperForward == same && wrapperReverse == same,
                "Wrapped physical identity changed: " + name);
        boolean fit = menuPath ? menu.fits(incoming, 0)
                : service.fits(inventory, incoming, InventoryContext.MENU_FIT);
        boolean fitAll = service.fitAll(inventory, new ItemStack[] {incoming}, InventoryContext.MENU_FIT, 0);
        require(fit == same && fitAll == same, "Capacity does not preserve identity: " + name);
        require(Arrays.equals(existingBefore, inventory.getItem(0).serializeAsBytes()),
                "Capacity check mutated the existing stack: " + name);
        require(menu == null || menu.captureChangeSequence() == sequence,
                "Capacity check changed the persistence sequence: " + name);
        ItemStack remainder = menuPath ? menu.pushItem(incoming, 0)
                : service.addItem(inventory, incoming, InventoryContext.MENU_INSERT);
        var actual = inventory.getItem(0);
        require(actual.getAmount() == (same ? 8 : 3), "Wrong retained quantity: " + name);
        require((remainder == null ? 0 : remainder.getAmount()) == (same ? 0 : 5),
                "Wrong remainder quantity: " + name);
        require(Arrays.equals(incomingBefore, incoming.serializeAsBytes()), "Input changed: " + name);
        if (!same) {
            require(Arrays.equals(existingBefore, actual.serializeAsBytes())
                    && Arrays.equals(incomingBefore, remainder.serializeAsBytes()),
                    "Rejected stack metadata changed: " + name);
        } else {
            ItemStack nativeReference = ItemStack.deserializeBytes(existingBefore);
            require(actual.isSimilar(nativeReference) && nativeReference.isSimilar(actual),
                    "Merged metadata changed: " + name);
        }
        if (menu != null) {
            require(same ? menu.captureChangeSequence() > sequence
                    : menu.captureChangeSequence() == sequence, "Unexpected persistence change: " + name);
        }
        for (int i = 1; i < inventory.getSize(); i++) {
            require(new ItemStack(Material.STONE, 64).equals(inventory.getItem(i)),
                    "Unrelated inventory slot changed: " + name);
        }
        capture(name + "-existing-before.bin", existingBefore);
        capture(name + "-incoming-before.bin", incomingBefore);
        capture(name + "-existing-after.bin", actual.serializeAsBytes());
        if (remainder != null) capture(name + "-remainder.bin", remainder.serializeAsBytes());
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("name", name);
        row.put("native_similar", same);
        row.put("wrapper_forward", wrapperForward);
        row.put("wrapper_reverse", wrapperReverse);
        row.put("fits", fit);
        row.put("fit_all", fitAll);
        row.put("existing_before", 3);
        row.put("incoming_before", 5);
        row.put("existing_after", actual.getAmount());
        row.put("remainder", remainder == null ? 0 : remainder.getAmount());
        row.put("passed", true);
        return row;
    }

    private List<Map<String, Object>> representations(ItemStack template) throws Exception {
        require(template instanceof SlimefunItemStack, "Registered fixture is not a SlimefunItemStack");
        Inventory inventory = Bukkit.createInventory(null, 9);
        ItemStack seeded = ItemStack.deserializeBytes(template.serializeAsBytes());
        seeded.setAmount(3);
        inventory.setItem(0, seeded);
        ItemStack held = inventory.getItem(0);
        require(held.getClass().getName().endsWith(".CraftItemStack"), "Native held item is not CraftItemStack");
        ItemStack nativeReference = ItemStack.deserializeBytes(template.serializeAsBytes());
        require(held.isSimilar(nativeReference) && nativeReference.isSimilar(held),
                "Registered/held native identity precondition failed");
        ItemStack plain = new ItemStack(template.getType());
        require(plain.setItemMeta(template.getItemMeta()), "Plain metadata copy failed");
        Map<String, ItemStack> alternatives = new LinkedHashMap<>();
        alternatives.put("template", template);
        alternatives.put("clone", template.clone());
        alternatives.put("wrapper", ItemStackWrapper.wrap(template));
        alternatives.put("plain", plain);
        List<Map<String, Object>> rows = new ArrayList<>();
        for (var entry : alternatives.entrySet()) {
            rows.add(representation("held_" + entry.getKey(), held, entry.getValue()));
            rows.add(representation(entry.getKey() + "_held", entry.getValue(), held));
        }
        require(held.getAmount() == 3 && nativeReference.getAmount() == template.getAmount(),
                "Representation comparison mutated quantities");
        return rows;
    }

    private Map<String, Object> representation(String name, ItemStack left, ItemStack right) {
        require(left.getType() == right.getType() && left.getItemMeta().equals(right.getItemMeta()),
                "Representation metadata differs: " + name);
        var leftMeta = left.getItemMeta().clone();
        var rightMeta = right.getItemMeta().clone();
        int leftAmount = left.getAmount();
        int rightAmount = right.getAmount();
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("name", name);
        row.put("left_class", left.getClass().getName());
        row.put("right_class", right.getClass().getName());
        row.put("full_meta_equal", true);
        // Observe the raw platform call separately. Registered and immutable
        // wrapper subclasses must not be passed through a Craft-only cast.
        try {
            row.put("raw_native_result", left.isSimilar(right));
        } catch (ClassCastException unsupportedRepresentation) {
            row.put("raw_native_exception", unsupportedRepresentation.getClass().getName());
        }
        boolean similar = Slimefun.getItemStackService().isSimilar(left, right, MatchContext.STACK_MERGE, true, false);
        require(similar, "Matching stack representation rejected: " + name);
        require(leftAmount == left.getAmount() && rightAmount == right.getAmount()
                && leftMeta.equals(left.getItemMeta()) && rightMeta.equals(right.getItemMeta()),
                "Representation comparison mutated its inputs: " + name);
        row.put("service_similar", similar);
        row.put("inputs_unchanged", true);
        return row;
    }

    private void capture(String name, byte[] bytes) throws Exception {
        String filename = phase + "-" + name;
        Path path = getDataFolder().toPath().resolve(filename);
        Files.createDirectories(path.getParent());
        Files.write(path, bytes);
        captures.put(filename, hash(bytes));
    }

    private void awaitShutdownReadiness() {
        new BukkitRunnable() {
            int elapsedTicks;
            int zeroWorkerSamples;

            @Override
            public void run() {
                try {
                    require(Bukkit.isPrimaryThread(), "Shutdown readiness outside Paper owner");
                    elapsedTicks++;
                    long active = Bukkit.getScheduler().getActiveWorkers().stream()
                            .filter(worker -> List.of("Slimefun", "Supreme").contains(worker.getOwner().getName()))
                            .count();
                    zeroWorkerSamples = active == 0 ? zeroWorkerSamples + 1 : 0;
                    if (zeroWorkerSamples >= 20) {
                        cancel();
                        Map<String, Object> ready = identity();
                        ready.put("active_plugin_workers", active);
                        ready.put("zero_worker_samples", zeroWorkerSamples);
                        ready.put("interval_ticks", 1);
                        ready.put("waited_ticks", elapsedTicks);
                        write(phase + "-ready.json", ready);
                        getLogger().info("SUPREME_CANDIDATE_SHUTDOWN_READY " + phase);
                    } else if (elapsedTicks >= 1800) {
                        throw new IllegalStateException("Addon startup workers did not drain before normal stop");
                    }
                } catch (Throwable failure) {
                    cancel();
                    fail(failure);
                }
            }
        }.runTaskTimer(this, 1L, 1L);
    }

    private static Path codePath(Class<?> type) throws Exception {
        Path path = Path.of(type.getProtectionDomain().getCodeSource().getLocation().toURI()).toRealPath();
        require(Files.isRegularFile(path), "Loaded class source is not a regular JAR");
        return path;
    }

    private static Map<String, Object> loadedSource(Class<?> type) throws Exception {
        Path path = codePath(type);
        String resource = "/" + type.getName().replace('.', '/') + ".class";
        try (var input = type.getResourceAsStream(resource)) {
            require(input != null, "Loaded class resource absent");
            return Map.of("path", path.toString(), "sha256", hash(Files.readAllBytes(path)),
                    "size", Files.size(path), "class_name", type.getName(), "class_sha256", hash(input.readAllBytes()));
        }
    }

    private static String hash(byte[] bytes) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
    }

    private Map<String, Object> identity() {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("schema", 1);
        data.put("token", token);
        data.put("phase", phase);
        data.put("mode", mode);
        data.put("pid", ProcessHandle.current().pid());
        return data;
    }

    @Override
    public void onDisable() {
        if (!started) return;
        Map<String, Object> data = identity();
        data.put("server_stopping", Bukkit.getServer().isStopping());
        write(phase + "-shutdown.json", data);
    }

    private static String property(String key) {
        String value = System.getProperty("supreme.candidate." + key, "");
        require(!value.isEmpty(), "Missing fixture property " + key);
        return value;
    }

    private void fail(Throwable failure) {
        getLogger().log(java.util.logging.Level.SEVERE, "SUPREME_CANDIDATE_BINDINGS_FAIL", failure);
        write((phase == null ? "startup" : phase) + "-bindings-failure.json", Map.of("failure", failure.toString()));
    }

    private void write(String name, Object value) {
        try {
            Files.createDirectories(getDataFolder().toPath());
            Files.writeString(getDataFolder().toPath().resolve(name), JSON.toJson(value));
        } catch (Exception failure) {
            throw new IllegalStateException("Cannot retain native Supreme evidence", failure);
        }
    }

    private static void require(boolean condition, String message) {
        if (!condition) throw new IllegalStateException(message);
    }

    private static final class GuardPreset extends BlockMenuPreset {
        GuardPreset() { super("SUPREME_CANDIDATE_NATIVE_GUARDS", "Native candidate guard"); }
        @Override public void init() { setSize(9); }
        @Override public boolean canOpen(Block block, Player player) { return false; }
        @Override public int[] getSlotsAccessedByItemTransport(ItemTransportFlow flow) { return new int[] {0}; }
    }
}
