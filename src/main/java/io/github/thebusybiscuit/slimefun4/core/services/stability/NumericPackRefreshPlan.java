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
import java.util.TreeMap;
import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.configuration.file.YamlConfiguration;

/** Exact, immutable numeric migration policy; never infer an old ID from a numeric range. */
record NumericPackRefreshPlan(
        Map<String, Integer> targets,
        Map<String, Integer> previous,
        String fingerprint,
        Map<String, Integer> bundledSources) {
    // Advance only together with the approved release pack/reference map.
    static final String V84_MAP_SHA256 = "b7f8a5c3fc7ff2d1f377c84c4d7792301fbc0dde313dc28da0a93abcdf01972c";
    private static final String COMMENT_CORRECTION_MAP =
            "5e02f116aa7b01fa1bf71a69297d42c8d5f0153975b8653e80e6119c9ac362cf";
    private static final String BEFORE_COMMENT_CORRECTION =
            "ba69b7f29ddbfd608d5abf62448ecef96efb19735d479f0e5930e630daa49757";

    NumericPackRefreshPlan(Map<String, Integer> targets, Map<String, Integer> previous, String fingerprint) {
        this(targets, previous, fingerprint, Map.of());
    }

    NumericPackRefreshPlan {
        targets = Map.copyOf(targets);
        previous = Map.copyOf(previous);
        bundledSources = Map.copyOf(bundledSources);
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
                if (old <= 0 || old == target || (float) old != (double) old || targets.getOrDefault(id, 0) != target) {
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

    // A sync targets exactly the effective positive mappings. Pin those choices separately
    // from the bundled map so a refresh journal cannot authorize a custom assignment.
    NumericPackRefreshPlan forConfiguredModels(Map<String, Integer> configured) throws IOException {
        var enabled = new TreeMap<String, Integer>();
        configured.forEach((id, value) -> {
            if (!id.isBlank() && value > 0 && (float) value == (double) value) {
                enabled.put(id, value);
            }
        });
        if (enabled.isEmpty()) {
            throw new IOException("No enabled numeric models in the loaded item-models.yml.");
        }
        StringBuilder entries = new StringBuilder();
        enabled.forEach((id, value) -> entries.append(id.length())
                .append(':')
                .append(id)
                .append('=')
                .append(value)
                .append('\n'));
        String policy =
                "sync-v1:" + fingerprint + ":" + digest(entries.toString().getBytes(StandardCharsets.UTF_8));
        return new NumericPackRefreshPlan(enabled, previous, policy, targets);
    }

    // Startup advice only. A successful match still needs the full alias and
    // configured-model fingerprint check before any write or live activation.
    static boolean referencesCurrentMap(String operation, String saved) {
        String hash = "[0-9a-f]{64}";
        return switch (operation) {
            case "sync" -> saved.matches("sync-v1:" + V84_MAP_SHA256 + ":" + hash + ":" + hash);
            case "refresh" -> saved.matches(V84_MAP_SHA256 + ":" + hash);
            default -> false;
        };
    }

    // Read-only startup classification. These four pre-release maps used sync-v1 and
    // the same alias table. They must never satisfy referencesCurrentMap or matchesJournal.
    static boolean isHistoricalSync(String saved) {
        String[] parts = saved.split(":", -1);
        if (parts.length != 4
                || !parts[0].equals("sync-v1")
                || !parts[2].equals("4ded13d775a897eb892b1191e872d393afff0bf432d2bed4b63d4540651fac8b")
                || !parts[3].matches("[0-9a-f]{64}")) return false;
        return switch (parts[1]) {
            case COMMENT_CORRECTION_MAP,
                    "78648fa6e35e4aa02e93d2eaf90179c2649975b08f13324abade4510a54bb30f",
                    "cf392988d127240cb9dd8a2c72ec87f8c7f8a04523b44ce189f8ba2d1a164805",
                    "f1d7d96e4e8fb60247a956b2114c2444dee4fe8f9e5c241ad008ac868f91485c" -> true;
            default -> false;
        };
    }

    boolean configuredOnly() {
        return !bundledSources.isEmpty();
    }

    /** Only exact same-ID sources qualify. A stored zero is empty, a configured zero opts out. */
    boolean replaceable(String id, float value) {
        int bundled = bundledSources.getOrDefault(id, 0);
        return targets.containsKey(id)
                && (value == 0F
                        || isPrevious(id, value)
                        || (bundled > 0 && Float.compare(value, (float) bundled) == 0));
    }

    /**
     * The checksum comment correction changed no numeric row. Bind this exception
     * to both exact map digests and the unchanged alias bytes. Future map revisions
     * must never inherit authorization from either of these development builds.
     */
    boolean matchesJournal(String recorded) {
        if (fingerprint.equals(recorded)) return true;
        return fingerprint.startsWith(COMMENT_CORRECTION_MAP + ":")
                && recorded.equals(BEFORE_COMMENT_CORRECTION + fingerprint.substring(COMMENT_CORRECTION_MAP.length()));
    }

    boolean isPrevious(String id, float value) {
        int old = previous.getOrDefault(id, 0);
        return old > 0 && Float.compare(value, (float) old) == 0;
    }

    boolean allowsConfig(String id, int configured, boolean repair) {
        int target = targets.getOrDefault(id, 0);
        return target > 0
                && (configured == target
                        || (!configuredOnly()
                                && !repair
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
