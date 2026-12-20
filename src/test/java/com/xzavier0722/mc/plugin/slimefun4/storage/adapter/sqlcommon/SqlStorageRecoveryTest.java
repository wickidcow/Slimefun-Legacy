package com.xzavier0722.mc.plugin.slimefun4.storage.adapter.sqlcommon;

import static org.junit.jupiter.api.Assertions.*;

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
}
