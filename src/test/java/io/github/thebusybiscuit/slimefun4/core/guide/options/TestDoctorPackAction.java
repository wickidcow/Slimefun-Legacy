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
        for (var action : new DoctorPackAction[] {DoctorPackAction.SYNC, DoctorPackAction.REFRESH}) {
            assertTrue(action.canConfirm(null, null, false, false, false));
            assertFalse(action.canConfirm(null, null, true, false, false));
        }
    }

    @Test
    void staleConfirmationsCannotSwitchCheckpoints() {
        for (var action : DoctorPackAction.values()) {
            boolean active = action == DoctorPackAction.OFF;
            assertTrue(action.canConfirm(SAVED, SAVED, false, true, active));
            assertFalse(action.canConfirm(SAVED, REPLACEMENT, false, true, active));
            assertFalse(action.canConfirm(null, SAVED, false, true, active));
            assertFalse(action.canConfirm(SAVED, null, false, true, active));
        }
    }

    @Test
    void liveRequiresAReadyCheckpointButOffRemainsAvailableDuringWork() {
        assertFalse(DoctorPackAction.LIVE.canConfirm(null, null, false, true, false));
        assertFalse(DoctorPackAction.LIVE.canConfirm(SAVED, SAVED, false, false, false));
        assertFalse(DoctorPackAction.LIVE.canConfirm(SAVED, SAVED, true, true, false));
        assertFalse(DoctorPackAction.LIVE.canConfirm(SAVED, SAVED, false, true, true));
        assertFalse(DoctorPackAction.OFF.canConfirm(SAVED, SAVED, false, true, false));
        assertTrue(DoctorPackAction.OFF.canConfirm(SAVED, SAVED, true, false, true));
    }
}
