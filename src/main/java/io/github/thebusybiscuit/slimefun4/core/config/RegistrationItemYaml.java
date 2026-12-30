package io.github.thebusybiscuit.slimefun4.core.config;

import java.io.File;
import java.io.IOException;
import java.util.Set;
import javax.annotation.Nullable;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.configuration.MemorySection;
import org.bukkit.configuration.file.YamlConfiguration;

/** Bukkit YAML with direct key iteration for the two wide levels of the registration file. */
final class RegistrationItemYaml extends YamlConfiguration {
    private boolean reading;

    void read(File file) throws IOException, InvalidConfigurationException {
        reading = true;
        try {
            load(file);
        } finally {
            reading = false;
        }
    }

    @Override
    public ConfigurationSection createSection(String path) {
        if (reading && !path.isEmpty() && path.indexOf(options().pathSeparator()) < 0 && !map.containsKey(path)) {
            var child = new ItemSection(this, path);
            set(path, child);
            return child;
        }
        return super.createSection(path);
    }

    // Only inspect keys while comparing on the registration thread. Never store a live view.
    @Nullable static Set<String> localKeys(ConfigurationSection section) {
        if (section instanceof RegistrationItemYaml yaml && yaml.direct()) return yaml.map.keySet();
        if (section instanceof ItemSection item
                && item.getRoot() instanceof RegistrationItemYaml yaml
                && yaml.direct()) {
            return item.keys();
        }
        return null;
    }

    private boolean direct() {
        return getDefaults() == null && options().pathSeparator() == '.';
    }

    private static final class ItemSection extends MemorySection {
        private ItemSection(ConfigurationSection parent, String key) {
            super(parent, key);
        }

        Set<String> keys() {
            return map.keySet();
        }
    }
}
