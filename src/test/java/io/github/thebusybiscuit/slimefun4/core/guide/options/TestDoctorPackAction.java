package io.github.thebusybiscuit.slimefun4.core.guide.options;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.file.Path;
import org.junit.jupiter.api.Test;

class TestDoctorPackAction {
    private static final Path SAVED = Path.of("first");
    private static final Path REPLACEMENT = Path.of("second");

    @Test
    void bindsTheIntendedNumericOperation() {
        assertEquals("slimefun doctor rp sync confirm", DoctorPackAction.SYNC.command);
        assertEquals("slimefun doctor rp refresh confirm", DoctorPackAction.REFRESH.command);
        assertEquals("slimefun doctor rp live confirm", DoctorPackAction.LIVE.command);
        assertEquals("slimefun doctor rp off", DoctorPackAction.OFF.command);
        assertEquals("sync", DoctorPackAction.SYNC.numericOperation());
        assertEquals("refresh", DoctorPackAction.REFRESH.numericOperation());
        assertNull(DoctorPackAction.LIVE.numericOperation());
        assertNull(DoctorPackAction.OFF.numericOperation());
        for (var action : new DoctorPackAction[] {DoctorPackAction.SYNC, DoctorPackAction.REFRESH}) {
            assertTrue(action.canConfirm(null, null, false, true, false, false));
            assertFalse(action.canConfirm(null, null, true, true, false, false));
        }
    }

    @Test
    void staleConfirmationsCannotSwitchCheckpoints() {
        for (var action : DoctorPackAction.values()) {
            boolean active = action == DoctorPackAction.OFF;
            assertTrue(action.canConfirm(SAVED, SAVED, false, true, true, active));
            assertFalse(action.canConfirm(SAVED, REPLACEMENT, false, true, true, active));
            assertFalse(action.canConfirm(null, SAVED, false, true, true, active));
            assertFalse(action.canConfirm(SAVED, null, false, true, true, active));
        }
    }

    @Test
    void numericAdmissionCanBecomeUnavailableWithoutChangingTheBackup() {
        for (var action : new DoctorPackAction[] {DoctorPackAction.SYNC, DoctorPackAction.REFRESH}) {
            assertTrue(action.canConfirm(SAVED, SAVED, false, true, false, false));
            assertFalse(action.canConfirm(SAVED, SAVED, false, false, true, false));
            assertFalse(action.canConfirm(null, null, false, false, false, false));
        }
    }

    @Test
    void liveRequiresAReadyCheckpointButOffRemainsAvailableDuringWork() {
        assertFalse(DoctorPackAction.LIVE.canConfirm(null, null, false, true, true, false));
        assertFalse(DoctorPackAction.LIVE.canConfirm(SAVED, SAVED, false, true, false, false));
        assertFalse(DoctorPackAction.LIVE.canConfirm(SAVED, SAVED, true, true, true, false));
        assertFalse(DoctorPackAction.LIVE.canConfirm(SAVED, SAVED, false, true, true, true));
        assertTrue(DoctorPackAction.LIVE.canConfirm(SAVED, SAVED, false, false, true, false));
        assertFalse(DoctorPackAction.OFF.canConfirm(SAVED, SAVED, false, true, true, false));
        assertTrue(DoctorPackAction.OFF.canConfirm(SAVED, SAVED, true, false, false, true));
    }
}
