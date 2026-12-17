package io.github.thebusybiscuit.slimefun4.core.services.stability;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.xzavier0722.mc.plugin.slimefun4.storage.common.DataScope;
import com.xzavier0722.mc.plugin.slimefun4.storage.controller.BlockIdStorageMaintenance;
import com.xzavier0722.mc.plugin.slimefun4.storage.controller.BlockIdStorageMaintenance.PersistedBlockIdentity;
import com.xzavier0722.mc.plugin.slimefun4.storage.controller.InventoryReadTestPlugin;
import com.xzavier0722.mc.plugin.slimefun4.storage.controller.PersistedBackpackItemStorageMaintenance;
import com.xzavier0722.mc.plugin.slimefun4.storage.controller.PersistedBackpackItemStorageMaintenance.BackpackItemRecord;
import com.xzavier0722.mc.plugin.slimefun4.storage.controller.PersistedItemStorageMaintenance;
import com.xzavier0722.mc.plugin.slimefun4.storage.controller.PersistedItemStorageMaintenance.PersistedItemRecord;
import com.xzavier0722.mc.plugin.slimefun4.storage.controller.PersistedItemStorageMaintenance.StoredItemValue;
import io.github.thebusybiscuit.slimefun4.api.diagnostics.LegacyBlockMigrationCandidate;
import io.github.thebusybiscuit.slimefun4.api.diagnostics.LegacyBlockMigrationProvider;
import io.github.thebusybiscuit.slimefun4.api.items.SlimefunItem;
import io.github.thebusybiscuit.slimefun4.core.SlimefunRegistry;
import io.github.thebusybiscuit.slimefun4.implementation.Slimefun;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.RegisteredServiceProvider;
import org.bukkit.plugin.ServicePriority;
import org.bukkit.plugin.java.JavaPlugin;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockbukkit.mockbukkit.MockBukkit;

class TestLegacyMigrationOwnership {
    private static final String OLD = "COBBLESTONE_GENERATOR";
    private static final String CURRENT = "IE_COBBLESTONE_GENERATOR";
    private final SlimefunRegistry registry = new SlimefunRegistry();

    private SlimefunItem register(String id) {
        var owner = mock(SlimefunItem.class);
        when(owner.getId()).thenReturn(id);
        registry.getSlimefunItemIds().put(id, owner);
        return owner;
    }

    @Test
    void blockAuditOnlyAcceptsUnclaimedIdsOrAliasesOfTheExactCanonicalItem() {
        registry.registerLegacySlimefunItemId(OLD, "MID");
        registry.registerLegacySlimefunItemId("MID", CURRENT);
        var target = register(CURRENT);
        var snapshot = new BlockIdStorageMaintenance.SnapshotResult(
                true,
                List.of(
                        new PersistedBlockIdentity("machine", null, OLD, false),
                        new PersistedBlockIdentity(
                                BlockIdStorageMaintenance.UNIVERSAL_SCOPE, "universal", null, OLD, true)));
        try (var core = mockStatic(Slimefun.class, RETURNS_DEEP_STUBS);
                var storage = mockConstruction(
                        BlockIdStorageMaintenance.class,
                        (mock, context) -> when(mock.snapshot()).thenReturn(snapshot))) {
            core.when(Slimefun::getRegistry).thenReturn(registry);
            var service = new PersistedBlockIdMigrationService();
            assertEquals(2, service.audit().rewriteCandidates());
            var live = registry.getSlimefunItemIds();
            live.put(OLD, target);
            live.put("MID", target);
            assertEquals(2, service.audit().rewriteCandidates());
            register("MID");
            assertEquals(2, service.audit().missingTargetRecords());
            live.remove("MID");
            register(OLD);
            assertEquals(0, service.preparePlan().plan().getRewriteCount());
            live.put(OLD, register("OTHER"));
            assertEquals(0, service.audit().rewriteCandidates());
            live.remove(OLD);
            live.put(CURRENT, live.get("OTHER"));
            assertEquals(0, service.audit().rewriteCandidates());
            assertEquals(CURRENT, registry.resolveLegacySlimefunItemId(OLD).orElseThrow());
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"claim", "remove", "extend"})
    void blockPlanCannotWriteAfterRegistryChanges(String change) {
        registry.registerLegacySlimefunItemId(OLD, CURRENT);
        register(CURRENT);
        var snapshot = new BlockIdStorageMaintenance.SnapshotResult(
                true, List.of(new PersistedBlockIdentity("machine", null, OLD, false)));
        try (var core = mockStatic(Slimefun.class, RETURNS_DEEP_STUBS);
                var storage = mockConstruction(BlockIdStorageMaintenance.class, (mock, context) -> {
                    when(mock.snapshot()).thenReturn(snapshot);
                    when(mock.rewrite(anyList())).thenThrow(new AssertionError("Stale plan reached storage"));
                })) {
            core.when(Slimefun::getRegistry).thenReturn(registry);
            var service = new PersistedBlockIdMigrationService();
            var plan = service.preparePlan().plan();
            assertEquals(1, plan.getRewriteCount());
            switch (change) {
                case "claim" -> register(OLD);
                case "remove" -> registry.getSlimefunItemIds().remove(CURRENT);
                case "extend" -> registry.registerLegacySlimefunItemId(CURRENT, "FUTURE");
            }
            assertEquals(
                    PersistedBlockIdMigrationService.ExecutionStatus.STALE,
                    service.execute(plan.getShortFingerprint()).status());
            assertTrue(service.getPreparedPlan().isEmpty());
        }
    }

    @Test
    void recoveryAndProviderValidationRejectConflictsEvenForItemsWithTheSameId() {
        registry.registerLegacySlimefunItemId(OLD, CURRENT);
        var target = register(CURRENT);
        registry.getSlimefunItemIds().put(OLD, target);
        var mappings = Map.of(OLD, CURRENT);
        try (var core = mockStatic(Slimefun.class)) {
            core.when(Slimefun::getRegistry).thenReturn(registry);
            assertTrue(LegacyItemMigrationService.validateProviderMappings(mappings)
                    .isEmpty());
            assertEquals("DECLARED TARGET READY", preview().status());
            register(CURRENT);
            assertFalse(LegacyItemMigrationService.validateProviderMappings(mappings)
                    .isEmpty());
            assertEquals("ID CONFLICT", preview().status());
            registry.getSlimefunItemIds().remove(OLD);
            registry.registerLegacySlimefunItemId(CURRENT, "FINAL");
            var terminal = register("FINAL");
            registry.getSlimefunItemIds().put(CURRENT, terminal);
            assertEquals("FINAL", preview().targetId());
            assertEquals("DECLARED TARGET READY", preview().status());
            assertFalse(LegacyItemMigrationService.validateProviderMappings(mappings)
                    .isEmpty());
        }
    }

    private LegacyItemRecoveryPreview.Entry preview() {
        return LegacyItemRecoveryPreview.build(Map.of(OLD, 2L), List.of(), registry, id -> Optional.empty())
                .getFirst();
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void placedMachineProviderCannotMigrateAfterAnotherAddonClaimsTheSource(boolean duringCallback) {
        registry.registerLegacySlimefunItemId(OLD, CURRENT);
        register(CURRENT);
        var plugin = mock(JavaPlugin.class, RETURNS_DEEP_STUBS);
        when(plugin.getName()).thenReturn("addon");
        when(plugin.getPluginMeta().getVersion()).thenReturn("1");
        var provider = mock(LegacyBlockMigrationProvider.class);
        var registration = new RegisteredServiceProvider<>(
                LegacyBlockMigrationProvider.class, provider, ServicePriority.Normal, plugin);
        var service = new LegacyBlockMigrationService(plugin);
        var candidate = new LegacyBlockMigrationCandidate(UUID.randomUUID(), 0, 64, 0, OLD, CURRENT, "claim");
        var world = mock(World.class);
        when(world.isChunkLoaded(0, 0)).thenReturn(true);
        when(provider.getLegacyBlockMappings()).thenReturn(Map.of(OLD, CURRENT));
        when(provider.scanLoadedCandidates()).thenReturn(List.of(candidate));
        try (var core = mockStatic(Slimefun.class);
                var bukkit = mockStatic(Bukkit.class)) {
            core.when(Slimefun::getRegistry).thenReturn(registry);
            bukkit.when(() -> Bukkit.getWorld(candidate.worldId())).thenReturn(world);
            var plan = service.preparePlan(registration).plan();
            assertNotNull(plan);
            if (duringCallback) {
                when(provider.isCandidateStillValid(candidate)).thenAnswer(call -> {
                    register(OLD);
                    return true;
                });
            } else {
                register(OLD);
            }
            assertEquals(1, service.execute(registration, plan).blocked());
            verify(provider, never()).migrate(any());
            assertFalse(service.preparePlan(registration).isReady());
        }
    }

    @Test
    void machineInventoriesAndBackpacksRejectConflictsAtScanAndConfirmation() throws Exception {
        try (var fixture = new InventoryReadTestPlugin(MockBukkit.mock())) {
            var data = Slimefun.getItemDataService();
            var item = new ItemStack(Material.DIAMOND, 37);
            data.setItemData(item, OLD);
            var original = StoredItemValue.current(item);
            var inventories = new PersistedItemStorageMaintenance.SnapshotResult(
                    true,
                    List.of(
                            new PersistedItemRecord(DataScope.BLOCK_INVENTORY, "machine", "3", original),
                            new PersistedItemRecord(DataScope.UNIVERSAL_INVENTORY, "universal", "7", original)));
            var backpacks = new PersistedBackpackItemStorageMaintenance.SnapshotResult(
                    true, List.of(new BackpackItemRecord("06132c87-7a64-4535-9a01-493c39ead43d", "4", original)), 0, 0);
            registry.registerLegacySlimefunItemId(OLD, CURRENT);
            registry.getSlimefunItemIds().put(OLD, register(CURRENT));
            try (var core = mockStatic(Slimefun.class, RETURNS_DEEP_STUBS);
                    var machines = mockConstruction(
                            PersistedItemStorageMaintenance.class,
                            (mock, context) -> when(mock.snapshot()).thenReturn(inventories));
                    var bags = mockConstruction(
                            PersistedBackpackItemStorageMaintenance.class,
                            (mock, context) -> when(mock.snapshot()).thenReturn(backpacks))) {
                core.when(Slimefun::getItemDataService).thenReturn(data);
                core.when(Slimefun::getRegistry).thenReturn(registry);
                var inventory = new PersistedItemIdMigrationService();
                var backpack = new PersistedBackpackItemIdMigrationService();
                var inventoryPlan = inventory.preparePlan().plan();
                var backpackPlan = backpack.preparePlan().plan();
                assertEquals(2, inventoryPlan.getRewriteCount());
                assertEquals(1, backpackPlan.getRewriteCount());
                register(OLD);
                assertEquals(2, inventory.audit().missingTargetRecords());
                assertEquals(1, backpack.audit().missingTargetRecords());
                assertEquals(
                        PersistedItemIdMigrationService.ExecutionStatus.STALE,
                        inventory.execute(inventoryPlan.getShortFingerprint()).status());
                assertEquals(
                        PersistedBackpackItemIdMigrationService.ExecutionStatus.STALE,
                        backpack.execute(backpackPlan.getShortFingerprint()).status());
                machines.constructed()
                        .forEach(storage -> verify(storage, never()).rewrite(anyList()));
                bags.constructed().forEach(storage -> verify(storage, never()).rewrite(anyList()));
                assertEquals(item, original.deserialize());
            }
        } finally {
            MockBukkit.unmock();
        }
    }
}
