package io.github.thebusybiscuit.slimefun4.core.services.stability;

import io.github.thebusybiscuit.slimefun4.implementation.Slimefun;
import java.io.IOException;
import java.io.InputStream;
import java.io.StringReader;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.Map;
import java.util.Properties;
import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.configuration.file.YamlConfiguration;

/** Exact, immutable numeric migration policy; never infer an old ID from a numeric range. */
record NumericPackRefreshPlan(Map<String, Integer> targets, Map<String, Integer> previous, String fingerprint) {
    // Advance only together with the approved release pack/reference map.
    static final String V84_MAP_SHA256 = "366efe628f2a98d8d1bf6af4104495d8b9dc33e8cab1261c54aa6ed30d05868e";

    NumericPackRefreshPlan {
        targets = Map.copyOf(targets);
        previous = Map.copyOf(previous);
    }

    static NumericPackRefreshPlan load() throws IOException {
        byte[] map = resource("/item-models.yml");
        byte[] aliases = resource("/item-model-refresh-aliases.properties");
        String mapHash = digest(map);
        if (!V84_MAP_SHA256.equals(mapHash)) {
            throw new IOException("Numeric refresh requires the exact approved v84 bundled model map.");
        }
        YamlConfiguration yaml = new YamlConfiguration();
        try {
            yaml.loadFromString(new String(map, StandardCharsets.UTF_8));
        } catch (InvalidConfigurationException e) {
            throw new IOException("Invalid bundled numeric model map", e);
        }
        Map<String, Integer> targets = new HashMap<>();
        for (String id : yaml.getKeys(false)) {
            int value = yaml.getInt(id);
            if (value > 0 && (float) value == (double) value) {
                targets.put(id, value);
            }
        }
        Properties properties = new Properties();
        properties.load(new StringReader(new String(aliases, StandardCharsets.UTF_8)));
        Map<String, Integer> previous = new HashMap<>();
        for (String id : properties.stringPropertyNames()) {
            String[] pair = properties.getProperty(id).split(",", -1);
            try {
                if (pair.length != 2) {
                    throw new NumberFormatException("expected previous,target");
                }
                int old = Integer.parseInt(pair[0]);
                int target = Integer.parseInt(pair[1]);
                if (old <= 0 || old == target || (float) old != (double) old
                        || targets.getOrDefault(id, 0) != target) {
                    throw new NumberFormatException("not an exact historical/target pair");
                }
                previous.put(id, old);
            } catch (NumberFormatException e) {
                throw new IOException("Invalid numeric refresh alias for " + id, e);
            }
        }
        if (targets.isEmpty() || previous.isEmpty()) {
            throw new IOException("Empty numeric refresh policy");
        }
        return new NumericPackRefreshPlan(targets, previous, mapHash + ":" + digest(aliases));
    }

    boolean isPrevious(String id, float value) {
        int old = previous.getOrDefault(id, 0);
        return old > 0 && Float.compare(value, (float) old) == 0;
    }

    boolean allowsConfig(String id, int configured, boolean repair) {
        int target = targets.getOrDefault(id, 0);
        return target > 0 && (configured == target || (!repair
                && (configured == 0 || previous.getOrDefault(id, -1) == configured)));
    }

    private static byte[] resource(String path) throws IOException {
        try (InputStream in = Slimefun.class.getResourceAsStream(path)) {
            if (in == null) {
                throw new IOException("Missing " + path);
            }
            return in.readAllBytes();
        }
    }

    private static String digest(byte[] bytes) throws IOException {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException e) {
            throw new IOException("SHA-256 is unavailable", e);
        }
    }
}
