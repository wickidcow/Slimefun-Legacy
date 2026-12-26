package io.github.thebusybiscuit.slimefun4.core.services.stability;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.xzavier0722.mc.plugin.slimefun4.storage.controller.InventoryReadTestPlugin;
import io.github.thebusybiscuit.slimefun4.api.diagnostics.LegacyItemSchemaCandidate;
import io.github.thebusybiscuit.slimefun4.api.diagnostics.LegacyItemSchemaMigrator;
import io.github.thebusybiscuit.slimefun4.api.diagnostics.LegacyItemSchemaProbe;
import io.github.thebusybiscuit.slimefun4.implementation.Slimefun;
import java.util.List;
import java.util.Map;
import java.util.function.Predicate;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.BundleMeta;
import org.bukkit.persistence.PersistentDataType;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockbukkit.mockbukkit.MockBukkit;

class LegacyItemSchemaMigrationExecutorTest {
    private static final String ID = "TEST_CRAFTING_BLUEPRINT";
    private static final NamespacedKey SCHEMA = new NamespacedKey("fixture", "schema");
    private static final NamespacedKey BAG = new NamespacedKey("slimefun", "b_uuid");
    private final ItemDoctorReport report = new ItemDoctorReport(true);
    private InventoryReadTestPlugin plugin;
    private ItemStack live;

    @BeforeEach
    void start() {
        plugin = new InventoryReadTestPlugin(MockBukkit.mock());
        live = new ItemStack(Material.PAPER, 12);
        Slimefun.getItemDataService().setItemData(live, ID);
        set(live, SCHEMA, "old");
    }

    @AfterEach
    void stop() {
        plugin.close();
        MockBukkit.unmock();
    }

    private static void set(ItemStack item, NamespacedKey key, String field) {
        var meta = item.getItemMeta();
        meta.getPersistentDataContainer().set(key, PersistentDataType.STRING, field);
        assertTrue(item.setItemMeta(meta));
    }

    private static String schema(ItemStack item) {
        return item.getItemMeta().getPersistentDataContainer().get(SCHEMA, PersistentDataType.STRING);
    }

    private LegacyItemSchemaMigrationExecutor executor(Predicate<ItemStack> action) {
        var auth = new LegacyItemSchemaMigrationPlan.Authorization(ID, "blueprint", "claim", "payload", 1, true);
        var plan = new LegacyItemSchemaMigrationPlan(
                "addon", "schema", "1", 1, System.currentTimeMillis(), 10000, List.of(auth));
        var probe = mock(LegacyItemSchemaProbe.class);
        when(probe.probeItem(any(), eq(ID)))
                .thenReturn(new LegacyItemSchemaCandidate(
                        "blueprint", LegacyItemSchemaCandidate.Readiness.READY, "legacy", "claim"));
        var migrator = mock(LegacyItemSchemaMigrator.class);
        when(migrator.migrateItem(any(), eq(ID), eq("blueprint"), eq("claim"), eq("payload")))
                .thenAnswer(i -> {
                    ItemStack isolated = i.getArgument(0);
                    assertNotSame(live, isolated);
                    return action.test(isolated);
                });
        return new LegacyItemSchemaMigrationExecutor(plan, Map.of(ID, probe), Map.of("blueprint", migrator));
    }

    @Test
    void onlyAuthorizedMetadataIsPublishedAndOnlyOnce() {
        var before = live.clone();
        var executor = executor(item -> {
            set(item, SCHEMA, "new");
            assertEquals(before, live);
            return true;
        });
        assertTrue(executor.inspectItem(live, report));
        set(before, SCHEMA, "new");
        assertEquals(before, live);
        assertFalse(executor.inspectItem(live, report));
        assertEquals(1, executor.getMigrated());
    }

    @Test
    void rejectedCallbacksNeverTouchTheOriginalOrCreateBindings() {
        var before = live.clone();
        List<Predicate<ItemStack>> invalid = List.of(
                item -> {
                    item.setAmount(5);
                    return true;
                },
                item -> {
                    set(item, BAG, "foreign");
                    return true;
                },
                item -> {
                    set(item, SCHEMA, "hidden");
                    return false;
                },
                item -> {
                    Slimefun.getItemDataService().setItemData(item, "OTHER");
                    return true;
                },
                item -> {
                    set(item, SCHEMA, "partial");
                    throw new IllegalStateException("interrupted");
                },
                item -> {
                    set(item, SCHEMA, "partial");
                    throw new NoClassDefFoundError("unavailable");
                });
        for (var mutation : invalid) {
            var executor = executor(mutation);
            assertFalse(executor.inspectItem(live, report));
            assertEquals(1, executor.getFailures());
            assertEquals(before, live);
        }
    }

    @Test
    void independentlyChangedStackAndExistingBackpackAreNeverOverwritten() {
        var executor = executor(item -> {
            set(item, SCHEMA, "new");
            set(live, SCHEMA, "third-party");
            return true;
        });
        assertFalse(executor.inspectItem(live, report));
        assertEquals("third-party", schema(live));
        set(live, BAG, "malformed");
        var original = live.clone();
        var held = executor(item -> fail("bag must be deferred"));
        assertFalse(held.inspectItem(live, report));
        assertEquals(0, held.getAuthorizedCandidates());
        assertEquals(original, live);
    }

    @Test
    void replacingAnInventorySlotDuringMigrationDoesNotResurrectTheOldStack() {
        var inventory = org.bukkit.Bukkit.createInventory(null, 9);
        inventory.setItem(0, live);
        var moved = new ItemStack(Material.DIAMOND, 7);
        var executor = executor(item -> {
            set(item, SCHEMA, "new");
            inventory.setItem(0, moved);
            return true;
        });
        assertFalse(executor.inspectInventory(inventory, report));
        assertEquals(moved, inventory.getItem(0));
        assertEquals("old", schema(live));
        assertEquals(1, executor.getFailures());
        assertEquals(0, executor.getMigrated());
        assertEquals(0, report.getRepairedStacks());
    }

    @Test
    void staleParentDoesNotOverwriteContentsOrReportAChildRepair() {
        live.setAmount(1);
        var parent = new ItemStack(Material.BUNDLE);
        var meta = (BundleMeta) parent.getItemMeta();
        meta.setItems(List.of(live));
        assertTrue(parent.setItemMeta(meta));
        var executor = executor(item -> {
            set(item, SCHEMA, "new");
            set(parent, SCHEMA, "changed-by-owner");
            return true;
        });
        assertFalse(executor.inspectItem(parent, report));
        assertEquals("changed-by-owner", schema(parent));
        assertEquals(
                "old", schema(((BundleMeta) parent.getItemMeta()).getItems().getFirst()));
        assertEquals(1, executor.getFailures());
        assertEquals(0, executor.getMigrated());
        assertEquals(0, report.getRepairedStacks());
    }

    @Test
    void repairsOnlyTheAuthorizedChildThroughFourBundleLayers() {
        live.setAmount(1);
        ItemStack outer = live;
        for (int i = 0; i < 4; i++) {
            var bag = new ItemStack(Material.BUNDLE);
            var meta = (BundleMeta) bag.getItemMeta();
            meta.setItems(List.of(outer));
            assertTrue(bag.setItemMeta(meta));
            outer = bag;
        }
        var executor = executor(item -> {
            set(item, SCHEMA, "new");
            return true;
        });
        assertTrue(executor.inspectItem(outer, report));
        for (int i = 0; i < 4; i++)
            outer = ((BundleMeta) outer.getItemMeta()).getItems().getFirst();
        assertEquals("new", schema(outer));
        assertEquals("old", schema(live));
        assertEquals(1, executor.getMigrated());
    }
}
