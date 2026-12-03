package io.github.thebusybiscuit.slimefun4.implementation.items.magical.runes;

import io.github.thebusybiscuit.slimefun4.api.items.ItemGroup;
import io.github.thebusybiscuit.slimefun4.api.items.SlimefunItem;
import io.github.thebusybiscuit.slimefun4.api.items.SlimefunItemStack;
import io.github.thebusybiscuit.slimefun4.api.recipes.RecipeType;
import io.github.thebusybiscuit.slimefun4.core.attributes.Soulbound;
import io.github.thebusybiscuit.slimefun4.core.handlers.ItemDropHandler;
import io.github.thebusybiscuit.slimefun4.core.services.sounds.SoundEffect;
import io.github.thebusybiscuit.slimefun4.implementation.Slimefun;
import io.github.thebusybiscuit.slimefun4.implementation.items.SimpleSlimefunItem;
import io.github.thebusybiscuit.slimefun4.implementation.items.magical.SoulboundItem;
import io.github.thebusybiscuit.slimefun4.utils.SlimefunUtils;
import io.github.thebusybiscuit.slimefun4.utils.ThreadUtils;
import java.util.Collection;
import java.util.Optional;
import javax.annotation.Nonnull;
import javax.annotation.ParametersAreNonnullByDefault;
import org.bukkit.Location;
import org.bukkit.SoundCategory;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Item;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;

/**
 * This {@link SlimefunItem} allows you to convert any {@link ItemStack} into a
 * {@link SoulboundItem}. It is also one of the very few utilisations of {@link ItemDropHandler}.
 *
 * @author Linox
 * @author Walshy
 * @author TheBusyBiscuit
 *
 * @see ItemDropHandler
 * @see Soulbound
 *
 */
public class SoulboundRune extends SimpleSlimefunItem<ItemDropHandler> {

    private static final double RANGE = 1.5;

    @ParametersAreNonnullByDefault
    public SoulboundRune(ItemGroup itemGroup, SlimefunItemStack item, RecipeType type, ItemStack[] recipe) {
        super(itemGroup, item, type, recipe);
    }

    @Override
    public @Nonnull ItemDropHandler getItemHandler() {
        return (e, p, item) -> {
            if (isItem(item.getItemStack())) {

                if (!canUse(p, true)) {
                    return true;
                }

                Slimefun.runSyncFor(item, () -> activate(p, item), 20L);

                return true;
            }
            return false;
        };
    }

    private void activate(@Nonnull Player p, @Nonnull Item rune) {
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

            if (itemStack.getAmount() == 1) {
                // This lightning is just an effect, it deals no damage.
                l.getWorld().strikeLightningEffect(l);

                Slimefun.runSyncAt(l, () -> commitSoulbound(p, rune, item, l), 10L);
            } else {
                sendMessage(p, "messages.soulbound-rune.fail");
            }
        }
    }

    @ParametersAreNonnullByDefault
    private void commitSoulbound(Player p, Item rune, Item item, Location location) {
        // The delayed location callback owns the ritual site, but either item may have moved to another region.
        // Leave both entities untouched unless their current owners are this thread as well.
        if (!Slimefun.getSchedulerService().isOwnedByCurrentRegion(rune)
                || !Slimefun.getSchedulerService().isOwnedByCurrentRegion(item)) {
            return;
        }

        // Re-read the live target after the ritual delay. It may have merged or changed in the meantime.
        if (!rune.isValid() || !item.isValid()) {
            sendMessage(p, "messages.soulbound-rune.fail");
            return;
        }
        ItemStack expectedRune = rune.getItemStack().clone();
        if (!isItem(expectedRune)) {
            return;
        }

        ItemStack liveTarget = item.getItemStack().clone();
        if (liveTarget.getAmount() != 1 || SlimefunUtils.isSoulbound(liveTarget) || isItem(liveTarget)) {
            sendMessage(p, "messages.soulbound-rune.fail");
            return;
        }

        ItemStack expectedTarget = liveTarget.clone();
        ItemStack soulbound = expectedTarget.clone();
        try {
            SlimefunUtils.setSoulbound(soulbound, true);
        } catch (RuntimeException x) {
            error("An Exception occurred while committing a Soulbound Rune", x);
            sendMessage(p, "messages.soulbound-rune.fail");
            return;
        }

        try {
            location.getWorld().createExplosion(location, 0);
            SoundEffect.SOULBOUND_RUNE_RITUAL_SOUND.playAt(location, SoundCategory.PLAYERS);
        } catch (RuntimeException x) {
            error("An Exception occurred while playing a Soulbound Rune effect", x);
        }

        try {
            if (!RuneOutputTransaction.commit(rune, item, expectedRune, expectedTarget, soulbound, location)) {
                sendMessage(p, "messages.soulbound-rune.fail");
                return;
            }
        } catch (RuntimeException x) {
            error("An Exception occurred while committing a Soulbound Rune output", x);
            sendMessage(p, "messages.soulbound-rune.fail");
            return;
        }
        sendMessage(p, "messages.soulbound-rune.success");
    }

    private void sendMessage(@Nonnull Player player, @Nonnull String key) {
        // Resolving a player's language reads their persistent data, so follow the player's current region.
        ThreadUtils.getEntityThreadExecutor(player)
                .execute(() -> Slimefun.getLocalization().sendMessage(player, key, true));
    }

    /**
     * This method checks whether a given {@link Entity} is an {@link Item} which can
     * be bound to a soul. We exclude the {@link SoulboundRune} itself and any already
     * {@link Soulbound} {@link Item}.
     *
     * @param entity
     *            The {@link Entity} to check
     *
     * @return Whether this {@link Entity} is compatible
     */
    private boolean findCompatibleItem(@Nonnull Entity entity) {
        if (entity instanceof Item item && Slimefun.getSchedulerService().isOwnedByCurrentRegion(item)) {
            return item.getPickupDelay() <= 0
                    && !SlimefunUtils.isSoulbound(item.getItemStack())
                    && !isItem(item.getItemStack());
        }

        return false;
    }
}
