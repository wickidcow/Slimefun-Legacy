package com.xzavier0722.mc.plugin.slimefun4.storage.adapter.sqlcommon;

import static org.junit.jupiter.api.Assertions.*;

import com.xzavier0722.mc.plugin.slimefun4.storage.adapter.StorageRecoveryReader;
import com.xzavier0722.mc.plugin.slimefun4.storage.adapter.StorageRecoveryReader.SlotKind;
import com.xzavier0722.mc.plugin.slimefun4.storage.common.DataType;
import java.nio.charset.StandardCharsets;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.Base64;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class SqlStorageRecoveryTest {
    @Test
    void structuralScanCatchesDamagedEmptyProfilesAndInteriorFractionalSlots() throws Exception {
        try (var db = DriverManager.getConnection("jdbc:sqlite::memory:");
                var sql = db.createStatement()) {
            sql.execute("CREATE TABLE player_profile(p_uuid TEXT)");
            sql.execute("CREATE TABLE player_backpack(b_id TEXT,p_uuid TEXT,b_size INTEGER)");
            sql.execute("CREATE TABLE backpack_inventory(b_id TEXT,i_slot INTEGER,i_item BLOB)");
            String owner = UUID.randomUUID().toString();
            String twin = UUID.randomUUID().toString();
            String conflict = UUID.randomUUID().toString();
            String lost = UUID.randomUUID().toString();
            String grid = UUID.randomUUID().toString();
            sql.execute("INSERT INTO player_profile VALUES ('" + owner + "'),('" + twin + "'),('" + twin + "')");
            sql.execute("INSERT INTO player_backpack VALUES ('" + conflict + "','" + owner + "',9),('" + conflict
                    + "','" + owner + "',9),('" + lost + "','" + twin + "',9),('" + grid + "','" + owner + "',9),('"
                    + UUID.randomUUID() + "','" + owner + "',54)");
            for (String slot : java.util.List.of("0", "3.5", "8")) {
                sql.execute("INSERT INTO backpack_inventory VALUES ('" + grid + "'," + slot + ",x'01')");
            }
            sql.execute("PRAGMA query_only=ON");
            var report = SqlStorageRecovery.inspect(db, "", DataType.PLAYER_PROFILE, false);
            assertEquals(4, report.checked());
            assertEquals(3, report.flagged(), report.toString());
            assertTrue(report.examples().contains("ambiguous backpack profile — " + conflict));
            assertTrue(report.examples().contains("missing or mismatched player profile — " + lost));
            assertTrue(report.examples().contains("invalid backpack slot number — " + grid));
        }
    }

    @Test
    void conflictingOwnersPreserveEachPhysicalSlotButProveNoStock() throws Exception {
        try (var db = DriverManager.getConnection("jdbc:sqlite::memory:");
                var sql = db.createStatement()) {
            sql.execute("CREATE TABLE t_block_record(loc TEXT,sf_id TEXT)");
            sql.execute("CREATE TABLE t_block_data(loc TEXT,data_key TEXT,data_val TEXT)");
            sql.execute("CREATE TABLE t_block_inventory(loc TEXT,i_slot INTEGER,i_item BLOB)");
            sql.execute("""
                    INSERT INTO t_block_record VALUES
                     ('same','NTW_QUANTUM_STORAGE_1'),('same','NTW_QUANTUM_STORAGE_1'),
                     ('tiers','IE_STORAGE_UNIT_1'),('tiers','IE_STORAGE_UNIT_2'),
                     ('mixed','IE_STORAGE_UNIT_1'),('mixed','NTW_QUANTUM_STORAGE_1'),
                     ('other','NTW_QUANTUM_STORAGE_0'),('other','UNRELATED'),
                     ('blank','IE_STORAGE_UNIT_1'),('blank',NULL),
                     ('valid','NTW_QUANTUM_STORAGE_1'),('ignored','UNRELATED')
                    """);
            sql.execute("INSERT INTO t_block_data SELECT DISTINCT loc,'stored_amount','3' FROM t_block_record");
            sql.execute("INSERT INTO t_block_data SELECT DISTINCT loc,'void_excess','false' FROM t_block_record");
            sql.execute("""
                    INSERT INTO t_block_inventory VALUES
                     ('same',4,x'01'),('same',7,x'02'),('tiers',10,x'03'),('tiers',13,x'04'),
                     ('mixed',1,x'05'),('mixed',4,x'06'),('mixed',13,x'07'),('mixed',16,x'08'),
                     ('other',4,x'09'),('blank',16,x'0A'),('valid',4,x'0B'),
                     ('same',16,x'0C'),('mixed',3,x'0D'),('ignored',4,x'0E')
                    """);
            sql.execute("PRAGMA query_only=ON");
            var slots = new java.util.ArrayList<Integer>();
            SqlStorageRecovery.readLinks(
                    db, "t_", DataType.BLOCK_STORAGE, false, new StorageRecoveryReader.LinkVisitor() {
                        public void profile(String id, String owner, int number) {
                            fail();
                        }

                        public void slot(String loc, int slot, SlotKind kind, long reserve, byte[] bytes) {
                            assertEquals(loc.equals("valid") ? 3 : -1, reserve, loc);
                            assertEquals(slot == 4 || slot == 13 ? SlotKind.DISPLAY : SlotKind.BUFFER, kind);
                            slots.add((int) bytes[0]);
                        }
                    });
            assertEquals(
                    java.util.stream.IntStream.rangeClosed(1, 11).boxed().toList(),
                    slots.stream().sorted().toList());
            var report = SqlStorageRecovery.inspect(db, "t_", DataType.BLOCK_STORAGE, false);
            assertEquals(6, report.checked());
            assertEquals(5, report.flagged());
            assertTrue(
                    report.examples().stream().allMatch(s -> s.contains("ambiguous storage owner")), report.toString());
        }
    }

    @Test
    void streamsOnlyBackpacksAndRealStorageSlotsWithIndependentDisplayBalances() throws Exception {
        try (var db = DriverManager.getConnection("jdbc:sqlite::memory:");
                var sql = db.createStatement()) {
            sql.execute("CREATE TABLE t_player_profile(p_uuid TEXT)");
            sql.execute("INSERT INTO t_player_profile VALUES ('owner')");
            sql.execute("CREATE TABLE t_player_backpack(b_id TEXT, p_uuid TEXT, b_num INTEGER, b_size INTEGER)");
            sql.execute("CREATE TABLE t_backpack_inventory(b_id TEXT,i_slot INTEGER,i_item BLOB)");
            sql.execute("CREATE TABLE t_block_record(loc TEXT, sf_id TEXT)");
            sql.execute("CREATE TABLE t_block_inventory(loc TEXT,i_slot INTEGER,i_item BLOB)");
            sql.execute("CREATE TABLE t_block_data(loc TEXT,data_key TEXT,data_val TEXT)");
            sql.execute("INSERT INTO t_player_backpack VALUES ('bag','owner',9,9)");
            sql.execute("INSERT INTO t_backpack_inventory VALUES ('bag',1,x'01'), ('orphan',2,zeroblob(1048577))");
            sql.execute(
                    "INSERT INTO t_block_record VALUES ('q','NTW_QUANTUM_STORAGE_14'), ('ie','IE_STORAGE_UNIT_1'), ('other','STONE')");
            sql.execute(
                    "INSERT INTO t_block_data VALUES ('q','stored_amount','NTAwMDAwMDAwMA=='),('q','void_excess','ZmFsc2U='),('ie','stored_amount','!')");
            sql.execute(
                    "INSERT INTO t_block_inventory VALUES ('q',4,x'02'),('q',7,x'03'),('q',13,x'04'),('ie',10,x'05'),('ie',13,x'06'),('ie',4,x'07'),('other',4,x'08')");
            sql.execute("PRAGMA query_only=ON");
            var rows = new java.util.ArrayList<String>();
            var visitor = new StorageRecoveryReader.LinkVisitor() {
                public void profile(String id, String owner, int number) {
                    rows.add(id + owner + number);
                }

                public void slot(String parent, int slot, SlotKind kind, long reserve, byte[] bytes) {
                    rows.add(parent + slot + kind + reserve + "-" + (bytes == null ? "none" : bytes[0]));
                }
            };
            SqlStorageRecovery.readLinks(db, "t_", DataType.PLAYER_PROFILE, false, visitor);
            SqlStorageRecovery.readLinks(db, "t_", DataType.BLOCK_STORAGE, true, visitor);
            assertEquals("bagowner9", rows.getFirst());
            assertEquals(7, rows.size());
            assertTrue(
                    rows.containsAll(java.util.List.of(
                            "bag1BACKPACK0-1",
                            "orphan2BACKPACK-1-none",
                            "q4DISPLAY5000000000-2",
                            "q7BUFFER0-3",
                            "ie10BUFFER0-5",
                            "ie13DISPLAY-1-6")),
                    rows.toString());
            assertThrows(
                    SQLException.class,
                    () -> SqlStorageRecovery.readLinks(db, "invalid;", DataType.PLAYER_PROFILE, false, visitor));
        }
    }

    @Test
    void checksPhysicalBuffersEvenWithoutAReserveAndDoesNotCountAmbiguousStock() throws Exception {
        try (var db = DriverManager.getConnection("jdbc:sqlite::memory:");
                var sql = db.createStatement()) {
            sql.execute("CREATE TABLE block_record(loc TEXT PRIMARY KEY,sf_id TEXT)");
            sql.execute("CREATE TABLE block_data(loc TEXT,data_key TEXT,data_val TEXT)");
            sql.execute("CREATE TABLE block_inventory(loc TEXT,i_slot INTEGER,i_item BLOB)");
            sql.execute("""
                    INSERT INTO block_record VALUES
                     ('q','NTW_QUANTUM_STORAGE_0'),('ie','IE_STORAGE_UNIT_1'),
                     ('dupe','NTW_QUANTUM_STORAGE_1'),('duplicate','IE_STORAGE_UNIT_2'),
                     ('empty','IE_STORAGE_UNIT_3'),('oversized','NTW_QUANTUM_STORAGE_2'),
                     ('null','NTW_QUANTUM_STORAGE_3')
                    """);
            sql.execute("""
                    INSERT INTO block_inventory VALUES
                     ('q',7,x'01'),('ie',10,x'01'),('ie',16,x'02'),
                     ('q',16,x''),('ie',7,NULL),
                     ('dupe',7,x'01'),('dupe',7,x'02'),
                     ('duplicate',10,x'03'),('duplicate',10,x'03'),
                     ('empty',16,x''),('oversized',1,zeroblob(1048577)),('null',7,NULL)
                    """);
            sql.execute("PRAGMA query_only=ON");
            var report = SqlStorageRecovery.inspect(db, "", DataType.BLOCK_STORAGE, false);
            assertEquals(7, report.checked());
            assertEquals(5, report.flagged(), report.toString());
            assertTrue(report.examples().stream().allMatch(row -> row.contains("buffer")));
            var checked = new java.util.ArrayList<String>();
            SqlStorageRecovery.readLinks(
                    db, "", DataType.BLOCK_STORAGE, false, new StorageRecoveryReader.LinkVisitor() {
                        public void profile(String id, String owner, int number) {
                            fail();
                        }

                        public void slot(String loc, int slot, SlotKind kind, long reserve, byte[] bytes) {
                            assertEquals(SlotKind.BUFFER, kind);
                            if (bytes == null) return;
                            assertEquals(loc.startsWith("dup") ? -1 : 0, reserve, loc);
                            checked.add(loc);
                        }
                    });
            assertEquals(7, checked.size());
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void flagsMalformedUnitsWithoutChangingOneByte(boolean encoded) throws Exception {
        try (var db = DriverManager.getConnection("jdbc:sqlite::memory:");
                var sql = db.createStatement()) {
            sql.execute("CREATE TABLE sf_block_record(loc TEXT PRIMARY KEY,sf_id TEXT)");
            sql.execute("CREATE TABLE sf_block_data(loc TEXT,data_key TEXT,data_val TEXT,PRIMARY KEY(loc,data_key))");
            sql.execute("CREATE TABLE sf_block_inventory(loc TEXT,i_slot INTEGER,i_item BLOB,PRIMARY KEY(loc,i_slot))");
            sql.execute(
                    "INSERT INTO sf_block_record VALUES ('a','NTW_QUANTUM_STORAGE_14'),('b','NTW_QUANTUM_STORAGE_0'),('c','IE_STORAGE_UNIT_1'),('d','IE_STORAGE_UNIT_2'),('e','NTW_QUANTUM_STORAGE_3'),('f','IE_STORAGE_UNIT_6'),('g','NTW_QUANTUM_STORAGE_15'),('h','STONE'),('i','IE_STORAGE_UNIT_3'),('j','NTW_QUANTUM_STORAGE_1'),('k','NTW_QUANTUM_STORAGE_9'),('l','NTW_QUANTUM_STORAGE_10'),('m','NTW_QUANTUM_STORAGE_8'),('n','IE_STORAGE_UNIT_2')");
            String[][] fields = {
                {"a", "5000000715", "true", "6000000000"},
                {"b", "65", "true"},
                {"c", "101", "false"},
                {"d", "6401", "true"},
                {"e", "40", "false", "39"},
                {"f", "1", "not-boolean"},
                {"i", "-1", "true"},
                {"j", "4096", "false"},
                {"k", "257", "false"},
                {"l", "1025", "false"},
                {"m", "2147483647", "false"},
                {"n", "715", "false"}
            };
            try (var put = db.prepareStatement("INSERT INTO sf_block_data VALUES (?,?,?)")) {
                for (var entry : fields) {
                    for (int i = 1; i < entry.length; i++) {
                        put.setString(1, entry[0]);
                        put.setString(2, new String[] {"", "stored_amount", "void_excess", "custom_max_amount"}[i]);
                        put.setString(
                                3,
                                encoded
                                        ? Base64.getEncoder().encodeToString(entry[i].getBytes(StandardCharsets.UTF_8))
                                        : entry[i]);
                        put.executeUpdate();
                    }
                }
            }
            sql.execute(
                    "INSERT INTO sf_block_inventory VALUES ('a',4,x'ABCD'),('c',16,x'30'),('f',13,x'0001'),('j',4,x'01'),('k',4,x'01'),('l',4,x'01'),('m',4,x'01'),('n',13,x'31')");
            sql.execute("PRAGMA query_only=ON");
            var result = SqlStorageRecovery.inspect(db, "sf_", DataType.BLOCK_STORAGE, encoded);
            assertEquals(12, result.checked());
            assertEquals(9, result.flagged());
            assertTrue(result.examples().stream().anyMatch(x -> x.contains("legacy IE2 display")));
            assertTrue(result.examples().stream().anyMatch(x -> x.contains("exceeds") && x.endsWith("STORAGE_9 k")));
            assertTrue(result.examples().stream().anyMatch(x -> x.contains("exceeds") && x.endsWith("STORAGE_10 l")));
            assertTrue(result.examples().stream().anyMatch(x -> x.contains("without display") && x.endsWith(" c")));
            assertTrue(result.examples().stream().noneMatch(x -> x.endsWith(" a")));
            assertThrows(
                    SQLException.class, () -> SqlStorageRecovery.inspect(db, "bad-", DataType.BLOCK_STORAGE, encoded));
        }
    }

    @Test
    void includesOrphanSlotsMissingPlayersAndInvalidSlotsWithoutInventingProfiles() throws Exception {
        try (var db = DriverManager.getConnection("jdbc:sqlite::memory:");
                var s = db.createStatement()) {
            s.execute("CREATE TABLE player_profile(p_uuid TEXT PRIMARY KEY)");
            s.execute("CREATE TABLE player_backpack(b_id TEXT PRIMARY KEY,p_uuid TEXT,b_size INTEGER)");
            s.execute("CREATE TABLE backpack_inventory(b_id TEXT,i_slot INTEGER,i_item BLOB,PRIMARY KEY(b_id,i_slot))");
            String owner = UUID.randomUUID().toString();
            String orphan = UUID.randomUUID().toString();
            String overflow = UUID.randomUUID().toString();
            s.execute("INSERT INTO player_profile VALUES('" + owner + "')");
            s.execute("INSERT INTO player_backpack VALUES('" + UUID.randomUUID() + "','" + owner + "',9),('" + overflow
                    + "','" + owner + "',9),('" + UUID.randomUUID() + "','" + UUID.randomUUID() + "',36)");
            s.execute("INSERT INTO backpack_inventory VALUES ('" + orphan + "',2,x'AB'),('" + orphan + "',8,x'CD'),('"
                    + overflow + "',9,x'EF')");
            s.execute("PRAGMA query_only=ON");
            var result = SqlStorageRecovery.inspect(db, "", DataType.PLAYER_PROFILE, false);
            assertEquals(4, result.checked());
            assertEquals(3, result.flagged());
            assertTrue(result.examples().stream().anyMatch(x -> x.contains(orphan) && x.contains("2 slots")));
            assertTrue(result.examples().stream().anyMatch(x -> x.contains("player profile")));
            assertTrue(result.examples().stream().anyMatch(x -> x.contains("outside")));
        }
    }

    @Test
    void rejectsImpossibleAndAmbiguousLedgersWithoutMultiplyingPhysicalBuffers() throws Exception {
        try (var db = DriverManager.getConnection("jdbc:sqlite::memory:");
                var sql = db.createStatement()) {
            sql.execute("CREATE TABLE block_record(loc TEXT, sf_id TEXT)");
            sql.execute("CREATE TABLE block_inventory(loc TEXT,i_slot INTEGER,i_item BLOB)");
            sql.execute("CREATE TABLE block_data(loc TEXT,data_key TEXT,data_val TEXT)");
            sql.execute(
                    "INSERT INTO block_record VALUES ('q','NTW_QUANTUM_STORAGE_0'),('ie','IE_STORAGE_UNIT_1'),('dup','NTW_QUANTUM_STORAGE_4'),('cap','NTW_QUANTUM_STORAGE_4')");
            sql.execute(
                    "INSERT INTO block_data VALUES ('q','stored_amount','65'),('ie','stored_amount','1025'),('dup','stored_amount','1'),('dup','stored_amount','1'),('cap','stored_amount','9'),('cap','custom_max_amount','8')");
            sql.execute(
                    "INSERT INTO block_inventory VALUES ('q',4,x'01'),('ie',13,x'01'),('dup',4,x'01'),('dup',1,x'01'),('cap',4,x'01')");
            sql.execute("INSERT INTO block_data SELECT loc,'void_excess','false' FROM block_record");
            sql.execute("PRAGMA query_only=ON");
            var rows = new java.util.HashSet<String>();
            SqlStorageRecovery.readLinks(
                    db, "", DataType.BLOCK_STORAGE, false, new StorageRecoveryReader.LinkVisitor() {
                        public void profile(String id, String owner, int number) {
                            fail();
                        }

                        public void slot(String parent, int slot, SlotKind kind, long reserve, byte[] bytes) {
                            assertTrue(rows.add(parent + slot));
                            assertEquals(kind == SlotKind.BUFFER ? 0 : -1, reserve);
                        }
                    });
            assertEquals(5, rows.size());
        }
    }

    @Test
    void damagedLedgerOrDuplicateTemplateCannotManufactureBackpackCopies() throws Exception {
        try (var db = DriverManager.getConnection("jdbc:sqlite::memory:");
                var sql = db.createStatement()) {
            sql.execute("CREATE TABLE block_record(loc TEXT,sf_id TEXT)");
            sql.execute("CREATE TABLE block_data(loc TEXT,data_key TEXT,data_val TEXT)");
            sql.execute("CREATE TABLE block_inventory(loc TEXT,i_slot INTEGER,i_item BLOB)");
            sql.execute("""
                    INSERT INTO block_record VALUES
                    ('ok','NTW_QUANTUM_STORAGE_0'),('okie','IE_STORAGE_UNIT_1'),
                    ('badvoid','IE_STORAGE_UNIT_2'),('missing','NTW_QUANTUM_STORAGE_2'),
                    ('multiple','NTW_QUANTUM_STORAGE_2'),('duplimit','NTW_QUANTUM_STORAGE_1'),
                    ('dupamount','IE_STORAGE_UNIT_2'),('nullcap','NTW_QUANTUM_STORAGE_3'),
                    ('dupdisplay','NTW_QUANTUM_STORAGE_2'),('empty','NTW_QUANTUM_STORAGE_3'),
                    ('oversize','NTW_QUANTUM_STORAGE_4')
                    """);
            sql.execute("INSERT INTO block_data SELECT loc,'stored_amount','2' FROM block_record");
            sql.execute("INSERT INTO block_data SELECT loc,'void_excess','false' FROM block_record "
                    + "WHERE loc NOT IN ('missing','badvoid')");
            sql.execute("""
                    INSERT INTO block_data VALUES ('badvoid','void_excess','TRUE'),
                    ('multiple','void_excess','false'),('duplimit','custom_max_amount','12'),
                    ('duplimit','custom_max_amount','12'),('dupamount','stored_amount','2'),
                    ('nullcap','custom_max_amount',NULL)
                    """);
            sql.execute("""
                    INSERT INTO block_inventory SELECT loc,
                      CASE WHEN sf_id LIKE 'IE%' THEN 13 ELSE 4 END,
                      CASE WHEN loc='oversize' THEN zeroblob(1048577) WHEN loc='empty' THEN x'' ELSE x'01' END
                      FROM block_record
                    """);
            sql.execute("INSERT INTO block_inventory VALUES ('dupdisplay',4,x'02'),('multiple',7,x'03')");
            sql.execute("PRAGMA query_only=ON");
            var rows = new java.util.ArrayList<String>();
            SqlStorageRecovery.readLinks(
                    db, "", DataType.BLOCK_STORAGE, false, new StorageRecoveryReader.LinkVisitor() {
                        public void profile(String id, String owner, int number) {
                            fail();
                        }

                        public void slot(String loc, int slot, SlotKind kind, long reserve, byte[] bytes) {
                            rows.add(loc + ":" + reserve);
                        }
                    });
            assertEquals(13, rows.size());
            assertTrue(rows.remove("ok:2"));
            assertTrue(rows.remove("okie:2"));
            assertTrue(rows.remove("multiple:0"));
            assertEquals(10, rows.size());
            assertTrue(rows.stream().allMatch(r -> r.endsWith(":-1")), rows.toString());
            var report = SqlStorageRecovery.inspect(db, "", DataType.BLOCK_STORAGE, false);
            assertEquals(11, report.checked());
            // The IE2 control has an intentionally opaque legacy payload. Only Quantum "ok" is clean.
            assertEquals(10, report.flagged(), report.toString());
        }
    }

    @Test
    void malformedProfileNumbersNeverAliasAnExistingLegacyBag() throws Exception {
        try (var db = DriverManager.getConnection("jdbc:sqlite::memory:");
                var sql = db.createStatement()) {
            sql.execute("CREATE TABLE player_profile(p_uuid TEXT)");
            sql.execute("CREATE TABLE player_backpack(b_id TEXT,p_uuid TEXT,b_num TEXT,b_size INTEGER)");
            sql.execute("CREATE TABLE backpack_inventory(b_id TEXT,i_slot INTEGER,i_item BLOB)");
            sql.execute("""
                    INSERT INTO player_backpack(b_id,p_uuid,b_num) VALUES ('ok','owner','7'),('wide','owner','4294967303'),
                     ('broken','owner','not-a-number'),('padded','owner','07'),('missing','owner',NULL)
                    """);
            sql.execute("INSERT INTO player_profile VALUES ('owner')");
            sql.execute("UPDATE player_backpack SET b_size=9");
            sql.execute("PRAGMA query_only=ON");
            var numbers = new java.util.HashMap<String, Integer>();
            SqlStorageRecovery.readLinks(
                    db, "", DataType.PLAYER_PROFILE, false, new StorageRecoveryReader.LinkVisitor() {
                        public void profile(String id, String owner, int number) {
                            numbers.put(id, number);
                        }

                        public void slot(String parent, int slot, SlotKind kind, long reserve, byte[] bytes) {
                            fail();
                        }
                    });
            assertEquals(java.util.Map.of("ok", 7, "wide", -1, "broken", -1, "padded", -1, "missing", -1), numbers);
        }
    }

    @Test
    void onlyUniqueOwnersAndValidSizesCanEstablishBackpackTargetsEvenWithoutSlots() throws Exception {
        try (var db = DriverManager.getConnection("jdbc:sqlite::memory:");
                var sql = db.createStatement()) {
            sql.execute("CREATE TABLE sf_player_profile(p_uuid TEXT COLLATE NOCASE)");
            sql.execute("CREATE TABLE sf_player_backpack(b_id TEXT,p_uuid TEXT,b_num INTEGER,b_size TEXT)");
            sql.execute("CREATE TABLE sf_backpack_inventory(b_id TEXT,i_slot INTEGER,i_item BLOB)");
            sql.execute("INSERT INTO sf_player_profile VALUES ('owner'),('duplicate'),('duplicate'),('UPPER')");
            sql.execute("""
                    INSERT INTO sf_player_backpack VALUES ('small','owner',1,'9'),('large','owner',2,'54'),
                       ('lost','absent',3,'9'),('ambiguous','duplicate',4,'9'),('case','upper',5,'9'),
                       ('odd','owner',6,'10'),('wide','owner',7,'4294967305'),('empty','owner',8,NULL)
                    """);
            sql.execute("PRAGMA query_only=ON");
            var numbers = new java.util.HashMap<String, Integer>();
            SqlStorageRecovery.readLinks(
                    db, "sf_", DataType.PLAYER_PROFILE, false, new StorageRecoveryReader.LinkVisitor() {
                        public void profile(String id, String owner, int number) {
                            assertNull(numbers.put(id, number), "owner join duplicated a profile");
                        }

                        public void slot(String parent, int slot, SlotKind kind, long reserve, byte[] bytes) {
                            fail();
                        }
                    });
            assertEquals(
                    java.util.Map.of(
                            "small",
                            1,
                            "large",
                            2,
                            "lost",
                            -1,
                            "ambiguous",
                            -1,
                            "case",
                            -1,
                            "odd",
                            -1,
                            "wide",
                            -1,
                            "empty",
                            -1),
                    numbers);
        }
    }

    @Test
    void untrustedBackpackSlotsStillStreamOnceEachButCannotEstablishStock() throws Exception {
        try (var db = DriverManager.getConnection("jdbc:sqlite::memory:");
                var sql = db.createStatement()) {
            sql.execute("CREATE TABLE player_profile(p_uuid TEXT)");
            sql.execute("CREATE TABLE player_backpack(b_id TEXT,p_uuid TEXT,b_num INTEGER,b_size INTEGER)");
            sql.execute("CREATE TABLE backpack_inventory(b_id TEXT,i_slot TEXT,i_item BLOB)");
            sql.execute("INSERT INTO player_profile VALUES ('owner')");
            sql.execute("""
                    INSERT INTO player_backpack VALUES ('bag','owner',1,9),('bad','owner',2,10),
                       ('twin','owner',3,9),('twin','owner',4,9),('lost','absent',5,9)
                    """);
            sql.execute("""
                    INSERT INTO backpack_inventory VALUES
                       ('bag','0',x'01'), ('bag','8',x'02'), ('bag','1',x'03'), ('bag','1',x'04'),
                       ('bag','9',x'05'), ('bag',NULL,x'06'), ('bag','4294967296',x'07'),
                       ('bag','02',x'08'), ('bad','0',x'09'), ('twin','1',x'0a'),
                       ('lost','0',x'0b'), ('orphan','0',x'0c')
                    """);
            sql.execute("PRAGMA query_only=ON");
            var rows = new java.util.HashMap<Integer, Long>();
            SqlStorageRecovery.readLinks(
                    db, "", DataType.PLAYER_PROFILE, false, new StorageRecoveryReader.LinkVisitor() {
                        public void profile(String id, String owner, int number) {}

                        public void slot(String parent, int slot, SlotKind kind, long reserve, byte[] bytes) {
                            assertEquals(SlotKind.BACKPACK, kind);
                            assertNull(rows.put((int) bytes[0], reserve), "row multiplied by profile join");
                        }
                    });
            assertEquals(12, rows.size());
            for (int i = 1; i <= 12; i++) assertEquals(i <= 2 ? 0L : -1L, rows.get(i), "item " + i);
        }
    }

    @Test
    void checksPayloadBoundsWithoutTreatingAnUnusedBackpackAsCorrupt() throws Exception {
        try (var db = DriverManager.getConnection("jdbc:sqlite::memory:");
                var sql = db.createStatement()) {
            sql.execute("CREATE TABLE player_profile(p_uuid TEXT PRIMARY KEY)");
            sql.execute("CREATE TABLE player_backpack(b_id TEXT PRIMARY KEY,p_uuid TEXT,b_size INTEGER)");
            sql.execute("CREATE TABLE backpack_inventory(b_id TEXT,i_slot INTEGER,i_item BLOB)");
            String owner = UUID.randomUUID().toString();
            sql.execute("INSERT INTO player_profile VALUES ('" + owner + "')");
            for (String bytes : java.util.List.of("NULL", "x''", "zeroblob(1048577)", "zeroblob(1048576)", "unused")) {
                String id = UUID.randomUUID().toString();
                sql.execute("INSERT INTO player_backpack VALUES ('" + id + "','" + owner + "',9)");
                if (!bytes.equals("unused")) {
                    sql.execute("INSERT INTO backpack_inventory VALUES ('" + id + "',0,x'01'),('" + id + "',8," + bytes
                            + ")");
                }
            }
            sql.execute("PRAGMA query_only=ON");
            var report = SqlStorageRecovery.inspect(db, "", DataType.PLAYER_PROFILE, false);
            assertEquals(5, report.checked());
            assertEquals(3, report.flagged(), report.toString());
            assertEquals(3, report.examples().size());
            assertTrue(
                    report.examples().stream().allMatch(line -> line.startsWith("empty or oversized backpack item")));
            assertEquals(report, SqlStorageRecovery.inspect(db, "", DataType.PLAYER_PROFILE, false));
        }
    }

    @Test
    void duplicateNullAndOverflowingSlotsAreNotHealthyBackpacks() throws Exception {
        try (var db = DriverManager.getConnection("jdbc:sqlite::memory:");
                var sql = db.createStatement()) {
            sql.execute("CREATE TABLE player_profile(p_uuid TEXT PRIMARY KEY)");
            sql.execute("CREATE TABLE player_backpack(b_id TEXT PRIMARY KEY,p_uuid TEXT,b_size INTEGER)");
            sql.execute("CREATE TABLE backpack_inventory(b_id TEXT,i_slot INTEGER,i_item BLOB)");
            String owner = UUID.randomUUID().toString();
            sql.execute("INSERT INTO player_profile VALUES ('" + owner + "')");
            for (String row : java.util.List.of("1,1", "NULL", "4294967296", "0", "empty", "size")) {
                String id = UUID.randomUUID().toString();
                long size = row.equals("size") ? 4294967305L : 9;
                sql.execute("INSERT INTO player_backpack VALUES ('" + id + "','" + owner + "'," + size + ")");
                if (size == 9 && !row.equals("empty")) {
                    for (String slot : row.split(","))
                        sql.execute("INSERT INTO backpack_inventory VALUES ('" + id + "'," + slot + ", x'01')");
                }
            }
            sql.execute("PRAGMA query_only=ON");
            var report = SqlStorageRecovery.inspect(db, "", DataType.PLAYER_PROFILE, false);
            assertEquals(6, report.checked());
            assertEquals(4, report.flagged(), report.toString());
        }
    }
}
