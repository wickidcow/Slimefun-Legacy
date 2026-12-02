package io.github.thebusybiscuit.slimefun4.core.services.compatibility;

import io.github.thebusybiscuit.slimefun4.api.annotations.SlimefunInternal;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.Collection;
import java.util.Collections;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.logging.Logger;
import org.bukkit.plugin.Plugin;

/** Reports maintained support routes without executing addon hooks or inspecting saved data. */
@SlimefunInternal
public final class MaintainedAddonSupportReporter {

    static final String RESOURCE_PATH = "compatibility/maintained-addon-support.txt";
    private final Map<Descriptor, String> repositories;
    private final Set<Plugin> reported = Collections.newSetFromMap(new IdentityHashMap<>());

    private MaintainedAddonSupportReporter(Map<Descriptor, String> repositories) {
        this.repositories = Map.copyOf(repositories);
    }

    public static MaintainedAddonSupportReporter load(ClassLoader classLoader, Logger logger) {
        try (InputStream stream = classLoader.getResourceAsStream(RESOURCE_PATH)) {
            if (stream == null) {
                throw new IOException("Missing maintained addon support metadata");
            }
            return parse(new BufferedReader(new InputStreamReader(stream, StandardCharsets.UTF_8)));
        } catch (IOException | RuntimeException error) {
            logger.warning("Maintained addon support routes are unavailable: " + error.getMessage());
            return new MaintainedAddonSupportReporter(Map.of());
        }
    }

    static MaintainedAddonSupportReporter parse(BufferedReader reader) throws IOException {
        Map<Descriptor, String> repositories = new LinkedHashMap<>();
        Set<String> seenRepositories = new HashSet<>();
        boolean schemaSeen = false;
        String line;
        while ((line = reader.readLine()) != null) {
            if (line.isBlank() || line.startsWith("#")) {
                continue;
            }
            if (!schemaSeen) {
                if (!line.equals("schema=1")) {
                    throw new IllegalArgumentException("Unsupported maintained addon support metadata schema");
                }
                schemaSeen = true;
                continue;
            }
            String[] fields = line.split("\\|", -1);
            if (fields.length != 4
                    || !fields[0].matches("[A-Za-z0-9_.-]+")
                    || !fields[1].matches("[A-Za-z_$][A-Za-z0-9_$]*(?:\\.[A-Za-z_$][A-Za-z0-9_$]*)*")
                    || !fields[2].matches("[A-Za-z0-9][A-Za-z0-9.+_-]{0,127}")
                    || !fields[3].matches("wickidcow/(?:SF_[A-Za-z0-9_]+|WorldEditSlimefun)")) {
                throw new IllegalArgumentException("Invalid maintained addon support descriptor");
            }
            Descriptor descriptor = new Descriptor(fields[0], fields[1], fields[2]);
            if (repositories.putIfAbsent(descriptor, fields[3]) != null || !seenRepositories.add(fields[3])) {
                throw new IllegalArgumentException("Duplicate maintained addon support descriptor or repository");
            }
        }
        if (!schemaSeen) {
            throw new IllegalArgumentException("Missing maintained addon support metadata schema");
        }
        return new MaintainedAddonSupportReporter(repositories);
    }

    /**
     * Runs after normal startup using descriptor metadata only. A matching descriptor selects a support route,
     * not a claim that the installed binary is byte-identical to a released artifact.
     */
    public synchronized void report(Collection<? extends Plugin> addons) {
        for (Plugin addon : addons) {
            if (addon == null || reported.contains(addon)) {
                continue;
            }
            try {
                if (!addon.isEnabled()) {
                    continue;
                }
                var metadata = addon.getPluginMeta();
                String repository = repositories.get(
                        new Descriptor(addon.getName(), metadata.getMainClass(), metadata.getVersion()));
                if (repository != null) {
                    addon.getLogger()
                            .info("Slimefun Legacy addon support: https://github.com/" + repository + "/issues");
                    reported.add(addon);
                }
            } catch (RuntimeException | LinkageError ignored) {
                // Optional support output must not interrupt item setup when a third-party descriptor is invalid.
            }
        }
    }

    private record Descriptor(String name, String mainClass, String version) {}
}
