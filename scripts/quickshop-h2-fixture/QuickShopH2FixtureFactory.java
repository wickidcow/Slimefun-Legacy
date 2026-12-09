import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Statement;
import java.util.HexFormat;
import java.util.Set;
import java.util.zip.ZipFile;

/** Creates only bounded synthetic test stores from the independently pinned stopped empty ZIP. */
public final class QuickShopH2FixtureFactory {
    private static final String TEMPLATE_SHA256 = "ef831800368dacaf31d92259a8dbb65850d681e86476db2ed6de81ee5e9187e8";
    private static final String STORE_SHA256 = "52f910534e063a4c10ec35aba6b0c92553fddcedf80cf46af4bbcab3db74075c";
    private static final Set<String> CASES = Set.of(
            "nonempty", "missing_parent", "missing_data", "missing_unmapped_data", "duplicate_mapping",
            "invalid_id", "invalid_provider", "wrong_version", "missing_version", "unknown_column",
            "unknown_table", "wrong_primary_key", "missing_index", "bigint_precision", "extra_constraint",
            "parent_bound", "mapped_bound", "output_bound");

    private QuickShopH2FixtureFactory() {}

    public static void main(String[] args) {
        int exit = 2;
        try {
            require(args.length == 3 && CASES.contains(args[1]));
            Path template = Path.of(args[0]).toAbsolutePath().normalize();
            Path destination = Path.of(args[2]).toAbsolutePath().normalize();
            require(destination.toString().matches("/[A-Za-z0-9_./+\\-]+") && !Files.exists(destination));
            byte[] archive = Files.readAllBytes(template);
            require(archive.length == 61560 && hash(archive).equals(TEMPLATE_SHA256));
            Files.createDirectory(destination);
            try (ZipFile zip = new ZipFile(template.toFile())) {
                require(zip.size() == 1);
                var entry = zip.getEntry("shops.mv.db");
                require(entry != null && entry.getSize() == 61440);
                try (InputStream input = zip.getInputStream(entry)) {
                    byte[] data = input.readNBytes(61441);
                    require(data.length == 61440 && hash(data).equals(STORE_SHA256));
                    Files.write(destination.resolve("shops.mv.db"), data, java.nio.file.StandardOpenOption.CREATE_NEW);
                }
            }
            // The only writable database opened by this test factory is the just-created synthetic copy.
            String url = "jdbc:h2:file:" + destination.resolve("shops")
                    + ";MODE=MYSQL;IFEXISTS=TRUE;AUTO_SERVER=FALSE;TRACE_LEVEL_FILE=0;TRACE_LEVEL_SYSTEM_OUT=0";
            try (Connection connection = DriverManager.getConnection(url);
                    Statement sql = connection.createStatement()) {
                connection.setAutoCommit(false);
                sql.setQueryTimeout(10);
                String scenario = args[1];
                if (scenario.equals("parent_bound") || scenario.equals("mapped_bound")
                        || scenario.equals("output_bound")) {
                    insertData(sql, "7", scenario.equals("output_bound") ? "v".repeat(255) : "vanilla");
                    int count = scenario.equals("output_bound") ? 70_000 : 100_001;
                    int parentCount = scenario.equals("mapped_bound") ? 100_000 : count;
                    sql.execute("INSERT INTO SHOPS (ID, DATA) SELECT X, 7 FROM SYSTEM_RANGE(1, " + parentCount + ")");
                    if (!scenario.equals("parent_bound")) {
                        String world = scenario.equals("output_bound") ? "w".repeat(255) : "world";
                        sql.execute("INSERT INTO SHOP_MAP (SHOP, WORLD, X, Y, Z) SELECT "
                                + (scenario.equals("mapped_bound")
                                        ? "CASE WHEN X = 100001 THEN 100000 ELSE X END" : "X")
                                + ", '" + world
                                + "', X, 64, 0 FROM SYSTEM_RANGE(1, " + count + ")");
                    }
                } else {
                    seed(sql);
                    switch (scenario) {
                        case "nonempty" -> { }
                        case "missing_parent" -> sql.execute(
                                "INSERT INTO SHOP_MAP (SHOP, WORLD, X, Y, Z) VALUES (5, 'world', 5, 64, 0)");
                        case "missing_data" -> sql.execute("DELETE FROM DATA WHERE ID = 9");
                        case "missing_unmapped_data" -> sql.execute("UPDATE SHOPS SET DATA = 13 WHERE ID = 4");
                        case "duplicate_mapping" -> sql.execute(
                                "INSERT INTO SHOP_MAP (SHOP, WORLD, X, Y, Z) VALUES (1, 'world', 999, 64, 0)");
                        case "invalid_id" -> sql.execute("INSERT INTO SHOPS (ID, DATA) VALUES (-1, 7)");
                        case "invalid_provider" -> sql.execute("UPDATE DATA SET INV_WRAPPER = '' WHERE ID = 7");
                        case "wrong_version" -> sql.execute(
                                "UPDATE METADATA SET \"VALUE\" = '22' WHERE \"KEY\" = 'database_version'");
                        case "missing_version" -> sql.execute(
                                "DELETE FROM METADATA WHERE \"KEY\" = 'database_version'");
                        case "unknown_column" -> sql.execute("ALTER TABLE SHOPS ADD COLUMN UNEXPECTED INTEGER");
                        case "unknown_table" -> sql.execute("CREATE TABLE EXTRA_TABLE (ID INTEGER)");
                        case "wrong_primary_key" -> sql.execute("ALTER TABLE SHOP_MAP DROP PRIMARY KEY");
                        case "missing_index" -> sql.execute("DROP INDEX IDX_QS_SHOPS_DATA");
                        case "bigint_precision" -> {
                            sql.execute("ALTER TABLE SHOPS ALTER COLUMN ID BIGINT");
                            sql.execute("INSERT INTO SHOPS (ID, DATA) VALUES (9007199254740993, 7)");
                        }
                        case "extra_constraint" -> sql.execute("ALTER TABLE SHOPS ADD CHECK (DATA > 0)");
                        default -> throw new IllegalArgumentException("Unsupported fixture");
                    }
                }
                connection.commit();
            }
            require(hash(Files.readAllBytes(template)).equals(TEMPLATE_SHA256));
            System.out.println("{\"status\":\"SYNTHETIC_FIXTURE_CREATED\"}");
            exit = 0;
        } catch (Exception | LinkageError failure) {
            System.out.println("{\"status\":\"SYNTHETIC_FIXTURE_REFUSED\"}");
        }
        System.exit(exit);
    }

    private static void seed(Statement sql) throws Exception {
        insertData(sql, "7", "vanilla");
        insertData(sql, "9", "custom-provider");
        insertData(sql, "2147483647", "vanilla");
        sql.execute("INSERT INTO SHOPS (ID, DATA) VALUES (1, 7), (2, 7), (3, 9), (4, 7), (2147483647, 2147483647)");
        sql.execute("INSERT INTO SHOP_MAP (SHOP, WORLD, X, Y, Z) VALUES "
                + "(1, 'world', 1, 64, 0), (2, 'world', 2, 64, 0), (3, 'other-world', 3, 64, 0),"
                + " (2147483647, 'world', 4, 64, 0)");
    }

    private static void insertData(Statement sql, String id, String provider) throws Exception {
        // All strings originate from the fixed benign fixture cases above, never caller SQL or owner data.
        sql.execute("INSERT INTO DATA (ID, OWNER, TYPE, ITEM, PRICE, UNLIMITED, HOLOGRAM, INV_WRAPPER, "
                + "INV_SYMBOL_LINK, ENCODED, CREATE_TIME) VALUES (" + id + ", 'fixture-owner', 0, 'fixture-item',"
                + " 1, FALSE, FALSE, '" + provider + "', 'fixture-link', 'fixture-encoded',"
                + " TIMESTAMP '2026-12-09 00:00:00')");
    }

    private static String hash(byte[] bytes) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
    }

    private static void require(boolean condition) {
        if (!condition) throw new IllegalArgumentException("Fixture refused");
    }
}
