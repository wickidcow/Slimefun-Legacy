package io.github.thebusybiscuit.slimefun4.core.networks.energy;

import java.math.BigInteger;

/**
 * Exact nonnegative energy pooled during one network transaction. Ordinary networks use only primitive arithmetic;
 * an aggregate beyond the signed-long range uses BigInteger until enough energy has been withdrawn.
 */
final class EnergyNetBalance {
    private long balance;
    private BigInteger overflow;

    void clear() {
        balance = 0L;
        overflow = null;
    }

    void add(long energy) {
        if (energy < 0L) {
            throw new IllegalArgumentException("Pooled energy cannot be negative");
        }
        if (energy == 0L) {
            return;
        }

        if (overflow != null) {
            overflow = overflow.add(BigInteger.valueOf(energy));
        } else if (energy > Long.MAX_VALUE - balance) {
            overflow = BigInteger.valueOf(balance).add(BigInteger.valueOf(energy));
        } else {
            balance += energy;
        }
    }

    /** Removes at most one component's legal long-sized allocation without saturating the remaining total. */
    long take(long maximum) {
        if (maximum < 0L) {
            throw new IllegalArgumentException("An energy allocation cannot be negative");
        }
        if (maximum == 0L) {
            return 0L;
        }

        if (overflow != null) {
            // The exact balance exceeds Long.MAX_VALUE, so every nonnegative long request fits.
            overflow = overflow.subtract(BigInteger.valueOf(maximum));
            if (overflow.bitLength() <= 63) {
                balance = overflow.longValueExact();
                overflow = null;
            }
            return maximum;
        }

        long transferred = Math.min(balance, maximum);
        balance -= transferred;
        return transferred;
    }

    /** The existing hologram uses a long-sized presentation value, never the transfer balance. */
    long saturatedValue() {
        return overflow == null ? balance : Long.MAX_VALUE;
    }
}
