package io.github.thebusybiscuit.slimefun4.core.services.stability;

import java.util.function.BooleanSupplier;

/** Conservative admission only; a deferred shop still requires its owner's migration adapter. */
final class QuickShopStockAdmission {
    enum Decision {
        DIRECT,
        MANAGED,
        UNRESOLVED
    }

    private QuickShopStockAdmission() {}

    static Decision decide(
            boolean marked,
            boolean pluginPresent,
            boolean sharedContainer,
            boolean qualifiedLookup,
            BooleanSupplier shopExists) {
        if (marked) {
            return Decision.MANAGED;
        }
        if (sharedContainer) {
            return Decision.UNRESOLVED;
        }
        if (!pluginPresent) {
            return Decision.DIRECT;
        }
        if (!qualifiedLookup) {
            return Decision.UNRESOLVED;
        }
        try {
            return shopExists.getAsBoolean() ? Decision.MANAGED : Decision.DIRECT;
        } catch (RuntimeException | LinkageError failure) {
            return Decision.UNRESOLVED;
        }
    }

    static boolean reviewedVersion(String version) {
        // Only the direct getShop(location, true) lookup was reviewed. See docs/quickshop-direct-lookup.md.
        return "6.3.0.3".equals(version) || "6.3.0.4".equals(version) || "6.3.0.5".equals(version);
    }
}
