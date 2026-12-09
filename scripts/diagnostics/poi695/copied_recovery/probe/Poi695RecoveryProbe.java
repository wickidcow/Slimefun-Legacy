package audit;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.TreeMap;
import java.util.UUID;
import java.util.logging.Level;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.ai.village.poi.PoiType;
import net.minecraft.world.entity.ai.village.poi.PoiTypes;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.Property;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import org.bukkit.Bukkit;
import org.bukkit.Chunk;
import org.bukkit.World;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.craftbukkit.CraftWorld;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.java.JavaPlugin;

/** An observational, console-invoked probe for exactly four frozen positions. */
public final class Poi695RecoveryProbe extends JavaPlugin {
    private static final String EXPECTED_WORLD = "full-stack-smoke-world";
    private static final long EXPECTED_SEED = -7360425240004233575L;
    private static final String BASELINE_REPORT_SHA256 =
            "a36e12a59ef1ffb79af3799f19afcca505f3e476a9a28ce53edea8c4e3e2c060";
    private static final String CLASSIFICATION = "FOUR_POSITION_CONDITIONAL_RECOVERY_OBSERVATION";
    private static final int MAX_RECEIPT_BYTES = 128 * 1024;
    private static final Gson JSON = new GsonBuilder()
            .disableHtmlEscaping().serializeNulls().setPrettyPrinting().create();

    private record Expected(
            int chunkX, int chunkZ, int x, int y, int z,
            String blockId, Map<String, String> properties, ResourceKey<PoiType> poiKey) {}

    private static final List<Expected> EXPECTED = List.of(
            new Expected(258, 257, 4133, 69, 4124, "minecraft:white_bed",
                    Map.of("part", "head", "facing", "north", "occupied", "false"), PoiTypes.HOME),
            new Expected(256, 258, 4097, 69, 4143, "minecraft:yellow_bed",
                    Map.of("part", "head", "facing", "north", "occupied", "false"), PoiTypes.HOME),
            new Expected(257, 259, 4126, 73, 4155, "minecraft:white_bed",
                    Map.of("part", "head", "facing", "south", "occupied", "false"), PoiTypes.HOME),
            new Expected(258, 259, 4139, 72, 4144, "minecraft:lectern",
                    Map.of("facing", "east", "has_book", "false", "powered", "false"), PoiTypes.LIBRARIAN));

    private String phase;
    private String runId;
    private String enableId;
    private Path receiptPath;
    private boolean invoked;

    @Override
    public void onEnable() {
        require(Bukkit.isPrimaryThread(), "ENABLE_NOT_PRIMARY_THREAD");
        phase = System.getProperty("albion.poi.phase", "");
        runId = System.getProperty("albion.poi.runId", "");
        require(phase.equals("initial") || phase.equals("restart"), "INVALID_PHASE_PROPERTY");
        require(runId.matches("[A-Za-z0-9][A-Za-z0-9_.-]{0,63}"), "INVALID_RUN_ID_PROPERTY");
        require(Bukkit.getMinecraftVersion().equals("26.3"), "WRONG_MINECRAFT_VERSION");
        enableId = UUID.randomUUID().toString();
        try {
            Path directory = getDataFolder().toPath().toAbsolutePath().normalize();
            Files.createDirectories(directory);
            require(Files.isDirectory(directory, LinkOption.NOFOLLOW_LINKS)
                    && !Files.isSymbolicLink(directory), "INVALID_RECEIPT_DIRECTORY");
            receiptPath = directory.resolve("recovery-" + phase + ".json");
            require(!Files.exists(receiptPath, LinkOption.NOFOLLOW_LINKS), "PHASE_RECEIPT_ALREADY_EXISTS");
        } catch (IOException failure) {
            throw new IllegalStateException("RECEIPT_DIRECTORY_UNAVAILABLE", failure);
        }
        Objects.requireNonNull(getCommand("poi695recovery"), "command missing from plugin.yml").setExecutor(this);
        getLogger().info("POI695_RECOVERY_READY phase=" + phase + " runId=" + runId
                + " enableId=" + enableId);
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (sender != Bukkit.getConsoleSender()) {
            getLogger().severe("POI695_RECOVERY_REJECTED reason=LOCAL_CONSOLE_REQUIRED");
            return true;
        }
        if (!Bukkit.isPrimaryThread()) {
            getLogger().severe("POI695_RECOVERY_REJECTED reason=NOT_PRIMARY_THREAD");
            return true;
        }
        if (invoked) {
            getLogger().severe("POI695_RECOVERY_REJECTED reason=REPEATED_INVOCATION");
            return true;
        }
        invoked = true;
        if (args.length != 1 || !args[0].equals("verify")) {
            getLogger().severe("POI695_RECOVERY_REJECTED reason=EXPECTED_VERIFY_ARGUMENT");
            return true;
        }
        verifyOnce();
        return true;
    }

    private void verifyOnce() {
        final long startedNanos = System.nanoTime();
        Map<String, Object> receipt = new LinkedHashMap<>();
        List<Map<String, Object>> observations = new ArrayList<>();
        receipt.put("schema", 1);
        receipt.put("classification", CLASSIFICATION);
        receipt.put("result", "FAIL");
        receipt.put("phase", phase);
        receipt.put("run_id", runId);
        receipt.put("enable_id", enableId);
        receipt.put("started_at_utc", Instant.now().toString());
        receipt.put("baseline_report_sha256", BASELINE_REPORT_SHA256);
        receipt.put("expected_world_name", EXPECTED_WORLD);
        receipt.put("expected_world_seed", EXPECTED_SEED);
        receipt.put("primary_thread", Bukkit.isPrimaryThread());
        receipt.put("thread_name", Thread.currentThread().getName());
        receipt.put("thread_id", Thread.currentThread().threadId());
        receipt.put("minecraft_version", Bukkit.getMinecraftVersion());
        receipt.put("bukkit_version", Bukkit.getBukkitVersion());
        receipt.put("server_version", Bukkit.getVersion());
        receipt.put("ordinary_chunk_load_requests", 0);
        receipt.put("inspected_position_count", 0);
        receipt.put("observations", observations);
        receipt.put("scope", "Exactly four baseline positions; no global POI count or original-failure resolution claim");
        receipt.put("stage", "IDENTITY_CHECKS");
        Throwable rejected = null;
        try {
            require(Bukkit.isPrimaryThread(), "VERIFY_NOT_PRIMARY_THREAD");
            require(!Files.exists(receiptPath, LinkOption.NOFOLLOW_LINKS), "PHASE_RECEIPT_ALREADY_EXISTS");
            require(Bukkit.getMinecraftVersion().equals("26.3"), "WRONG_MINECRAFT_VERSION");
            World world = Objects.requireNonNull(Bukkit.getWorld(EXPECTED_WORLD), "EXPECTED_WORLD_MISSING");
            receipt.put("world_name", world.getName());
            receipt.put("world_uuid", world.getUID().toString());
            receipt.put("world_seed", world.getSeed());
            require(world.getName().equals(EXPECTED_WORLD), "WORLD_NAME_DIFFERS");
            require(world.getSeed() == EXPECTED_SEED, "WORLD_SEED_DIFFERS");
            require(world instanceof CraftWorld, "WORLD_IS_NOT_CRAFTWORLD");
            Plugin core = Objects.requireNonNull(Bukkit.getPluginManager().getPlugin("Slimefun"), "SLIMEFUN_MISSING");
            require(core.isEnabled(), "SLIMEFUN_NOT_ENABLED");
            require(core.getPluginMeta().getVersion().equals("4.1.83"), "SLIMEFUN_VERSION_DIFFERS");
            require(Bukkit.getPluginManager().getPlugin("R135FluffyNetworksProbe") == null,
                    "ORIGINAL_HELPER_STILL_LOADED");
            receipt.put("loaded_plugins", pluginInventory());
            receipt.put("plugin_inventory_scope", "Names, declared versions and enabled state; byte digests are bound by the external harness");
            ServerLevel level = ((CraftWorld) world).getHandle();

            for (Expected expected : EXPECTED) {
                Map<String, Object> row = new LinkedHashMap<>();
                observations.add(row);
                row.put("chunk_x", expected.chunkX());
                row.put("chunk_z", expected.chunkZ());
                row.put("x", expected.x());
                row.put("y", expected.y());
                row.put("z", expected.z());
                row.put("section_y", Math.floorDiv(expected.y(), 16));
                row.put("expected_block_id", expected.blockId());
                row.put("expected_block_properties", new TreeMap<>(expected.properties()));
                row.put("expected_poi_registry", expected.poiKey().registry().toString());
                row.put("expected_poi_key", expected.poiKey().identifier().toString());
                row.put("phase", phase);
                row.put("primary_thread_before", Bukkit.isPrimaryThread());
                row.put("owner_thread_before", Bukkit.isOwnedByCurrentRegion(world, expected.chunkX(), expected.chunkZ()));
                require(Boolean.TRUE.equals(row.get("primary_thread_before"))
                        && Boolean.TRUE.equals(row.get("owner_thread_before")), "OWNER_ACCESS_BEFORE_LOAD_FAILED");
                row.put("stage", "ORDINARY_CHUNK_LOAD");
                receipt.put("stage", "ORDINARY_CHUNK_LOAD");
                receipt.put("ordinary_chunk_load_requests", observations.size());
                // The only chunk-loading call: one ordinary synchronous request per fixed chunk.
                Chunk bukkitChunk = world.getChunkAt(expected.chunkX(), expected.chunkZ());
                require(bukkitChunk.getX() == expected.chunkX() && bukkitChunk.getZ() == expected.chunkZ(),
                        "BUKKIT_CHUNK_COORDINATES_DIFFER");
                row.put("primary_thread_after", Bukkit.isPrimaryThread());
                row.put("owner_thread_after", Bukkit.isOwnedByCurrentRegion(world, expected.chunkX(), expected.chunkZ()));
                require(Boolean.TRUE.equals(row.get("primary_thread_after"))
                        && Boolean.TRUE.equals(row.get("owner_thread_after")), "OWNER_ACCESS_AFTER_LOAD_FAILED");
                // Read only an already-loaded native LevelChunk; this accessor does not request loading.
                LevelChunk nativeChunk = level.getChunkSource()
                        .getChunkAtIfLoadedImmediately(expected.chunkX(), expected.chunkZ());
                require(nativeChunk != null, "NATIVE_LEVEL_CHUNK_MISSING_AFTER_LOAD");
                require(nativeChunk.getPos().x() == expected.chunkX() && nativeChunk.getPos().z() == expected.chunkZ(),
                        "NATIVE_CHUNK_COORDINATES_DIFFER");
                ChunkStatus nativeStatus = nativeChunk.getPersistedStatus();
                row.put("native_chunk_class", nativeChunk.getClass().getName());
                row.put("native_status_key", nativeStatus == null ? null : nativeStatus.getName());
                row.put("native_status_is_full", nativeStatus == ChunkStatus.FULL);
                row.put("native_full_chunk_status", nativeChunk.getFullStatus().name());
                require(nativeStatus == ChunkStatus.FULL, "NATIVE_CHUNK_NOT_FULL");
                row.put("stage", "STATE_AND_POI_LOOKUP");
                receipt.put("stage", "STATE_AND_POI_LOOKUP");
                BlockPos position = new BlockPos(expected.x(), expected.y(), expected.z());
                BlockState actualState = nativeChunk.getBlockState(position);
                String actualBlockId = Objects.requireNonNull(
                        BuiltInRegistries.BLOCK.getKey(actualState.getBlock()), "BLOCK_ID_MISSING").toString();
                Map<String, String> actualProperties = blockProperties(actualState);
                row.put("actual_block_id", actualBlockId);
                row.put("actual_block_properties", actualProperties);
                row.put("block_state_matches", actualBlockId.equals(expected.blockId())
                        && actualProperties.equals(expected.properties()));

                Optional<Holder<PoiType>> found = level.getPoiManager().getType(position);
                row.put("poi_holder_present", found.isPresent());
                ResourceKey<PoiType> actualKey = found.flatMap(Holder::unwrapKey).orElse(null);
                row.put("poi_registry_key_present", actualKey != null);
                row.put("actual_poi_registry", actualKey == null ? null : actualKey.registry().toString());
                row.put("actual_poi_key", actualKey == null ? null : actualKey.identifier().toString());
                boolean exactKeyMatch = actualKey != null && actualKey.equals(expected.poiKey())
                        && found.orElseThrow().is(expected.poiKey());
                row.put("poi_key_matches", exactKeyMatch);
                require(Boolean.TRUE.equals(row.get("block_state_matches")), "SAVED_BLOCK_STATE_CHANGED");
                require(found.isPresent(), "POI_HOLDER_MISSING");
                require(actualKey != null, "POI_REGISTRY_KEY_MISSING");
                require(exactKeyMatch, "POI_REGISTRY_KEY_DIFFERS");
                row.put("stage", "VERIFIED");
                receipt.put("inspected_position_count", observations.size());
            }
            require(observations.size() == EXPECTED.size(), "INCOMPLETE_POSITION_SET");
            receipt.put("stage", "COMPLETED");
            receipt.put("result", "PASS");
        } catch (Throwable failure) {
            rejected = failure;
            receipt.put("result", "FAIL");
            receipt.put("error_type", failure.getClass().getName());
            receipt.put("error", boundedMessage(failure));
        }
        receipt.put("completed_at_utc", Instant.now().toString());
        receipt.put("elapsed_millis", (System.nanoTime() - startedNanos) / 1_000_000L);
        try {
            publishAtomically(receipt);
            getLogger().info("POI695_RECOVERY_RESULT result=" + receipt.get("result")
                    + " phase=" + phase + " runId=" + runId + " enableId=" + enableId
                    + " receipt=plugins/Poi695RecoveryProbe/recovery-" + phase + ".json");
        } catch (Throwable failure) {
            getLogger().log(Level.SEVERE, "POI695_RECOVERY_RECEIPT_FAILURE phase=" + phase
                    + " runId=" + runId, failure);
        }
        if (rejected != null) {
            getLogger().log(Level.SEVERE, "POI695_RECOVERY_FAIL phase=" + phase + " runId=" + runId, rejected);
        }
    }

    private static List<Map<String, Object>> pluginInventory() {
        Plugin[] plugins = Bukkit.getPluginManager().getPlugins();
        require(plugins.length <= 128, "PLUGIN_INVENTORY_BOUND_EXCEEDED");
        Arrays.sort(plugins, Comparator.comparing(p -> p.getPluginMeta().getName()));
        List<Map<String, Object>> inventory = new ArrayList<>();
        for (Plugin plugin : plugins) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("name", plugin.getPluginMeta().getName());
            row.put("version", plugin.getPluginMeta().getVersion());
            row.put("enabled", plugin.isEnabled());
            inventory.add(row);
        }
        return inventory;
    }

    private static Map<String, String> blockProperties(BlockState state) {
        Map<String, String> properties = new TreeMap<>();
        require(state.getProperties().size() <= 32, "BLOCK_PROPERTY_BOUND_EXCEEDED");
        for (Property<?> property : state.getProperties()) {
            require(properties.put(property.getName(), propertyValue(state, property)) == null,
                    "DUPLICATE_BLOCK_PROPERTY");
        }
        return properties;
    }

    private static <T extends Comparable<T>> String propertyValue(BlockState state, Property<T> property) {
        return property.getName(state.getValue(property));
    }

    private void publishAtomically(Map<String, Object> receipt) throws IOException {
        byte[] encoded = (JSON.toJson(receipt) + "\n").getBytes(StandardCharsets.UTF_8);
        require(encoded.length <= MAX_RECEIPT_BYTES, "RECEIPT_BOUND_EXCEEDED");
        require(!Files.exists(receiptPath, LinkOption.NOFOLLOW_LINKS), "REFUSE_EXISTING_RECEIPT");
        Path temporary = Files.createTempFile(receiptPath.getParent(), ".recovery-" + phase + "-", ".tmp");
        try {
            try (FileChannel file = FileChannel.open(temporary, StandardOpenOption.WRITE)) {
                ByteBuffer buffer = ByteBuffer.wrap(encoded);
                while (buffer.hasRemaining()) {
                    file.write(buffer);
                }
                file.force(true);
            }
            // Same-directory atomic publication; no non-atomic fallback or receipt overwrite.
            require(!Files.exists(receiptPath, LinkOption.NOFOLLOW_LINKS), "REFUSE_EXISTING_RECEIPT");
            Files.move(temporary, receiptPath, StandardCopyOption.ATOMIC_MOVE);
        } finally {
            Files.deleteIfExists(temporary);
        }
    }

    private static String boundedMessage(Throwable failure) {
        String message = String.valueOf(failure.getMessage());
        return message.length() <= 2048 ? message : message.substring(0, 2048);
    }

    private static void require(boolean condition, String reason) {
        if (!condition) {
            throw new IllegalStateException(reason);
        }
    }
}
