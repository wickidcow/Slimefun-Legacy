package io.github.thebusybiscuit.slimefun4.core.commands.subcommands;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.xzavier0722.mc.plugin.slimefun4.storage.controller.InventoryReadTestPlugin;
import io.github.thebusybiscuit.slimefun4.api.items.SlimefunItem;
import io.github.thebusybiscuit.slimefun4.core.SlimefunRegistry;
import io.github.thebusybiscuit.slimefun4.core.services.stability.ItemDoctorReport;
import io.github.thebusybiscuit.slimefun4.implementation.Slimefun;
import java.util.List;
import java.util.Map;
import org.bukkit.command.CommandSender;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockbukkit.mockbukkit.MockBukkit;
import org.mockito.ArgumentCaptor;

class TestDoctorLegacyIdCorrelation {

    private InventoryReadTestPlugin fixture;
    private SlimefunRegistry registry;

    @BeforeEach
    void setup() {
        fixture = new InventoryReadTestPlugin(MockBukkit.mock());
        registry = Slimefun.getRegistry();
    }

    @AfterEach
    void cleanup() {
        try {
            if (fixture != null) fixture.close();
        } finally {
            MockBukkit.unmock();
        }
    }

    @Test
    void itemAndBlockDiagnosticsResolveTheRegisteredTerminalTargetWithoutMutation() {
        registerChain();
        registerCurrent();
        var mappings = Map.copyOf(registry.getLegacySlimefunItemIds());
        var liveItems = Map.copyOf(registry.getSlimefunItemIds());

        String output = send(Map.of("OLD", 2L), List.of("OLD"), List.of());

        assertTrue(output.contains("[READY] OLD -> CURRENT"), output);
        assertTrue(output.contains("[BLOCK LEGACY] OLD -> CURRENT"), output);
        assertTrue(output.contains("ready 2 | target missing/changed/conflicting 0"), output);
        assertFalse(output.contains("TARGET MISSING"), output);
        assertEquals(mappings, registry.getLegacySlimefunItemIds());
        assertEquals(liveItems, registry.getSlimefunItemIds());
        assertFalse(registry.getSlimefunItemIds().containsKey("OLD"));
        assertFalse(registry.getSlimefunItemIds().containsKey("MIDDLE"));
    }

    @Test
    void registeredIntermediateDoesNotHideAMissingTerminalTarget() {
        registerChain();
        registry.getSlimefunItemIds().put("MIDDLE", mock(SlimefunItem.class));

        String output = send(Map.of("OLD", 2L), List.of("OLD"), List.of());

        assertTrue(output.contains("[TARGET MISSING] OLD -> CURRENT"), output);
        assertTrue(output.contains("[BLOCK TARGET MISSING] OLD -> CURRENT"), output);
        assertTrue(output.contains("ready 0 | target missing/changed/conflicting 2"), output);
        assertFalse(output.contains("[READY]"), output);
    }

    @Test
    void undeclaredOrRemovedMappingsAreNeverGuessedFromRegisteredItems() {
        registerCurrent();

        String output = send(Map.of("OLD", 2L), List.of("OLD"), List.of("UNMAPPED_OLD_ITEM"));

        assertTrue(output.contains("[TARGET MISSING] OLD"), output);
        assertTrue(output.contains("[NO DECLARED MAPPING] UNMAPPED_OLD_ITEM"), output);
        assertTrue(output.contains("ready 0 | target missing/changed/conflicting 2"), output);
        assertFalse(output.contains("[READY]"), output);
        assertFalse(output.contains("-> CURRENT"), output);
        assertTrue(registry.getLegacySlimefunItemIds().isEmpty());
    }

    @Test
    void invalidCycleCannotAppearReadyBecauseAnIntermediateItemIsRegistered() throws Exception {
        // Production registration already rejects cycles. Inject corrupt legacy
        // state to exercise the resolver's fail-closed diagnostic branch too.
        var field = SlimefunRegistry.class.getDeclaredField("legacySlimefunItemIds");
        field.setAccessible(true);
        @SuppressWarnings("unchecked")
        Map<String, String> aliases = (Map<String, String>) field.get(registry);
        aliases.put("OLD", "MIDDLE");
        aliases.put("MIDDLE", "OLD");
        registry.getSlimefunItemIds().put("MIDDLE", mock(SlimefunItem.class));
        var before = Map.copyOf(aliases);

        String output = send(Map.of("OLD", 2L), List.of("OLD"), List.of());

        assertTrue(output.contains("[TARGET MISSING] OLD"), output);
        assertTrue(output.contains("[BLOCK TARGET MISSING] OLD"), output);
        assertTrue(output.contains("ready 0 | target missing/changed/conflicting 2"), output);
        assertFalse(output.contains("[READY]"), output);
        assertEquals(before, registry.getLegacySlimefunItemIds());
    }

    @Test
    void directDeclaredMappingsRemainReady() {
        registry.registerLegacySlimefunItemId("OLD", "CURRENT");
        registerCurrent();

        String output = send(Map.of("OLD", 2L), List.of("OLD"), List.of());

        assertTrue(output.contains("[READY] OLD -> CURRENT"), output);
        assertTrue(output.contains("[BLOCK LEGACY] OLD -> CURRENT"), output);
        assertTrue(output.contains("ready 2 | target missing/changed/conflicting 0"), output);
    }

    @Test
    void conflictingLiveIdIsNeverReportedAsReady() {
        registerChain();
        registerCurrent();
        registry.getSlimefunItemIds().put("MIDDLE", mock(SlimefunItem.class));
        String output = send(Map.of("OLD", 2L), List.of("OLD"), List.of());
        assertTrue(output.contains("[ID CONFLICT] OLD -> CURRENT"), output);
        assertTrue(output.contains("[BLOCK ID CONFLICT] OLD -> CURRENT"), output);
        assertFalse(output.contains("[READY]"), output);
    }

    private void registerCurrent() {
        SlimefunItem current = mock(SlimefunItem.class);
        when(current.getId()).thenReturn("CURRENT");
        registry.getSlimefunItemIds().put("CURRENT", current);
    }

    private void registerChain() {
        registry.registerLegacySlimefunItemId("OLD", "MIDDLE");
        registry.registerLegacySlimefunItemId("MIDDLE", "CURRENT");
    }

    private String send(Map<String, Long> counts, List<String> blocks, List<String> unknownItems) {
        var report = mock(ItemDoctorReport.class);
        when(report.getLegacyMigrationCandidateCounts()).thenReturn(counts);
        when(report.getLegacyMigrationCandidates())
                .thenReturn(counts.values().stream().mapToLong(Long::longValue).sum());
        when(report.getLegacyBlockIdSamples()).thenReturn(blocks);
        when(report.getLegacyBlockIds()).thenReturn((long) blocks.size());
        when(report.getUnknownBlockIdSamples()).thenReturn(List.of());
        when(report.getUnknownIdSamples()).thenReturn(unknownItems);
        when(report.getUnknownIds()).thenReturn((long) unknownItems.size());
        var sender = mock(CommandSender.class);

        DoctorLegacyIdCorrelation.send(sender, report);

        var messages = ArgumentCaptor.forClass(String.class);
        verify(sender, atLeastOnce()).sendMessage(messages.capture());
        return String.join("\n", messages.getAllValues()).replaceAll("(?i)§[0-9A-FK-OR]", "");
    }
}
