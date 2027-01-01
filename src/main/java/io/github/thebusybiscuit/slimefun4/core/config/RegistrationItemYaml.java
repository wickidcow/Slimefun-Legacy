package io.github.thebusybiscuit.slimefun4.core.config;

import java.io.File;
import java.io.IOException;
import java.util.List;
import java.util.Set;
import javax.annotation.Nullable;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.configuration.MemorySection;
import org.bukkit.configuration.file.YamlConfiguration;

/** Bukkit YAML with direct key iteration for the two wide levels of the registration file. */
final class RegistrationItemYaml extends YamlConfiguration {
    private boolean reading;
    private boolean commented;

    // Bukkit routes YAML comments through these setters. A dotted write on the root may
    // update the child directly. Once any comment is supplied, keep using Bukkit lookups.
    @Override
    public void setComments(String path, @Nullable List<String> lines) {
        noteComments(lines);
        super.setComments(path, lines);
    }

    @Override
    public void setInlineComments(String path, @Nullable List<String> lines) {
        noteComments(lines);
        super.setInlineComments(path, lines);
    }

    private void noteComments(@Nullable List<String> lines) {
        if (lines != null && !lines.isEmpty()) commented = true;
    }

    static boolean withoutComments(ConfigurationSection section) {
        return (section instanceof RegistrationItemYaml || section instanceof ItemSection)
                && section.getRoot() instanceof RegistrationItemYaml yaml
                && !yaml.commented
                && yaml.direct();
    }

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
        private final RegistrationItemYaml parent;

        private ItemSection(RegistrationItemYaml parent, String key) {
            super(parent, key);
            this.parent = parent;
        }

        @Override
        public void setComments(String path, @Nullable List<String> lines) {
            parent.noteComments(lines);
            super.setComments(path, lines);
        }

        @Override
        public void setInlineComments(String path, @Nullable List<String> lines) {
            parent.noteComments(lines);
            super.setInlineComments(path, lines);
        }

        Set<String> keys() {
            return map.keySet();
        }
    }
}
