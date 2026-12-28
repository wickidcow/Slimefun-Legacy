package io.github.thebusybiscuit.slimefun4.core.config;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import javax.annotation.Nullable;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.FileConfiguration;

/**
 * One-use baseline taken before addons can change Items.yml. Never retain live sections or
 * share mutable lists with the registration copy. Fall back to the independent YAML reader for custom serialized objects.
 */
record ItemSettingsSnapshot(String header, List<String> yamlHeader, List<String> footer, Section root) {

    @Nullable static ItemSettingsSnapshot capture(@Nullable String header, FileConfiguration yaml) {
        var root = Section.capture(yaml);
        if (root == null) return null;
        var options = yaml.options();
        return new ItemSettingsSnapshot(header, copy(options.getHeader()), copy(options.getFooter()), root);
    }

    boolean matches(@Nullable String currentHeader, FileConfiguration yaml) {
        return Objects.equals(header, currentHeader)
                && yamlHeader.equals(yaml.options().getHeader())
                && footer.equals(yaml.options().getFooter())
                && root.matches(yaml);
    }

    // Bukkit represents blank lines in comments as null.
    private static List<String> copy(List<String> lines) {
        return lines.isEmpty() ? List.of() : new ArrayList<>(lines);
    }

    private record Setting(String key, Object value, List<String> comments, List<String> inline) {}

    private record Section(List<Setting> settings) {
        @Nullable static Section capture(ConfigurationSection source) {
            var values = source.getValues(false);
            var settings = new ArrayList<Setting>(values.size());
            for (var entry : values.entrySet()) {
                String key = entry.getKey();
                Object value = entry.getValue();
                if (value instanceof ConfigurationSection child) {
                    value = capture(child);
                    if (value == null) return null;
                } else if (value instanceof List<?> list) {
                    if (!list.stream().allMatch(Section::scalar)) return null;
                    value = new ArrayList<>(list);
                } else if (!scalar(value)) {
                    return null;
                }
                settings.add(
                        new Setting(key, value, copy(source.getComments(key)), copy(source.getInlineComments(key))));
            }
            return new Section(settings);
        }

        private static boolean scalar(Object value) {
            return value == null
                    || value instanceof String
                    || value instanceof Boolean
                    || value instanceof Integer
                    || value instanceof Long
                    || value instanceof Double;
        }

        boolean matches(ConfigurationSection current) {
            var values = current.getValues(false);
            if (settings.size() != values.size()) return false;
            for (var setting : settings) {
                String key = setting.key();
                Object value = values.get(key);
                if (setting.value() instanceof Section child) {
                    if (!(value instanceof ConfigurationSection section) || !child.matches(section)) return false;
                } else if (!Objects.equals(setting.value(), value) || (value == null && !values.containsKey(key))) {
                    return false;
                }
                if (!setting.comments().equals(current.getComments(key))
                        || !setting.inline().equals(current.getInlineComments(key))) return false;
            }
            return true;
        }
    }
}
