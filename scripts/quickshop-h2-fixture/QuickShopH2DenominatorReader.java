import java.io.BufferedOutputStream;
import java.io.FilterOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.io.OutputStreamWriter;
import java.io.Writer;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.zip.CRC32;
import java.util.zip.ZipFile;

/** Fixed-profile producer for trusted stopped test fixtures; not an isolation boundary or live-store tool. */
public final class QuickShopH2DenominatorReader {
    private static final String DRIVER_SHA256 = "d623cdc0f61d218cf549a8d09f1c391ff91096116b22e2475475fce4fbe72bd0";
    private static final String COLUMN_SHA256 = "f84e9a6006b7efaaeb3e1428392ceb4da229084ffbceb0963dce7ac91391d733";
    private static final String FORMAT = "hikari-6.3.0.4-h2-schema21-projection-v1";
    private static final int MAX_ROWS = 100_000;
    private static final int MAX_OUTPUT = 32 * 1024 * 1024;
    private static final long MAX_STORE = 256L * 1024 * 1024;
    private static final Set<String> TABLES = Set.of(
            "DATA", "EXTERNAL_CACHE", "LOG_CHANGES", "LOG_OTHERS", "LOG_PURCHASE", "LOG_TRANSACTION",
            "MESSAGE", "METADATA", "PLAYERS", "SHOPS", "SHOP_MAP", "TAGS");
    private static final Map<String, Object> REPORT = new LinkedHashMap<>();
    private static String stage = "INPUT";

    private QuickShopH2DenominatorReader() {}

    public static void main(String[] args) {
        int exit = 2;
        REPORT.put("format", "hikari-h2-fixture-producer-receipt-v1");
        REPORT.put("scope", "TRUSTED_STOPPED_FIXTURE_ONLY");
        REPORT.put("os_isolation_guarantee", false);
        REPORT.put("epoch_verified", false);
        REPORT.put("migration_verified", false);
        REPORT.put("total_coverage", "UNVERIFIED");
        try {
            require(args.length == 2 && digestArgument(args[0]) && digestArgument(args[1]), "INPUT");
            Path snapshot = Path.of("snapshot.zip").toAbsolutePath().normalize();
            require(snapshot.toString().matches("/[A-Za-z0-9_./+\\-]+"), "PATH_PROFILE");
            inspectZip(snapshot, args[0], args[1]);
            Class<?> driver = Class.forName("org.h2.Driver");
            Path jar = Path.of(driver.getProtectionDomain().getCodeSource().getLocation().toURI());
            require(hashFile(jar, 3_000_000).equals(DRIVER_SHA256), "DRIVER_IDENTITY");
            REPORT.put("driver_sha256", DRIVER_SHA256);
            REPORT.put("snapshot_sha256", args[0]);
            REPORT.put("source_sha256", args[1]);
            String url = "jdbc:h2:zip:" + snapshot + "!/shops"
                    + ";MODE=MYSQL;IFEXISTS=TRUE;ACCESS_MODE_DATA=r;AUTO_SERVER=FALSE"
                    + ";TRACE_LEVEL_FILE=0;TRACE_LEVEL_SYSTEM_OUT=0";
            stage = "CONNECTION";
            DriverManager.setLoginTimeout(5);
            try (Connection connection = DriverManager.getConnection(url)) {
                DatabaseMetaData metadata = connection.getMetaData();
                require(connection.getAutoCommit() && connection.isReadOnly(), "READ_ONLY");
                require("H2".equals(metadata.getDatabaseProductName())
                        && "2.1.214 (2022-06-13)".equals(metadata.getDriverVersion())
                        && "2.1.214 (2022-06-13)".equals(metadata.getDatabaseProductVersion()), "ENGINE_PROFILE");
                REPORT.put("driver_version", metadata.getDriverVersion());
                REPORT.put("engine_version", metadata.getDatabaseProductVersion());
                REPORT.put("read_only_before", true);
                stage = "CATALOG";
                require("MySQL".equals(scalar(connection,
                        "SELECT SETTING_VALUE FROM INFORMATION_SCHEMA.SETTINGS"
                                + " WHERE SETTING_NAME = 'MODE' FETCH FIRST 2 ROWS ONLY")), "MODE");
                inspectCatalog(connection);
                stage = "SCHEMA_VERSION";
                require("21".equals(scalar(connection,
                        "SELECT SUBSTRING(\"VALUE\", 1, 32) FROM \"PUBLIC\".\"METADATA\""
                                + " WHERE \"KEY\" = 'database_version' FETCH FIRST 2 ROWS ONLY")), "SCHEMA_VERSION");
                REPORT.put("schema_version", "21");
                stage = "PROJECTION";
                project(connection);
                require(connection.isReadOnly(), "READ_ONLY");
                REPORT.put("read_only_after", true);
            }
            stage = "POST_CLOSE_IDENTITY";
            inspectZip(snapshot, args[0], args[1]);
            Files.move(Path.of("projection.pending.json"), Path.of("projection.json"),
                    StandardCopyOption.ATOMIC_MOVE);
            REPORT.put("projection_sha256", hashFile(Path.of("projection.json"), MAX_OUTPUT));
            REPORT.put("projection_bytes", Files.size(Path.of("projection.json")));
            REPORT.put("status", "FIXTURE_PRODUCER_PASS");
            exit = 0;
        } catch (Exception | LinkageError failure) {
            REPORT.put("status", "FIXTURE_PRODUCER_REFUSED");
            REPORT.put("stage", stage);
            REPORT.put("reason", failure instanceof Refusal refusal ? refusal.code
                    : failure instanceof OutputLimit ? "OUTPUT_BOUND" : "READER_FAILURE");
            // No SQL text, records, identifiers, paths, credentials or raw exception messages.
        }
        System.out.println(json(REPORT));
        System.exit(exit);
    }

    private static void inspectCatalog(Connection connection) throws Exception {
        DatabaseMetaData meta = connection.getMetaData();
        require("SHOPS".equals(connection.getCatalog()), "CATALOG_NAME");
        Set<String> schemas = new HashSet<>();
        try (ResultSet rows = meta.getSchemas()) {
            while (rows.next()) {
                require(schemas.size() < 8 && schemas.add(text(rows.getString("TABLE_SCHEM"), 255)), "SCHEMAS");
            }
        }
        require(schemas.equals(Set.of("INFORMATION_SCHEMA", "PUBLIC")), "SCHEMAS");
        Set<String> tables = new HashSet<>();
        String tableQuery = "SELECT TABLE_NAME, TABLE_TYPE, STORAGE_TYPE, TABLE_CLASS, COMMIT_ACTION"
                + " FROM INFORMATION_SCHEMA.TABLES WHERE TABLE_SCHEMA = 'PUBLIC' FETCH FIRST 65 ROWS ONLY";
        try (Statement query = statement(connection); ResultSet rows = query.executeQuery(tableQuery)) {
            while (rows.next()) {
                require(tables.size() < 64 && tables.add(text(rows.getString(1), 255)), "TABLES");
                require("BASE TABLE".equals(rows.getString(2)) && "CACHED".equals(rows.getString(3))
                        && "org.h2.mvstore.db.MVTable".equals(rows.getString(4)) && rows.getString(5) == null,
                        "TABLE_IMPLEMENTATION");
            }
        }
        require(tables.equals(TABLES), "TABLES");
        for (String[] object : List.of(new String[] {"ROUTINES", "ROUTINE_SCHEMA"},
                new String[] {"TRIGGERS", "TRIGGER_SCHEMA"}, new String[] {"DOMAINS", "DOMAIN_SCHEMA"},
                new String[] {"SYNONYMS", "SYNONYM_SCHEMA"}, new String[] {"CONSTANTS", "CONSTANT_SCHEMA"},
                new String[] {"SEQUENCES", "SEQUENCE_SCHEMA"})) {
            try (Statement query = statement(connection); ResultSet rows = query.executeQuery(
                    "SELECT 1 FROM INFORMATION_SCHEMA." + object[0] + " WHERE " + object[1]
                            + " = 'PUBLIC' FETCH FIRST 1 ROWS ONLY")) {
                require(!rows.next(), "UNSUPPORTED_SCHEMA_OBJECT");
            }
        }
        Map<String, Object> observed = new TreeMap<>();
        Map<String, Object> indexes = new TreeMap<>();
        for (String table : List.of("DATA", "SHOPS", "SHOP_MAP", "METADATA")) {
            String constraintQuery = "SELECT CONSTRAINT_TYPE FROM INFORMATION_SCHEMA.TABLE_CONSTRAINTS"
                    + " WHERE TABLE_SCHEMA = 'PUBLIC' AND TABLE_NAME = '" + table + "' FETCH FIRST 9 ROWS ONLY";
            require("PRIMARY KEY".equals(scalar(connection, constraintQuery)), "CONSTRAINT_PROFILE");
            Map<String, Object> columns = new TreeMap<>();
            try (ResultSet rows = meta.getColumns("SHOPS", "PUBLIC", table, "%")) {
                while (rows.next()) {
                    require(columns.size() < 64, "COLUMN_BOUND");
                    Map<String, Object> column = new LinkedHashMap<>();
                    column.put("jdbc_type", rows.getInt("DATA_TYPE"));
                    column.put("type_name", text(rows.getString("TYPE_NAME"), 255));
                    column.put("size", rows.getInt("COLUMN_SIZE"));
                    column.put("nullable", rows.getInt("NULLABLE"));
                    column.put("auto_increment", text(rows.getString("IS_AUTOINCREMENT"), 16));
                    column.put("generated", text(rows.getString("IS_GENERATEDCOLUMN"), 16));
                    require(columns.put(text(rows.getString("COLUMN_NAME"), 255), column) == null, "COLUMNS");
                }
            }
            List<String> expectedPrimary = switch (table) {
                case "SHOP_MAP" -> List.of("WORLD", "X", "Y", "Z");
                case "METADATA" -> List.of("KEY");
                default -> List.of("ID");
            };
            Map<Integer, String> primary = new TreeMap<>();
            try (ResultSet rows = meta.getPrimaryKeys("SHOPS", "PUBLIC", table)) {
                while (rows.next()) {
                    int position = rows.getInt("KEY_SEQ");
                    require(position > 0 && position <= 8 && primary.size() < 8
                            && primary.put(position, text(rows.getString("COLUMN_NAME"), 255)) == null, "PRIMARY_KEY");
                }
            }
            require(new ArrayList<>(primary.values()).equals(expectedPrimary), "PRIMARY_KEY");
            for (int i = 1; i <= primary.size(); i++) require(primary.containsKey(i), "PRIMARY_KEY");
            Map<String, Object> tableMetadata = new LinkedHashMap<>();
            tableMetadata.put("columns", columns);
            tableMetadata.put("primary_key", new ArrayList<>(primary.values()));
            observed.put(table, tableMetadata);
            indexes.put(table, inspectIndexes(meta, table, expectedPrimary));
        }
        String fingerprint = hash(json(observed).getBytes(StandardCharsets.UTF_8));
        REPORT.put("required_columns_primary_sha256", fingerprint);
        require(fingerprint.equals(COLUMN_SHA256), "COLUMN_PROFILE");
        REPORT.put("index_shape", indexes);
        REPORT.put("index_shape_sha256", hash(json(indexes).getBytes(StandardCharsets.UTF_8)));
        REPORT.put("catalog", "SHOPS");
        REPORT.put("active_mode", "MySQL");
        REPORT.put("table_implementation", "CACHED:org.h2.mvstore.db.MVTable");
    }

    private static List<String> inspectIndexes(DatabaseMetaData meta, String table, List<String> primary)
            throws Exception {
        Map<String, TreeMap<Integer, String>> columns = new TreeMap<>();
        Map<String, Boolean> unique = new HashMap<>();
        int count = 0;
        try (ResultSet rows = meta.getIndexInfo("SHOPS", "PUBLIC", table, false, true)) {
            while (rows.next()) {
                require(++count <= 32 && rows.getShort("TYPE") == DatabaseMetaData.tableIndexOther, "INDEX_PROFILE");
                String name = text(rows.getString("INDEX_NAME"), 255);
                boolean isUnique = !rows.getBoolean("NON_UNIQUE");
                Boolean previous = unique.putIfAbsent(name, isUnique);
                require(previous == null || previous == isUnique, "INDEX_PROFILE");
                int ordinal = rows.getInt("ORDINAL_POSITION");
                require(ordinal > 0 && ordinal <= 8 && "A".equals(rows.getString("ASC_OR_DESC"))
                        && rows.getString("FILTER_CONDITION") == null, "INDEX_PROFILE");
                require(columns.computeIfAbsent(name, ignored -> new TreeMap<>())
                        .put(ordinal, text(rows.getString("COLUMN_NAME"), 255)) == null, "INDEX_PROFILE");
            }
        }
        List<String> shape = new ArrayList<>();
        for (Map.Entry<String, TreeMap<Integer, String>> index : columns.entrySet()) {
            var values = index.getValue();
            for (int i = 1; i <= values.size(); i++) require(values.containsKey(i), "INDEX_PROFILE");
            boolean isUnique = unique.get(index.getKey());
            List<String> names = new ArrayList<>(values.values());
            if (isUnique) require(names.equals(primary), "INDEX_PROFILE");
            else require(index.getKey().equals(switch (table) {
                case "DATA" -> "IDX_QS_DATA_OWNER";
                case "SHOPS" -> "IDX_QS_SHOPS_DATA";
                case "SHOP_MAP" -> "IDX_QS_SHOP_MAP_SHOP";
                default -> "";
            }), "INDEX_PROFILE");
            shape.add((isUnique ? "UNIQUE:" : "NONUNIQUE:") + String.join(",", names));
        }
        shape.sort(String::compareTo);
        List<String> expected = new ArrayList<>();
        expected.add("UNIQUE:" + String.join(",", primary));
        switch (table) {
            case "DATA" -> expected.add("NONUNIQUE:OWNER");
            case "SHOPS" -> expected.add("NONUNIQUE:DATA");
            case "SHOP_MAP" -> expected.add("NONUNIQUE:SHOP");
            default -> { }
        }
        expected.sort(String::compareTo);
        require(shape.equals(expected), "INDEX_PROFILE");
        return shape;
    }

    private static void project(Connection connection) throws Exception {
        Map<String, String> parents = new HashMap<>();
        Map<String, String> providers = new HashMap<>();
        Set<String> mapped = new HashSet<>();
        String parentQuery = "SELECT S.\"ID\", S.\"DATA\", D.\"ID\", SUBSTRING(D.\"INV_WRAPPER\", 1, 256)"
                + " FROM \"PUBLIC\".\"SHOPS\" S LEFT JOIN \"PUBLIC\".\"DATA\" D ON D.\"ID\" = S.\"DATA\""
                + " ORDER BY S.\"ID\" FETCH FIRST 100001 ROWS ONLY";
        String mappedQuery = "SELECT M.\"SHOP\", SUBSTRING(M.\"WORLD\", 1, 256), S.\"ID\", D.\"ID\","
                + " SUBSTRING(D.\"INV_WRAPPER\", 1, 256) FROM \"PUBLIC\".\"SHOP_MAP\" M"
                + " LEFT JOIN \"PUBLIC\".\"SHOPS\" S ON S.\"ID\" = M.\"SHOP\""
                + " LEFT JOIN \"PUBLIC\".\"DATA\" D ON D.\"ID\" = S.\"DATA\""
                + " ORDER BY M.\"SHOP\" FETCH FIRST 100001 ROWS ONLY";
        try (Writer out = new OutputStreamWriter(new BoundedOutput(new BufferedOutputStream(Files.newOutputStream(
                Path.of("projection.pending.json"), StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE))),
                StandardCharsets.UTF_8)) {
            out.write("{\"format\":" + json(FORMAT) + ",\"parents\":[");
            try (Statement query = statement(connection); ResultSet rows = query.executeQuery(parentQuery)) {
                while (rows.next()) {
                    require(parents.size() < MAX_ROWS, "PARENT_ROW_BOUND");
                    String sid = id(rows, 1), pointer = id(rows, 2);
                    require(pointer.equals(id(rows, 3)), "MISSING_DATA_ROW");
                    String provider = key(rows.getString(4));
                    require(parents.putIfAbsent(sid, pointer) == null, "DUPLICATE_PARENT");
                    String old = providers.putIfAbsent(pointer, provider);
                    require(old == null || old.equals(provider), "CONTRADICTORY_DATA_ROW");
                    if (parents.size() > 1) out.write(',');
                    out.write(json(List.of(sid, pointer)));
                }
            }
            out.write("],\"mapped\":[");
            try (Statement query = statement(connection); ResultSet rows = query.executeQuery(mappedQuery)) {
                while (rows.next()) {
                    require(mapped.size() < MAX_ROWS, "MAPPED_ROW_BOUND");
                    String sid = id(rows, 1), world = key(rows.getString(2));
                    String parent = id(rows, 3), pointer = id(rows, 4), provider = key(rows.getString(5));
                    require(mapped.add(sid), "DUPLICATE_MAPPING");
                    require(sid.equals(parent) && pointer.equals(parents.get(sid)), "CONTRADICTORY_PARENT_ROW");
                    require(provider.equals(providers.get(pointer)), "CONTRADICTORY_DATA_ROW");
                    if (mapped.size() > 1) out.write(',');
                    out.write(json(List.of(sid, world, parent, pointer, provider)));
                }
            }
            out.write("]}\n");
        }
        REPORT.put("parent_rows", parents.size());
        REPORT.put("mapped_rows", mapped.size());
    }

    private static String id(ResultSet rows, int column) throws Exception {
        BigDecimal value = rows.getBigDecimal(column);
        require(value != null, "MISSING_PARENT_OR_DATA_ROW");
        final long number;
        try { number = value.longValueExact(); }
        catch (ArithmeticException invalid) { throw new Refusal("INVALID_ID"); }
        require(number > 0, "INVALID_ID");
        return Long.toString(number);
    }

    private static String key(String value) throws Refusal {
        require(value != null && !value.isEmpty() && value.codePointCount(0, value.length()) <= 255, "INVALID_KEY");
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            require(c != 0, "INVALID_KEY");
            if (Character.isHighSurrogate(c)) {
                require(i + 1 < value.length() && Character.isLowSurrogate(value.charAt(++i)), "INVALID_KEY");
            } else require(!Character.isLowSurrogate(c), "INVALID_KEY");
        }
        return value;
    }

    private static Statement statement(Connection connection) throws SQLException {
        Statement statement = connection.createStatement(ResultSet.TYPE_FORWARD_ONLY, ResultSet.CONCUR_READ_ONLY);
        statement.setQueryTimeout(5);
        statement.setMaxRows(MAX_ROWS + 1);
        return statement;
    }

    private static String scalar(Connection connection, String sql) throws Exception {
        try (Statement statement = statement(connection); ResultSet rows = statement.executeQuery(sql)) {
            require(rows.next(), "MISSING_SCALAR");
            String value = text(rows.getString(1), 255);
            require(!rows.next(), "CONTRADICTORY_SCALAR");
            return value;
        }
    }

    private static void inspectZip(Path path, String archiveHash, String sourceHash) throws Exception {
        require(Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)
                && Files.size(path) <= MAX_STORE + 12288, "SNAPSHOT_PROFILE");
        require(hashFile(path, MAX_STORE + 12288).equals(archiveHash), "SNAPSHOT_IDENTITY");
        try (ZipFile zip = new ZipFile(path.toFile())) {
            require(zip.size() == 1, "SNAPSHOT_PROFILE");
            var entry = zip.getEntry("shops.mv.db");
            require(entry != null && !entry.isDirectory() && entry.getMethod() == 0
                    && entry.getSize() > 0 && entry.getSize() <= MAX_STORE
                    && entry.getCompressedSize() == entry.getSize(), "SNAPSHOT_PROFILE");
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            CRC32 crc = new CRC32();
            long size = 0;
            try (var input = zip.getInputStream(entry)) {
                byte[] buffer = new byte[64 * 1024];
                int count;
                while ((count = input.read(buffer)) != -1) {
                    size += count;
                    require(size <= MAX_STORE, "SNAPSHOT_BOUND");
                    digest.update(buffer, 0, count);
                    crc.update(buffer, 0, count);
                }
            }
            require(size == entry.getSize() && crc.getValue() == entry.getCrc()
                    && HexFormat.of().formatHex(digest.digest()).equals(sourceHash), "SNAPSHOT_PAYLOAD");
        }
    }

    private static String hashFile(Path path, long limit) throws Exception {
        require(Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS) && Files.size(path) <= limit, "FILE_BOUND");
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        long size = 0;
        try (var input = Files.newInputStream(path)) {
            byte[] buffer = new byte[64 * 1024];
            int count;
            while ((count = input.read(buffer)) != -1) {
                size += count;
                require(size <= limit, "FILE_BOUND");
                digest.update(buffer, 0, count);
            }
        }
        return HexFormat.of().formatHex(digest.digest());
    }

    private static String hash(byte[] bytes) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
    }

    private static boolean digestArgument(String value) { return value.matches("[0-9a-f]{64}"); }
    private static String text(String value, int maximum) throws Refusal {
        require(value != null && value.length() <= maximum, "METADATA_STRING");
        return value;
    }
    private static void require(boolean condition, String code) throws Refusal {
        if (!condition) throw new Refusal(code);
    }

    private static final class Refusal extends Exception {
        private static final long serialVersionUID = 1L;
        private final String code;
        private Refusal(String code) { this.code = code; }
    }

    private static final class BoundedOutput extends FilterOutputStream {
        private long size;
        private BoundedOutput(OutputStream output) { super(output); }
        @Override public void write(int value) throws IOException {
            if (++size > MAX_OUTPUT) throw new OutputLimit();
            out.write(value);
        }
        @Override public void write(byte[] bytes, int offset, int length) throws IOException {
            if ((size += length) > MAX_OUTPUT) throw new OutputLimit();
            out.write(bytes, offset, length);
        }
    }

    private static final class OutputLimit extends IOException {
        private static final long serialVersionUID = 1L;
    }

    private static String json(Object value) {
        if (value == null) return "null";
        if (value instanceof Number || value instanceof Boolean) return value.toString();
        if (value instanceof Map<?, ?> map) {
            List<String> entries = new ArrayList<>();
            map.forEach((key, item) -> entries.add(json(String.valueOf(key)) + ":" + json(item)));
            return "{" + String.join(",", entries) + "}";
        }
        if (value instanceof Iterable<?> items) {
            List<String> entries = new ArrayList<>();
            items.forEach(item -> entries.add(json(item)));
            return "[" + String.join(",", entries) + "]";
        }
        String string = value.toString();
        StringBuilder out = new StringBuilder("\"");
        for (int i = 0; i < string.length(); i++) {
            char c = string.charAt(i);
            switch (c) {
                case '"' -> out.append("\\\"");
                case '\\' -> out.append("\\\\");
                case '\n' -> out.append("\\n");
                case '\r' -> out.append("\\r");
                case '\t' -> out.append("\\t");
                default -> {
                    if (c < 0x20) out.append(String.format("\\u%04x", (int) c));
                    else out.append(c);
                }
            }
        }
        return out.append('"').toString();
    }
}
