package io.github.thebusybiscuit.slimefun4.core.services.stability;

import io.github.thebusybiscuit.slimefun4.core.services.scheduling.TaskHandle;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Function;
import javax.annotation.Nullable;
import org.bukkit.inventory.ItemStack;

/**
 * A bounded batch for one physical inventory or player slot group. Only the owner thread encodes items.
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

    boolean intact() {
        return !backup.itemJournalFailed();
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
        stage(slot, identity, original, false);
    }

    void stage(int slot, String identity, ItemStack original, boolean portable) throws IOException {
        stage(slot, identity, original, portable, null);
    }

    void stagePlaced(int slot, String identity, ItemStack original, byte[] expectedImage) throws IOException {
        stage(slot, identity, original, false, expectedImage);
    }

    private void stage(int slot, String identity, ItemStack original, boolean portable, @Nullable byte[] expectedImage)
            throws IOException {
        if (sealed
                || full()
                || slot < 0
                || (!entries.isEmpty() && slot <= entries.getLast().slot())) {
            throw new IOException("Invalid physical backup batch");
        }
        String line = ResourcePackDoctorBackup.itemLine(identity, original, expectedImage);
        entries.add(new Entry(slot, identity, line, portable));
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

        // A different batch, even one with equal contents, cannot authorize this owner.
        void claim(Receipt receipt) {
            if (receipt.entries != entries) throw new IllegalStateException("Mismatched physical backup receipt");
            if (receipt.claim(backup) == null)
                throw new IllegalStateException("Item backup interrupted. Preserve the journal for review.");
        }

        Receipt force() throws IOException {
            if (!submitted.compareAndSet(false, true)) throw new IOException("Physical backup already submitted");
            StringBuilder lines = new StringBuilder();
            for (Entry entry : entries) lines.append(entry.line());
            backup.appendPhysical(lines.toString());
            return new Receipt(backup, entries);
        }
    }

    static final class Receipt {
        private final List<Entry> entries;
        private final ResourcePackDoctorBackup backup;
        private final AtomicBoolean claimed = new AtomicBoolean();

        private Receipt(ResourcePackDoctorBackup backup, List<Entry> entries) {
            this.backup = backup;
            this.entries = entries;
        }

        // Consume even on failure. A damaged journal cannot be retried by an already queued callback.
        @Nullable List<Entry> claim(@Nullable ResourcePackDoctorBackup expected) {
            if (!claimed.compareAndSet(false, true)) throw new IllegalStateException("Physical backup already claimed");
            return backup == expected && !backup.itemJournalFailed() ? entries : null;
        }
    }

    /**
     * Transfer a pending reservation before returning to the previous owner. Canceled, rejected
     * and duplicate delivery paths must neither strand the pass nor publish twice.
     */
    static void dispatch(
            AtomicInteger pending,
            BooleanSupplier active,
            Function<Runnable, TaskHandle> submit,
            Runnable work,
            Consumer<Throwable> failed) {
        if (!active.getAsBoolean()) return;
        pending.incrementAndGet();
        AtomicBoolean claimed = new AtomicBoolean();
        Runnable tracked = () -> {
            if (!claimed.compareAndSet(false, true)) return;
            try {
                if (active.getAsBoolean()) work.run();
            } catch (RuntimeException | LinkageError failure) {
                failed.accept(failure);
            } finally {
                pending.decrementAndGet();
            }
        };
        try {
            if (submit.apply(tracked).isCancelled()) {
                throw new java.util.concurrent.CancellationException("Physical upgrade dispatch cancelled");
            }
        } catch (RuntimeException | LinkageError failure) {
            if (claimed.compareAndSet(false, true)) {
                try {
                    failed.accept(failure);
                } finally {
                    pending.decrementAndGet();
                }
            }
        }
    }

    /** A normal hopper or player edit invalidated a previously staged slot. */
    static final class SlotChanged extends IOException {
        private static final long serialVersionUID = 1L;
    }

    record Entry(int slot, String identity, String line, boolean portable) {
        void verify(String key, ItemStack original) throws IOException {
            if (!identity.equals(key)) throw new IOException("Physical backup identity mismatch");
            if (!line.equals(ResourcePackDoctorBackup.itemLine(key, original))) throw new SlotChanged();
        }
    }
}
