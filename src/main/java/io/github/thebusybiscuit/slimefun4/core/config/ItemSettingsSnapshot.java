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

    private static boolean sameComments(List<String> expected, List<String> actual) {
        // Bukkit returns an empty list for almost every key. Avoid allocating an iterator per comparison.
        return expected.isEmpty() ? actual.isEmpty() : expected.equals(actual);
    }

    private record Setting(String key, Object value, List<String> comments, List<String> inline) {}

    // Only the five standard local Boolean settings fit this representation. No hash or
    // live section is retained. Any extension or comment still gets a full snapshot.
    private record Switches(int bits) {
        private static final String[] KEYS = {
            "enabled", "can-be-used-in-workbenches", "hide-in-guide", "allow-enchanting", "allow-disenchanting"
        };

        // A replacement section or a new comment elsewhere can change the reader between passes.
        static int read(ConfigurationSection section) {
            var direct = RegistrationItemYaml.localKeys(section);
            var values = direct == null ? section.getValues(false) : null;
            if ((direct == null ? values.size() : direct.size()) != KEYS.length) return -1;
            boolean checkComments = !RegistrationItemYaml.withoutComments(section);
            int bits = 0;
            for (String key : KEYS) {
                Object value = direct == null ? values.get(key) : section.get(key, null);
                if (!(value instanceof Boolean flag)) return -1;
                if (checkComments
                        && (!section.getComments(key).isEmpty()
                                || !section.getInlineComments(key).isEmpty())) return -1;
                bits = (bits << 1) | (flag ? 1 : 0);
            }
            return bits;
        }
    }

    private record Section(List<Setting> settings) {
        @Nullable static Section capture(ConfigurationSection source) {
            var direct = RegistrationItemYaml.localKeys(source);
            boolean noComments = RegistrationItemYaml.withoutComments(source);
            var values = direct == null ? source.getValues(false) : null;
            var keys = direct == null ? values.keySet() : direct;
            var settings = new ArrayList<Setting>(keys.size());
            for (String key : keys) {
                if (direct != null && (key.isEmpty() || key.indexOf('.') >= 0)) return null;
                Object value = values == null ? source.get(key, null) : values.get(key);
                if (value instanceof ConfigurationSection child) {
                    int flags = noComments ? Switches.read(child) : -1;
                    value = flags < 0 ? capture(child) : new Switches(flags);
                    if (value == null) return null;
                } else if (value instanceof List<?> list) {
                    if (!list.stream().allMatch(Section::scalar)) return null;
                    value = new ArrayList<>(list);
                } else if (!scalar(value)) {
                    return null;
                }
                settings.add(new Setting(
                        key,
                        value,
                        noComments ? List.of() : copy(source.getComments(key)),
                        noComments ? List.of() : copy(source.getInlineComments(key))));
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
            var direct = RegistrationItemYaml.localKeys(current);
            boolean noComments = RegistrationItemYaml.withoutComments(current);
            var values = direct == null ? current.getValues(false) : null;
            var keys = direct == null ? values.keySet() : direct;
            if (settings.size() != keys.size()) return false;
            for (var setting : settings) {
                String key = setting.key();
                Object value = values == null ? current.get(key, null) : values.get(key);
                if (setting.value() instanceof Switches switches) {
                    if (!(value instanceof ConfigurationSection section) || switches.bits() != Switches.read(section))
                        return false;
                } else if (setting.value() instanceof Section child) {
                    if (!(value instanceof ConfigurationSection section) || !child.matches(section)) return false;
                } else if (!Objects.equals(setting.value(), value) || (value == null && !keys.contains(key))) {
                    return false;
                }
                if (noComments) {
                    if (!setting.comments().isEmpty() || !setting.inline().isEmpty()) return false;
                } else if (!sameComments(setting.comments(), current.getComments(key))
                        || !sameComments(setting.inline(), current.getInlineComments(key))) return false;
            }
            return true;
        }
    }
}
