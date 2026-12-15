package io.github.thebusybiscuit.slimefun4.core.services.stability;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

class TestQuickShopStockAdmission {
    @Test
    void persistedMarkerDefersEvenWithoutRuntimeProvider() {
        AtomicInteger lookups = new AtomicInteger();
        assertEquals(
                QuickShopStockAdmission.Decision.MANAGED,
                QuickShopStockAdmission.decide(true, false, false, false, () -> lookups.incrementAndGet() != 0));
        assertEquals(0, lookups.get());
    }

    @Test
    void noProviderAllowsOrdinaryUnmarkedContainer() {
        assertEquals(
                QuickShopStockAdmission.Decision.DIRECT,
                QuickShopStockAdmission.decide(false, false, false, false, () -> {
                    throw new AssertionError("Absent plugin must not be queried");
                }));
    }

    @Test
    void noSharedOrUnqualifiedLookupAndNoFallbackAfterFailure() {
        AtomicInteger lookups = new AtomicInteger();
        assertEquals(
                QuickShopStockAdmission.Decision.UNRESOLVED,
                QuickShopStockAdmission.decide(false, false, true, false, () -> lookups.incrementAndGet() != 0));
        assertEquals(
                QuickShopStockAdmission.Decision.UNRESOLVED,
                QuickShopStockAdmission.decide(false, true, true, true, () -> lookups.incrementAndGet() != 0));
        assertEquals(
                QuickShopStockAdmission.Decision.UNRESOLVED,
                QuickShopStockAdmission.decide(false, true, false, false, () -> lookups.incrementAndGet() != 0));
        assertEquals(0, lookups.get());
        assertEquals(
                QuickShopStockAdmission.Decision.UNRESOLVED,
                QuickShopStockAdmission.decide(false, true, false, true, () -> {
                    throw new IllegalStateException("Unavailable owner registry");
                }));
    }

    @Test
    void reviewedDirectLookupProtectsShopButAllowsOrdinaryStock() {
        assertEquals(
                QuickShopStockAdmission.Decision.MANAGED,
                QuickShopStockAdmission.decide(false, true, false, true, () -> true));
        assertEquals(
                QuickShopStockAdmission.Decision.DIRECT,
                QuickShopStockAdmission.decide(false, true, false, true, () -> false));
        assertTrue(QuickShopStockAdmission.reviewedVersion("6.3.0.3"));
        assertTrue(QuickShopStockAdmission.reviewedVersion("6.3.0.4"));
        assertTrue(QuickShopStockAdmission.reviewedVersion("6.3.0.5"));
        assertFalse(QuickShopStockAdmission.reviewedVersion("6.3.0.5-SNAPSHOT"));
        assertFalse(QuickShopStockAdmission.reviewedVersion("6.3.0.6"));
        assertFalse(QuickShopStockAdmission.reviewedVersion(null));
    }

    @Test
    void reviewedHikariStillRequiresAnUnmarkedSingleContainerAndASuccessfulLookup() {
        boolean reviewed = QuickShopStockAdmission.reviewedVersion("6.3.0.5");
        AtomicInteger lookups = new AtomicInteger();
        assertEquals(
                QuickShopStockAdmission.Decision.MANAGED,
                QuickShopStockAdmission.decide(true, true, false, reviewed, () -> lookups.incrementAndGet() != 0));
        assertEquals(
                QuickShopStockAdmission.Decision.UNRESOLVED,
                QuickShopStockAdmission.decide(false, true, true, reviewed, () -> lookups.incrementAndGet() != 0));
        assertEquals(0, lookups.get());
        assertEquals(
                QuickShopStockAdmission.Decision.UNRESOLVED,
                QuickShopStockAdmission.decide(false, true, false, reviewed, () -> {
                    throw new LinkageError("Hikari API unavailable");
                }));
        assertEquals(
                QuickShopStockAdmission.Decision.MANAGED,
                QuickShopStockAdmission.decide(false, true, false, reviewed, () -> true));
        assertEquals(
                QuickShopStockAdmission.Decision.DIRECT,
                QuickShopStockAdmission.decide(false, true, false, reviewed, () -> false));
    }
}
