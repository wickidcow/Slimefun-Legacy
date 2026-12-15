package local.refresh;

import static io.papermc.paper.datacomponent.DataComponentTypes.CUSTOM_MODEL_DATA;
import static io.papermc.paper.datacomponent.DataComponentTypes.CUSTOM_NAME;
import static io.papermc.paper.datacomponent.DataComponentTypes.DAMAGE;
import static io.papermc.paper.datacomponent.DataComponentTypes.LORE;

import io.github.thebusybiscuit.slimefun4.api.items.SlimefunItem;
import io.papermc.paper.datacomponent.item.CustomModelData;
import io.papermc.paper.datacomponent.item.ItemLore;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.inventory.ItemStack;
import org.bukkit.persistence.PersistentDataType;

/** Disposable Paper fixture. Call after registration on the main server thread. */
final class RefreshChecks {
    private static final NamespacedKey ID = new NamespacedKey("slimefun", "slimefun_item");

    static void run() {
        require(Bukkit.isPrimaryThread(), "test requires the server thread");
        for (String key : List.of("CARBONADO", "STEEL_INGOT")) {
            var registered = Objects.requireNonNull(SlimefunItem.getById(key)).getItem();
            var original = registered.serializeAsBytes();
            var current = ItemStack.deserializeBytes(original);
            unchanged("current", current);
            unchanged("different quantity", current.asQuantity(31));
            refresh(restyle(current).asQuantity(23), current.asQuantity(23), key);

            var renamed = current.clone();
            renamed.setData(CUSTOM_NAME, Component.text("Custom shop name"));
            unchanged("renamed", renamed);

            var lore = restyle(current);
            lore.setData(LORE, ItemLore.lore(List.of(Component.text("Private inscription"))));
            unchanged("custom lore", lore);

            var unknownModel = restyle(current);
            unknownModel.setData(
                    CUSTOM_MODEL_DATA, CustomModelData.customModelData().addFloat(16_000_111f));
            unchanged("unknown model", unknownModel);

            var extra = restyle(current);
            extra.editMeta(meta -> meta.getPersistentDataContainer()
                    .set(new NamespacedKey("fixture", "charge"), PersistentDataType.INTEGER, 7));
            unchanged("extra typed state", extra);

            var noId = restyle(current);
            noId.editMeta(meta -> meta.getPersistentDataContainer().remove(ID));
            unchanged("missing identifier", noId);

            var wrongType = restyle(current);
            wrongType.editMeta(meta -> meta.getPersistentDataContainer().set(ID, PersistentDataType.INTEGER, 1));
            unchanged("wrong identifier type", wrongType);
            require(Arrays.equals(registered.serializeAsBytes(), original), "registered template changed for " + key);
        }

        var damaged = restyle(grant("EXPLOSIVE_PICKAXE"));
        damaged.setData(DAMAGE, 7);
        require(Integer.valueOf(7).equals(damaged.getData(DAMAGE)), "damage fixture");
        unchanged("damaged item", damaged);
        unchanged("vanilla", new ItemStack(Material.IRON_INGOT, 32));

        if (SlimefunItem.getById("IE_MYTHRIL") != null) {
            var target = grant("IE_MYTHRIL").asQuantity(19);
            if (target.hasData(CUSTOM_MODEL_DATA)
                    && target.getData(CUSTOM_MODEL_DATA).floats().equals(List.of(2_302_144f))) {
                var missing = restyle(target);
                missing.resetData(CUSTOM_MODEL_DATA);
                refresh(missing, target, "IE_MYTHRIL");
                var historical = restyle(target);
                historical.setData(
                        CUSTOM_MODEL_DATA, CustomModelData.customModelData().addFloat(2_305_068f));
                refresh(historical, target, "IE_MYTHRIL");
                historical.setData(
                        CUSTOM_MODEL_DATA,
                        CustomModelData.customModelData().addFloat(2_305_068f).addString("private"));
                unchanged("alias with extra model channel", historical);
            }
        }
        Bukkit.getLogger().info("Listing policy native controls passed");
    }

    private static ItemStack grant(String id) {
        return ItemStack.deserializeBytes(
                SlimefunItem.getById(id).getItem().clone().serializeAsBytes());
    }

    private static ItemStack restyle(ItemStack source) {
        var copy = source.clone();
        var old = Objects.requireNonNull(source.getData(CUSTOM_NAME));
        copy.setData(CUSTOM_NAME, old.color(NamedTextColor.DARK_GRAY));
        require(!copy.isSimilar(source), "style control has no difference");
        return copy;
    }

    private static void unchanged(String reason, ItemStack input) {
        var original = input.serializeAsBytes();
        var result = ListingPolicy.inspect(input);
        require(result.replacement() == null, reason + " had a replacement");
        require(Arrays.equals(original, input.serializeAsBytes()), reason + " mutated in place");
    }

    private static void refresh(ItemStack input, ItemStack expected, String id) {
        var original = input.serializeAsBytes();
        var result = ListingPolicy.inspect(input);
        require(Arrays.equals(original, input.serializeAsBytes()), "preview changed source for " + id);
        require(id.equals(result.id()), "wrong candidate ID for " + id);
        var actual = result.replacement();
        require(actual != null, id + " rejected as " + result.status());
        require(actual.getAmount() == input.getAmount(), "quantity changed for " + id);
        require(actual.isSimilar(expected) && expected.isSimilar(actual), "replacement differs for " + id);
        unchanged("idempotent " + id, actual);
    }

    private static void require(boolean condition, String reason) {
        if (!condition) throw new AssertionError(reason);
    }
}
