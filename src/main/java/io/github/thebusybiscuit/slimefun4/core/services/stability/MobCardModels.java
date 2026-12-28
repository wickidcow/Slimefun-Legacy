package io.github.thebusybiscuit.slimefun4.core.services.stability;

import io.github.thebusybiscuit.slimefun4.api.items.ItemState;
import io.github.thebusybiscuit.slimefun4.api.items.SlimefunItem;
import io.github.thebusybiscuit.slimefun4.implementation.Slimefun;
import java.util.Locale;
import javax.annotation.Nullable;
import org.bukkit.inventory.ItemStack;
import org.bukkit.persistence.PersistentDataType;

/** Resolve a stored IE2 card's visual variant without changing its persistent identity. */
@org.jetbrains.annotations.ApiStatus.Internal
public final class MobCardModels {
    /** Read-only identity comparison. An infuser or SmartSpawner output carries the generic ID.
     * Never treat the generic registration, a guide card or the player's other hand as its recipe.
     */
    public static @Nullable ItemStack craftedReference(ItemStack item, String storedId) {
        if (!GENERIC.equals(storedId)) return null;
        var variant = resolve(item, storedId);
        if (variant == null) return null;
        var output = variant.getRecipeOutput();
        return output != null && resolve(output, GENERIC) == variant ? output : null;
    }

    static final String GENERIC = "IE_MOB_DATA_CARD";

    private MobCardModels() {}

    static boolean isCard(String id) {
        return GENERIC.equals(id) || (id.startsWith(GENERIC + "_") && !id.equals(GENERIC + "_EMPTY"));
    }

    // The generic registration may be an AIR placeholder. The enabled variant owns the material.
    static @Nullable SlimefunItem resolve(ItemStack item, String storedId) {
        var stored = SlimefunItem.getById(storedId);
        var meta = item.getItemMeta();
        if (stored == null
                || stored.getState() != ItemState.ENABLED
                || !storedId.equals(stored.getId())
                || meta == null
                || meta.hasItemModel()) {
            return null;
        }
        var data = meta.getPersistentDataContainer();
        var mobKey = ItemModelEnableExecutor.IE2_MOB_ID;
        var idKey = Slimefun.getItemDataService().getKey();
        if (data.has(ItemModelEnableExecutor.IE2_STORAGE_DISPLAY)
                || data.has(ItemModelEnableExecutor.FLUFFY_STORAGE_DISPLAY)
                || !data.has(idKey, PersistentDataType.STRING)
                || !storedId.equals(data.get(idKey, PersistentDataType.STRING))
                || !data.has(mobKey, PersistentDataType.STRING)) {
            return null;
        }
        String mob = data.get(mobKey, PersistentDataType.STRING);
        if (mob == null || !mob.matches("[a-z0-9_]+") || mob.equals("empty")) {
            return null;
        }
        String variantId = GENERIC + "_" + mob.toUpperCase(Locale.ROOT);
        if (!GENERIC.equals(storedId) && !variantId.equals(storedId)) {
            return null;
        }
        var variant = SlimefunItem.getById(variantId);
        if (variant == null || variant.getState() != ItemState.ENABLED || !variantId.equals(variant.getId())) {
            return null;
        }
        var template = variant.getItem();
        if (template.getType().isAir() || template.getType() != item.getType() || !template.hasItemMeta()) {
            return null;
        }
        var expected = template.getItemMeta();
        var tags = expected.getPersistentDataContainer();
        if (expected.hasItemModel()
                || !tags.has(idKey, PersistentDataType.STRING)
                || !variantId.equals(tags.get(idKey, PersistentDataType.STRING))
                || !tags.has(mobKey, PersistentDataType.STRING)
                || !mob.equals(tags.get(mobKey, PersistentDataType.STRING))) {
            return null;
        }
        return variant;
    }
}
