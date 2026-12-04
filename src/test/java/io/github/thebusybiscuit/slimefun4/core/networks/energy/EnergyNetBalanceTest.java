package io.github.thebusybiscuit.slimefun4.core.networks.energy;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.math.BigInteger;
import java.util.Random;
import org.junit.jupiter.api.Test;

class EnergyNetBalanceTest {
    private static final BigInteger MAX = BigInteger.valueOf(Long.MAX_VALUE);

    @Test
    void ordinaryTransfersRemainBoundedByTheAvailableBalance() {
        EnergyNetBalance balance = new EnergyNetBalance();
        assertEquals(0L, balance.take(128L));
        balance.add(41L);
        balance.add(1L);
        assertEquals(42L, balance.saturatedValue());
        assertEquals(10L, balance.take(10L));
        assertEquals(32L, balance.take(128L));
        assertEquals(0L, balance.saturatedValue());
    }

    @Test
    void theFirstJouleBeyondLongMaximumIsNotLost() {
        EnergyNetBalance balance = new EnergyNetBalance();
        balance.add(Long.MAX_VALUE);
        balance.add(1L);

        assertEquals(Long.MAX_VALUE, balance.saturatedValue(), "presentation may saturate, transfer must not");
        assertEquals(1L, balance.take(1L));
        assertEquals(Long.MAX_VALUE, balance.take(Long.MAX_VALUE));
        assertEquals(0L, balance.take(1L));
    }

    @Test
    void repeatedBoundaryCrossingsRetainTheExactRemainder() {
        EnergyNetBalance balance = new EnergyNetBalance();
        balance.add(Long.MAX_VALUE);
        balance.add(9L);
        assertEquals(10L, balance.take(10L));
        assertEquals(Long.MAX_VALUE - 1L, balance.saturatedValue());

        balance.add(3L);
        assertEquals(Long.MAX_VALUE, balance.take(Long.MAX_VALUE));
        assertEquals(2L, balance.take(128L));
        assertEquals(0L, balance.saturatedValue());
    }

    @Test
    void multipleFullLongBalancesCanBeDrainedSeparately() {
        EnergyNetBalance balance = new EnergyNetBalance();
        balance.add(Long.MAX_VALUE);
        balance.add(Long.MAX_VALUE);
        balance.add(Long.MAX_VALUE);
        balance.add(17L);

        assertEquals(Long.MAX_VALUE, balance.take(Long.MAX_VALUE));
        assertEquals(Long.MAX_VALUE, balance.take(Long.MAX_VALUE));
        assertEquals(Long.MAX_VALUE, balance.take(Long.MAX_VALUE));
        assertEquals(17L, balance.take(Long.MAX_VALUE));
        assertEquals(0L, balance.take(Long.MAX_VALUE));
    }

    @Test
    void clearingAnOverflowedTickDoesNotLeakIntoTheNextTransaction() {
        EnergyNetBalance balance = new EnergyNetBalance();
        balance.add(Long.MAX_VALUE);
        balance.add(1L);
        balance.clear();
        assertEquals(0L, balance.saturatedValue());
        balance.add(7L);
        assertEquals(7L, balance.take(Long.MAX_VALUE));

        balance.add(Long.MAX_VALUE);
        balance.clear();
        balance.add(5L);
        assertEquals(5L, balance.take(Long.MAX_VALUE));
    }

    @Test
    void invalidAmountsAreRejectedBeforeChangingAnOverflowedBalance() {
        EnergyNetBalance balance = new EnergyNetBalance();
        balance.add(Long.MAX_VALUE);
        balance.add(1L);

        assertThrows(IllegalArgumentException.class, () -> balance.add(-1L));
        assertThrows(IllegalArgumentException.class, () -> balance.take(Long.MIN_VALUE));
        assertEquals(Long.MAX_VALUE, balance.take(Long.MAX_VALUE));
        assertEquals(1L, balance.take(1L));
    }

    @Test
    void zeroOperationsDoNotChangeAnOverflowedBalance() {
        EnergyNetBalance balance = new EnergyNetBalance();
        balance.add(Long.MAX_VALUE);
        balance.add(1L);
        balance.add(0L);
        assertEquals(0L, balance.take(0L));
        assertEquals(Long.MAX_VALUE, balance.take(Long.MAX_VALUE));
        assertEquals(1L, balance.take(1L));
    }

    @Test
    void mixedTransactionsAgreeWithIndependentArbitraryPrecisionAccounting() {
        EnergyNetBalance balance = new EnergyNetBalance();
        BigInteger expected = BigInteger.ZERO;
        Random random = new Random(693L);

        for (int i = 0; i < 512; i++) {
            long amount =
                    switch (i % 4) {
                        case 0 -> Long.MAX_VALUE;
                        case 1 -> Long.MAX_VALUE / 2L;
                        case 2 -> random.nextInt(1024);
                        default -> random.nextLong() & Long.MAX_VALUE;
                    };
            if (random.nextBoolean()) {
                balance.add(amount);
                expected = expected.add(BigInteger.valueOf(amount));
            } else {
                BigInteger transferred = expected.min(BigInteger.valueOf(amount));
                assertEquals(transferred.longValueExact(), balance.take(amount), "allocation " + i);
                expected = expected.subtract(transferred);
            }
            assertEquals(expected.min(MAX).longValueExact(), balance.saturatedValue(), "presentation " + i);
        }

        BigInteger drained = BigInteger.ZERO;
        long amount;
        while ((amount = balance.take(Long.MAX_VALUE)) != 0L) {
            drained = drained.add(BigInteger.valueOf(amount));
        }
        assertEquals(expected, drained);
    }
}
