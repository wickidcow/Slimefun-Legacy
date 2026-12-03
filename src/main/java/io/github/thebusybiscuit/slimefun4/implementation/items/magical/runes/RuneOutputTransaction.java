package io.github.thebusybiscuit.slimefun4.implementation.items.magical.runes;

import io.github.thebusybiscuit.slimefun4.core.services.scheduling.SlimefunScheduler;
import io.github.thebusybiscuit.slimefun4.implementation.Slimefun;
import io.github.thebusybiscuit.slimefun4.utils.ThreadUtils;
import java.util.concurrent.atomic.AtomicReference;
import java.util.logging.Level;
import javax.annotation.Nonnull;
import javax.annotation.Nullable;
import javax.annotation.ParametersAreNonnullByDefault;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.entity.Item;
import org.bukkit.inventory.ItemStack;

/** Keeps ritual inputs until their replacement has actually spawned and the input preimages still match. */
final class RuneOutputTransaction {

    private RuneOutputTransaction() {}

    @ParametersAreNonnullByDefault
    static boolean commit(
            Item rune,
            Item target,
            ItemStack expectedRune,
            ItemStack expectedTarget,
            ItemStack preparedOutput,
            Location location) {
        SlimefunScheduler scheduler = Slimefun.getSchedulerService();
        ItemStack runeBefore = expectedRune.clone();
        ItemStack targetBefore = expectedTarget.clone();
        ItemStack outputBefore = preparedOutput.clone();
        if (rune == target
                || runeBefore.getAmount() < 1
                || targetBefore.getAmount() != 1
                || outputBefore.getAmount() != 1
                || !matches(scheduler, rune, runeBefore)
                || !matches(scheduler, target, targetBefore)) {
            return false;
        }

        ItemStack remainingRunes = runeBefore.clone();
        remainingRunes.setAmount(runeBefore.getAmount() - 1);
        ItemStack emptyTarget = new ItemStack(Material.AIR, 0);
        AtomicReference<Item> staged = new AtomicReference<>();
        boolean committed = false;
        RuntimeException commitFailure = null;
        try {
            // Capture the entity before Bukkit calls ItemSpawnEvent, including when that call later throws.
            Item output = location.getWorld().dropItemNaturally(location, outputBefore.clone(), staged::set);
            if (output == null
                    || output != staged.get()
                    || output == rune
                    || output == target
                    || !matches(scheduler, output, outputBefore)
                    || !matches(scheduler, rune, runeBefore)
                    || !matches(scheduler, target, targetBefore)) {
                return false;
            }
            try {
                // Native Item#setItemStack does not fire removal events, even for an empty stack.
                // Consume both contents before retiring either entity: remove() can call other plugins.
                target.setItemStack(emptyTarget);
                rune.setItemStack(remainingRunes);
            } catch (RuntimeException failure) {
                restore(scheduler, target, emptyTarget, targetBefore, failure);
                restore(scheduler, rune, remainingRunes, runeBefore, failure);
                throw failure;
            }
            committed = true;
        } catch (RuntimeException failure) {
            commitFailure = failure;
            throw failure;
        } finally {
            if (!committed) {
                try {
                    discard(staged.get(), rune, target);
                } catch (RuntimeException cleanupFailure) {
                    if (commitFailure == null) {
                        throw cleanupFailure;
                    }
                    if (cleanupFailure != commitFailure) {
                        commitFailure.addSuppressed(cleanupFailure);
                    }
                }
            }
        }

        // The exchange is committed. A removal listener may now change, refill or move the other input.
        // Never write an old snapshot again, and never retire a listener's replacement contents.
        retireEmpty(scheduler, target);
        retireEmpty(scheduler, rune);
        return true;
    }

    private static boolean matches(
            @Nonnull SlimefunScheduler scheduler, @Nonnull Item entity, @Nonnull ItemStack expected) {
        if (!scheduler.isOwnedByCurrentRegion(entity) || !entity.isValid()) {
            return false;
        }
        ItemStack actual = entity.getItemStack();
        return expected.isEmpty() ? actual.isEmpty() : expected.equals(actual);
    }

    private static void restore(
            @Nonnull SlimefunScheduler scheduler,
            @Nonnull Item entity,
            @Nonnull ItemStack written,
            @Nonnull ItemStack original,
            @Nonnull RuntimeException failure) {
        try {
            // A setter can throw before or after writing. Restore only our exact still-owned value.
            if (matches(scheduler, entity, written)) {
                entity.setItemStack(original.clone());
            }
        } catch (RuntimeException recoveryFailure) {
            if (recoveryFailure != failure) {
                failure.addSuppressed(recoveryFailure);
            }
        }
    }

    private static void retireEmpty(@Nonnull SlimefunScheduler scheduler, @Nonnull Item entity) {
        try {
            if (scheduler.isOwnedByCurrentRegion(entity)
                    && entity.isValid()
                    && entity.getItemStack().isEmpty()) {
                entity.remove();
            }
        } catch (RuntimeException failure) {
            // Contents are already consumed. Native item ticking can retire any remaining empty entity.
            Slimefun.logger().log(Level.WARNING, "Could not retire an empty rune ritual input", failure);
        }
    }

    private static void discard(@Nullable Item output, @Nonnull Item rune, @Nonnull Item target) {
        if (output != null && output != rune && output != target) {
            // A spawn listener may have moved the uncommitted output to another region.
            ThreadUtils.getEntityThreadExecutor(output).execute(() -> {
                SlimefunScheduler scheduler = Slimefun.getSchedulerService();
                if (!scheduler.isOwnedByCurrentRegion(output) || !output.isValid()) {
                    return;
                }
                RuntimeException failure = null;
                try {
                    // Failed retirement must not leave a usable duplicate beside the preserved inputs.
                    output.setItemStack(new ItemStack(Material.AIR, 0));
                } catch (RuntimeException clearFailure) {
                    failure = clearFailure;
                }
                try {
                    // A failing setter can still have changed the entity; follow its current state.
                    if (scheduler.isOwnedByCurrentRegion(output) && output.isValid()) {
                        output.remove();
                    }
                } catch (RuntimeException removalFailure) {
                    if (failure == null) {
                        failure = removalFailure;
                    } else if (removalFailure != failure) {
                        failure.addSuppressed(removalFailure);
                    }
                }
                if (failure != null) {
                    throw failure;
                }
            });
        }
    }
}
