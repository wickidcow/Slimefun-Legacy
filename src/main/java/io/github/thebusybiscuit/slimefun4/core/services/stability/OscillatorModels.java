package io.github.thebusybiscuit.slimefun4.core.services.stability;

import io.github.thebusybiscuit.slimefun4.api.items.ItemState;
import io.github.thebusybiscuit.slimefun4.api.items.SlimefunItem;
import io.github.thebusybiscuit.slimefun4.api.recipes.RecipeType;
import io.github.thebusybiscuit.slimefun4.implementation.Slimefun;
import java.util.Set;
import javax.annotation.Nullable;
import org.bukkit.NamespacedKey;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataType;

/** IE2 crafts generic oscillators. Their target, carrier and registered variant must agree. */
@org.jetbrains.annotations.ApiStatus.Internal
public final class OscillatorModels {
    public static final String GENERIC = "IE_OSCILLATOR";
    static final NamespacedKey TARGET = new NamespacedKey("infinityexpansion2", "oscillator_target");
    private static final Set<String> TARGETS =
            Set.of("LAPIS_LAZULI", "DIAMOND", "REDSTONE", "QUARTZ", "EMERALD", "COAL", "GOLD_INGOT");

    private OscillatorModels() {}

    static @Nullable SlimefunItem resolve(ItemStack item) {
        var generic = SlimefunItem.getById(GENERIC);
        if (!enabled(generic, GENERIC)
                || !item.hasItemMeta()
                || item.getAmount() < 1
                || item.getAmount() > item.getMaxStackSize()) return null;
        String target = target(item.getItemMeta(), GENERIC);
        if (target == null
                || !TARGETS.contains(target)
                || !item.getType().name().equals(target)) return null;
        String id = GENERIC + "_" + target;
        var variant = SlimefunItem.getById(id);
        if (!enabled(variant, id)
                || variant.getAddon() != generic.getAddon()
                || variant.getRecipeType() != RecipeType.ENHANCED_CRAFTING_TABLE) return null;
        var template = variant.getItem();
        if (template.getType() != item.getType() || !target.equals(target(template.getItemMeta(), id))) return null;
        return variant;
    }

    private static boolean enabled(@Nullable SlimefunItem item, String id) {
        return item != null && item.getState() == ItemState.ENABLED && id.equals(item.getId());
    }

    private static @Nullable String target(ItemMeta meta, String expectedId) {
        var tags = meta.getPersistentDataContainer();
        var key = Slimefun.getItemDataService().getKey();
        if (meta.hasItemModel()
                || tags.has(ItemModelEnableExecutor.IE2_STORAGE_DISPLAY)
                || tags.has(ItemModelEnableExecutor.FLUFFY_STORAGE_DISPLAY)
                || !tags.has(key, PersistentDataType.STRING)
                || !expectedId.equals(tags.get(key, PersistentDataType.STRING))
                || !tags.has(TARGET, PersistentDataType.STRING)) return null;
        return tags.get(TARGET, PersistentDataType.STRING);
    }

    public static @Nullable ItemStack craftedReference(ItemStack held) {
        var variant = resolve(held);
        if (variant == null) return null;
        var output = variant.getRecipeOutput();
        return resolve(output) == variant ? output : null;
    }

    public static @Nullable ItemStack recipeOutput(SlimefunItem variant, ItemStack original) {
        if (resolve(original) != variant) return null;
        var textures = Slimefun.getItemTextureService();
        int model = textures.getModelData(variant.getId());
        if (model <= 0
                || (float) model != (double) model
                || !textures.hasNoModelOverride(GENERIC)
                || !textures.hasExactModelData(variant.getId(), model)) return null;
        var meta = original.getItemMeta();
        var before = meta.getCustomModelDataComponent().getFloats();
        var expected =
                variant.getItem().getItemMeta().getCustomModelDataComponent().getFloats();
        if ((!before.isEmpty() && before.getFirst() != 0F)
                || expected.isEmpty()
                || expected.getFirst() != (float) model) return null;
        // A SlimefunItemStack clone can reapply the generic registration. Detach only the result.
        textures.setTexture(meta, variant.getId());
        var result = new ItemStack(original.getType(), original.getAmount());
        return result.setItemMeta(meta) && result.getItemMeta().equals(meta) ? result : null;
    }
}
