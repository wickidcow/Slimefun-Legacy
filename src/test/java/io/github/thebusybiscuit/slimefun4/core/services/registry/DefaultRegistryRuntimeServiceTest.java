package io.github.thebusybiscuit.slimefun4.core.services.registry;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import io.github.thebusybiscuit.slimefun4.api.SlimefunAddon;
import io.github.thebusybiscuit.slimefun4.api.items.ItemGroup;
import io.github.thebusybiscuit.slimefun4.api.items.SlimefunItem;
import io.github.thebusybiscuit.slimefun4.api.registry.RegistryRuntimeService;
import io.github.thebusybiscuit.slimefun4.core.SlimefunRegistry;
import java.util.List;
import me.mrCookieSlime.Slimefun.Objects.handlers.BlockTicker;
import org.bukkit.plugin.java.JavaPlugin;
import org.junit.jupiter.api.Test;

class DefaultRegistryRuntimeServiceTest {
    @Test
    void startupReportsOnlyTheFirstCompletedPassWithoutReadingItems() {
        var registry = mock(SlimefunRegistry.class);
        var service = new DefaultRegistryRuntimeService(registry);
        assertTrue(service.getStartupTimings().isEmpty());
        service.recordStartup(100L, 2_000_100L, 5_000_000_100L, 5_001_700_100L);
        service.recordStartup(1L, 2L, 3L, 4L);
        assertEquals(
                new DefaultRegistryRuntimeService.StartupTimings(2, 4998, 1),
                service.getStartupTimings().orElseThrow());
        assertTrue(
                new DefaultRegistryRuntimeService(registry).getStartupTimings().isEmpty());
        verifyNoInteractions(registry);
    }

    private static SlimefunAddon owner(String name) {
        var plugin = mock(JavaPlugin.class, RETURNS_DEEP_STUBS);
        when(plugin.getName()).thenReturn(name);
        when(plugin.getPluginMeta().getVersion()).thenReturn("1");
        var owner = mock(SlimefunAddon.class);
        when(owner.getJavaPlugin()).thenReturn(plugin);
        return owner;
    }

    @Test
    void doctorCountsEachItemOnceAndRetainsUnownedAndGroupOnlyEntries() {
        var registry = mock(SlimefunRegistry.class);
        var service = new DefaultRegistryRuntimeService(registry);
        var owner = owner("Zones");
        var first = mock(SlimefunItem.class);
        var second = mock(SlimefunItem.class);
        var unowned = mock(SlimefunItem.class);
        var group = mock(ItemGroup.class);
        var extra = mock(ItemGroup.class);
        when(first.getAddon()).thenReturn(owner);
        when(second.getAddon()).thenReturn(owner);
        when(unowned.getAddon()).thenThrow(new IllegalStateException("owner unavailable"));
        when(second.isDisabled()).thenReturn(true);
        when(unowned.isDisabled()).thenReturn(true);
        var ticker = mock(BlockTicker.class);
        when(first.getBlockTicker()).thenReturn(ticker);
        var groupOnly = owner("Alpha");
        var alias = owner("zones");
        when(group.getAddon()).thenReturn(groupOnly);
        when(extra.getAddon()).thenReturn(alias);
        when(registry.getAllSlimefunItems()).thenReturn(List.of(first));
        service.markInitialRegistrationFinalized();
        when(registry.getAllSlimefunItems()).thenReturn(List.of(first, second, unowned));
        when(registry.getEnabledSlimefunItems()).thenReturn(List.of(first));
        when(registry.getAllItemGroups()).thenReturn(List.of(group, extra));
        clearInvocations(registry);

        var report = service.getReport();
        assertEquals(3, report.summary().getTotalItems());
        assertEquals(2, report.summary().getRuntimeRegisteredItems());
        assertEquals(1, report.summary().getEnabledItems());
        assertEquals(2, report.summary().getDisabledItems());
        assertEquals(2, report.summary().getRepresentedPlugins());
        assertEquals(2, report.addons().size());
        assertEquals("Alpha", report.addons().getFirst().getPluginName());
        assertEquals(0, report.addons().getFirst().getTotalItems());
        var zones = report.addons().getLast();
        assertEquals("Zones", zones.getPluginName());
        assertEquals(1, zones.getItemGroups());
        assertEquals(2, zones.getTotalItems());
        assertEquals(1, zones.getDisabledItems());
        assertEquals(1, zones.getEnabledItems());
        assertEquals(1, zones.getTickingItems());
        assertThrows(UnsupportedOperationException.class, () -> report.addons().clear());
        verify(registry).getAllSlimefunItems();
        verify(registry, never()).getDisabledSlimefunItems();
        verify(first).isDisabled();
        verify(second).isDisabled();
        verify(unowned).isDisabled();
        verify(first).getAddon();
        verify(second).getAddon();
        verify(unowned).getAddon();
    }

    @Test
    void totalsRemainLiveWithoutBuildingAddonDetails() {
        var registry = mock(SlimefunRegistry.class);
        var service = new DefaultRegistryRuntimeService(registry);
        var item = mock(SlimefunItem.class);
        var owner = owner("Example");
        var plugin = owner.getJavaPlugin();
        clearInvocations(plugin);
        when(item.getAddon()).thenReturn(owner);
        when(registry.getAllSlimefunItems()).thenReturn(List.of(item));
        assertEquals(1, service.getSnapshot().getRepresentedPlugins());
        when(item.isDisabled()).thenReturn(true);
        assertEquals(1, service.getSnapshot().getDisabledItems());
        verify(item, never()).getBlockTicker();
        verify(plugin, never()).getPluginMeta();
        verify(registry, never()).getDisabledSlimefunItems();
    }

    @Test
    void olderProvidersCanStillSupplySeparateViews() {
        var service = mock(RegistryRuntimeService.class, CALLS_REAL_METHODS);
        var snapshot = new DefaultRegistryRuntimeService(mock(SlimefunRegistry.class)).getSnapshot();
        when(service.getSnapshot()).thenReturn(snapshot);
        var report = service.getReport();
        assertSame(snapshot, report.summary());
        assertTrue(report.addons().isEmpty());
    }
}
