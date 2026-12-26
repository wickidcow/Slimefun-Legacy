package io.github.thebusybiscuit.slimefun4.api.registry;

import io.github.thebusybiscuit.slimefun4.api.annotations.SlimefunAPI;
import java.util.List;
import javax.annotation.Nonnull;

/** Read-only addon-facing view of Slimefun's registry health and ownership. */
@SlimefunAPI
public interface RegistryRuntimeService {

    @Nonnull
    RegistryRuntimeSnapshot getSnapshot();

    @Nonnull
    List<AddonRegistrySnapshot> getAddonSnapshots();

    /** Captures both views together. Older implementations can supply the two views separately. */
    default @Nonnull Report getReport() {
        return new Report(getSnapshot(), getAddonSnapshots());
    }

    /** Registry totals and their read-only addon breakdown. */
    record Report(
            @Nonnull RegistryRuntimeSnapshot summary,
            @Nonnull List<AddonRegistrySnapshot> addons) {
        public Report {
            addons = List.copyOf(addons);
        }
    }
}
