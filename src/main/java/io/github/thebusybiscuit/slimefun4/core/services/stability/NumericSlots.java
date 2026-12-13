package io.github.thebusybiscuit.slimefun4.core.services.stability;

import javax.annotation.Nullable;
import org.bukkit.entity.Player;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;

/** Owner-thread slot operations. Only serialized before-images may cross to the disk worker. */
sealed interface NumericSlots {
    int size();

    String identity(int slot);

    @Nullable ItemStack read(int slot);

    void write(int slot, ItemStack item);

    record Storage(Inventory inventory, String prefix) implements NumericSlots {
        @Override
        public int size() {
            return inventory.getSize();
        }

        @Override
        public String identity(int slot) {
            return prefix + slot;
        }

        @Override
        public ItemStack read(int slot) {
            return inventory.getItem(slot);
        }

        @Override
        public void write(int slot, ItemStack item) {
            inventory.setItem(slot, item);
        }
    }

    record Cursor(Player player, String key) implements NumericSlots {
        @Override
        public int size() {
            return 1;
        }

        @Override
        public String identity(int slot) {
            if (slot != 0) throw new IllegalArgumentException("Invalid cursor slot");
            return key;
        }

        @Override
        public ItemStack read(int slot) {
            return player.getItemOnCursor();
        }

        @Override
        public void write(int slot, ItemStack item) {
            player.setItemOnCursor(item);
        }
    }
}
