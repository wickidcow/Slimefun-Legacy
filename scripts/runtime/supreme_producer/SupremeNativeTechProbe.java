package audit;

import com.github.relativobr.supreme.Supreme;
import com.github.relativobr.supreme.machine.tech.SafeTechGenerator;
import io.github.thebusybiscuit.slimefun4.api.items.SlimefunItem;
import io.github.thebusybiscuit.slimefun4.implementation.Slimefun;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitRunnable;
import me.mrCookieSlime.Slimefun.api.inventory.BlockMenu;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.event.HoverEvent;
import net.kyori.adventure.text.format.NamedTextColor;

/** Test-only actual registered generator tick, not a mocked output resolver. */
public final class SupremeNativeTechProbe extends JavaPlugin {
    private static final String MACHINE = "SUPREME_TECH_GENERATOR";
    private static final String CARD = "SUPREME_CARD_CARBONADO";
    private static final String OUTPUT = "CARBONADO";
    private static final int AMOUNT = 5;
    private String phase;
    private Location location;
    private SafeTechGenerator generator;

    @Override public void onEnable() {
        if (!"disposable".equals(System.getProperty("supreme.native.probe"))) {
            Bukkit.getPluginManager().disablePlugin(this);
            return;
        }
        phase = System.getProperty("supreme.native.phase", "");
        Bukkit.getScheduler().runTaskLater(this, () -> {
            try { begin(); } catch (Throwable error) { fail(error); }
        }, 60L);
    }

    private void begin() throws Exception {
        require(phase.equals("seed") || phase.equals("verify"), "unexpected phase");
        require(Bukkit.isPrimaryThread(), "fixture not on Paper main thread");
        require(Bukkit.getPluginManager().isPluginEnabled("Supreme"), "Supreme not enabled");
        require(SlimefunItem.getById(MACHINE) instanceof SafeTechGenerator, "actual safe generator absent");
        generator = (SafeTechGenerator) SlimefunItem.getById(MACHINE);
        require(Supreme.getSupremeOptions().getMaxAmountTechGenerator() == AMOUNT, "fixture amount not applied");
        require(generator.getTimeProcess() == 3, "fixture cycle duration not applied");
        location = new Location(Bukkit.getWorlds().getFirst(), 128, 100, 128);
        location.getChunk().load();
        var controller = Slimefun.getDatabaseManager().getBlockDataController();
        if (phase.equals("seed")) {
            location.getBlock().setType(generator.getItem().getType());
            var data = controller.createBlock(location, MACHINE);
            if (!data.isDataLoaded()) controller.loadBlockData(data);
            data.setData("supreme.native.fixture", "actual-generator");
        }
        new BukkitRunnable() {
            int attempts;
            @Override public void run() {
                try {
                    var data = controller.getBlockData(location);
                    if (data != null && data.getBlockMenu() != null) {
                        cancel();
                        require("actual-generator".equals(data.getData("supreme.native.fixture")), "saved machine marker absent");
                        if (phase.equals("seed")) seed(data.getBlockMenu());
                        else verify(data.getBlockMenu());
                        Files.writeString(receipt(phase + ".pass"), "PASS\n");
                        getLogger().info("SUPREME_NATIVE_TECH_" + phase.toUpperCase(java.util.Locale.ROOT) + "_PASS");
                    } else if (++attempts > 120) {
                        cancel(); fail(new AssertionError("native machine menu did not load"));
                    }
                } catch (Throwable error) { cancel(); fail(error); }
            }
        }.runTaskTimer(this, 1L, 5L);
    }

    private void seed(BlockMenu menu) throws Exception {
        int[] outputs = generator.getOutputSlots();
        int cardSlot = generator.getInputSlots()[0];
        require(outputs.length >= 2, "need independent output slots");
        require(Arrays.stream(outputs).noneMatch(i -> i == cardSlot), "overlapping card/output slots");
        var registered = SlimefunItem.getById(OUTPUT);
        var cardItem = SlimefunItem.getById(CARD);
        require(registered != null && cardItem != null, "actual registered card/output missing");
        var templateBefore = registered.getItem().serializeAsBytes();
        var recipeBefore = registered.getRecipeOutput().serializeAsBytes();
        var cardTemplateBefore = cardItem.getItem().serializeAsBytes();
        var cheat = registered.getItem().clone();
        cheat.setAmount(1);
        var recipe = registered.getRecipeOutput().clone();
        recipe.setAmount(1);
        require(cheat.isSimilar(recipe) && recipe.isSimilar(cheat), "registered give/recipe references differ");
        var card = cardItem.getItem().clone();
        card.setAmount(1);
        var cardBefore = card.serializeAsBytes();
        for (int i : generator.getInputSlots()) require(empty(menu.getItemInSlot(i)), "nonempty fresh input");
        for (int i : outputs) require(empty(menu.getItemInSlot(i)), "nonempty fresh output");
        menu.replaceExistingItem(cardSlot, card);
        // Negative control: full output may not consume energy or begin a cycle.
        for (int i : outputs) menu.replaceExistingItem(i, new ItemStack(Material.STONE, 64));
        generator.setCharge(location, generator.getCapacity());
        int fullCharge = generator.getCharge(location);
        generator.tick(location.getBlock());
        require(generator.getCharge(location) == fullCharge, "full output consumed energy");
        for (int i : outputs) {
            require(new ItemStack(Material.STONE, 64).equals(menu.getItemInSlot(i)), "full output overwritten");
            menu.replaceExistingItem(i, new ItemStack(Material.AIR));
        }
        // A deliberately different same-ID fixture is not authentic historical AlbionMC stock.
        var distinct = cheat.clone();
        var meta = distinct.getItemMeta();
        meta.displayName(Component.text("Historical fixture", NamedTextColor.GOLD)
            .hoverEvent(HoverEvent.showText(Component.text("do not merge"))));
        require(distinct.setItemMeta(meta), "distinct fixture metadata rejected");
        distinct.setAmount(3);
        require(!distinct.isSimilar(cheat), "same-ID negative control not distinct");
        int distinctSlot = outputs[0];
        menu.replaceExistingItem(distinctSlot, distinct);
        byte[] distinctBefore = menu.getItemInSlot(distinctSlot).serializeAsBytes();
        generator.setCharge(location, 0);
        generator.tick(location.getBlock()); // select actual registered card
        int initial = generator.getProgressTime(location.getBlock());
        generator.tick(location.getBlock()); // no-power control
        require(initial == 6 && generator.getProgressTime(location.getBlock()) == initial,
            "no-power control advanced the actual generator");
        require(freshCount(menu, outputs, distinctSlot, cheat) == 0, "output without charge");

        // Six paid ticks followed by exactly one delivery tick. Do not silently
        // start another cycle if the first delivery is routed into the wrong slot.
        Files.write(receipt("distinct-before.bin"), distinctBefore);
        Files.write(receipt("fresh-reference-before.bin"), cheat.serializeAsBytes());
        for (int step = 0; step < initial; step++) {
            generator.setCharge(location, generator.getCapacity());
            int before = generator.getCharge(location);
            int progress = generator.getProgressTime(location.getBlock());
            generator.tick(location.getBlock());
            require(generator.getProgressTime(location.getBlock()) == progress - 1,
                "unexpected paid progress at step " + step);
            require(generator.getCharge(location) < before, "progress without energy consumption");
            require(freshCount(menu, outputs, distinctSlot, cheat) == 0, "output before cycle completed");
            require(Arrays.equals(distinctBefore, menu.getItemInSlot(distinctSlot).serializeAsBytes()),
                "same-ID distinct output changed before delivery");
        }
        require(generator.getProgressTime(location.getBlock()) == 0, "cycle did not finish");
        generator.setCharge(location, 0);
        generator.tick(location.getBlock()); // completed cycle delivers without another paid step
        require(generator.getCharge(location) == 0, "delivery charged extra energy");
        // Retain actual native evidence even when the negative control fails.
        StringBuilder delivery = new StringBuilder();
        for (int i : outputs) {
            var stack = menu.getItemInSlot(i);
            if (!empty(stack)) {
                Files.write(receipt("delivery-slot-" + i + ".bin"), stack.serializeAsBytes());
                delivery.append("slot=").append(i).append(" amount=").append(stack.getAmount())
                    .append(" freshSimilar=").append(cheat.isSimilar(stack)).append('\n');
            }
        }
        Files.writeString(receipt("delivery-state.txt"), delivery.toString());
        getLogger().info("SUPREME_NATIVE_TECH_DELIVERY " + delivery.toString().replace('\n', ';'));
        require(Arrays.equals(distinctBefore, menu.getItemInSlot(distinctSlot).serializeAsBytes()),
            "same-ID distinct output changed on first delivery: " + delivery.toString().replace('\n', ';'));
        require(freshCount(menu, outputs, distinctSlot, cheat) == AMOUNT, "actual produced quantity differs");
        require(Arrays.equals(cardBefore, menu.getItemInSlot(cardSlot).serializeAsBytes()), "card mutated");
        require(Arrays.equals(templateBefore, registered.getItem().serializeAsBytes()), "registered template mutated");
        require(Arrays.equals(recipeBefore, registered.getRecipeOutput().serializeAsBytes()), "registered recipe mutated");
        require(Arrays.equals(cardTemplateBefore, cardItem.getItem().serializeAsBytes()), "registered card mutated");

        var merged = Bukkit.createInventory(null, 9);
        require(merged.addItem(cheat.clone()).isEmpty(), "reference insert failed");
        for (int i : outputs) {
            var stack = menu.getItemInSlot(i);
            if (!empty(stack)) {
                Files.write(receipt("slot-" + i + ".bin"), stack.serializeAsBytes());
                if (i != distinctSlot) {
                    require(merged.addItem(stack.clone()).isEmpty(), "actual output inventory insertion failed");
                    Files.write(receipt("actual-carbonado.bin"), stack.serializeAsBytes());
                }
            }
        }
        require(Arrays.stream(merged.getContents()).filter(s -> !empty(s)).count() == 1,
            "actual output did not merge with fresh cheat reference");
        require(merged.getItem(0).getAmount() == AMOUNT + 1, "inventory merge lost quantity");
        Files.write(receipt("cheat-reference.bin"), cheat.serializeAsBytes());
        // Stop further production without touching any output. This is only a disposable fixture.
        menu.replaceExistingItem(cardSlot, new ItemStack(Material.AIR));
        menu.markDirty();
    }

    private void verify(BlockMenu menu) throws Exception {
        int[] outputs = generator.getOutputSlots();
        int distinctSlot = outputs[0];
        var reference = ItemStack.deserializeBytes(Files.readAllBytes(receipt("cheat-reference.bin")));
        require(empty(menu.getItemInSlot(generator.getInputSlots()[0])), "fixture card reappeared");
        for (int i : outputs) {
            Path path = receipt("slot-" + i + ".bin");
            var actual = menu.getItemInSlot(i);
            if (!Files.exists(path)) {
                require(empty(actual), "unexpected output after restart");
            } else {
                var expected = ItemStack.deserializeBytes(Files.readAllBytes(path));
                require(!empty(actual) && expected.equals(actual) && expected.isSimilar(actual)
                    && actual.isSimilar(expected) && expected.getItemMeta().equals(actual.getItemMeta()),
                    "saved output metadata or amount changed in slot " + i);
                Files.write(receipt("restart-slot-" + i + ".bin"), actual.serializeAsBytes());
            }
        }
        require(freshCount(menu, outputs, distinctSlot, reference) == AMOUNT, "restart fresh quantity changed");
        require(menu.getItemInSlot(distinctSlot).getAmount() == 3
            && !menu.getItemInSlot(distinctSlot).isSimilar(reference), "restart negative control changed");
        require(reference.isSimilar(SlimefunItem.getById(OUTPUT).getItem()), "fresh reference changed on restart");
    }

    private static int freshCount(BlockMenu menu, int[] slots, int excluded, ItemStack reference) {
        int count = 0;
        for (int i : slots) {
            var stack = menu.getItemInSlot(i);
            if (i != excluded && !empty(stack)) {
                require(reference.isSimilar(stack) && stack.isSimilar(reference), "actual output identity mismatch");
                count += stack.getAmount();
            }
        }
        return count;
    }

    private static boolean empty(ItemStack stack) {
        return stack == null || stack.getType().isAir() || stack.getAmount() <= 0;
    }

    private Path receipt(String name) throws Exception {
        Files.createDirectories(getDataFolder().toPath());
        return getDataFolder().toPath().resolve(name);
    }

    private static void require(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
    }

    private void fail(Throwable error) {
        getLogger().log(java.util.logging.Level.SEVERE, "SUPREME_NATIVE_TECH_FAIL", error);
        try { Files.writeString(receipt(phase + ".fail"), error.toString()); }
        catch (Exception ignored) { getLogger().severe("Could not retain failure receipt"); }
    }
}
