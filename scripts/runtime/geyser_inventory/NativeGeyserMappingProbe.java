import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.zip.ZipFile;
import org.geysermc.api.Geyser;
import org.geysermc.geyser.api.GeyserApi;
import org.geysermc.geyser.api.predicate.PredicateStrategy;
import org.geysermc.geyser.api.predicate.context.item.ChargedProjectile;
import org.geysermc.geyser.api.predicate.context.item.ItemPredicateContext;
import org.geysermc.geyser.api.predicate.item.RangeDispatchPredicate;
import org.geysermc.geyser.item.GeyserCustomMappingData;
import org.geysermc.geyser.registry.loader.ProviderRegistryLoader;
import org.geysermc.geyser.registry.mappings.versions.item.ItemMappingsReader_v2;

/** Offline check of declared mapping thresholds, using the Geyser 2.12.2 build 1333 reader and comparator. */
public final class NativeGeyserMappingProbe {
    private static final String JAR = "d4175b4346180deab0a5d2dce6a51d0844f3f82c39f3e4158dff353c089cb310";

    private static void require(boolean condition, String message) {
        if (!condition) throw new IllegalStateException(message);
    }

    private static String sha(Path path) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(path)));
    }

    // No server or session is created. Only the real factory registry is exposed to the reader.
    private static Comparator<GeyserCustomMappingData> init() throws Exception {
        Path jar = Path.of(ItemMappingsReader_v2.class.getProtectionDomain().getCodeSource().getLocation().toURI());
        require(sha(jar).equals(JAR), "Unexpected Geyser JAR");
        var providers = new ProviderRegistryLoader().load(new HashMap<>());
        Geyser.set((GeyserApi) Proxy.newProxyInstance(
                NativeGeyserMappingProbe.class.getClassLoader(), new Class<?>[] {GeyserApi.class}, (obj, method, args) -> {
                    if (method.getName().equals("provider")) return providers.get(args[0]).create((Object[]) args[1]);
                    throw new AssertionError(method);
                }));
        // Instantiate the same comparator used by ItemRegistryPopulator's sorted multimap.
        var constructor = Class.forName(
                        "org.geysermc.geyser.registry.populator.ItemRegistryPopulator$CustomItemDefinitionComparator")
                .getDeclaredConstructor();
        constructor.setAccessible(true);
        @SuppressWarnings("unchecked")
        var comparator = (Comparator<GeyserCustomMappingData>) constructor.newInstance();
        return comparator;
    }

    private static ItemPredicateContext context(int number, String charge) {
        List<ChargedProjectile> projectiles = charge.isEmpty()
                ? List.of()
                : List.of(ChargedProjectile.of(ChargedProjectile.ChargeType.valueOf(charge.toUpperCase(Locale.ROOT)), 1));
        return (ItemPredicateContext) Proxy.newProxyInstance(
                NativeGeyserMappingProbe.class.getClassLoader(), new Class<?>[] {ItemPredicateContext.class}, (obj, method, args) -> {
                    if (method.getName().equals("customModelDataFloat") && (int) args[0] == 0) return (float) number;
                    if (method.getName().equals("chargedProjectiles")) return projectiles;
                    throw new AssertionError(method);
                });
    }

    private record Trial(String carrier, int number, String charge, boolean legacy) {}

    private final Comparator<GeyserCustomMappingData> comparator;
    private final Map<String, TreeSet<GeyserCustomMappingData>> groups = new TreeMap<>();
    private final Map<String, Trial> trials = new TreeMap<>();

    private NativeGeyserMappingProbe() throws Exception {
        comparator = init();
    }

    private void read(String file, JsonObject items) {
        var expected = new HashMap<String, JsonObject>();
        for (var carrier : items.entrySet()) {
            for (var value : carrier.getValue().getAsJsonArray()) {
                var row = value.getAsJsonObject();
                var identifier = row.get("bedrock_identifier").getAsString();
                require(expected.put(carrier.getKey() + " " + identifier, row) == null, "Duplicate " + identifier);
            }
        }
        new ItemMappingsReader_v2().read(Path.of(file), items, (carrier, definition) -> {
            var id = definition.bedrockIdentifier().toString();
            var row = expected.remove(carrier + " " + id);
            boolean legacy = row.get("type").getAsString().equals("legacy");
            require(legacy != file.endsWith("/albion_valhallammo_mappings.json"), "Unexpected mapping file " + id);
            var icon = row.getAsJsonObject("bedrock_options").get("icon").getAsString();
            int number = legacy ? row.get("custom_model_data").getAsInt() : -1;
            String charge = "";
            if (!legacy) {
                for (var value : row.getAsJsonArray("predicate")) {
                    var predicate = value.getAsJsonObject();
                    switch (predicate.get("property").getAsString()) {
                        case "custom_model_data" -> number = predicate.get("threshold").getAsInt();
                        case "charge_type" -> charge = predicate.get("value").getAsString();
                        default -> throw new AssertionError(predicate);
                    }
                }
            }
            require(number > 0 && number < (1 << 24) && definition.model().equals(carrier)
                    && definition.icon().equals(icon) && definition.predicateStrategy() == PredicateStrategy.AND
                    && definition.priority() == (row.has("priority") ? row.get("priority").getAsInt() : 0)
                    && definition.predicates().size() == (charge.isEmpty() ? 1 : 2), "Definition drift " + id);
            int ranges = 0;
            for (var p : definition.predicates()) {
                if (p instanceof RangeDispatchPredicate range) {
                    ranges++;
                    require(range.threshold() == number && !range.negated() && range.index() == 0
                            && !p.test(context(number - 1, charge)) && p.test(context(number, charge))
                            && p.test(context(number + 1, charge)), "Unexpected numeric predicate " + id);
                }
            }
            require(ranges == 1, "Missing range " + id);
            require(trials.put(id, new Trial(carrier.toString(), number, charge, legacy)) == null, "Duplicate " + id);
            // The wire item is irrelevant to selection. A sorted group corresponds to one Java carrier and model.
            var data = new GeyserCustomMappingData(definition, null, trials.size());
            require(groups.computeIfAbsent(carrier.toString(), key -> new TreeSet<>(comparator)).add(data),
                    "Comparator dropped " + id);
        });
        require(expected.isEmpty(), "Lost rows " + expected.keySet());
    }

    private void run(Path pack) throws Exception {
        String hash = sha(pack);
        int expected = switch (hash) {
            case "8f3b7a894d9bc5fc8a0812a22572ae95ea788f7d20e8cd9d473fbee07921da12" -> 2601;
            case "0dbd26a736320787b17c6687ac1dd304dea3b0b7f4eb7af0fe1cd5dfd9bc5458" -> 2607;
            default -> throw new IllegalStateException("Unreviewed Geyser ZIP " + hash);
        };
        try (var zip = new ZipFile(pack.toFile())) {
            for (var entry : Collections.list(zip.entries())) {
                String file = entry.getName();
                if (!file.startsWith("Geyser-Spigot/custom_mappings/") || !file.endsWith(".json")) continue;
                var root = JsonParser.parseString(new String(zip.getInputStream(entry).readAllBytes(),
                        StandardCharsets.UTF_8)).getAsJsonObject();
                if (!root.has("items")) continue;
                require(root.get("format_version").getAsInt() == 2, "Wrong mapping version " + file);
                read(file, root.getAsJsonObject("items"));
            }
        }
        var shadows = new TreeMap<String, Integer>();
        int legacy = 0, external = 0, lostLegacy = 0, lostExternal = 0;
        for (var entry : trials.entrySet()) {
            Trial t = entry.getValue();
            if (t.legacy) legacy++;
            else external++;
            var ctx = context(t.number, t.charge);
            var winner = groups.get(t.carrier).stream()
                    .map(GeyserCustomMappingData::definition)
                    .filter(d -> d.predicates().stream().allMatch(p -> p.test(ctx)))
                    .findFirst().orElseThrow();
            if (!winner.bedrockIdentifier().toString().equals(entry.getKey())) {
                if (t.legacy) lostLegacy++;
                else lostExternal++;
                shadows.merge(winner.bedrockIdentifier().toString(), 1, Integer::sum);
            }
        }
        System.out.println("pack_sha256=" + sha(pack));
        System.out.println("provider_sha256=" + JAR);
        System.out.println("legacy=" + legacy + " mismatches=" + lostLegacy);
        System.out.println("external=" + external + " mismatches=" + lostExternal);
        System.out.println("higher_ranked=" + shadows);
        require(sha(pack).equals(hash), "Candidate changed during verification");
        require(legacy == expected && external == 507, "Incomplete candidate");
        require(shadows.isEmpty(), "Declared mappings do not all win at their own thresholds");
    }

    public static void main(String[] args) throws Exception {
        require(args.length == 1, "Expected Geyser ZIP");
        new NativeGeyserMappingProbe().run(Path.of(args[0]));
    }
}
