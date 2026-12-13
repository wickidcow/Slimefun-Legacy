package io.github.thebusybiscuit.slimefun4.core.services.stability;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.xzavier0722.mc.plugin.slimefun4.storage.controller.SlimefunBlockData;
import me.mrCookieSlime.Slimefun.api.inventory.BlockMenu;
import org.junit.jupiter.api.Test;

class TestNumericIe2StorageGuard {

    @Test
    void positiveReserveRequiresSameUnlockedMenuBalanceAndVoidPolicy() {
        SlimefunBlockData data = mock(SlimefunBlockData.class);
        BlockMenu menu = mock(BlockMenu.class);
        when(data.getBlockMenu()).thenReturn(menu);
        when(data.getData("stored_amount")).thenReturn("17");
        when(data.getData("void_excess")).thenReturn("false");
        assertTrue(ResourcePackDoctorService.matchesIe2StorageSettings(data, menu, "17", "false"));

        when(menu.locked()).thenReturn(true);
        assertFalse(ResourcePackDoctorService.matchesIe2StorageSettings(data, menu, "17", "false"));
        when(menu.locked()).thenReturn(false);

        when(data.getData("void_excess")).thenReturn("true");
        assertFalse(ResourcePackDoctorService.matchesIe2StorageSettings(data, menu, "17", "false"));
        when(data.getData("void_excess")).thenReturn("false");

        when(data.getData("stored_amount")).thenReturn("18");
        assertFalse(ResourcePackDoctorService.matchesIe2StorageSettings(data, menu, "17", "false"));
        when(data.getData("stored_amount")).thenReturn("17");

        when(data.getBlockMenu()).thenReturn(mock(BlockMenu.class));
        assertFalse(ResourcePackDoctorService.matchesIe2StorageSettings(data, menu, "17", "false"));
    }

    @Test
    void zeroReservePreservesAbsenceAsDistinctFromExplicitPolicy() {
        SlimefunBlockData data = mock(SlimefunBlockData.class);
        BlockMenu menu = mock(BlockMenu.class);
        when(data.getBlockMenu()).thenReturn(menu);
        when(data.getData("stored_amount")).thenReturn("0");
        assertTrue(ResourcePackDoctorService.matchesIe2StorageSettings(data, menu, "0", null));
        assertFalse(ResourcePackDoctorService.matchesIe2StorageSettings(data, menu, "0", "false"));

        when(data.getData("void_excess")).thenReturn("false");
        assertFalse(ResourcePackDoctorService.matchesIe2StorageSettings(data, menu, "0", null));
        assertTrue(ResourcePackDoctorService.matchesIe2StorageSettings(data, menu, "0", "false"));

        assertFalse(ResourcePackDoctorService.matchesIe2StorageSettings(null, menu, "0", "false"));
        assertFalse(ResourcePackDoctorService.matchesIe2StorageSettings(data, null, "0", "false"));
        when(data.getData("stored_amount")).thenReturn(null);
        assertFalse(ResourcePackDoctorService.matchesIe2StorageSettings(data, menu, "0", "false"));
    }
}
