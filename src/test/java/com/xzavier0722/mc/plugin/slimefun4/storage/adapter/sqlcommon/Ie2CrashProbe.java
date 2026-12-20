package com.xzavier0722.mc.plugin.slimefun4.storage.adapter.sqlcommon;

import com.xzavier0722.mc.plugin.slimefun4.storage.adapter.StorageUnitStore.Save;
import java.sql.DriverManager;
import java.util.HashMap;
import java.util.Map;

/** Child JVM for an abrupt stop on either side of the actual JDBC commit. */
public final class Ie2CrashProbe {
    private Ie2CrashProbe() {}

    static Save transfer() {
        var slots = new HashMap<Integer, byte[]>();
        slots.put(10, null);
        slots.put(16, new byte[] {64});
        return new Save(
                "w%_;1:2:3",
                "w%_;0:0", "IE_STORAGE_UNIT_1", Map.of("stored_amount", "715", "void_excess", "true"), slots);
    }

    static Save quantumTransfer() {
        var slots = new HashMap<Integer, byte[]>();
        slots.put(1, null);
        slots.put(7, new byte[] {64});
        return new Save(
                "w%_;1:2:3",
                "w%_;0:0",
                "NTW_QUANTUM_STORAGE_14",
                Map.of("stored_amount", "5000000715", "void_excess", "true", "custom_max_amount", "6600000000"),
                slots);
    }

    public static void main(String[] args) throws Exception {
        Class.forName("org.sqlite.JDBC");
        try (var db = DriverManager.getConnection("jdbc:sqlite:" + args[0])) {
            var interrupted = QuantumCrashProbe.atCommit(
                    db,
                    () -> {
                        if (args[1].equals("before")) Runtime.getRuntime().halt(23);
                    },
                    () -> Runtime.getRuntime().halt(24));
            SqlStorageUnit.execute(interrupted, "x_", args[2].equals("quantum") ? quantumTransfer() : transfer());
        }
        throw new AssertionError("Commit not reached");
    }
}
