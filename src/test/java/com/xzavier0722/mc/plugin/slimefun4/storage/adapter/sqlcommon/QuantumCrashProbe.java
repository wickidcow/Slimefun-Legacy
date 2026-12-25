package com.xzavier0722.mc.plugin.slimefun4.storage.adapter.sqlcommon;

import com.xzavier0722.mc.plugin.slimefun4.storage.adapter.QuantumDisplayStore.Change;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.DriverManager;

/** Only launched in a disposable JVM with a temporary SQLite file. */
public final class QuantumCrashProbe {
    private QuantumCrashProbe() {}

    static Change change() {
        return new Change(
                "w%_;1:2:3",
                "w%_;0:0",
                "NTW_QUANTUM_STORAGE_1",
                "43",
                "false",
                "256",
                new byte[] {1, 0, -1},
                new byte[] {2, 0, -1},
                new byte[] {3, 0, -1});
    }

    static Connection atCommit(Connection connection, Runnable before, Runnable after) {
        return (Connection) Proxy.newProxyInstance(
                Connection.class.getClassLoader(), new Class<?>[] {Connection.class}, (proxy, method, parameters) -> {
                    try {
                        if (method.getName().equals("commit")) before.run();
                        Object result = method.invoke(connection, parameters);
                        if (method.getName().equals("commit")) after.run();
                        return result;
                    } catch (InvocationTargetException failure) {
                        throw failure.getCause();
                    }
                });
    }

    public static void main(String[] args) throws Exception {
        Class.forName("org.sqlite.JDBC");
        try (var db = DriverManager.getConnection("jdbc:sqlite:" + args[0]);
                var sql = db.createStatement()) {
            sql.execute("PRAGMA synchronous=NORMAL");
            var interrupted = atCommit(
                    db,
                    () -> {
                        if (args[1].equals("before")) Runtime.getRuntime().halt(23);
                    },
                    () -> Runtime.getRuntime().halt(24));
            SqlQuantumDisplay.execute(interrupted, "x_", change());
        }
        throw new AssertionError("Commit not reached");
    }
}
