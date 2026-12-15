package io.github.thebusybiscuit.slimefun4.core.services.compatibility;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonParser;
import io.papermc.paper.plugin.configuration.PluginMeta;
import java.io.BufferedReader;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.StringReader;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.logging.Handler;
import java.util.logging.LogRecord;
import java.util.logging.Logger;
import org.bukkit.plugin.Plugin;
import org.junit.jupiter.api.Test;

class TestMaintainedAddonSupportReporter {

    private static final String ROW = "Example|example.Main|1.0.0|wickidcow/SF_Example\n";

    @Test
    void generatedCatalogueReportsOnlySourceMatchedOfficialAddonsThroughTheirOwnLogger() throws IOException {
        var reporter = MaintainedAddonSupportReporter.load(getClass().getClassLoader(), Logger.getAnonymousLogger());
        var matrix = JsonParser.parseString(Files.readString(Path.of("compatibility/sfl-addon-release-matrix.json")))
                .getAsJsonObject();
        int revision = matrix.get("bundle_revision").getAsInt();
        var lock = JsonParser.parseString(
                        Files.readString(Path.of("compatibility/r" + revision + "-official-addon-releases.json")))
                .getAsJsonObject();
        assertEquals(revision, lock.get("bundle_revision").getAsInt());
        var releases = lock.getAsJsonArray("releases");
        var sources = matrix.getAsJsonArray("addons");
        assertEquals(sources.size(), releases.size());
        var sourceByRepository = new HashMap<String, String>();
        for (var value : sources) {
            var row = value.getAsJsonObject();
            sourceByRepository.put(
                    row.get("repository").getAsString(),
                    row.get("source_commit").getAsString());
        }
        for (var value : releases) {
            var row = value.getAsJsonObject();
            var fixture = new Fixture(
                    row.get("plugin_name").getAsString(),
                    row.get("main_class").getAsString(),
                    row.get("plugin_version").getAsString());
            reporter.report(List.of(fixture.plugin));
            String repository = row.get("repository").getAsString();
            assertEquals(row.get("source_commit").getAsString(), sourceByRepository.remove(repository), repository);
            assertEquals(
                    List.of("Slimefun Legacy addon support: https://github.com/" + repository + "/issues"),
                    fixture.messages);
        }
        assertTrue(sourceByRepository.isEmpty());
    }

    @Test
    void aPluginNameAloneCannotSelectAMaintainedSupportRoute() throws IOException {
        var reporter = parse("schema=1\n" + ROW);
        var wrongMain = new Fixture("Example", "another.Main", "1.0.0");
        var wrongVersion = new Fixture("Example", "example.Main", "0.9.0");
        var wrongName = new Fixture("ExampleCopy", "example.Main", "1.0.0");
        reporter.report(List.of(wrongMain.plugin, wrongVersion.plugin, wrongName.plugin));
        assertTrue(wrongMain.messages.isEmpty());
        assertTrue(wrongVersion.messages.isEmpty());
        assertTrue(wrongName.messages.isEmpty());
    }

    @Test
    void disabledAddonsAreSkippedAndSuccessfulDispatchIsNotRepeated() throws IOException {
        var reporter = parse("schema=1\n" + ROW);
        var fixture = new Fixture("Example", "example.Main", "1.0.0");
        fixture.enabled = false;
        reporter.report(List.of(fixture.plugin));
        assertTrue(fixture.messages.isEmpty());
        fixture.enabled = true;
        reporter.report(List.of(fixture.plugin, fixture.plugin));
        reporter.report(List.of(fixture.plugin));
        fixture.enabled = false;
        reporter.report(List.of(fixture.plugin));
        fixture.enabled = true;
        reporter.report(List.of(fixture.plugin));
        assertEquals(
                List.of("Slimefun Legacy addon support: https://github.com/wickidcow/SF_Example/issues"),
                fixture.messages);
    }

    @Test
    void replacementPluginInstanceCanReportWithoutRepeatingThePreviousInstance() throws IOException {
        var reporter = parse("schema=1\n" + ROW);
        var original = new Fixture("Example", "example.Main", "1.0.0");
        var replacement = new Fixture("Example", "example.Main", "1.0.0");
        reporter.report(List.of(original.plugin));
        reporter.report(List.of(replacement.plugin, original.plugin));
        assertEquals(1, original.messages.size());
        assertEquals(original.messages, replacement.messages);
    }

    @Test
    void unpublishedDevelopmentInventoryCanHaveNoKnownSupportRoutes() throws IOException {
        var reporter = parse("schema=1\n");
        var fixture = new Fixture("Example", "example.Main", "1.0.0");
        reporter.report(List.of(fixture.plugin));
        assertTrue(fixture.messages.isEmpty());
    }

    @Test
    void prereleaseAndBuildIdentifiersAreMatchedExactly() throws IOException {
        var reporter = parse("schema=1\nExample|example.Main|2.0.0-rc.1+build_2|wickidcow/SF_Example\n");
        var candidate = new Fixture("Example", "example.Main", "2.0.0-rc.1+build_2");
        var release = new Fixture("Example", "example.Main", "2.0.0");
        reporter.report(List.of(candidate.plugin, release.plugin));
        assertEquals(1, candidate.messages.size());
        assertTrue(release.messages.isEmpty());
    }

    @Test
    void invalidThirdPartyMetadataDoesNotStopOtherSupportReports() throws IOException {
        var reporter = parse("schema=1\n" + ROW);
        var invalid = new Fixture("Example", "example.Main", "1.0.0");
        invalid.invalidMetadata = true;
        var valid = new Fixture("Example", "example.Main", "1.0.0");
        reporter.report(List.of(invalid.plugin, valid.plugin));
        assertTrue(invalid.messages.isEmpty());
        assertEquals(1, valid.messages.size());
    }

    @Test
    void malformedOrAmbiguousCatalogueIsRejectedAsAWhole() {
        for (String content : List.of(
                "",
                "schema=2\n" + ROW,
                "schema=1\n" + ROW + ROW,
                "schema=1\n" + ROW + "Other|other.Main|1.0.0|wickidcow/SF_Example\n",
                "schema=1\nExample|example.Main|1.0.0|other-owner/SF_Example\n",
                "schema=1\nExample|example.Main|1.0.0|wickidcow/SF_Example/issues?override=true\n",
                "schema=1\nExample|example..Main|1.0.0|wickidcow/SF_Example\n",
                "schema=1\nExample|example.1Main|1.0.0|wickidcow/SF_Example\n",
                "schema=1\nExample|example.Main.|1.0.0|wickidcow/SF_Example\n",
                "schema=1\nExample|example.Main|-invalid|wickidcow/SF_Example\n",
                "schema=1\nExample|example.Main|" + "v".repeat(129) + "|wickidcow/SF_Example\n",
                "schema=1\nExample|example.Main|1.0.0\n")) {
            assertThrows(IllegalArgumentException.class, () -> parse(content));
        }
    }

    @Test
    void missingOrMalformedPackagedMetadataCannotEmitAPartialRoute() {
        for (String content : new String[] {null, "schema=1\n" + ROW + "invalid\n"}) {
            ClassLoader loader = new ClassLoader(null) {
                @Override
                public InputStream getResourceAsStream(String name) {
                    return content == null ? null : new ByteArrayInputStream(content.getBytes(StandardCharsets.UTF_8));
                }
            };
            var warnings = new ArrayList<String>();
            var reporter = MaintainedAddonSupportReporter.load(loader, logger(warnings));
            var fixture = new Fixture("Example", "example.Main", "1.0.0");
            reporter.report(List.of(fixture.plugin));
            assertTrue(fixture.messages.isEmpty());
            assertEquals(1, warnings.size());
        }
    }

    private static MaintainedAddonSupportReporter parse(String content) throws IOException {
        return MaintainedAddonSupportReporter.parse(new BufferedReader(new StringReader(content)));
    }

    private static Logger logger(List<String> messages) {
        Logger logger = Logger.getAnonymousLogger();
        logger.setUseParentHandlers(false);
        logger.addHandler(new Handler() {
            @Override
            public void publish(LogRecord record) {
                messages.add(record.getMessage());
            }

            @Override
            public void flush() {}

            @Override
            public void close() {}
        });
        return logger;
    }

    /** Strict proxies fail if reporting attempts an addon hook, world, inventory, or server access. */
    private static final class Fixture {
        private final List<String> messages = new ArrayList<>();
        private final Plugin plugin;
        private boolean enabled = true;
        private boolean invalidMetadata;

        private Fixture(String name, String mainClass, String version) {
            Logger logger = logger(messages);
            PluginMeta metadata = (PluginMeta) Proxy.newProxyInstance(
                    PluginMeta.class.getClassLoader(), new Class<?>[] {PluginMeta.class}, (proxy, method, args) -> {
                        return switch (method.getName()) {
                            case "getMainClass" -> mainClass;
                            case "getVersion" -> version;
                            default -> throw new AssertionError("Unexpected metadata access: " + method.getName());
                        };
                    });
            plugin = (Plugin) Proxy.newProxyInstance(
                    Plugin.class.getClassLoader(), new Class<?>[] {Plugin.class}, (proxy, method, args) -> {
                        return switch (method.getName()) {
                            case "getName" -> name;
                            case "isEnabled" -> enabled;
                            case "getLogger" -> logger;
                            case "getPluginMeta" -> {
                                if (invalidMetadata) {
                                    throw new IllegalStateException("Invalid third-party metadata");
                                }
                                yield metadata;
                            }
                            default -> throw new AssertionError("Unexpected plugin access: " + method.getName());
                        };
                    });
        }
    }
}
