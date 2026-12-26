package io.github.thebusybiscuit.slimefun4.core.services.compatibility;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import io.github.thebusybiscuit.slimefun4.api.platform.PlatformCapability;
import io.github.thebusybiscuit.slimefun4.api.platform.PlatformFamily;
import org.bukkit.Server;
import org.junit.jupiter.api.Test;

class PlatformDetectionTest {
    @Test
    void derivesTheSchedulerAndFamilyFromOneCapabilitySet() throws ReflectiveOperationException {
        Server server = mock(Server.class);
        when(server.getName()).thenReturn("Purpur");
        when(server.getVersion()).thenReturn("Purpur 26.4.1");
        when(server.getMinecraftVersion()).thenReturn("26.4.1");
        var service = new DefaultPlatformCompatibilityService();
        var bridge = DefaultPlatformCompatibilityService.class.getMethod("initialize", Server.class, boolean.class);
        bridge.invoke(service, server, true);
        assertEquals(PlatformFamily.FOLIA, service.getProfile().getFamily());
        assertTrue(service.supports(PlatformCapability.REGION_OWNED_EXECUTION));

        service.initialize(server);
        boolean regionized = RuntimePlatformDetector.isRegionOwnedExecution();
        assertEquals(regionized, service.supports(PlatformCapability.REGION_OWNED_EXECUTION));
        assertEquals(
                regionized ? PlatformFamily.FOLIA : PlatformFamily.PURPUR,
                service.getProfile().getFamily());
        assertTrue(service.isMinecraftVersionAtLeast(26, 4, 1));
        assertFalse(service.isMinecraftVersionAtLeast(26, 4, 2));
    }
}
