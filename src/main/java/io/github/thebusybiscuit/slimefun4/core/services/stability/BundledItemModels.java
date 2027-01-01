package io.github.thebusybiscuit.slimefun4.core.services.stability;

import io.github.thebusybiscuit.slimefun4.api.annotations.SlimefunInternal;
import io.github.thebusybiscuit.slimefun4.implementation.Slimefun;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.configuration.file.YamlConfiguration;

/** Shares only the ordered, read-only defaults in the plugin JAR. Never cache the server's active model settings. */
@SlimefunInternal
public final class BundledItemModels {
    private record Snapshot(byte[] bytes, Map<String, Integer> models) {}

    private static Snapshot current;

    private BundledItemModels() {}

    public static Map<String, Integer> load() throws IOException {
        try (var input = Slimefun.class.getResourceAsStream("/item-models.yml")) {
            if (input == null) throw new IOException("Missing bundled item-models.yml");
            return parse(input.readAllBytes());
        }
    }

    // Refresh supplies the exact bytes it verified against the release pin. Compare content
    // on every read, and publish only after all rows have been validated.
    static synchronized Map<String, Integer> parse(byte[] source) throws IOException {
        if (current != null && Arrays.equals(current.bytes(), source)) return current.models();

        byte[] bytes = source.clone();
        var yaml = new YamlConfiguration();
        try {
            yaml.loadFromString(new String(bytes, StandardCharsets.UTF_8));
        } catch (InvalidConfigurationException e) {
            throw new IOException("Invalid bundled item-models.yml", e);
        }

        var models = new LinkedHashMap<String, Integer>();
        for (var entry : yaml.getValues(false).entrySet()) {
            if (!(entry.getValue() instanceof Integer number)) {
                throw new IOException("Expected a bundled integer model for " + entry.getKey());
            }
            models.put(entry.getKey(), number);
        }
        if (models.isEmpty()) throw new IOException("Empty bundled item-models.yml");
        current = new Snapshot(bytes, Collections.unmodifiableMap(models));
        return current.models();
    }
}
