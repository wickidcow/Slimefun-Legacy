package io.github.thebusybiscuit.slimefun4.core.services.stability;

import static org.junit.jupiter.api.Assertions.*;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class TestNetworksItemUpdate {
    @TempDir
    Path root;

    private final NetworksDrawerSession.Registration owner =
            new NetworksDrawerSession.Registration(null, grant -> fail(), true);

    private NumericPackRefreshPlan plan(int model) throws IOException {
        return NumericPackRefreshPlan.load().forConfiguredModels(Map.of("COPPER_WIRE", model));
    }

    @Test
    void itemAndNumericGrantsCannotBeConfused() {
        assertFalse(new NetworksDrawerGrant("id", () -> true, System::nanoTime).isItemUpdate());
        assertTrue(new NetworksDrawerGrant("id", () -> true, System::nanoTime, true).isItemUpdate());
    }

    @Test
    void itemRecoveryRequiresOriginalBuildMapReceiptAndJournal() throws Exception {
        Path marker = root.resolve("networks-drawers.pending");
        Path rp = root.resolve("resource-pack-doctor.yml");
        Files.writeString(rp, "preserved");
        var plan = plan(42);
        var items = new NetworksItemUpdate(root, plan, "A");
        Path directory = items.checkpoint(root, marker, false);
        var session = new NetworksDrawerSession(owner, plan, directory, marker, items);
        session.arm();
        assertEquals("preserved", Files.readString(rp));
        assertEquals("preserved", Files.readString(directory.resolve("resource-pack-doctor.yml")));
        assertThrows(IOException.class, () -> session.retire());
        assertThrows(IOException.class, () -> items.checkpoint(root, marker, false));
        assertThrows(IOException.class, () -> new NetworksItemUpdate(root, plan, "B").checkpoint(root, marker, true));
        assertThrows(
                IOException.class, () -> new NetworksItemUpdate(root, plan(43), "A").checkpoint(root, marker, true));
        var restart = new NetworksItemUpdate(root, plan, "A");
        assertEquals(directory, restart.checkpoint(root, marker, true));
        var resumed = new NetworksDrawerSession(owner, plan, directory, marker, restart);
        resumed.armRecovery();
        resumed.requireArmed();
        Files.writeString(directory.resolve("networks-items.sha256"), "changed");
        assertThrows(IOException.class, resumed::requireArmed);
        assertThrows(IOException.class, session::armRecovery);
        assertEquals(items.marker(directory), Files.readString(marker));
    }

    @Test
    void numericOnlyOwnersAndForeignMarkersNeverAdmitItemRecovery() throws Exception {
        var plan = plan(42);
        var items = new NetworksItemUpdate(root, plan, "A");
        Path marker = root.resolve("networks-drawers.pending");
        Path dir = items.checkpoint(root, marker, false);
        var oldOwner = new NetworksDrawerSession.Registration(null, grant -> fail());
        assertThrows(
                IllegalArgumentException.class, () -> new NetworksDrawerSession(oldOwner, plan, dir, marker, items));
        var session = new NetworksDrawerSession(owner, plan, dir, marker, items);
        assertThrows(IOException.class, session::armRecovery);
        assertTrue(Files.notExists(marker));
        Files.writeString(dir.resolve("numeric-refresh.sha256"), plan.fingerprint());
        var numeric = new NetworksDrawerSession(owner, plan, dir, marker, "sync");
        numeric.arm();
        assertThrows(IOException.class, () -> items.checkpoint(root, marker, true));
        assertThrows(IOException.class, session::armRecovery);
        numeric.requireArmed();
        Files.writeString(marker, items.marker(dir));
        assertThrows(IOException.class, numeric::requireRecovery);
        Files.writeString(marker, items.marker(dir) + "trailing");
        assertThrows(IOException.class, () -> items.checkpoint(root, marker, true));
    }

    @Test
    void malformedCheckpointIdentityReturnsARecoveryErrorAndPreservesTheMarker() throws IOException {
        var items = new NetworksItemUpdate(root, plan(42), "A");
        Path marker = root.resolve("networks-drawers.pending");
        for (String name : List.of("0".repeat(36), "-".repeat(36), "123456789-123-1234-1234-123456789abc")) {
            String damaged = "drawer-items-v1:" + name + ":" + "0".repeat(64);
            Files.writeString(marker, damaged);
            var failure = assertThrows(IOException.class, () -> items.checkpoint(root, marker, true));
            assertTrue(failure.getMessage().contains("/sf doctor rp status"));
            assertThrows(IOException.class, () -> items.checkpoint(root, marker, false));
            assertEquals(damaged, Files.readString(marker));
            assertTrue(Files.notExists(root.resolve("backups")));
        }
    }

    @Test
    void unpairedServerCannotCreateCheckpoints() {
        var service = new ResourcePackDoctorService(null, null);
        for (var args : List.of(
                new String[] {"doctor", "update", "networks"},
                new String[] {"doctor", "update", "networks", "resume"})) {
            var output = new ArrayList<String>();
            service.serverUpdate(args, output::add);
            assertTrue(output.getFirst().contains("No paired Networks"));
            assertFalse(service.isSweepActive());
        }
    }
}
