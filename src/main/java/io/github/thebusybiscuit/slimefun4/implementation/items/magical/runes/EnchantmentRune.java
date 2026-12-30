package io.github.thebusybiscuit.slimefun4.implementation.items.magical.runes;

import io.github.thebusybiscuit.slimefun4.api.items.ItemGroup;
import io.github.thebusybiscuit.slimefun4.api.items.SlimefunItem;
import io.github.thebusybiscuit.slimefun4.api.items.SlimefunItemStack;
import io.github.thebusybiscuit.slimefun4.api.recipes.RecipeType;
import io.github.thebusybiscuit.slimefun4.core.handlers.ItemDropHandler;
import io.github.thebusybiscuit.slimefun4.core.services.sounds.SoundEffect;
import io.github.thebusybiscuit.slimefun4.implementation.Slimefun;
import io.github.thebusybiscuit.slimefun4.implementation.items.SimpleSlimefunItem;
import io.github.thebusybiscuit.slimefun4.utils.ThreadUtils;
import io.papermc.paper.registry.RegistryAccess;
import io.papermc.paper.registry.RegistryKey;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ThreadLocalRandom;
import javax.annotation.Nonnull;
import javax.annotation.Nullable;
import javax.annotation.ParametersAreNonnullByDefault;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.Particle;
import org.bukkit.SoundCategory;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Item;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;

/**
 * This {@link SlimefunItem} allows you to enchant any enchantable {@link ItemStack} with a random
 * {@link Enchantment}. It is also one of the very few utilisations of {@link ItemDropHandler}.
 *
 * @author Linox
 *
 * @see ItemDropHandler
 *
 */
public class EnchantmentRune extends SimpleSlimefunItem<ItemDropHandler> {

    private static final double RANGE = 1.5;

    @Nullable private volatile EnchantmentChoices applicableEnchantments;

    @ParametersAreNonnullByDefault
    public EnchantmentRune(ItemGroup itemGroup, SlimefunItemStack item, RecipeType recipeType, ItemStack[] recipe) {
        super(itemGroup, item, recipeType, recipe);

        // Keep the delayed registry snapshot so enchantments added during plugin startup participate.
        // Publish a complete snapshot before any region can start selecting enchantments.
        Slimefun.runSync(() -> applicableEnchantments =
                new EnchantmentChoices(RegistryAccess.registryAccess().getRegistry(RegistryKey.ENCHANTMENT)));
    }

    static final class EnchantmentChoices {
        private final List<Enchantment> registered;
        private final Map<Material, List<Enchantment>> byMaterial = new ConcurrentHashMap<>();

        EnchantmentChoices(Iterable<Enchantment> registry) {
            var choices = new ArrayList<Enchantment>();
            for (Enchantment enchantment : registry) {
                if (!enchantment.equals(Enchantment.BINDING_CURSE)
                        && !enchantment.equals(Enchantment.VANISHING_CURSE)) {
                    choices.add(enchantment);
                }
            }
            registered = List.copyOf(choices);
        }

        List<Enchantment> candidates(Material material) {
            // Conflict filtering is specific to the live target. Never remove entries from the shared list.
            return new ArrayList<>(byMaterial.computeIfAbsent(material, this::findApplicable));
        }

        private List<Enchantment> findApplicable(Material material) {
            var choices = new ArrayList<Enchantment>();
            for (Enchantment enchantment : registered) {
                // Even a custom predicate that edits its argument only sees its own plain probe.
                if (enchantment.canEnchantItem(new ItemStack(material))) {
                    choices.add(enchantment);
                }
            }
            return List.copyOf(choices);
        }
    }

    @Override
    public ItemDropHandler getItemHandler() {
        return (e, p, item) -> {
            if (isItem(item.getItemStack())) {
                if (canUse(p, true)) {
                    Slimefun.runSyncFor(
                            item,
                            () -> {
                                try {
                                    addRandomEnchantment(p, item);
                                } catch (Exception x) {
                                    error("An Exception occurred while trying to apply an Enchantment Rune", x);
                                }
                            },
                            20L);
                }

                return true;
            }

            return false;
        };
    }

    private void addRandomEnchantment(@Nonnull Player p, @Nonnull Item rune) {
        // Being sure the entity is still valid and not picked up or whatsoever.
        if (!rune.isValid()) {
            return;
        }

        Location l = rune.getLocation();
        Collection<Entity> entites = l.getWorld().getNearbyEntities(l, RANGE, RANGE, RANGE, this::findCompatibleItem);
        Optional<Entity> optional = entites.stream().findFirst();

        if (optional.isPresent()) {
            Item item = (Item) optional.get();
            ItemStack itemStack = item.getItemStack();

            EnchantmentChoices choices = applicableEnchantments;
            Material material = itemStack.getType();
            if (choices == null || !material.isItem()) {
                sendMessage(p, "messages.enchantment-rune.fail");
                return;
            }

            SlimefunItem slimefunItem = SlimefunItem.getByItem(itemStack);

            // Fixes #2878 - Respect enchantability config setting.
            if (slimefunItem != null && !slimefunItem.isEnchantable()) {
                sendMessage(p, "messages.enchantment-rune.fail");
                return;
            }

            /*
             * Removing the enchantments that the item already has from enchantmentSet.
             * This also removes any conflicting enchantments
             */
            List<Enchantment> potentialEnchantments = choices.candidates(material);
            removeIllegalEnchantments(itemStack, potentialEnchantments);

            if (potentialEnchantments.isEmpty()) {
                sendMessage(p, "messages.enchantment-rune.no-enchantment");
                return;
            }

            Enchantment enchantment =
                    potentialEnchantments.get(ThreadLocalRandom.current().nextInt(potentialEnchantments.size()));
            int level = getRandomlevel(enchantment);

            if (itemStack.getAmount() == 1) {
                // This lightning is just an effect, it deals no damage.
                l.getWorld().strikeLightningEffect(l);

                Slimefun.runSyncAt(l, () -> commitEnchantment(p, rune, item, enchantment, level, l), 10L);
            } else {
                sendMessage(p, "messages.enchantment-rune.fail");
            }
        }
    }

    @ParametersAreNonnullByDefault
    private void commitEnchantment(
            Player p, Item rune, Item item, Enchantment enchantment, int level, Location location) {
        // The delayed location callback owns the ritual site, but either item may have moved to another region.
        // Leave both entities untouched unless their current owners are this thread as well.
        if (!Slimefun.getSchedulerService().isOwnedByCurrentRegion(rune)
                || !Slimefun.getSchedulerService().isOwnedByCurrentRegion(item)) {
            return;
        }

        // Re-read both entities at commit time. They may have merged, been modified or been picked up during the delay.
        if (!rune.isValid() || !item.isValid()) {
            return;
        }
        ItemStack expectedRune = rune.getItemStack().clone();
        if (!isItem(expectedRune)) {
            return;
        }

        ItemStack liveTarget = item.getItemStack().clone();
        if (liveTarget.getAmount() != 1 || !canApplyEnchantment(liveTarget, enchantment)) {
            sendMessage(p, "messages.enchantment-rune.fail");
            return;
        }

        SlimefunItem liveSlimefunItem = SlimefunItem.getByItem(liveTarget);
        if (liveSlimefunItem != null && !liveSlimefunItem.isEnchantable()) {
            sendMessage(p, "messages.enchantment-rune.fail");
            return;
        }

        ItemStack expectedTarget = liveTarget.clone();
        ItemStack enchanted = expectedTarget.clone();
        try {
            enchanted.addEnchantment(enchantment, level);
        } catch (RuntimeException x) {
            error("An Exception occurred while committing an Enchantment Rune", x);
            sendMessage(p, "messages.enchantment-rune.fail");
            return;
        }

        try {
            location.getWorld().spawnParticle(Particle.ENCHANTED_HIT, location, 1);
            SoundEffect.ENCHANTMENT_RUNE_ADD_ENCHANT_SOUND.playAt(location, SoundCategory.PLAYERS);
        } catch (RuntimeException x) {
            error("An Exception occurred while playing an Enchantment Rune effect", x);
        }

        try {
            if (!RuneOutputTransaction.commit(rune, item, expectedRune, expectedTarget, enchanted, location)) {
                sendMessage(p, "messages.enchantment-rune.fail");
                return;
            }
        } catch (RuntimeException x) {
            error("An Exception occurred while committing an Enchantment Rune output", x);
            sendMessage(p, "messages.enchantment-rune.fail");
            return;
        }
        sendMessage(p, "messages.enchantment-rune.success");
    }

    private void sendMessage(@Nonnull Player player, @Nonnull String key) {
        // Resolving a player's language reads their persistent data, so follow the player's current region.
        ThreadUtils.getEntityThreadExecutor(player)
                .execute(() -> Slimefun.getLocalization().sendMessage(player, key, true));
    }

    private boolean canApplyEnchantment(@Nonnull ItemStack target, @Nonnull Enchantment enchantment) {
        if (!enchantment.canEnchantItem(target)) {
            return false;
        }

        for (Enchantment existing : target.getEnchantments().keySet()) {
            if (existing.equals(enchantment)
                    || existing.conflictsWith(enchantment)
                    || enchantment.conflictsWith(existing)) {
                return false;
            }
        }

        return true;
    }

    private int getRandomlevel(@Nonnull Enchantment enchantment) {
        int level = 1;

        if (enchantment.getMaxLevel() != 1) {
            level = ThreadLocalRandom.current().nextInt(enchantment.getMaxLevel()) + 1;
        }

        return level;
    }

    private void removeIllegalEnchantments(
            @Nonnull ItemStack target, @Nonnull List<Enchantment> potentialEnchantments) {
        for (Enchantment enchantment : target.getEnchantments().keySet()) {
            Iterator<Enchantment> iterator = potentialEnchantments.iterator();

            while (iterator.hasNext()) {
                Enchantment possibleEnchantment = iterator.next();

                // Duplicate or conflict
                if (possibleEnchantment.equals(enchantment) || possibleEnchantment.conflictsWith(enchantment)) {
                    iterator.remove();
                }
            }
        }
    }

    private boolean findCompatibleItem(@Nonnull Entity n) {
        if (n instanceof Item item && Slimefun.getSchedulerService().isOwnedByCurrentRegion(item)) {
            return !isItem(item.getItemStack());
        }

        return false;
    }
}
