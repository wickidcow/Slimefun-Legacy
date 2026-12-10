package io.github.thebusybiscuit.slimefun4.core.services.stability;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import org.bukkit.inventory.ItemStack;

/**
 * A bounded batch for one ordinary physical container. Only the owner thread encodes items.
 * The worker forces immutable text to disk, then returns a single-use receipt to the owner.
 */
final class NumericPhysicalJournal {
    private final ResourcePackDoctorBackup backup;
    private final List<Entry> entries = new ArrayList<>(4);
    private int characters;
    private boolean sealed;

    NumericPhysicalJournal(ResourcePackDoctorBackup backup) {
        this.backup = backup;
    }

    boolean full() {
        // Yield early for large nested stacks without imposing a new per-item size limit.
        return entries.size() >= 4 || characters >= 256 * 1024;
    }

    void discard() {
        entries.clear();
        sealed = true;
    }

    boolean isEmpty() {
        return entries.isEmpty();
    }

    void stage(int slot, String identity, ItemStack original) throws IOException {
        if (sealed || full() || slot < 0 || (!entries.isEmpty() && slot <= entries.getLast().slot())) {
            throw new IOException("Invalid physical backup batch");
        }
        String line = ResourcePackDoctorBackup.itemLine(identity, original);
        entries.add(new Entry(slot, identity, line));
        characters += line.length();
    }

    Pending seal() {
        if (sealed || entries.isEmpty()) throw new IllegalStateException("No open physical backup batch");
        sealed = true;
        return new Pending(backup, List.copyOf(entries));
    }

    static final class Pending {
        private final ResourcePackDoctorBackup backup;
        private final List<Entry> entries;
        private final AtomicBoolean submitted = new AtomicBoolean();

        private Pending(ResourcePackDoctorBackup backup, List<Entry> entries) {
            this.backup = backup;
            this.entries = entries;
        }

        Receipt force() throws IOException {
            if (!submitted.compareAndSet(false, true)) throw new IOException("Physical backup already submitted");
            StringBuilder lines = new StringBuilder();
            for (Entry entry : entries) lines.append(entry.line());
            backup.appendPhysical(lines.toString());
            return new Receipt(entries);
        }
    }

    static final class Receipt {
        private final List<Entry> entries;
        private final AtomicBoolean claimed = new AtomicBoolean();

        private Receipt(List<Entry> entries) {
            this.entries = entries;
        }

        List<Entry> claim() {
            if (!claimed.compareAndSet(false, true)) throw new IllegalStateException("Physical backup already claimed");
            return entries;
        }
    }

    record Entry(int slot, String identity, String line) {
        void verify(String key, ItemStack original) throws IOException {
            if (!identity.equals(key) || !line.equals(ResourcePackDoctorBackup.itemLine(key, original))) {
                throw new IOException("Physical item changed after its before-image was prepared");
            }
        }
    }
}
