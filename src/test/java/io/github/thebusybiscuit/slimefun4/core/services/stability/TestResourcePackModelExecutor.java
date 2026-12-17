package io.github.thebusybiscuit.slimefun4.core.services.stability;

import com.xzavier0722.mc.plugin.slimefun4.storage.controller.BlockDataController;
import com.xzavier0722.mc.plugin.slimefun4.storage.controller.InventoryReadTestPlugin;
import com.xzavier0722.mc.plugin.slimefun4.storage.controller.PersistedItemStorageMaintenance;
import com.xzavier0722.mc.plugin.slimefun4.storage.controller.SlimefunBlockData;
import com.xzavier0722.mc.plugin.slimefun4.storage.util.DataUtils;
import io.github.bakedlibs.dough.config.Config;
import io.github.thebusybiscuit.slimefun4.api.items.ItemGroup;
import io.github.thebusybiscuit.slimefun4.api.items.ItemState;
import io.github.thebusybiscuit.slimefun4.api.items.SlimefunItem;
import io.github.thebusybiscuit.slimefun4.api.items.SlimefunItemStack;
import io.github.thebusybiscuit.slimefun4.api.recipes.RecipeType;
import io.github.thebusybiscuit.slimefun4.core.guide.SlimefunGuideImplementation;
import io.github.thebusybiscuit.slimefun4.core.guide.SlimefunGuideMode;
import io.github.thebusybiscuit.slimefun4.core.services.CustomTextureService;
import io.github.thebusybiscuit.slimefun4.core.services.scheduling.SlimefunScheduler;
import io.github.thebusybiscuit.slimefun4.core.services.scheduling.TaskHandle;
import io.github.thebusybiscuit.slimefun4.implementation.Slimefun;
import java.io.File;
import java.io.IOException;
import java.lang.reflect.Field;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import net.kyori.adventure.text.Component;
import org.bukkit.Chunk;
import org.bukkit.Color;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.block.Block;
import org.bukkit.block.BlockState;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Entity;
import org.bukkit.entity.GlowItemFrame;
import org.bukkit.entity.ItemFrame;
import org.bukkit.event.world.ChunkLoadEvent;
import org.bukkit.event.world.EntitiesLoadEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.BundleMeta;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.inventory.meta.components.CustomModelDataComponent;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.Plugin;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockbukkit.mockbukkit.MockBukkit;
import org.mockbukkit.mockbukkit.ServerMock;
import org.mockito.Mockito;

class TestResourcePackModelExecutor {
    private static final String ID = "STEEL_INGOT";
    private static final float MODEL = 2200080.0f;
    private InventoryReadTestPlugin fixture;
    private Slimefun plugin;
    private Config mappings;

    @TempDir
    Path directory;

    TestResourcePackModelExecutor() {}

    @BeforeEach
    void setUp() throws Exception {
        ServerMock server = MockBukkit.mock();
        this.fixture = new InventoryReadTestPlugin(server);
        this.plugin = Slimefun.instance();
        Field field = CustomTextureService.class.getDeclaredField("config");
        field.setAccessible(true);
        this.mappings = new Config(
                this.directory.resolve("item-models.yml").toFile(), (FileConfiguration) new YamlConfiguration());
        new CustomTextureService(this.mappings);
        field.set(Slimefun.getItemTextureService(), this.mappings);
        for (SlimefunGuideMode mode : SlimefunGuideMode.values()) {
            SlimefunGuideImplementation guide = (SlimefunGuideImplementation) Proxy.newProxyInstance(
                    this.getClass().getClassLoader(),
                    new Class[] {SlimefunGuideImplementation.class},
                    (proxy, method, args) -> switch (method.getName()) {
                        case "getMode" -> mode;
                        case "getItem" -> new ItemStack(Material.ENCHANTED_BOOK);
                        default -> null;
                    });
            Slimefun.getRegistry().registerSlimefunGuide(mode, guide);
        }
        this.registerTemplate(false);
        Assertions.assertEquals(
                (Object) ID,
                (Object) Slimefun.getItemDataService().getItemData(this.item()).orElse("missing"),
                (String) Slimefun.getItemDataService().getKey().toString());
    }

    @AfterEach
    void tearDown() throws Exception {
        try {
            if (this.fixture != null) {
                this.fixture.close();
            }
        } finally {
            MockBukkit.unmock();
        }
    }

    @Test
    void repairedStackMatchesModelFreeOriginalAndBackupPrecedesMutation() {
        ItemStack modelFree = this.item();
        ItemStack old = TestResourcePackModelExecutor.modeled(modelFree, 2200080.0f);
        Assertions.assertTrue((boolean) old.getItemMeta().hasCustomModelDataComponent(), (String)
                old.getItemMeta().serialize().toString());
        Assertions.assertEquals(List.of(Float.valueOf(2200080.0f)), (Object)
                old.getItemMeta().getCustomModelDataComponent().getFloats());
        AtomicInteger backups = new AtomicInteger();
        ResourcePackModelExecutor executor = new ResourcePackModelExecutor(true, (identity, original) -> {
            Assertions.assertEquals((Object) "backpack:uuid:3", (Object) identity);
            Assertions.assertEquals((Object) old, (Object) original);
            Assertions.assertTrue((boolean) old.getItemMeta().hasCustomModelDataComponent());
            backups.incrementAndGet();
        });
        ItemDoctorReport report = new ItemDoctorReport(true);
        Assertions.assertTrue((boolean) executor.inspectItem(old, report, "backpack:uuid:3"), (String)
                ("SF=" + report.getSlimefunStacks() + ", candidates=" + report.getItemModelCandidates() + ", conflicts="
                        + report.getItemModelConflicts() + ", failures=" + report.getFailures()));
        Assertions.assertEquals((Object) modelFree, (Object) old);
        Assertions.assertTrue((boolean) modelFree.isSimilar(old));
        Assertions.assertEquals((int) 1, (int) backups.get());
        Assertions.assertEquals((long) 1L, (long) report.getItemModelRepairs());
        Assertions.assertFalse((boolean) executor.inspectItem(old, report));
        Assertions.assertEquals((int) 1, (int) backups.get(), (String)
                "Repeated cleanup must not create another backup or mutate a clean item");
    }

    private void clearCardTemplateModel(String id) {
        ItemStack template = SlimefunItem.getById(id).getItem();
        var meta = template.getItemMeta();
        meta.setCustomModelDataComponent(null);
        Assertions.assertTrue(template.setItemMeta(meta));
    }

    @ParameterizedTest
    @ValueSource(ints = {2302106, 2303000})
    void cleanupRecognizesInfuserAndHistoricalCardModelsOnlyAfterRestart(int previous) throws Exception {
        String generic = "IE_MOB_DATA_CARD";
        String cow = generic + "_COW";
        mappings.setValue(generic, 2303000);
        mappings.setValue(cow, 2302106);
        registerCardTemplate(generic, null, 2303000F);
        registerCardTemplate(cow, "cow", 2302106F);
        ItemStack input = card(generic, "cow", previous);
        var original = input.clone();
        var preview = new ResourcePackModelExecutor(false, (key, before) -> Assertions.fail("preview wrote"));
        var scan = new ItemDoctorReport(false);
        Assertions.assertFalse(preview.inspectItem(input, scan));
        Assertions.assertEquals(1, scan.getItemModelCandidates());
        Assertions.assertTrue(ResourcePackModelExecutor.sameNumericSlot(original, input));

        AtomicInteger backups = new AtomicInteger();
        var cleanup = new ResourcePackModelExecutor(true, (key, before) -> {
            Assertions.assertTrue(ResourcePackModelExecutor.sameNumericSlot(original, before));
            Assertions.assertTrue(ResourcePackModelExecutor.sameNumericSlot(original, input));
            backups.incrementAndGet();
        });
        mappings.setValue(generic, 0);
        mappings.setValue(cow, 0);
        clearCardTemplateModel(generic);
        var stale = new ItemDoctorReport(true);
        Assertions.assertFalse(cleanup.inspectItem(input, stale));
        Assertions.assertEquals(1, stale.getItemModelConflicts());
        Assertions.assertEquals(0, backups.get());

        clearCardTemplateModel(cow);
        var report = new ItemDoctorReport(true);
        Assertions.assertTrue(cleanup.inspectItem(input, report));
        Assertions.assertEquals(1, report.getItemModelRepairs());
        Assertions.assertEquals(16, input.getAmount());
        Assertions.assertEquals(original.getType(), input.getType());
        Assertions.assertEquals(
                original.getItemMeta().getPersistentDataContainer(),
                input.getItemMeta().getPersistentDataContainer());
        Assertions.assertFalse(input.getItemMeta().hasCustomModelDataComponent());
        Assertions.assertFalse(cleanup.inspectItem(input, report));
        Assertions.assertEquals(1, backups.get());
        Assertions.assertEquals(0, report.getFailures());
    }

    @Test
    void cleanupPreservesOtherInfuserLanesAndRejectsAmbiguousOrCustomCards() throws Exception {
        String generic = "IE_MOB_DATA_CARD";
        String cow = generic + "_COW";
        mappings.setValue(generic, 0);
        mappings.setValue(cow, 0);
        registerCardTemplate(generic, null, 2303000F);
        registerCardTemplate(cow, "cow", 2302106F);
        clearCardTemplateModel(generic);
        clearCardTemplateModel(cow);
        var input = card(generic, "cow", 2302106F);
        var meta = input.getItemMeta();
        var component = meta.getCustomModelDataComponent();
        component.setFloats(List.of(2302106F, 42.5F));
        component.setStrings(List.of("other"));
        component.setFlags(List.of(true));
        component.setColors(List.of(Color.RED));
        meta.setCustomModelDataComponent(component);
        input.setItemMeta(meta);
        var cleanup = new ResourcePackModelExecutor(true, (key, before) -> {});
        Assertions.assertTrue(cleanup.inspectItem(input, new ItemDoctorReport(true)));
        var after = input.getItemMeta().getCustomModelDataComponent();
        Assertions.assertEquals(List.of(42.5F), after.getFloats());
        Assertions.assertEquals(List.of("other"), after.getStrings());
        Assertions.assertEquals(List.of(true), after.getFlags());
        Assertions.assertEquals(List.of(Color.RED), after.getColors());
        Assertions.assertFalse(cleanup.inspectItem(input, new ItemDoctorReport(true)));

        var ambiguous = card(generic, "cow", 2302106F);
        component.setFloats(List.of(2302106F, 2303000F));
        meta.setCustomModelDataComponent(component);
        ambiguous.setItemMeta(meta);
        var wrongType = card(generic, "cow", 2302106F);
        var wrongMeta = wrongType.getItemMeta();
        wrongMeta.getPersistentDataContainer().set(ItemModelEnableExecutor.IE2_MOB_ID, PersistentDataType.INTEGER, 1);
        wrongType.setItemMeta(wrongMeta);
        var display = card(generic, "cow", 2302106F);
        var displayMeta = display.getItemMeta();
        displayMeta
                .getPersistentDataContainer()
                .set(ItemModelEnableExecutor.IE2_STORAGE_DISPLAY, PersistentDataType.BYTE, (byte) 1);
        display.setItemMeta(displayMeta);
        for (var item : List.of(
                wrongType,
                ambiguous,
                display,
                card(generic, null, 2302106F),
                card(generic, "Cow", 2302106F),
                card(generic, "cow", 2302126F),
                card(generic, "cow", 99123F),
                card(generic, "sheep", 2302106F))) {
            assertCardCleanupRefused(item);
        }
        var correct = card(generic, "cow", 2302106F);
        for (String id : List.of(generic, cow)) {
            for (Object custom : new Object[] {null, "0", 0.5, 730002}) {
                mappings.getConfiguration().set(id, custom);
                assertCardCleanupRefused(correct);
            }
            mappings.setValue(id, 0);
            var definition = SlimefunItem.getById(id);
            setDefinitionState(definition, ItemState.DISABLED);
            assertCardCleanupRefused(correct);
            setDefinitionState(definition, ItemState.ENABLED);
        }
    }

    private void assertCardCleanupRefused(ItemStack input) {
        var before = input.clone();
        for (boolean repair : List.of(false, true)) {
            var executor = new ResourcePackModelExecutor(repair, (key, item) -> Assertions.fail("unexpected backup"));
            var report = new ItemDoctorReport(repair);
            Assertions.assertFalse(executor.inspectItem(input, report));
            Assertions.assertEquals(0, report.getItemModelCandidates());
            Assertions.assertEquals(0, report.getFailures());
            Assertions.assertTrue(ResourcePackModelExecutor.sameNumericSlot(before, input));
        }
    }

    @Test
    void backupFailureLeavesWholeStackAndRepairCountsUnchanged() {
        ItemStack item = TestResourcePackModelExecutor.modeled(this.item(), 2200080.0f);
        ItemStack original = item.clone();
        ItemDoctorReport report = new ItemDoctorReport(true);
        ResourcePackModelExecutor executor = new ResourcePackModelExecutor(true, (identity, before) -> {
            throw new IOException("disk full");
        });
        Assertions.assertFalse((boolean) executor.inspectItem(item, report));
        Assertions.assertEquals((Object) original, (Object) item);
        Assertions.assertEquals((long) 1L, (long) report.getItemModelCandidates());
        Assertions.assertEquals((long) 0L, (long) report.getItemModelRepairs());
        Assertions.assertEquals((long) 1L, (long) report.getFailures());
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void backupMustNotOverwriteNewerItemMetadata(boolean failBackup) {
        ItemStack live = modeled(item(), 2200080.0f);
        ItemStack newer = modeled(item(), 2305060.0f);
        var report = new ItemDoctorReport(true);
        var executor = new ResourcePackModelExecutor(true, (identity, before) -> {
            Assertions.assertEquals(live, before);
            Assertions.assertTrue(live.setItemMeta(newer.getItemMeta()));
            if (failBackup) throw new IOException("disk full");
        });

        Assertions.assertFalse(executor.inspectItem(live, report));
        Assertions.assertTrue(ResourcePackModelExecutor.sameNumericSlot(newer, live));
        Assertions.assertEquals(0, report.getItemModelRepairs());
        Assertions.assertEquals(1, report.getFailures());
    }

    @ParameterizedTest
    @ValueSource(strings = {"accept", "replace", "withdraw", "retire", "ignore", "throw-after"})
    void cleanupChecksTheLiveSlotAcrossBackupAndReadback(String mode) {
        var original = modeled(item(), MODEL);
        var before = original.clone();
        var replacement = modeled(item(), 2305060.0f);
        replacement.setAmount(7);
        var slot = new AtomicReference<ItemStack>(original);
        var writes = new AtomicInteger();
        var backups = new AtomicInteger();
        var retired = new AtomicBoolean();
        var inventory = Mockito.mock(Inventory.class);
        Mockito.when(inventory.getSize()).thenReturn(2);
        Mockito.when(inventory.getItem(0)).thenAnswer(call -> slot.get());
        Mockito.doAnswer(call -> {
                    int attempt = writes.incrementAndGet();
                    if (!mode.equals("ignore")) slot.set(call.getArgument(1));
                    if (mode.equals("throw-after") && attempt == 1) throw new IllegalStateException("partial write");
                    return null;
                })
                .when(inventory)
                .setItem(Mockito.eq(0), Mockito.any());
        var executor = new ResourcePackModelExecutor(true, (identity, snapshot) -> {
            Assertions.assertEquals("backpack:test:0", identity);
            Assertions.assertTrue(ResourcePackModelExecutor.sameNumericSlot(before, snapshot));
            backups.incrementAndGet();
            switch (mode) {
                case "replace" -> slot.set(replacement);
                case "withdraw" -> slot.set(null);
                case "retire" -> retired.set(true);
                default -> {}
            }
        });
        var report = new ItemDoctorReport(true);
        boolean accepted = mode.equals("accept");
        Assertions.assertEquals(
                accepted,
                executor.inspectInventory(inventory, report, "backpack:test", () -> !retired.getAndSet(false)));
        Assertions.assertEquals(1, backups.get());
        Assertions.assertEquals(1, report.getItemModelCandidates());
        Assertions.assertEquals(accepted ? 1 : 0, report.getItemModelRepairs());
        Assertions.assertEquals(accepted ? 0 : 1, report.getFailures());
        Assertions.assertTrue(ResourcePackModelExecutor.sameNumericSlot(before, original));
        switch (mode) {
            case "replace" -> Assertions.assertSame(replacement, slot.get());
            case "withdraw" -> Assertions.assertNull(slot.get());
            case "accept" -> Assertions.assertEquals(item(), slot.get());
            default -> Assertions.assertTrue(ResourcePackModelExecutor.sameNumericSlot(before, slot.get()));
        }
        if (mode.equals("retire")) Mockito.verify(inventory, Mockito.never()).getItem(1);
        int expectedWrites =
                switch (mode) {
                    case "accept", "ignore" -> 1;
                    case "throw-after" -> 2;
                    default -> 0;
                };
        Assertions.assertEquals(expectedWrites, writes.get());
    }

    @Test
    void previewFindsOldNumericMappingWithoutChangingAnything() {
        this.mappings.setValue(ID, (Object) 2200080);
        ItemStack item = TestResourcePackModelExecutor.modeled(this.item(), 2200080.0f);
        ItemStack original = item.clone();
        ItemDoctorReport report = new ItemDoctorReport(false);
        ResourcePackModelExecutor executor = new ResourcePackModelExecutor(
                false, (identity, before) -> Assertions.fail((String) "A scan must never write a backup"));
        Assertions.assertFalse((boolean) executor.inspectItem(item, report));
        Assertions.assertEquals((Object) original, (Object) item);
        Assertions.assertEquals((int) 2200080, (int) this.mappings.getInt(ID));
        Assertions.assertEquals((long) 1L, (long) report.getItemModelCandidates());
        Assertions.assertEquals((long) 0L, (long) report.getItemModelRepairs());
    }

    @Test
    void externalModelsAndCustomizedMappingsAreProtected() {
        ResourcePackModelExecutor executor = new ResourcePackModelExecutor(
                true, (identity, before) -> Assertions.fail((String) "Protected models cannot be rewritten"));
        for (float model : List.of(Float.valueOf(99123.0f), Float.valueOf(2200080.0f))) {
            if (model == 2200080.0f) {
                this.mappings.setValue(ID, (Object) 99123);
            }
            ItemStack item = TestResourcePackModelExecutor.modeled(this.item(), model);
            ItemStack original = item.clone();
            Assertions.assertFalse((boolean) executor.inspectItem(item, new ItemDoctorReport(true)));
            Assertions.assertEquals((Object) original, (Object) item);
        }
    }

    @Test
    void removesOnlyLegacyFloatAndKeepsEveryExternalLane() {
        ModernMetaStack item = new ModernMetaStack(this.item());
        ItemMeta meta = item.getItemMeta();
        CustomModelDataComponent component = meta.getCustomModelDataComponent();
        component.setFloats(List.of(Float.valueOf(2200080.0f), Float.valueOf(99123.0f)));
        component.setFlags(List.of(Boolean.valueOf(true), Boolean.valueOf(false)));
        component.setStrings(List.of("itemsadder:custom_item"));
        component.setColors(List.of(Color.RED));
        meta.setCustomModelDataComponent(component);
        item.setItemMeta(meta);
        ResourcePackModelExecutor executor = new ResourcePackModelExecutor(true, (identity, before) -> {});
        Assertions.assertTrue((boolean) executor.inspectItem(item, new ItemDoctorReport(true)));
        CustomModelDataComponent result = item.getItemMeta().getCustomModelDataComponent();
        Assertions.assertEquals(List.of(Float.valueOf(99123.0f)), (Object) result.getFloats());
        Assertions.assertEquals(List.of(Boolean.valueOf(true), Boolean.valueOf(false)), (Object) result.getFlags());
        Assertions.assertEquals(List.of("itemsadder:custom_item"), (Object) result.getStrings());
        Assertions.assertEquals(List.of(Color.RED), (Object) result.getColors());
        Assertions.assertEquals((int) 32, (int) item.getAmount());
        Assertions.assertEquals((Object) ID, (Object)
                Slimefun.getItemDataService().getItemData(item).orElseThrow());
    }

    @Test
    void oldRuntimeTemplateBlocksCleanupUntilRestart() {
        this.registerTemplate(true);
        ItemStack item = TestResourcePackModelExecutor.modeled(this.item(), 2200080.0f);
        ItemStack before = item.clone();
        ItemDoctorReport report = new ItemDoctorReport(true);
        ResourcePackModelExecutor executor = new ResourcePackModelExecutor(
                true, (identity, original) -> Assertions.fail((String) "Restart barrier must precede backup/repair"));
        Assertions.assertFalse((boolean) executor.inspectItem(item, report));
        Assertions.assertEquals((Object) before, (Object) item);
        Assertions.assertEquals((long) 1L, (long) report.getItemModelConflicts());
        Assertions.assertTrue((Slimefun.getItemTextureService().getHostedPackTemplateMismatchCount() > 0 ? 1 : 0) != 0);
        this.registerTemplate(false);
        Assertions.assertEquals((int) 0, (int) Slimefun.getItemTextureService().getHostedPackTemplateMismatchCount());
    }

    @Test
    void nestedBundleRepairsAreCoveredByOriginalOuterStackBackup() {
        ItemStack bundle = new ItemStack(Material.BUNDLE);
        BundleMeta meta = (BundleMeta) bundle.getItemMeta();
        meta.setItems(List.of(TestResourcePackModelExecutor.modeled(this.item(), 2200080.0f)));
        bundle.setItemMeta((ItemMeta) meta);
        ItemStack original = bundle.clone();
        AtomicInteger backups = new AtomicInteger();
        ResourcePackModelExecutor executor = new ResourcePackModelExecutor(true, (identity, before) -> {
            Assertions.assertEquals((Object) original, (Object) before);
            backups.incrementAndGet();
        });
        ItemDoctorReport report = new ItemDoctorReport(true);
        Assertions.assertTrue((boolean) executor.inspectItem(bundle, report));
        Assertions.assertEquals(
                (Object) this.item(),
                ((BundleMeta) bundle.getItemMeta()).getItems().getFirst());
        Assertions.assertEquals((int) 1, (int) backups.get());
        Assertions.assertEquals((long) 1L, (long) report.getItemModelRepairs());
    }

    @ParameterizedTest
    @ValueSource(strings = {"amount", "metadata", "alias", "empty", "rollback", "moved"})
    void numericPublicationValidatesTheActualCopyBeforeCallingTheSetter(String fault) {
        mappings.setValue(ID, 2200080);
        registerTemplate(true);
        var plan = new NumericPackRefreshPlan(Map.of(ID, 2200080), Map.of(ID, 2305060), "test");
        var armed = new AtomicBoolean();
        var writes = new AtomicInteger();
        var backups = new AtomicInteger();
        var live = new AtomicReference<ItemStack>();
        var foreign = new ItemStack(Material.DIAMOND, 7);
        boolean interrupted = fault.equals("rollback") || fault.equals("moved");
        class LateCopy extends ModernMetaStack {
            LateCopy(ItemStack source) {
                super(source);
            }

            @Override
            public ItemStack clone() {
                var copy = new LateCopy(this);
                if (armed.compareAndSet(true, false)) {
                    switch (fault) {
                        case "alias" -> {
                            return this;
                        }
                        case "empty" -> {
                            return null;
                        }
                        case "metadata" -> copy.setItemMeta(new ItemStack(Material.IRON_INGOT).getItemMeta());
                        case "moved" -> live.set(foreign);
                        default -> copy.setAmount(1);
                    }
                }
                return copy;
            }
        }
        var original = new LateCopy(modeled(item(), 2305060F));
        live.set(original);
        var executor = new ResourcePackModelExecutor(
                true,
                (key, before) -> {
                    backups.incrementAndGet();
                    armed.set(!interrupted);
                },
                new ItemModelEnableExecutor(true, plan));
        var report = new ItemDoctorReport(true);
        boolean applied = executor.inspectOwnedNumericStack(
                () -> true,
                live::get,
                replacement -> {
                    live.set(replacement);
                    if (writes.incrementAndGet() == 1 && interrupted) {
                        armed.set(true);
                        throw new IllegalStateException("setter interrupted after storing candidate");
                    }
                },
                report,
                "owned-test");

        Assertions.assertEquals(1, backups.get());
        Assertions.assertFalse(armed.get());
        Assertions.assertEquals(interrupted ? 1 : 0, writes.get());
        Assertions.assertFalse(applied);
        Assertions.assertEquals(1, report.getFailures());
        Assertions.assertEquals(0, report.getItemModelRepairs());
        if (!interrupted) Assertions.assertSame(original, live.get());
        if (fault.equals("moved")) Assertions.assertSame(foreign, live.get());
        else Assertions.assertEquals(32, live.get().getAmount());
    }

    @ParameterizedTest
    @ValueSource(strings = {"snapshot", "working", "metadata", "null"})
    void cleanupRejectsInexactInitialCopiesBeforeInspection(String fault) {
        var original = modeled(item(), MODEL);
        var live = new ModernMetaStack(original) {
            private int copies;

            @Override
            public ItemStack clone() {
                var copy = super.clone();
                if (++copies == 1) {
                    if (fault.equals("snapshot")) copy.setAmount(1);
                } else if (copies == 2) {
                    if (fault.equals("null")) return null;
                    if (fault.equals("working")) copy.setAmount(1);
                    if (fault.equals("metadata")) {
                        var meta = copy.getItemMeta();
                        meta.setUnbreakable(!meta.isUnbreakable());
                        copy.setItemMeta(meta);
                    }
                }
                return copy;
            }
        };
        var backups = new AtomicInteger();
        var executor = new ResourcePackModelExecutor(true, (key, before) -> backups.incrementAndGet());
        var report = new ItemDoctorReport(true);
        Assertions.assertFalse(executor.inspectItem(live, report));
        Assertions.assertTrue(ResourcePackModelExecutor.sameNumericSlot(original, live));
        Assertions.assertEquals(0, backups.get());
        Assertions.assertEquals(1, report.getFailures());
        Assertions.assertEquals(0, report.getScannedStacks());
        Assertions.assertEquals(0, report.getItemModelRepairs());
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "reject",
                "ignore",
                "foreign-reject",
                "foreign-throw",
                "foreign-success",
                "installed-throw",
                "installed-reject",
                "repeated-throw"
            })
    void failedCleanupOnlyRestoresItsOwnInstalledMetadata(String mode) {
        var original = modeled(item(), MODEL);
        var foreign = original.clone();
        var meta = foreign.getItemMeta();
        meta.setUnbreakable(!meta.isUnbreakable());
        foreign.setItemMeta(meta);
        var writes = new AtomicInteger();
        var interrupted = new IllegalStateException("interrupted");
        var live = new ModernMetaStack(original) {
            private boolean ready = true;

            @Override
            public boolean setItemMeta(ItemMeta supplied) {
                if (!ready) return super.setItemMeta(supplied);
                if (writes.incrementAndGet() > 1) {
                    boolean restored = super.setItemMeta(supplied);
                    if (mode.equals("repeated-throw")) throw interrupted;
                    return restored;
                }
                if (mode.startsWith("foreign")) super.setItemMeta(foreign.getItemMeta());
                if (mode.startsWith("installed") || mode.equals("repeated-throw")) super.setItemMeta(supplied);
                if (mode.endsWith("throw")) throw interrupted;
                return mode.equals("ignore") || mode.equals("foreign-success");
            }
        };
        var backups = new AtomicInteger();
        var executor = new ResourcePackModelExecutor(true, (key, before) -> backups.incrementAndGet());
        var report = new ItemDoctorReport(true);
        Assertions.assertFalse(executor.inspectItem(live, report));
        Assertions.assertEquals(1, backups.get());
        Assertions.assertEquals(1, report.getFailures());
        Assertions.assertEquals(0, report.getItemModelRepairs());
        Assertions.assertTrue(
                ResourcePackModelExecutor.sameNumericSlot(mode.startsWith("foreign") ? foreign : original, live));
        Assertions.assertEquals(mode.startsWith("installed") || mode.equals("repeated-throw") ? 2 : 1, writes.get());
    }

    @Test
    void cleanupCannotJournalATruncatedCopy() {
        var original = modeled(item(), MODEL);
        var truncated = original.clone();
        truncated.setAmount(1);
        var snapshot = new ModernMetaStack(original) {
            @Override
            public ItemStack clone() {
                return truncated;
            }
        };
        var live = new ModernMetaStack(original) {
            private boolean first = true;

            @Override
            public ItemStack clone() {
                if (!first) return super.clone();
                first = false;
                return snapshot;
            }
        };
        var backups = new AtomicInteger();
        var executor = new ResourcePackModelExecutor(true, (key, before) -> backups.incrementAndGet());
        var report = new ItemDoctorReport(true);
        Assertions.assertFalse(executor.inspectItem(live, report));
        Assertions.assertEquals(0, backups.get());
        Assertions.assertEquals(1, report.getFailures());
        Assertions.assertEquals(0, report.getItemModelRepairs());
        Assertions.assertTrue(ResourcePackModelExecutor.sameNumericSlot(original, live));
    }

    @Test
    void cleanupRequiresIndependentOriginalAndStagedCopies() {
        for (boolean returnsSelf : List.of(true, false)) {
            var shared = new ItemStack(Material.IRON_INGOT, 3);
            ItemStack live = new ItemStack(Material.IRON_INGOT, 3) {
                @Override
                public ItemStack clone() {
                    return returnsSelf ? this : shared;
                }
            };
            var models = Mockito.mock(ItemDoctorTraversalExecutor.class);
            var executor =
                    new ResourcePackModelExecutor(true, (id, before) -> Assertions.fail("unexpected backup"), models);
            var report = new ItemDoctorReport(true);
            Assertions.assertFalse(executor.inspectItem(live, report));
            Mockito.verifyNoInteractions(models);
            Assertions.assertEquals(1, report.getFailures());
            Assertions.assertEquals(0, report.getItemModelRepairs());
        }
    }

    @ParameterizedTest
    @CsvSource({"true, alias", "false, alias", "true, null", "false, null", "true, truncated", "false, truncated"})
    void numericSlotsRejectInvalidSnapshotsBeforeStaging(boolean journaled, String fault) throws IOException {
        var live = new ItemStack(Material.IRON_INGOT, 3) {
            @Override
            public ItemStack clone() {
                return switch (fault) {
                    case "alias" -> this;
                    case "null" -> null;
                    default -> new ItemStack(Material.IRON_INGOT, 1);
                };
            }
        };
        var inventory = Mockito.mock(Inventory.class);
        Mockito.when(inventory.getSize()).thenReturn(1);
        Mockito.when(inventory.getItem(0)).thenReturn(live);
        var report = new ItemDoctorReport(true);
        var backup = ResourcePackDoctorBackup.create(directory, "refresh");
        var executor =
                new ResourcePackModelExecutor(backup, new ItemModelEnableExecutor(true, NumericPackRefreshPlan.load()));
        var journal = executor.beginPhysicalJournal();
        executor.inspectSlotSlice(
                new NumericSlots.Storage(inventory, "test:"),
                report,
                0,
                () -> true,
                () -> 0L,
                0L,
                journaled ? journal : null);
        Assertions.assertEquals(1, report.getFailures());
        Assertions.assertEquals(0, report.getItemModelRepairs());
        Assertions.assertTrue(journal.isEmpty());
        Mockito.verify(inventory, Mockito.never()).setItem(Mockito.anyInt(), Mockito.any());
    }

    @Test
    void nestedInspectionRejectsACloneThatStillReferencesTheSource() {
        ItemStack exposed = new ItemStack(Material.IRON_INGOT, 3) {
            @Override
            public ItemStack clone() {
                return this;
            }
        };
        var outer = Mockito.mock(ItemStack.class);
        var bundle = Mockito.mock(BundleMeta.class);
        Mockito.when(outer.getItemMeta()).thenReturn(bundle);
        Mockito.when(bundle.hasItems()).thenReturn(true);
        Mockito.when(bundle.getItems()).thenReturn(List.of(exposed));
        var report = new ItemDoctorReport(true);
        Assertions.assertThrows(
                IllegalStateException.class,
                () -> NestedModelItems.inspect(outer, report, 1, (child, current, depth) -> {
                    child.setAmount(1);
                    return false;
                }));
        Assertions.assertEquals(3, exposed.getAmount());
        Mockito.verify(bundle, Mockito.never()).setItems(Mockito.anyList());
        Mockito.verify(outer, Mockito.never()).setItemMeta(Mockito.any());
    }

    @Test
    void nestedPreparationCannotEditAnExposedChildBeforeBackup() {
        var exposed = modeled(item(), MODEL);
        var before = exposed.clone();
        var outer = Mockito.mock(ItemStack.class);
        var bundle = Mockito.mock(BundleMeta.class);
        Mockito.when(outer.getItemMeta()).thenReturn(bundle);
        Mockito.when(bundle.hasItems()).thenReturn(true);
        Mockito.when(bundle.getItems()).thenReturn(List.of(exposed));
        var report = new ItemDoctorReport(true);
        boolean changed = NestedModelItems.inspect(outer, report, 1, (copy, current, depth) -> {
            Assertions.assertNotSame(exposed, copy);
            Assertions.assertEquals(before, copy);
            copy.setAmount(17);
            current.failure();
            return true;
        });
        Assertions.assertFalse(changed);
        Assertions.assertEquals(1L, report.getFailures());
        Assertions.assertEquals(before, exposed);
        Mockito.verify(bundle, Mockito.never()).setItems(Mockito.anyList());
        Mockito.verify(outer, Mockito.never()).setItemMeta(Mockito.any());
    }

    @Test
    void checkedMappingResetBacksUpLiveValuesAndPreservesCustomMappings() throws IOException {
        this.mappings.setValue(ID, (Object) 2200080);
        this.mappings.setValue("BRONZE_INGOT", (Object) 123456);
        this.mappings.setValue("MY_ADDON_ITEM", (Object) 654321);
        int reset = Slimefun.getItemTextureService().removeHostedPackMappingsChecked(this.directory);
        Assertions.assertEquals((int) 1, (int) reset);
        Assertions.assertEquals((int) 0, (int) this.mappings.getInt(ID));
        Assertions.assertEquals((int) 123456, (int) this.mappings.getInt("BRONZE_INGOT"));
        Assertions.assertEquals((int) 654321, (int) this.mappings.getInt("MY_ADDON_ITEM"));
        YamlConfiguration saved = YamlConfiguration.loadConfiguration((File) this.mappings.getFile());
        Assertions.assertEquals((int) 0, (int) saved.getInt(ID));
        YamlConfiguration backup = YamlConfiguration.loadConfiguration(
                (File) this.directory.resolve("item-models-current.yml").toFile());
        Assertions.assertEquals((int) 2200080, (int) backup.getInt(ID));
    }

    @Test
    void failedMappingBackupDoesNotChangeLiveMappings() {
        this.mappings.setValue(ID, (Object) 2200080);
        Assertions.assertThrows(
                IOException.class,
                () -> Slimefun.getItemTextureService()
                        .removeHostedPackMappingsChecked(this.directory.resolve("missing")));
        Assertions.assertEquals((int) 2200080, (int) this.mappings.getInt(ID));
    }

    @ParameterizedTest
    @ValueSource(strings = {"networks", "networks-changed"})
    void unavailableQuantumOwnerDefersEvenAnOtherwiseEligibleStack(String namespace) throws IOException {
        this.mappings.setValue(ID, 2200080);
        this.registerTemplate(true);
        var plan = new NumericPackRefreshPlan(Map.of(ID, 2200080), Map.of(ID, 2305060), "test");
        var backup = ResourcePackDoctorBackup.create(directory, "server-update");
        var executor = new ResourcePackModelExecutor(
                backup, new ItemModelEnableExecutor(true, plan), new PortableQuantumUpdate(plan));
        var old = modeled(item(), 2305060.0f);
        var meta = old.getItemMeta();
        meta.getPersistentDataContainer()
                .set(new NamespacedKey(namespace, "quantum_storage"), PersistentDataType.STRING, "unreadable");
        old.setItemMeta(meta);
        Inventory inventory = org.bukkit.Bukkit.createInventory(null, 9);
        inventory.setItem(0, old.clone());
        inventory.setItem(1, old.clone());
        var storage = new NumericSlots.Storage(inventory, "test:");
        var report = new ItemDoctorReport(true);
        var batch = executor.beginPhysicalJournal();
        Assertions.assertEquals(1, executor.inspectSlotSlice(storage, report, 0, () -> true, () -> 0L, 0L, batch));
        Assertions.assertTrue(batch.isEmpty());
        Assertions.assertEquals(1, report.getItemModelReadinessDeferrals());
        Assertions.assertEquals(0, report.getItemModelRepairs());
        Assertions.assertEquals(old, inventory.getItem(0));
        Assertions.assertFalse(Files.exists(backup.directory().resolve("items.tsv")));
    }

    @ParameterizedTest
    @ValueSource(strings = {"alias", "native", "transfer", "restore-native", "repeated", "success"})
    void portablePublicationChecksTheActualWriteAndRestoreCopies(String fault) throws IOException {
        var backup = ResourcePackDoctorBackup.create(directory, "server-update");
        var plan = new NumericPackRefreshPlan(Map.of(ID, 2200080), Map.of(ID, 2305060), "test");
        var bridge = Mockito.mock(PortableQuantumUpdate.class);
        Mockito.when(bridge.active()).thenReturn(true);
        var executor = new ResourcePackModelExecutor(backup, new ItemModelEnableExecutor(true, plan), bridge);
        var marker = new NamespacedKey("networks", "quantum_storage");
        var live = new AtomicReference<ItemStack>();
        var foreign = new ItemStack(Material.DIAMOND, 7);
        var writes = new AtomicInteger();
        var armed = new AtomicBoolean();
        boolean repeated = fault.equals("repeated");
        boolean interrupt = repeated || fault.equals("transfer") || fault.equals("restore-native");
        var interrupted = new IllegalStateException("Interrupted after storing the prepared item");
        class PortableCopy extends ItemStack {
            boolean damaged;

            PortableCopy(ItemStack source) {
                super(source.getType());
                setItemMeta(source.getItemMeta());
            }

            @Override
            public ItemStack clone() {
                var copy = new PortableCopy(this);
                if (armed.compareAndSet(true, false)) {
                    switch (fault) {
                        case "alias" -> {
                            return this;
                        }
                        case "transfer" -> live.set(foreign);
                        case "native", "restore-native" -> copy.damaged = true;
                        default -> {}
                    }
                }
                return copy;
            }

            @Override
            public byte[] serializeAsBytes() {
                byte[] image = super.serializeAsBytes();
                if (damaged) image[image.length - 1] ^= 1;
                return image;
            }
        }
        var original = new PortableCopy(new ItemStack(Material.BARREL));
        var meta = original.getItemMeta();
        meta.getPersistentDataContainer().set(marker, PersistentDataType.STRING, "before");
        original.setItemMeta(meta);
        live.set(original);
        Mockito.when(bridge.inspect(Mockito.any(), Mockito.any())).thenAnswer(call -> {
            ItemStack candidate = call.getArgument(0);
            var next = candidate.getItemMeta();
            next.getPersistentDataContainer().set(marker, PersistentDataType.STRING, "after");
            candidate.setItemMeta(next);
            ItemDoctorReport staged = call.getArgument(1);
            staged.itemModelRepaired();
            armed.set(!interrupt);
            return true;
        });
        var inventory = Mockito.mock(Inventory.class);
        Mockito.when(inventory.getItem(0)).thenAnswer(call -> live.get());
        Mockito.doAnswer(call -> {
                    live.set(call.getArgument(1));
                    int attempt = writes.incrementAndGet();
                    if (attempt == 1 && interrupt) {
                        armed.set(true);
                        throw interrupted;
                    }
                    if (repeated) throw interrupted;
                    return null;
                })
                .when(inventory)
                .setItem(Mockito.eq(0), Mockito.any());
        var storage = new NumericSlots.Storage(inventory, "test:");
        var batch = executor.beginPhysicalJournal();
        batch.stage(0, storage.identity(0), original, true);
        var receipt = batch.seal().force();
        var report = new ItemDoctorReport(true);
        executor.publishSlots(storage, report, () -> true, receipt);
        boolean success = fault.equals("success");
        Assertions.assertFalse(armed.get());
        Assertions.assertEquals(repeated ? 2 : (interrupt || success ? 1 : 0), writes.get());
        Assertions.assertEquals(success ? 1 : 0, report.getItemModelRepairs());
        Assertions.assertEquals(success ? 0 : 1, report.getFailures());
        if (fault.equals("transfer")) Assertions.assertSame(foreign, live.get());
        if (!interrupt && !success) Assertions.assertSame(original, live.get());
        Assertions.assertEquals(
                "before", original.getItemMeta().getPersistentDataContainer().get(marker, PersistentDataType.STRING));
        Assertions.assertThrows(IllegalStateException.class, () -> receipt.claim(backup));
    }

    @Test
    void portableReceiptCannotFallBackToGenericRepairWhenBridgeDisappears() throws IOException {
        this.mappings.setValue(ID, 2200080);
        this.registerTemplate(true);
        var plan = new NumericPackRefreshPlan(Map.of(ID, 2200080), Map.of(ID, 2305060), "test");
        var backup = ResourcePackDoctorBackup.create(directory, "server-update");
        var executor = new ResourcePackModelExecutor(backup, new ItemModelEnableExecutor(true, plan));
        var old = modeled(item(), 2305060.0f);
        Inventory inventory = org.bukkit.Bukkit.createInventory(null, 9);
        inventory.setItem(0, old.clone());
        var storage = new NumericSlots.Storage(inventory, "test:");
        var report = new ItemDoctorReport(true);
        var batch = executor.beginPhysicalJournal();
        batch.stage(0, storage.identity(0), old, true);
        var receipt = batch.seal().force();
        Assertions.assertFalse(executor.publishSlots(storage, report, () -> true, receipt));
        Assertions.assertThrows(IllegalStateException.class, () -> receipt.claim(backup));
        Assertions.assertEquals(0, report.getItemModelRepairs());
        Assertions.assertEquals(old, inventory.getItem(0));
    }

    @Test
    void itemJournalRoundTripPreservesProtectedMetadata() throws IOException {
        ResourcePackDoctorBackup backup = ResourcePackDoctorBackup.create(this.directory, "uninstall");
        ItemStack item = this.item();
        backup.item("player:uuid:12", item);
        String[] fields = Files.readString(backup.directory().resolve("items.tsv"))
                .strip()
                .split("\t");
        Assertions.assertEquals((Object) "player:uuid:12", (Object)
                new String(Base64.getDecoder().decode(fields[0]), StandardCharsets.UTF_8));
        Assertions.assertEquals((Object) "B", (Object) fields[1]);
        Assertions.assertEquals((Object) item, (Object)
                DataUtils.deserializeItemStack(Base64.getDecoder().decode(fields[2])));
    }

    @Test
    void noDeferredModelCleanupExistsWithoutSavedAuthorization() {
        Assertions.assertNull(
                (Object) Slimefun.getItemDoctorService().getResourcePackDoctor().deferredExecutor());
        Assertions.assertFalse((boolean) Slimefun.getItemDoctorService()
                .getResourcePackDoctor()
                .resume(result -> Assertions.fail())
                .accepted());
    }

    @Test
    void numericRefreshUpdatesOnlyRecognizedPreviousOrMissingFirstFloat() {
        this.mappings.setValue(ID, (Object) 2200080);
        this.registerTemplate(true);
        NumericPackRefreshPlan plan = new NumericPackRefreshPlan(Map.of(ID, 2200080), Map.of(ID, 2305060), "test");
        AtomicInteger backups = new AtomicInteger();
        ResourcePackModelExecutor executor = new ResourcePackModelExecutor(
                true, (identity, before) -> backups.incrementAndGet(), new ItemModelEnableExecutor(true, plan));
        ItemStack legacy = modeled(this.item(), 2305060.0f);
        ItemMeta meta = legacy.getItemMeta();
        CustomModelDataComponent component = meta.getCustomModelDataComponent();
        component.setFloats(List.of(2305060.0f, 99123.0f));
        component.setStrings(List.of("custom:opaque"));
        component.setFlags(List.of(true));
        component.setColors(List.of(Color.RED));
        meta.setCustomModelDataComponent(component);
        legacy.setItemMeta(meta);
        ItemStack expected = legacy.clone();
        ItemMeta expectedMeta = expected.getItemMeta();
        CustomModelDataComponent expectedComponent = expectedMeta.getCustomModelDataComponent();
        expectedComponent.setFloats(List.of(2200080.0f, 99123.0f));
        expectedMeta.setCustomModelDataComponent(expectedComponent);
        expected.setItemMeta(expectedMeta);
        ItemDoctorReport report = new ItemDoctorReport(true);
        Assertions.assertTrue(executor.inspectItem(legacy, report));
        Assertions.assertEquals(expected, legacy);
        Assertions.assertEquals(32, legacy.getAmount());
        Assertions.assertFalse(executor.inspectItem(legacy, report));
        ItemStack missing = new ModernMetaStack(this.item());
        Assertions.assertTrue(executor.inspectItem(missing, report));
        ItemStack unknown = modeled(this.item(), 123456.0f);
        ItemStack original = unknown.clone();
        Assertions.assertFalse(executor.inspectItem(unknown, report));
        Assertions.assertEquals(original, unknown);
        Assertions.assertEquals(2, backups.get());
        Assertions.assertEquals(2L, report.getItemModelRepairs());
        Assertions.assertEquals(1L, report.getItemModelConflicts());
    }

    @Test
    void physicalBackupDispatchBalancesDelayedCancelledAndRejectedDelivery() {
        var pending = new AtomicInteger();
        var calls = new AtomicInteger();
        var failures = new java.util.ArrayList<Throwable>();
        var active = new AtomicBoolean(true);
        var queue = new ArrayDeque<Runnable>();
        var accepted = Mockito.mock(TaskHandle.class);
        var cancelled = Mockito.mock(TaskHandle.class);
        Mockito.when(cancelled.isCancelled()).thenReturn(true);
        java.util.function.Function<Runnable, TaskHandle> submit = task -> {
            queue.add(task);
            return accepted;
        };
        NumericPhysicalJournal.dispatch(
                pending,
                active::get,
                submit,
                () -> {
                    Assertions.assertEquals(1, pending.get());
                    NumericPhysicalJournal.dispatch(
                            pending, active::get, submit, calls::incrementAndGet, failures::add);
                    Assertions.assertEquals(2, pending.get());
                },
                failures::add);
        Assertions.assertEquals(1, pending.get());
        queue.remove().run();
        Assertions.assertEquals(1, pending.get());
        Assertions.assertEquals(0, calls.get());
        Runnable publish = queue.remove();
        publish.run();
        publish.run();
        Assertions.assertEquals(1, calls.get());
        Assertions.assertEquals(0, pending.get());
        NumericPhysicalJournal.dispatch(
                pending,
                active::get,
                task -> {
                    queue.add(task);
                    return cancelled;
                },
                calls::incrementAndGet,
                failures::add);
        queue.remove().run();
        NumericPhysicalJournal.dispatch(
                pending,
                active::get,
                task -> {
                    throw new java.util.concurrent.RejectedExecutionException();
                },
                calls::incrementAndGet,
                failures::add);
        NumericPhysicalJournal.dispatch(
                pending,
                active::get,
                submit,
                () -> {
                    throw new java.io.UncheckedIOException(new IOException("simulated force failure"));
                },
                failures::add);
        queue.remove().run();
        NumericPhysicalJournal.dispatch(pending, active::get, submit, calls::incrementAndGet, failures::add);
        active.set(false);
        queue.remove().run();
        Assertions.assertEquals(0, pending.get());
        Assertions.assertEquals(1, calls.get());
        Assertions.assertEquals(3, failures.size());
        Assertions.assertInstanceOf(java.util.concurrent.CancellationException.class, failures.get(0));
        Assertions.assertInstanceOf(java.util.concurrent.RejectedExecutionException.class, failures.get(1));
        Assertions.assertInstanceOf(java.io.UncheckedIOException.class, failures.get(2));
    }

    @Test
    void livePhysicalJournalBoundsPendingWritesAcrossChunksAndReleasesRetiredWork() throws IOException {
        var backup = ResourcePackDoctorBackup.create(directory, "refresh");
        var plan = new NumericPackRefreshPlan(Map.of(ID, 2200080), Map.of(ID, 2305060), "test");
        var service = Mockito.mock(ResourcePackDoctorService.class);
        var scheduler = Mockito.mock(SlimefunScheduler.class);
        var workers = new ArrayDeque<Runnable>();
        var accepted = Mockito.mock(TaskHandle.class);
        Mockito.when(scheduler.runAsync(Mockito.any(Runnable.class))).thenAnswer(call -> {
            workers.add(call.getArgument(0));
            return accepted;
        });
        var live = new NumericLiveJournal();
        var report = new ItemDoctorReport(true);
        var inventory = Mockito.mock(Inventory.class);
        var world = MockBukkit.getMock().addSimpleWorld("busy");
        for (int window = 0; window < 2; window++) {
            var expected = new ResourcePackModelExecutor(backup, new ItemModelEnableExecutor(true, plan));
            Mockito.when(service.deferredExecutor()).thenReturn(expected);
            for (int index = 0; index < 5; index++) {
                var location = new Location(world, 16 * index, 65, 9);
                var journal = expected.beginPhysicalJournal();
                journal.stage(0, "test:" + index, this.item());
                live.submit(
                        scheduler,
                        expected,
                        service,
                        inventory,
                        location,
                        report,
                        () -> Assertions.fail("Worker touched a retired chunk"),
                        journal.seal(),
                        null,
                        () -> Assertions.fail("Retired chunk continued"));
            }
            Assertions.assertEquals(4, workers.size());
            Assertions.assertEquals(window * 5 + 1, report.getItemModelReadinessDeferrals());
            Mockito.when(service.deferredExecutor()).thenReturn(null);
            while (!workers.isEmpty()) workers.remove().run();
            Assertions.assertEquals((window + 1) * 5, report.getItemModelReadinessDeferrals());
            Assertions.assertFalse(Files.exists(backup.directory().resolve("items.tsv")));
        }
        Mockito.verifyNoInteractions(inventory);
        Assertions.assertEquals(0, report.getFailures());
    }

    @ParameterizedTest
    @ValueSource(strings = {"off-on", "close", "retire", "reject"})
    void livePhysicalJournalDiscardsStalePublicationAndAllowsFreshRetry(String action) throws Exception {
        this.mappings.setValue(ID, 2200080);
        this.registerTemplate(true);
        var plan = new NumericPackRefreshPlan(Map.of(ID, 2200080), Map.of(ID, 2305060), "test");
        var backup = ResourcePackDoctorBackup.create(directory, "refresh");
        var path = backup.directory().resolve("items.tsv");
        var active =
                new AtomicReference<>(new ResourcePackModelExecutor(backup, new ItemModelEnableExecutor(true, plan)));
        var service = Mockito.mock(ResourcePackDoctorService.class);
        Mockito.when(service.deferredExecutor()).thenAnswer(call -> active.get());
        var scheduler = Mockito.mock(SlimefunScheduler.class);
        var accepted = Mockito.mock(TaskHandle.class);
        var workers = new ArrayDeque<Runnable>();
        var publications = new ArrayDeque<Runnable>();
        var location = new Location(MockBukkit.getMock().addSimpleWorld("live"), 7, 65, 9);
        var viewer = action.equals("close") || action.equals("retire")
                ? MockBukkit.getMock().addPlayer()
                : null;
        var first = new AtomicBoolean(true);
        Mockito.when(scheduler.isOwnedByCurrentRegion(location)).thenReturn(true);
        Mockito.when(scheduler.runAsync(Mockito.any(Runnable.class))).thenAnswer(call -> {
            workers.add(call.getArgument(0));
            return accepted;
        });
        if (viewer == null) {
            Mockito.when(scheduler.runAtLater(Mockito.eq(location), Mockito.any(Runnable.class), Mockito.eq(1L)))
                    .thenAnswer(call -> {
                        if (action.equals("reject") && first.get()) {
                            throw new java.util.concurrent.RejectedExecutionException();
                        }
                        publications.add(call.getArgument(1));
                        return accepted;
                    });
        } else {
            Mockito.when(scheduler.isOwnedByCurrentRegion(viewer)).thenReturn(true);
            Mockito.when(scheduler.runForLater(
                            Mockito.same(viewer),
                            Mockito.any(Runnable.class),
                            Mockito.any(Runnable.class),
                            Mockito.eq(1L)))
                    .thenAnswer(call -> {
                        // Simulate retirement instead of publication for the first viewer dispatch.
                        publications.add(call.getArgument(action.equals("retire") && first.get() ? 2 : 1));
                        return accepted;
                    });
        }

        var live = new NumericLiveJournal();
        var report = new ItemDoctorReport(true);
        Inventory inventory = org.bukkit.Bukkit.createInventory(null, 9);
        var old = modeled(this.item(), 2305060.0f);
        old.setAmount(13);
        inventory.setItem(8, old.clone());
        var ownerThread = Thread.currentThread();
        var open = new AtomicBoolean(true);
        var continued = new AtomicInteger();
        try (var owners = Mockito.mockStatic(NumericRefreshInventoryOwners.class);
                var worker = java.util.concurrent.Executors.newSingleThreadExecutor()) {
            owners.when(() -> NumericRefreshInventoryOwners.allowsPhysicalSlice(inventory, location, report))
                    .thenReturn(true);
            for (int attempt = 1; attempt <= 2; attempt++) {
                var expected = active.get();
                var journal = expected.beginPhysicalJournal();
                expected.inspectPhysicalSlice(inventory, location, report, 0, () -> true, () -> 0L, journal);
                live.submit(
                        scheduler,
                        expected,
                        service,
                        inventory,
                        location,
                        report,
                        () -> {
                            Assertions.assertSame(
                                    ownerThread, Thread.currentThread(), "Worker checked live inventory access");
                            return open.get();
                        },
                        journal.seal(),
                        viewer,
                        continued::incrementAndGet);
                if (first.get()) Assertions.assertFalse(Files.exists(path));
                Assertions.assertTrue(publications.isEmpty());
                worker.submit(workers.remove()).get(5, java.util.concurrent.TimeUnit.SECONDS);
                Assertions.assertEquals(attempt, Files.readAllLines(path).size());
                Assertions.assertEquals(old, inventory.getItem(8));
                Assertions.assertEquals(0, report.getItemModelRepairs());
                Assertions.assertEquals(0, continued.get());
                if (first.get() && action.equals("off-on")) {
                    // The replacement window shares the same backup and plan, but has a distinct authorization.
                    active.set(null);
                    active.set(new ResourcePackModelExecutor(backup, new ItemModelEnableExecutor(true, plan)));
                }
                if (first.get() && action.equals("close")) open.set(false);
                if (first.get() && action.equals("reject")) Assertions.assertTrue(publications.isEmpty());
                else publications.remove().run();
                if (first.getAndSet(false)) {
                    Assertions.assertEquals(old, inventory.getItem(8));
                    Assertions.assertEquals(0, report.getItemModelRepairs());
                    Assertions.assertEquals(0, continued.get());
                    open.set(true);
                }
            }
            var repaired = modeled(this.item(), MODEL);
            repaired.setAmount(13);
            Assertions.assertEquals(repaired, inventory.getItem(8));
            Assertions.assertEquals(1, report.getItemModelRepairs());
            Assertions.assertEquals(action.equals("reject") ? 1 : 0, report.getFailures());
            Assertions.assertEquals(1, continued.get());
            Assertions.assertTrue(workers.isEmpty());
            Assertions.assertTrue(publications.isEmpty());
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"retirement", "menu", "transfer", "unchanged"})
    void forcedPlacedBackupCannotAuthorizeAStaleMenu(String change) throws IOException {
        var backup = ResourcePackDoctorBackup.create(directory, "refresh");
        var batch = new NumericPhysicalJournal(backup);
        var controller = Mockito.mock(BlockDataController.class);
        var data = Mockito.mock(SlimefunBlockData.class);
        var menu = Mockito.mock(me.mrCookieSlime.Slimefun.api.inventory.BlockMenu.class);
        var inventory = Mockito.mock(Inventory.class);
        Mockito.when(data.getBlockMenu()).thenReturn(menu);
        Mockito.when(menu.toInventory()).thenReturn(inventory);
        Mockito.when(inventory.getHolder(false)).thenReturn(menu);
        Mockito.when(controller.isCurrentDoctorInventoryOwner(data)).thenReturn(true);
        var guard = PortableQuantumUpdate.placedMenuGuard(controller, data, batch, () -> true);
        Assertions.assertTrue(guard.getAsBoolean());

        String owner = "PLACED_QUANTUM:world;7:65:9:NTW_QUANTUM_STORAGE_14:7000000123:9000000009:true:";
        batch.stage(0, owner + "template", new ItemStack(Material.DIAMOND));
        batch.stage(1, owner + "display", new ItemStack(Material.PAPER));
        batch.stage(2, owner + "output", new ItemStack(Material.DIAMOND, 64));
        var pending = batch.seal();
        var receipt = pending.force();
        switch (change) {
            case "retirement" ->
                Mockito.when(controller.isCurrentDoctorInventoryOwner(data)).thenReturn(false);
            case "menu" -> Mockito.when(data.getBlockMenu()).thenReturn(null);
            case "transfer" -> Mockito.when(menu.captureChangeSequence()).thenReturn(1L);
            case "unchanged" -> {}
            default -> Assertions.fail(change);
        }
        pending.claim(receipt);
        Assertions.assertEquals(change.equals("unchanged"), guard.getAsBoolean());
        Mockito.verify(inventory, Mockito.never()).getItem(Mockito.anyInt());
        Assertions.assertEquals(
                3, Files.readAllLines(backup.directory().resolve("items.tsv")).size());
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "no-display",
                "wrong-tier",
                "mixed-ledger",
                "over-limit",
                "negative",
                "overflow",
                "void-flag",
                "substituted",
                "output-meta",
                "overstack",
                "wrong-order",
                "extra"
            })
    void placedQuantumRejectsInconsistentOriginalsBeforeWritingAnyRow(String fault) throws IOException {
        var batch = new NumericPhysicalJournal(ResourcePackDoctorBackup.create(directory, "refresh"));
        var originals = new PlacedQuantumJournal();
        String tier = "NTW_QUANTUM_STORAGE_14";
        String ledger =
                switch (fault) {
                    case "wrong-tier" -> "NTW_QUANTUM_STORAGE_13:4:10:false:";
                    case "over-limit" -> tier + ":11:10:false:";
                    case "negative" -> tier + ":-1:10:false:";
                    case "overflow" -> tier + ":1:9223372036854775808:true:";
                    case "void-flag" -> tier + ":1:10:yes:";
                    default -> tier + ":4:10:false:";
                };
        var template = item().asQuantity(1);
        var other = new ItemStack(template.getType());
        originals.accept(
                ledger + (fault.equals("wrong-order") ? "display" : "template"),
                fault.equals("substituted") ? other : template);
        if (!fault.equals("no-display")) {
            String display = fault.equals("mixed-ledger") ? tier + ":3:10:false:" : ledger;
            originals.accept(display + (fault.equals("wrong-order") ? "template" : "display"), template);
        }
        originals.accept(
                ledger + "output",
                fault.equals("output-meta") ? other : template.asQuantity(fault.equals("overstack") ? 65 : 7));
        if (fault.equals("extra")) originals.accept(ledger + "reserve", template);

        Assertions.assertFalse(originals.stage(batch, "world;7:65:9", tier, template));
        Assertions.assertTrue(batch.isEmpty());
    }

    @ParameterizedTest
    @ValueSource(ints = {0, 1, 2})
    void placedQuantumRefusesUnstableStorageBytesAtAnyRow(int unstable) throws IOException {
        var backup = ResourcePackDoctorBackup.create(directory, "refresh");
        var batch = new NumericPhysicalJournal(backup);
        var originals = new PlacedQuantumJournal();
        String tier = "NTW_QUANTUM_STORAGE_14";
        String ledger = tier + ":0:9000000009:true:";
        var template = item().asQuantity(1);
        var rows = List.of(template, template.clone(), template.asQuantity(64));
        originals.accept(ledger + "template", rows.get(0));
        originals.accept(ledger + "display", rows.get(1));
        originals.accept(ledger + "output", rows.get(2));

        // Simulate a codec that reconstructs equal stacks but changes opaque bytes on re-encode.
        var decoded = rows.get(unstable).clone();
        var index = new AtomicInteger();
        try (var codec = Mockito.mockStatic(DataUtils.class, Mockito.CALLS_REAL_METHODS)) {
            codec.when(() -> DataUtils.deserializeItemStack(Mockito.any(byte[].class)))
                    .thenAnswer(call -> {
                        if (index.getAndIncrement() == unstable) return decoded;
                        return call.callRealMethod();
                    });
            codec.when(() -> DataUtils.serializeItemStackBytesForStorage(Mockito.same(decoded)))
                    .thenReturn(new byte[] {1, 2, 3});
            Assertions.assertThrows(IOException.class, () -> originals.stage(batch, "world;7:65:9", tier, template));
        }
        Assertions.assertEquals(unstable + 1, index.get());
        Assertions.assertTrue(batch.isEmpty());
        Assertions.assertThrows(IllegalStateException.class, batch::seal);
        Assertions.assertTrue(Files.notExists(backup.directory().resolve("items.tsv")));
    }

    @Test
    void placedQuantumRefusesDisplayModelLossDuringBackup() throws IOException {
        var backup = ResourcePackDoctorBackup.create(directory, "refresh");
        var batch = new NumericPhysicalJournal(backup);
        var originals = new PlacedQuantumJournal();
        String tier = "NTW_QUANTUM_STORAGE_14";
        String ledger = tier + ":7000000123:9000000009:false:";
        var template = item().asQuantity(1);
        var display = modeled(template, MODEL);
        var decoded = DataUtils.deserializeItemStack(DataUtils.serializeItemStackBytesForStorage(display));
        Assertions.assertEquals(display, decoded);
        Assertions.assertFalse(ResourcePackModelExecutor.sameNumericSlot(display, decoded));
        originals.accept(ledger + "template", template);
        originals.accept(ledger + "display", display);
        originals.accept(ledger + "output", template.asQuantity(64));

        Assertions.assertThrows(IOException.class, () -> originals.stage(batch, "world;7:65:9", tier, template));
        Assertions.assertTrue(batch.isEmpty());
        Assertions.assertThrows(IllegalStateException.class, batch::seal);
        Assertions.assertTrue(Files.notExists(backup.directory().resolve("items.tsv")));
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void placedQuantumJournalKeepsDetachedImagesAndPaidOutputSeparateFromReserve(boolean paid) throws IOException {
        var backup = ResourcePackDoctorBackup.create(directory, "refresh");
        var batch = new NumericPhysicalJournal(backup);
        String tier = "NTW_QUANTUM_STORAGE_14";
        String ledger = tier + (paid ? ":0:9000000009:true:" : ":7000000123:9000000009:false:");
        var template = item().asQuantity(1);
        var display = template.clone();
        display.editMeta(meta -> meta.lore(List.of(Component.text("Storage status"))));
        var output = template.asQuantity(64);
        var originals = new PlacedQuantumJournal();
        originals.accept(ledger + "template", template.clone());
        originals.accept(ledger + "display", display);
        if (paid) originals.accept(ledger + "output", output);
        var expected = List.of(template, display.clone(), output.clone());
        display.setAmount(2);
        output.setAmount(1);

        Assertions.assertTrue(originals.stage(batch, "world;7:65:9", tier, template));
        var pending = batch.seal();
        pending.claim(pending.force());
        var rows = Files.readAllLines(backup.directory().resolve("items.tsv"));
        Assertions.assertEquals(paid ? 3 : 2, rows.size());
        for (int i = 0; i < rows.size(); i++) {
            var fields = rows.get(i).split("\t");
            String role = List.of("template", "display", "output").get(i);
            Assertions.assertEquals(
                    "PLACED_QUANTUM:world;7:65:9:" + ledger + role,
                    new String(Base64.getDecoder().decode(fields[0]), StandardCharsets.UTF_8));
            Assertions.assertEquals(
                    expected.get(i),
                    DataUtils.deserializeItemStack(Base64.getDecoder().decode(fields[2])));
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void placedQuantumDefersLargeOriginalsAsOneUnit(boolean paid) throws IOException {
        var backup = ResourcePackDoctorBackup.create(directory, "refresh");
        var batch = new NumericPhysicalJournal(backup);
        var originals = new PlacedQuantumJournal();
        String tier = "NTW_QUANTUM_STORAGE_14";
        String ledger = tier + ":7:9000000009:false:";
        var template = item().asQuantity(1);
        var random = new java.util.Random(42);
        template.editMeta(meta -> {
            for (int i = 0; i < 4; i++) {
                byte[] bytes = new byte[30000];
                random.nextBytes(bytes);
                meta.getPersistentDataContainer()
                        .set(
                                NamespacedKey.fromString("addon:opaque_" + i),
                                PersistentDataType.STRING,
                                Base64.getEncoder().encodeToString(bytes));
            }
        });
        int size = ResourcePackDoctorBackup.itemLine("template", template).length();
        Assertions.assertTrue(size < 256 * 1024 && size * 2 > 256 * 1024, "Row size " + size);
        originals.accept(ledger + "template", template);
        originals.accept(ledger + "display", template);
        if (paid) originals.accept(ledger + "output", template.asQuantity(64));

        Assertions.assertFalse(originals.stage(batch, "world;7:65:9", tier, template));
        Assertions.assertTrue(batch.isEmpty());
        Assertions.assertThrows(IllegalStateException.class, batch::seal);
        Assertions.assertTrue(Files.notExists(backup.directory().resolve("items.tsv")));
        Assertions.assertFalse(backup.itemJournalFailed());
    }

    @ParameterizedTest
    @ValueSource(strings = {"below", "limit", "error"})
    void placedQuantumChecksTheFinalOutputRowBeforeSealing(String boundary) throws IOException {
        var backup = ResourcePackDoctorBackup.create(directory, "refresh");
        var batch = new NumericPhysicalJournal(backup);
        var originals = new PlacedQuantumJournal();
        String tier = "NTW_QUANTUM_STORAGE_14";
        String ledger = tier + ":0:9000000009:true:";
        var template = item().asQuantity(1);
        originals.accept(ledger + "template", template);
        originals.accept(ledger + "display", template);
        originals.accept(ledger + "output", template.asQuantity(64));

        try (var codec = Mockito.mockStatic(ResourcePackDoctorBackup.class)) {
            var rows = codec.when(() -> ResourcePackDoctorBackup.itemLine(
                            Mockito.anyString(), Mockito.any(), Mockito.any(byte[].class)))
                    .thenReturn("a\n", "b\n");
            if (boundary.equals("error")) {
                rows.thenThrow(new IOException("output encoding failed"));
                Assertions.assertThrows(IOException.class, () -> originals.stage(batch, "block", tier, template));
            } else {
                boolean fits = boundary.equals("below");
                rows.thenReturn("x".repeat(256 * 1024 - (fits ? 6 : 5)) + "\n");
                Assertions.assertEquals(fits, originals.stage(batch, "block", tier, template));
                if (fits) {
                    Assertions.assertNotNull(batch.seal());
                    return;
                }
            }
        }
        Assertions.assertTrue(batch.isEmpty());
        Assertions.assertThrows(IllegalStateException.class, batch::seal);
        Assertions.assertTrue(Files.notExists(backup.directory().resolve("items.tsv")));
    }

    @Test
    void placedQuantumRequiresItsOwnForcedJournalEvenForIdenticalSnapshots() throws Exception {
        var backup = ResourcePackDoctorBackup.create(directory, "refresh");
        var first = new NumericPhysicalJournal(backup);
        var second = new NumericPhysicalJournal(backup);
        String owner = "PLACED_QUANTUM:world;7:65:9:NTW_QUANTUM_STORAGE_14:7000000123:9000000009:true:";
        var template = new ItemStack(Material.DIAMOND);
        var output = new ItemStack(Material.DIAMOND, 64);
        for (var batch : List.of(first, second)) {
            batch.stage(0, owner + "template", template);
            batch.stage(1, owner + "display", template);
            batch.stage(2, owner + "output", output);
        }
        var pending = first.seal();
        var other = second.seal();
        var receipt = pending.force();
        Assertions.assertThrows(IllegalStateException.class, () -> other.claim(receipt));
        pending.claim(receipt);
        Assertions.assertThrows(IllegalStateException.class, () -> pending.claim(receipt));
        Assertions.assertEquals(
                3, Files.readAllLines(backup.directory().resolve("items.tsv")).size());
    }

    @ParameterizedTest
    @ValueSource(strings = {"missing", "empty", "lost-output", "extra-row", "changed-tail"})
    void placedQuantumStopsActivePassWhenEarlierBackupEvidenceChanges(String damage) throws IOException {
        var backup = ResourcePackDoctorBackup.create(directory, "server-update");
        var path = backup.directory().resolve("items.tsv");
        String owner = "PLACED_QUANTUM:world;7:65:9:NTW_QUANTUM_STORAGE_14:7000000123:9000000009:true:";
        var first = new NumericPhysicalJournal(backup);
        first.stage(0, owner + "template", new ItemStack(Material.DIAMOND));
        first.stage(1, owner + "display", new ItemStack(Material.PAPER));
        first.stage(2, owner + "output", new ItemStack(Material.DIAMOND, 64));
        var awaitingOwner = first.seal();
        var receipt = awaitingOwner.force();
        var original = Files.readString(path);
        var lines = Files.readAllLines(path);
        switch (damage) {
            case "missing" -> Files.delete(path);
            case "empty" -> Files.writeString(path, "");
            case "lost-output" -> Files.writeString(path, lines.getFirst() + "\n" + lines.get(1) + "\n");
            case "extra-row" -> Files.writeString(path, original + lines.getFirst() + "\n");
            case "changed-tail" -> {
                int offset = original.length() - 8;
                String changed = original.charAt(offset) == 'A' ? "B" : "A";
                Files.writeString(path, original.substring(0, offset) + changed + original.substring(offset + 1));
            }
            default -> Assertions.fail(damage);
        }
        var evidence = Files.exists(path) ? Files.readString(path) : null;
        var next = new NumericPhysicalJournal(backup);
        next.stage(0, "player:other:0", new ItemStack(Material.EMERALD));
        var pending = next.seal();
        Assertions.assertThrows(IOException.class, pending::force);
        Assertions.assertEquals(evidence, Files.exists(path) ? Files.readString(path) : null);
        Assertions.assertThrows(IllegalStateException.class, () -> awaitingOwner.claim(receipt));

        // Restoring the path must not silently reauthorize a failed pass.
        Files.writeString(path, original);
        Assertions.assertThrows(IOException.class, () -> backup.item("later", new ItemStack(Material.STONE)));
        Assertions.assertEquals(original, Files.readString(path));
    }

    @Test
    void intactItemBatchesRemainClaimableOutOfOrderAndRowFailuresStaySeparate() throws IOException {
        var backup = ResourcePackDoctorBackup.create(directory, "server-update");
        var item = new ItemStack(Material.DIAMOND, 7);
        var stored = PersistedItemStorageMaintenance.StoredItemValue.current(item);
        var first = new NumericPhysicalJournal(backup);
        first.stage(0, "player:one:0", item);
        var pending = first.seal();
        var receipt = pending.force();
        backup.row("block:one", stored);
        backup.items(Map.of("block:two", item));
        var rows = backup.directory().resolve("rows.tsv");
        Files.delete(rows);
        Assertions.assertThrows(IOException.class, () -> backup.row("block:three", stored));
        Assertions.assertFalse(Files.exists(rows));

        var second = new NumericPhysicalJournal(backup);
        second.stage(1, "player:one:1", item);
        var other = second.seal();
        other.claim(other.force());
        pending.claim(receipt);
        Assertions.assertEquals(
                3, Files.readAllLines(backup.directory().resolve("items.tsv")).size());
    }

    @Test
    void failedAppendRevokesEarlierUnclaimedReceiptsWithoutRequiringAnOwnerDiskRead() throws IOException {
        var backup = ResourcePackDoctorBackup.create(directory, "refresh");
        var journal = new NumericPhysicalJournal(backup);
        journal.stage(0, "player:one:0", new ItemStack(Material.DIAMOND));
        var pending = journal.seal();
        var receipt = pending.force();
        var path = backup.directory().resolve("items.tsv");
        Files.writeString(path, "partial", java.nio.file.StandardOpenOption.APPEND);
        Assertions.assertThrows(IOException.class, () -> backup.item("later", new ItemStack(Material.STONE)));
        Assertions.assertThrows(IllegalStateException.class, () -> pending.claim(receipt));
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void journalFailureBeforeOwnerCallbackCountsFailureWithoutAccessingSlots(boolean player) throws IOException {
        var backup = ResourcePackDoctorBackup.create(directory, "refresh");
        var plan = new NumericPackRefreshPlan(Map.of(ID, 2200080), Map.of(ID, 2305060), "test");
        var executor = new ResourcePackModelExecutor(backup, new ItemModelEnableExecutor(true, plan));
        var journal = executor.beginPhysicalJournal();
        journal.stage(0, "pending:0", new ItemStack(Material.DIAMOND));
        var receipt = journal.seal().force();
        Files.delete(backup.directory().resolve("items.tsv"));
        Assertions.assertThrows(IOException.class, () -> backup.item("later", new ItemStack(Material.STONE)));

        var inventory = Mockito.mock(Inventory.class);
        var report = new ItemDoctorReport(true);
        var slots = new NumericSlots.Storage(inventory, "pending:");
        if (player) {
            Assertions.assertFalse(executor.publishSlots(slots, report, () -> true, receipt));
        } else {
            Assertions.assertFalse(
                    executor.publishPhysical(inventory, new Location(null, 1, 2, 3), report, () -> true, receipt));
        }
        Assertions.assertEquals(1, report.getFailures());
        Assertions.assertEquals(0, report.getItemModelRepairs());
        Assertions.assertThrows(IllegalStateException.class, () -> receipt.claim(backup));
        Mockito.verifyNoInteractions(inventory);
    }

    @ParameterizedTest
    @ValueSource(ints = {1, 2, 3})
    void placedQuantumReopenRequiresFreshGroupAfterInterruptedWrite(int startedRows) throws IOException {
        var backup = ResourcePackDoctorBackup.create(directory, "refresh");
        var path = backup.directory().resolve("items.tsv");
        String owner = "PLACED_QUANTUM:world;7:65:9:NTW_QUANTUM_STORAGE_14:7000000123:9000000009:true:";
        var template = new ItemStack(Material.DIAMOND);
        var display = new ItemStack(Material.PAPER);
        var first = new NumericPhysicalJournal(backup);
        first.stage(0, owner + "template", template);
        first.stage(1, owner + "display", display);
        first.stage(2, owner + "output", new ItemStack(Material.DIAMOND, 64));
        var oldReceipt = first.seal().force();
        var lines = Files.readAllLines(path);
        Assertions.assertEquals(3, lines.size());

        // Simulate a crash between rows or just before the final newline of the paid output.
        String prefix = String.join("\n", lines.subList(0, startedRows));
        boolean tornOutput = startedRows == 3;
        if (!tornOutput) prefix += "\n";
        Files.writeString(path, prefix);

        var retry = new NumericPhysicalJournal(new ResourcePackDoctorBackup(backup.directory()));
        var remaining = new ItemStack(Material.DIAMOND, 7);
        retry.stage(0, owner + "template", template);
        retry.stage(1, owner + "display", display);
        retry.stage(2, owner + "output", remaining);
        var pending = retry.seal();
        Assertions.assertThrows(IllegalStateException.class, () -> pending.claim(oldReceipt));
        if (tornOutput) {
            Assertions.assertThrows(IOException.class, pending::force);
            Assertions.assertEquals(prefix, Files.readString(path));
            return;
        }

        var receipt = pending.force();
        pending.claim(receipt);
        var saved = Files.readAllLines(path);
        Assertions.assertEquals(startedRows + 3, saved.size());
        Assertions.assertEquals(lines.subList(0, startedRows), saved.subList(0, startedRows));
        Assertions.assertEquals(lines.subList(0, 2), saved.subList(startedRows, startedRows + 2));
        String[] output = saved.getLast().split("\t");
        String key = new String(Base64.getDecoder().decode(output[0]), StandardCharsets.UTF_8);
        Assertions.assertEquals(owner + "output", key);
        Assertions.assertEquals(
                remaining, DataUtils.deserializeItemStack(Base64.getDecoder().decode(output[2])));
    }

    @ParameterizedTest
    @CsvSource({"1, false", "2, false", "3, false", "2, true"})
    void transientOwnerLossRetiresEntireForcedReceipt(int retirementRead, boolean throwsOnCheck) throws IOException {
        this.mappings.setValue(ID, 2200080);
        this.registerTemplate(true);
        var plan = new NumericPackRefreshPlan(Map.of(ID, 2200080), Map.of(ID, 2305060), "test");
        var backup = ResourcePackDoctorBackup.create(directory, "server-update");
        var executor = new ResourcePackModelExecutor(backup, new ItemModelEnableExecutor(true, plan));
        var batch = executor.beginPhysicalJournal();
        var original = modeled(item(), 2305060.0f);
        var contents = new ItemStack[] {original.clone(), original.clone()};
        var inventory = Mockito.mock(Inventory.class);
        var slots = new NumericSlots.Storage(inventory, "player:one:");
        for (int i = 0; i < contents.length; i++) batch.stage(i, slots.identity(i), contents[i]);
        var receipt = batch.seal().force();

        // Lose the player inventory for just one check after the initial read, comparison or readback.
        var retired = new AtomicBoolean();
        var reads = new AtomicInteger();
        Mockito.when(inventory.getItem(Mockito.anyInt())).thenAnswer(call -> {
            if (reads.incrementAndGet() == retirementRead) retired.set(true);
            return contents[(int) call.getArgument(0)];
        });
        Mockito.doAnswer(call -> {
                    contents[(int) call.getArgument(0)] = call.getArgument(1);
                    return null;
                })
                .when(inventory)
                .setItem(Mockito.anyInt(), Mockito.any(ItemStack.class));

        var report = new ItemDoctorReport(true);
        Assertions.assertFalse(executor.publishSlots(
                slots,
                report,
                () -> {
                    if (!retired.getAndSet(false)) return true;
                    if (throwsOnCheck) throw new IllegalStateException("Inventory unavailable");
                    return false;
                },
                receipt));
        Mockito.verify(inventory, Mockito.never()).getItem(1);
        Mockito.verify(inventory, Mockito.times(retirementRead == 3 ? 1 : 0))
                .setItem(Mockito.anyInt(), Mockito.any(ItemStack.class));
        Assertions.assertEquals(retirementRead == 3 ? modeled(item(), MODEL) : original, contents[0]);
        Assertions.assertEquals(original, contents[1]);
        Assertions.assertEquals(0, report.getItemModelRepairs());
        Assertions.assertThrows(IllegalStateException.class, () -> receipt.claim(backup));
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void interruptedJournalStopsClaimedBatchBeforeNextWrite(boolean beforeFirstWrite) throws IOException {
        this.mappings.setValue(ID, 2200080);
        this.registerTemplate(true);
        var plan = new NumericPackRefreshPlan(Map.of(ID, 2200080), Map.of(ID, 2305060), "test");
        var backup = ResourcePackDoctorBackup.create(directory, "server-update");
        var executor = new ResourcePackModelExecutor(backup, new ItemModelEnableExecutor(true, plan));
        var batch = executor.beginPhysicalJournal();
        var original = modeled(item(), 2305060.0f);
        var contents = new ItemStack[] {original.clone(), original.clone()};
        var inventory = Mockito.mock(Inventory.class);
        var slots = new NumericSlots.Storage(inventory, "player:one:");
        for (int i = 0; i < contents.length; i++) batch.stage(i, slots.identity(i), contents[i]);
        var receipt = batch.seal().force();
        var path = backup.directory().resolve("items.tsv");
        var other = executor.beginPhysicalJournal();
        other.stage(0, "player:two:0", original);
        var waiting = other.seal();
        var writes = new AtomicInteger();
        var reads = new AtomicInteger();
        Mockito.when(inventory.getItem(Mockito.anyInt())).thenAnswer(call -> {
            int slot = call.getArgument(0);
            // Another append discovers missing evidence during the final comparison or the readback.
            if (slot == 0 && reads.incrementAndGet() == (beforeFirstWrite ? 2 : 3)) {
                Files.delete(path);
                Assertions.assertThrows(IOException.class, waiting::force);
            }
            return contents[slot];
        });
        Mockito.doAnswer(call -> {
                    writes.incrementAndGet();
                    contents[(int) call.getArgument(0)] = call.getArgument(1);
                    return null;
                })
                .when(inventory)
                .setItem(Mockito.anyInt(), Mockito.any(ItemStack.class));

        var report = new ItemDoctorReport(true);
        boolean completed = executor.publishSlots(slots, report, () -> true, receipt);
        Assertions.assertTrue(backup.itemJournalFailed());
        Assertions.assertEquals(beforeFirstWrite ? 0 : 1, writes.get());
        Assertions.assertEquals(beforeFirstWrite ? original : modeled(item(), MODEL), contents[0]);
        Assertions.assertEquals(original, contents[1]);
        Assertions.assertFalse(completed);
        Assertions.assertEquals(1, report.getFailures());
        Assertions.assertEquals(0, report.getItemModelRepairs());
        Assertions.assertThrows(IllegalStateException.class, () -> receipt.claim(backup));
        Assertions.assertFalse(Files.exists(path));
    }

    @Test
    void receiptCannotAuthorizeAnotherWriterEvenWhenReopenedAtSamePath() throws IOException {
        var plan = new NumericPackRefreshPlan(Map.of(ID, 2200080), Map.of(ID, 2305060), "test");
        var backup = ResourcePackDoctorBackup.create(directory, "server-update");
        var batch = new NumericPhysicalJournal(backup);
        batch.stage(0, "player:one:0", new ItemStack(Material.DIAMOND));
        var receipt = batch.seal().force();
        var reopened = new ResourcePackDoctorBackup(backup.directory());
        var executor = new ResourcePackModelExecutor(reopened, new ItemModelEnableExecutor(true, plan));
        var report = new ItemDoctorReport(true);
        var inventory = Mockito.mock(Inventory.class);
        var slots = new NumericSlots.Storage(inventory, "player:one:");
        Assertions.assertFalse(executor.publishSlots(slots, report, () -> true, receipt));
        Assertions.assertEquals(1, report.getFailures());
        Assertions.assertThrows(IllegalStateException.class, () -> receipt.claim(backup));
        Mockito.verifyNoInteractions(inventory);
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void placedQuantumSaveRequiresAnIntactJournalThroughAcknowledgement(boolean interrupted) throws IOException {
        var backup = ResourcePackDoctorBackup.create(directory, "server-update");
        var batch = new NumericPhysicalJournal(backup);
        batch.stage(0, "PLACED_QUANTUM:one:template", new ItemStack(Material.DIAMOND));
        batch.stage(1, "PLACED_QUANTUM:one:display", new ItemStack(Material.PAPER));
        batch.stage(2, "PLACED_QUANTUM:one:output", new ItemStack(Material.DIAMOND, 64));
        var pending = batch.seal();
        pending.claim(pending.force());
        var report = new ItemDoctorReport(true);
        var save = new java.util.concurrent.CompletableFuture<Void>();
        var tracked = NumericInventorySave.placedQuantum(report, backup, save);
        Assertions.assertTrue(batch.intact());
        if (interrupted) {
            Files.delete(backup.directory().resolve("items.tsv"));
            Assertions.assertThrows(IOException.class, () -> backup.item("other", item()));
            Assertions.assertFalse(batch.intact());
        }
        Assertions.assertFalse(tracked.isDone());
        Assertions.assertEquals(0, report.getItemModelRepairs());
        save.complete(null);
        tracked.join();
        Assertions.assertEquals(interrupted ? 1 : 0, report.getFailures());
        Assertions.assertEquals(interrupted ? 0 : 1, report.getItemModelRepairs());
        Assertions.assertEquals(interrupted ? 0 : 1, report.getRepairedStacks());
    }

    @Test
    void asynchronousJournalIsDurableBeforeOwnerPublicationAndCountsEachSlotOnce() throws Exception {
        this.mappings.setValue(ID, 2200080);
        this.registerTemplate(true);
        var plan = new NumericPackRefreshPlan(Map.of(ID, 2200080), Map.of(ID, 2305060), "test");
        var backup = ResourcePackDoctorBackup.create(directory, "refresh");
        var executor = new ResourcePackModelExecutor(backup, new ItemModelEnableExecutor(true, plan));
        var path = backup.directory().resolve("items.tsv");
        Location location = new Location(MockBukkit.getMock().addSimpleWorld("durable"), 7, 65, 9);
        Inventory inventory = org.bukkit.Bukkit.createInventory(null, 9);
        var old = modeled(this.item(), 2305060.0f);
        for (int i = 5; i < 9; i++) inventory.setItem(i, old.clone());
        var report = new ItemDoctorReport(true);
        try (var owners = Mockito.mockStatic(NumericRefreshInventoryOwners.class)) {
            owners.when(() -> NumericRefreshInventoryOwners.allowsPhysicalSlice(inventory, location, report))
                    .thenReturn(true);
            var journal = executor.beginPhysicalJournal();
            Assertions.assertEquals(
                    -1, executor.inspectPhysicalSlice(inventory, location, report, 0, () -> true, () -> 0L, journal));
            Assertions.assertTrue(journal.full());
            Assertions.assertFalse(Files.exists(path));
            var pending = journal.seal();
            Assertions.assertThrows(IllegalStateException.class, journal::seal);
            Assertions.assertEquals(0, report.getItemModelRepairs());
            for (int i = 5; i < 9; i++) Assertions.assertEquals(old, inventory.getItem(i));
            NumericPhysicalJournal.Receipt receipt;
            try (var worker = java.util.concurrent.Executors.newSingleThreadExecutor()) {
                receipt = worker.submit(pending::force).get(5, java.util.concurrent.TimeUnit.SECONDS);
            }
            Assertions.assertThrows(IOException.class, pending::force);
            var lines = Files.readAllLines(path);
            Assertions.assertEquals(4, lines.size());
            for (int i = 5; i < 9; i++) {
                Assertions.assertEquals(old, inventory.getItem(i));
                String id = "block:" + location.getWorld().getUID() + ":7:65:9:" + i;
                Assertions.assertEquals(
                        ResourcePackDoctorBackup.itemLine(id, old).strip(), lines.get(i - 5));
            }
            var replaced = old.clone();
            replaced.setAmount(old.getAmount() + 1);
            inventory.setItem(6, replaced);
            inventory.setItem(7, new ItemStack(Material.EMERALD, 13));
            Assertions.assertTrue(executor.publishPhysical(inventory, location, report, () -> true, receipt));
            Assertions.assertEquals(replaced, inventory.getItem(6));
            Assertions.assertEquals(new ItemStack(Material.EMERALD, 13), inventory.getItem(7));
            for (int i : new int[] {5, 8})
                Assertions.assertEquals(modeled(this.item(), 2200080.0f), inventory.getItem(i));
            Assertions.assertEquals(2, report.getItemModelRepairs());
            Assertions.assertEquals(4, report.getScannedStacks());
            Assertions.assertEquals(0, report.getFailures());
            Assertions.assertEquals(2, report.getItemModelReadinessDeferrals());
            Assertions.assertEquals(lines, Files.readAllLines(path));
            Assertions.assertThrows(
                    IllegalStateException.class,
                    () -> executor.publishPhysical(inventory, location, report, () -> true, receipt));
        }
    }

    @Test
    void partialJournalOrStaleOwnerCannotAuthorizePhysicalWrites() throws Exception {
        this.mappings.setValue(ID, 2200080);
        this.registerTemplate(true);
        var plan = new NumericPackRefreshPlan(Map.of(ID, 2200080), Map.of(ID, 2305060), "test");
        var backup = ResourcePackDoctorBackup.create(directory, "refresh");
        var executor = new ResourcePackModelExecutor(backup, new ItemModelEnableExecutor(true, plan));
        var path = backup.directory().resolve("items.tsv");
        Location location = new Location(MockBukkit.getMock().addSimpleWorld("stale"), 7, 65, 9);
        Inventory inventory = org.bukkit.Bukkit.createInventory(null, 9);
        var old = modeled(this.item(), 2305060.0f);
        inventory.setItem(8, old.clone());
        var report = new ItemDoctorReport(true);
        try (var owners = Mockito.mockStatic(NumericRefreshInventoryOwners.class)) {
            owners.when(() -> NumericRefreshInventoryOwners.allowsPhysicalSlice(inventory, location, report))
                    .thenReturn(true);
            var journal = executor.beginPhysicalJournal();
            executor.inspectPhysicalSlice(inventory, location, report, 0, () -> true, () -> 0L, journal);
            var receipt = journal.seal().force();
            owners.when(() -> NumericRefreshInventoryOwners.allowsPhysicalSlice(inventory, location, report))
                    .thenReturn(false);
            Assertions.assertFalse(executor.publishPhysical(inventory, location, report, () -> true, receipt));
            Assertions.assertEquals(old, inventory.getItem(8));
            Assertions.assertEquals(0, report.getItemModelRepairs());
            Files.writeString(path, "partial", java.nio.file.StandardOpenOption.APPEND);
            var malformed = Files.readAllBytes(path);
            var failed = executor.beginPhysicalJournal();
            failed.stage(8, "test:8", old);
            var pending = failed.seal();
            Assertions.assertThrows(IOException.class, pending::force);
            Assertions.assertThrows(IOException.class, pending::force);
            Assertions.assertArrayEquals(malformed, Files.readAllBytes(path));
        }
    }

    @Test
    void physicalSlicesYieldAtTimeOrStackLimitsAndRecheckLiveSlots() {
        this.mappings.setValue(ID, 2200080);
        this.registerTemplate(true);
        var plan = new NumericPackRefreshPlan(Map.of(ID, 2200080), Map.of(ID, 2305060), "test");
        var backups = new java.util.ArrayList<String>();
        var executor = new ResourcePackModelExecutor(
                true, (identity, original) -> backups.add(identity), new ItemModelEnableExecutor(true, plan));
        var world = MockBukkit.getMock().addSimpleWorld("slices");
        Location location = new Location(world, 7, 65, 9);
        Inventory inventory = org.bukkit.Bukkit.createInventory(null, 9);
        for (int i = 0; i < 9; i++) inventory.setItem(i, modeled(this.item(), 2305060.0f));
        var report = new ItemDoctorReport(true);
        var time = new java.util.concurrent.atomic.AtomicLong();
        try (var owners = Mockito.mockStatic(NumericRefreshInventoryOwners.class)) {
            owners.when(() -> NumericRefreshInventoryOwners.allowsPhysicalSlice(inventory, location, report))
                    .thenReturn(true);
            int slot = executor.inspectPhysicalSlice(inventory, location, report, 0, () -> true, () -> 0L);
            Assertions.assertEquals(4, slot);
            Assertions.assertEquals(4, backups.size());
            inventory.setItem(slot, new ItemStack(Material.EMERALD, 17));
            slot = executor.inspectPhysicalSlice(
                    inventory, location, report, slot, () -> true, () -> time.getAndAdd(2_000_000L));
            Assertions.assertEquals(5, slot);
            Assertions.assertEquals(new ItemStack(Material.EMERALD, 17), inventory.getItem(4));
            Assertions.assertEquals(4, backups.size());
            Assertions.assertEquals(
                    -1, executor.inspectPhysicalSlice(inventory, location, report, slot, () -> false, () -> 0L));
            Assertions.assertEquals(4, backups.size());
            Assertions.assertEquals(
                    -1, executor.inspectPhysicalSlice(inventory, location, report, slot, () -> true, () -> 0L));
            Assertions.assertEquals(8, backups.size());
            Assertions.assertEquals(8, new java.util.HashSet<>(backups).size());
            Assertions.assertEquals(8L, report.getItemModelRepairs());
            Assertions.assertEquals(1L, report.getInventories());
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void standaloneCommandsLeaveProtectedStockIntactAndStillRepairOrdinaryStock(boolean adopt) {
        mappings.setValue(ID, adopt ? (int) MODEL : 0);
        var inventory = Mockito.mock(Inventory.class);
        var location = new Location(null, 1, 2, 3);
        var holder = Mockito.mock(org.bukkit.block.Chest.class);
        Mockito.when(inventory.getHolder(false)).thenReturn(holder);
        Mockito.when(inventory.getLocation()).thenReturn(location);
        Mockito.when(inventory.getSize()).thenReturn(1);
        ItemStack input = adopt ? new ModernMetaStack(item()) : modeled(item(), MODEL);
        ItemStack before = input.clone();
        AtomicReference<ItemStack> live = new AtomicReference<>(input);
        Mockito.when(inventory.getItem(0)).thenAnswer(call -> live.get());
        Mockito.doAnswer(call -> {
                    live.set(call.getArgument(1));
                    return null;
                })
                .when(inventory)
                .setItem(Mockito.eq(0), Mockito.any());
        var models = adopt ? new ItemModelEnableExecutor(true) : new ItemModelRepairExecutor(true);
        var result = new ItemDoctorReport(true);
        try (var owners = Mockito.mockStatic(NumericRefreshInventoryOwners.class)) {
            owners.when(() -> NumericRefreshInventoryOwners.allowsPhysicalSlice(inventory, location, result))
                    .thenReturn(false);
            Assertions.assertFalse(models.inspectInventory(inventory, result));
            Assertions.assertTrue(ResourcePackModelExecutor.sameNumericSlot(before, live.get()));
            Mockito.verify(inventory, Mockito.never()).setItem(Mockito.anyInt(), Mockito.any());
            Assertions.assertEquals(0, result.getItemModelRepairs());

            owners.when(() -> NumericRefreshInventoryOwners.allowsPhysicalSlice(inventory, location, result))
                    .thenReturn(true);
            Assertions.assertTrue(models.inspectInventory(inventory, result));
            Mockito.verify(inventory).setItem(Mockito.eq(0), Mockito.any());
            Assertions.assertEquals(1, result.getItemModelRepairs());
            Assertions.assertEquals(0, result.getFailures());
            Assertions.assertTrue(ResourcePackModelExecutor.sameNumericSlot(before, input));
            Assertions.assertTrue(ResourcePackModelExecutor.sameNumericSlot(
                    adopt ? modeled(item(), MODEL) : new ModernMetaStack(item()), live.get()));
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"numeric", "cleanup", "standalone"})
    void earlierRepairCannotAuthorizeSavingARetiredMenu(String mode) {
        boolean numeric = mode.equals("numeric");
        mappings.setValue(ID, numeric ? 2200080 : 0);
        registerTemplate(numeric);
        var before = modeled(item(), numeric ? 2305060.0f : MODEL);
        var live = new AtomicReference<ItemStack>(before);
        var allowed = new AtomicBoolean(true);
        var inventory = Mockito.mock(Inventory.class);
        var location = new Location(null, 1, 2, 3);
        var chest = Mockito.mock(org.bukkit.block.Chest.class);
        Mockito.when(inventory.getLocation()).thenReturn(location);
        Mockito.when(inventory.getHolder(false)).thenReturn(chest);
        Mockito.when(inventory.getSize()).thenReturn(3);
        Mockito.when(inventory.getItem(0)).thenAnswer(call -> live.get());
        Mockito.doAnswer(call -> {
                    live.set(call.getArgument(1));
                    return null;
                })
                .when(inventory)
                .setItem(Mockito.eq(0), Mockito.any());
        Mockito.when(inventory.getItem(1)).thenAnswer(call -> {
            allowed.set(false);
            return null;
        });

        var report = new ItemDoctorReport(true);
        var identity = "BLOCK_INVENTORY:slice;1:2:3";
        var plan = new NumericPackRefreshPlan(Map.of(ID, 2200080), Map.of(ID, 2305060), "test");
        var executor = numeric
                ? new ResourcePackModelExecutor(true, (id, stack) -> {}, new ItemModelEnableExecutor(true, plan))
                : new ResourcePackModelExecutor(true, (id, stack) -> {});
        try (var owners = Mockito.mockStatic(NumericRefreshInventoryOwners.class)) {
            owners.when(() -> NumericRefreshInventoryOwners.allowsInventory(inventory, identity, report))
                    .thenAnswer(call -> allowed.get());
            owners.when(() -> NumericRefreshInventoryOwners.allowsPhysicalSlice(inventory, location, report))
                    .thenAnswer(call -> allowed.get());
            boolean save = mode.equals("standalone")
                    ? ResourcePackModelExecutor.inspectStandaloneInventory(
                            new ItemModelRepairExecutor(true), inventory, report, null, identity)
                    : executor.inspectInventory(inventory, report, identity);
            Mockito.verify(inventory).setItem(Mockito.eq(0), Mockito.any());
            Mockito.verify(inventory).getItem(1);
            Mockito.verify(inventory, Mockito.never()).getItem(2);
            Assertions.assertFalse(ResourcePackModelExecutor.sameNumericSlot(before, live.get()));
            Assertions.assertFalse(save, "A save would snapshot the entire retired inventory");
        }
    }

    @Test
    void numericRefreshCountsOnlyVerifiedOrdinaryInventorySlotWrites() {
        this.mappings.setValue(ID, 2200080);
        this.registerTemplate(true);
        // The slot-write proxy represents an entity-owned inventory, not an
        // arbitrary locationless GUI. Its writes are deliberately controllable.
        var owner = MockBukkit.getMock().addPlayer();
        NumericPackRefreshPlan plan = new NumericPackRefreshPlan(Map.of(ID, 2200080), Map.of(ID, 2305060), "test");
        for (String mode : List.of("accept", "ignore", "throw-before", "throw-after")) {
            ItemStack original = modeled(this.item(), 2305060.0f);
            AtomicReference<ItemStack> live = new AtomicReference<>(original);
            AtomicInteger writes = new AtomicInteger();
            AtomicInteger backups = new AtomicInteger();
            Inventory inventory = (Inventory) Proxy.newProxyInstance(
                    getClass().getClassLoader(), new Class<?>[] {Inventory.class}, (proxy, method, args) -> {
                        return switch (method.getName()) {
                            case "getHolder" -> owner;
                            case "getLocation" -> null;
                            case "getSize" -> 1;
                            case "getItem" -> live.get();
                            case "setItem" -> {
                                int attempt = writes.incrementAndGet();
                                if (mode.equals("throw-before")) throw new IllegalStateException("rejected");
                                if (!mode.equals("ignore")) live.set((ItemStack) args[1]);
                                if (mode.equals("throw-after") && attempt == 1) {
                                    throw new IllegalStateException("installed, then rejected");
                                }
                                yield null;
                            }
                            default -> throw new UnsupportedOperationException(method.getName());
                        };
                    });
            ResourcePackModelExecutor executor = new ResourcePackModelExecutor(
                    true,
                    (identity, backup) -> {
                        Assertions.assertEquals("numeric-test:0", identity);
                        Assertions.assertEquals(
                                List.of(2305060.0f),
                                live.get()
                                        .getItemMeta()
                                        .getCustomModelDataComponent()
                                        .getFloats());
                        Assertions.assertEquals(original, backup);
                        backups.incrementAndGet();
                    },
                    new ItemModelEnableExecutor(true, plan));
            ItemDoctorReport report = new ItemDoctorReport(true);
            boolean accepted = mode.equals("accept");
            Assertions.assertEquals(accepted, executor.inspectInventory(inventory, report, "numeric-test"), mode);
            Assertions.assertEquals(1, backups.get(), mode);
            Assertions.assertEquals(mode.equals("throw-after") ? 2 : 1, writes.get(), mode);
            Assertions.assertEquals(1L, report.getItemModelCandidates(), mode);
            Assertions.assertEquals(accepted ? 1L : 0L, report.getItemModelRepairs(), mode);
            Assertions.assertEquals(accepted ? 0L : 1L, report.getFailures(), mode);
            Assertions.assertEquals(
                    List.of(accepted ? 2200080.0f : 2305060.0f),
                    live.get().getItemMeta().getCustomModelDataComponent().getFloats(),
                    mode);
            Assertions.assertEquals(32, live.get().getAmount(), mode);
            Assertions.assertEquals(
                    original.getItemMeta().getPersistentDataContainer(),
                    live.get().getItemMeta().getPersistentDataContainer(),
                    mode);
            Assertions.assertEquals(
                    List.of(2305060.0f),
                    original.getItemMeta().getCustomModelDataComponent().getFloats(),
                    mode);
        }
    }

    @Test
    void numericInventoryStopsReadingAndWritingAfterObservedOwnerLoss() {
        this.mappings.setValue(ID, 2200080);
        this.registerTemplate(true);
        var owner = MockBukkit.getMock().addPlayer();
        NumericPackRefreshPlan plan = new NumericPackRefreshPlan(Map.of(ID, 2200080), Map.of(ID, 2305060), "test");
        for (String mode : List.of("initial-read", "backup", "prewrite-read", "write", "readback")) {
            ItemStack original = modeled(this.item(), 2305060.0f);
            ItemStack expected = modeled(original, 2200080.0f);
            AtomicReference<ItemStack> live = new AtomicReference<>(original);
            AtomicBoolean retired = new AtomicBoolean();
            AtomicInteger lostChecks = new AtomicInteger();
            AtomicInteger reads = new AtomicInteger();
            AtomicInteger writes = new AtomicInteger();
            AtomicInteger backups = new AtomicInteger();
            Inventory inventory = (Inventory) Proxy.newProxyInstance(
                    getClass().getClassLoader(), new Class<?>[] {Inventory.class}, (proxy, method, args) -> {
                        return switch (method.getName()) {
                            // Deliberately allow the policy to become positive again.
                            // The same visit must still stop after its first refusal.
                            case "getHolder" -> retired.get() && lostChecks.incrementAndGet() == 1 ? null : owner;
                            case "getLocation" -> null;
                            case "getSize" -> 2;
                            case "getItem" -> {
                                Assertions.assertEquals(0, args[0], mode);
                                Assertions.assertEquals(0, lostChecks.get(), mode);
                                int count = reads.incrementAndGet();
                                if ((mode.equals("initial-read") && count == 1)
                                        || (mode.equals("prewrite-read") && count == 2)
                                        || (mode.equals("readback") && count == 3)) retired.set(true);
                                yield live.get().clone();
                            }
                            case "setItem" -> {
                                Assertions.assertEquals(0, args[0], mode);
                                Assertions.assertEquals(0, lostChecks.get(), mode);
                                Assertions.assertEquals(1, writes.incrementAndGet(), mode);
                                live.set(((ItemStack) args[1]).clone());
                                if (mode.equals("write")) retired.set(true);
                                yield null;
                            }
                            default -> throw new UnsupportedOperationException(method.getName());
                        };
                    });
            ResourcePackModelExecutor executor = new ResourcePackModelExecutor(
                    true,
                    (identity, backup) -> {
                        Assertions.assertEquals("numeric-test:0", identity);
                        Assertions.assertTrue(ResourcePackModelExecutor.sameNumericSlot(original, backup));
                        backups.incrementAndGet();
                        if (mode.equals("backup")) retired.set(true);
                    },
                    new ItemModelEnableExecutor(true, plan));
            ItemDoctorReport report = new ItemDoctorReport(true);
            Assertions.assertFalse(executor.inspectInventory(inventory, report, "numeric-test"), mode);
            boolean published = mode.equals("write") || mode.equals("readback");
            Assertions.assertEquals(1, lostChecks.get(), mode);
            Assertions.assertEquals(published ? 1 : 0, writes.get(), mode);
            Assertions.assertEquals(mode.equals("initial-read") ? 0 : 1, backups.get(), mode);
            Assertions.assertEquals(1L, report.getItemModelUnresolvedOwnerDeferrals(), mode);
            Assertions.assertEquals(mode.equals("initial-read") ? 0L : 1L, report.getItemModelCandidates(), mode);
            Assertions.assertEquals(0L, report.getItemModelRepairs(), mode);
            Assertions.assertEquals(mode.equals("initial-read") ? 0L : 1L, report.getFailures(), mode);
            Assertions.assertTrue(
                    ResourcePackModelExecutor.sameNumericSlot(published ? expected : original, live.get()));
        }
    }

    @Test
    void numericRefreshDoesNotOverwriteSlotChangedDuringJournalWrite() {
        this.mappings.setValue(ID, 2200080);
        this.registerTemplate(true);
        // The slot-write proxy represents an entity-owned inventory, not an
        // arbitrary locationless GUI. Its writes are deliberately controllable.
        var owner = MockBukkit.getMock().addPlayer();
        NumericPackRefreshPlan plan = new NumericPackRefreshPlan(Map.of(ID, 2200080), Map.of(ID, 2305060), "test");
        ItemStack original = modeled(this.item(), 2305060.0f);
        ItemStack replacement = new ItemStack(Material.DIAMOND, 7);
        AtomicReference<ItemStack> live = new AtomicReference<>(original);
        AtomicInteger writes = new AtomicInteger();
        Inventory inventory = (Inventory) Proxy.newProxyInstance(
                getClass().getClassLoader(), new Class<?>[] {Inventory.class}, (proxy, method, args) -> {
                    return switch (method.getName()) {
                        case "getHolder" -> owner;
                        case "getLocation" -> null;
                        case "getSize" -> 1;
                        case "getItem" -> live.get();
                        case "setItem" -> {
                            writes.incrementAndGet();
                            live.set((ItemStack) args[1]);
                            yield null;
                        }
                        default -> throw new UnsupportedOperationException(method.getName());
                    };
                });
        ResourcePackModelExecutor executor = new ResourcePackModelExecutor(
                true, (identity, backup) -> live.set(replacement), new ItemModelEnableExecutor(true, plan));
        ItemDoctorReport report = new ItemDoctorReport(true);
        Assertions.assertFalse(executor.inspectInventory(inventory, report, "numeric-test"));
        Assertions.assertSame(replacement, live.get());
        Assertions.assertEquals(0, writes.get());
        Assertions.assertEquals(1L, report.getItemModelCandidates());
        Assertions.assertEquals(0L, report.getItemModelRepairs());
        Assertions.assertEquals(1L, report.getFailures());
        Assertions.assertEquals(
                List.of(2305060.0f),
                original.getItemMeta().getCustomModelDataComponent().getFloats());
    }

    @Test
    void numericRefreshDefersUnqualifiedLocationlessInventoriesBeforeReadingOrWriting() {
        this.mappings.setValue(ID, 2200080);
        this.registerTemplate(true);
        NumericPackRefreshPlan plan = new NumericPackRefreshPlan(Map.of(ID, 2200080), Map.of(ID, 2305060), "test");
        InventoryHolder foreignHolder = () -> {
            throw new AssertionError("Foreign owner inventory must not be accessed");
        };
        for (boolean repair : List.of(false, true)) {
            for (InventoryHolder holder : java.util.Arrays.asList(null, foreignHolder)) {
                AtomicInteger accesses = new AtomicInteger();
                AtomicInteger backups = new AtomicInteger();
                Inventory inventory = (Inventory) Proxy.newProxyInstance(
                        getClass().getClassLoader(), new Class<?>[] {Inventory.class}, (proxy, method, args) -> {
                            return switch (method.getName()) {
                                case "getHolder" -> holder;
                                case "getLocation" -> null;
                                default -> {
                                    accesses.incrementAndGet();
                                    throw new AssertionError("Unqualified inventory access: " + method.getName());
                                }
                            };
                        });
                ResourcePackModelExecutor executor = new ResourcePackModelExecutor(
                        repair,
                        (identity, backup) -> backups.incrementAndGet(),
                        new ItemModelEnableExecutor(repair, plan));
                ItemDoctorReport report = new ItemDoctorReport(repair);
                // A plausible-looking identity string is not owner authorization.
                Assertions.assertFalse(executor.inspectInventory(inventory, report, "player:unverified:inventory"));
                Assertions.assertEquals(0, accesses.get());
                Assertions.assertEquals(0, backups.get());
                Assertions.assertEquals(1L, report.getItemModelUnresolvedOwnerDeferrals());
                Assertions.assertEquals(0L, report.getItemModelCandidates());
                Assertions.assertEquals(0L, report.getItemModelRepairs());
            }
        }
    }

    @Test
    void ownedNumericStackPublishesOnlyVerifiedChangesAndPreservesForeignReplacements() {
        this.mappings.setValue(ID, 2200080);
        this.registerTemplate(true);
        NumericPackRefreshPlan plan = new NumericPackRefreshPlan(Map.of(ID, 2200080), Map.of(ID, 2305060), "test");
        for (String mode : List.of(
                "accept",
                "preview",
                "ignore",
                "throw-before",
                "throw-after",
                "foreign-before",
                "matching-before",
                "foreign-after",
                "owner-retired",
                "owner-lost-after")) {
            ItemStack original = modeled(this.item(), 2305060.0f);
            ItemStack replacement = new ItemStack(Material.DIAMOND, 7);
            ItemStack matching = modeled(original, 2200080.0f);
            AtomicReference<ItemStack> live = new AtomicReference<>(original);
            AtomicBoolean owned = new AtomicBoolean(true);
            AtomicInteger writes = new AtomicInteger();
            AtomicInteger backups = new AtomicInteger();
            boolean repair = !mode.equals("preview");
            ResourcePackModelExecutor executor = new ResourcePackModelExecutor(
                    repair,
                    (identity, backup) -> {
                        Assertions.assertEquals("owned-test", identity);
                        Assertions.assertTrue(ResourcePackModelExecutor.sameNumericSlot(original, backup));
                        backups.incrementAndGet();
                        if (mode.equals("foreign-before")) live.set(replacement);
                        if (mode.equals("matching-before")) live.set(matching);
                        if (mode.equals("owner-retired")) owned.set(false);
                    },
                    new ItemModelEnableExecutor(repair, plan));
            ItemDoctorReport report = new ItemDoctorReport(repair);
            boolean accepted = mode.equals("accept");
            Assertions.assertEquals(
                    accepted,
                    executor.inspectOwnedNumericStack(
                            owned::get,
                            live::get,
                            candidate -> {
                                int attempt = writes.incrementAndGet();
                                if (mode.equals("throw-before")) throw new IllegalStateException("rejected");
                                if (!mode.equals("ignore")) live.set(candidate);
                                if (attempt == 1 && mode.equals("throw-after")) {
                                    throw new IllegalStateException("installed, then rejected");
                                }
                                if (mode.equals("foreign-after")) live.set(replacement);
                                if (mode.equals("owner-lost-after")) owned.set(false);
                            },
                            report,
                            "owned-test"),
                    mode);
            int expectedWrites =
                    switch (mode) {
                        case "preview", "foreign-before", "matching-before", "owner-retired" -> 0;
                        case "throw-after" -> 2;
                        default -> 1;
                    };
            Assertions.assertEquals(expectedWrites, writes.get(), mode);
            Assertions.assertEquals(repair ? 1 : 0, backups.get(), mode);
            Assertions.assertEquals(1L, report.getItemModelCandidates(), mode);
            Assertions.assertEquals(accepted ? 1L : 0L, report.getItemModelRepairs(), mode);
            Assertions.assertEquals(accepted || !repair ? 0L : 1L, report.getFailures(), mode);
            if (mode.equals("foreign-before") || mode.equals("foreign-after")) {
                Assertions.assertSame(replacement, live.get(), mode);
            } else if (mode.equals("matching-before")) {
                Assertions.assertSame(matching, live.get(), mode);
            } else {
                ItemStack expected = accepted || mode.equals("owner-lost-after") ? matching : original;
                Assertions.assertTrue(ResourcePackModelExecutor.sameNumericSlot(expected, live.get()), mode);
            }
            Assertions.assertEquals(
                    List.of(2305060.0f),
                    original.getItemMeta().getCustomModelDataComponent().getFloats(),
                    mode);
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"owner-lost", "owner-error", "readback-mismatch", "readback-error"})
    void failedVerificationCannotRollBackALaterMatchingReplacement(String mode) {
        mappings.setValue(ID, 2200080);
        registerTemplate(true);
        var plan = new NumericPackRefreshPlan(Map.of(ID, 2200080), Map.of(ID, 2305060), "test");
        var executor =
                new ResourcePackModelExecutor(true, (key, before) -> {}, new ItemModelEnableExecutor(true, plan));
        var report = new ItemDoctorReport(true);
        var original = modeled(item(), 2305060F);
        var replacement = modeled(original, MODEL);
        var live = new AtomicReference<>(original);
        var writes = new AtomicInteger();
        var interrupted = new AtomicBoolean();

        boolean applied = executor.inspectOwnedNumericStack(
                () -> {
                    if (writes.get() == 1 && mode.startsWith("owner") && interrupted.compareAndSet(false, true)) {
                        live.set(replacement);
                        if (mode.equals("owner-error")) throw new IllegalStateException("owner unavailable");
                        return false;
                    }
                    return true;
                },
                () -> {
                    if (writes.get() == 1 && mode.startsWith("readback") && interrupted.compareAndSet(false, true)) {
                        live.set(replacement);
                        if (mode.equals("readback-error")) throw new IllegalStateException("slot unavailable");
                        return new ItemStack(Material.DIAMOND, 7);
                    }
                    return live.get();
                },
                candidate -> {
                    writes.incrementAndGet();
                    live.set(candidate);
                },
                report,
                "owned-test");

        Assertions.assertTrue(interrupted.get());
        Assertions.assertFalse(applied);
        Assertions.assertEquals(1, writes.get());
        Assertions.assertSame(replacement, live.get());
        Assertions.assertEquals(1L, report.getFailures());
        Assertions.assertEquals(0L, report.getItemModelRepairs());
        Assertions.assertEquals(0L, report.getRepairedStacks());
    }

    @Test
    void numericSlotVerificationRejectsChangesInEveryModelLane() {
        ItemStack original = modeled(this.item(), 2305060.0f);
        ItemMeta originalMeta = original.getItemMeta();
        CustomModelDataComponent originalModel = originalMeta.getCustomModelDataComponent();
        originalModel.setFloats(List.of(2305060.0f, 99123.0f));
        originalModel.setFlags(List.of(true));
        originalModel.setStrings(List.of("custom:opaque"));
        originalModel.setColors(List.of(Color.RED));
        originalMeta.setCustomModelDataComponent(originalModel);
        original.setItemMeta(originalMeta);

        Assertions.assertTrue(ResourcePackModelExecutor.sameNumericSlot(original, original.clone()));
        for (String lane : List.of("float", "flag", "string", "color")) {
            ItemStack changed = original.clone();
            ItemMeta meta = changed.getItemMeta();
            CustomModelDataComponent model = meta.getCustomModelDataComponent();
            switch (lane) {
                case "float" -> model.setFloats(List.of(2305060.0f, 99124.0f));
                case "flag" -> model.setFlags(List.of(false));
                case "string" -> model.setStrings(List.of("custom:foreign"));
                case "color" -> model.setColors(List.of(Color.BLUE));
                default -> throw new AssertionError(lane);
            }
            meta.setCustomModelDataComponent(model);
            changed.setItemMeta(meta);
            Assertions.assertFalse(ResourcePackModelExecutor.sameNumericSlot(original, changed), lane);
        }
        ItemStack differentAmount = original.clone();
        differentAmount.setAmount(31);
        Assertions.assertFalse(ResourcePackModelExecutor.sameNumericSlot(original, differentAmount));
        Assertions.assertFalse(ResourcePackModelExecutor.sameNumericSlot(original, null));
    }

    @Test
    void numericNestedMetaRejectsIgnoredOrRejectedOuterSetters() {
        ItemStack bundle = new ItemStack(Material.BUNDLE);
        BundleMeta before = (BundleMeta) bundle.getItemMeta();
        before.setItems(List.of(new ItemStack(Material.IRON_INGOT, 3)));
        bundle.setItemMeta(before);
        BundleMeta expected = (BundleMeta) bundle.getItemMeta();
        expected.setItems(List.of(new ItemStack(Material.IRON_INGOT, 5)));
        for (boolean ignore : List.of(false, true)) {
            ItemStack rejected = new ItemStack(Material.BUNDLE) {
                {
                    super.setItemMeta(before);
                }

                @Override
                public boolean setItemMeta(ItemMeta meta) {
                    return ignore;
                }
            };
            Assertions.assertThrows(IllegalStateException.class, () -> NestedModelItems.publish(rejected, expected));
            Assertions.assertEquals(
                    3,
                    ((BundleMeta) rejected.getItemMeta()).getItems().getFirst().getAmount());
        }
        NestedModelItems.publish(bundle, expected);
        Assertions.assertEquals(
                5, ((BundleMeta) bundle.getItemMeta()).getItems().getFirst().getAmount());
    }

    @Test
    void numericNestedContentsPreserveOrderQuantityAndEmptySlots() {
        ItemStack first = modeled(this.item(), 2305060.0f);
        ItemStack second = new ItemStack(Material.DIAMOND, 3);
        var expected = java.util.Arrays.asList(first, null, second);
        Assertions.assertTrue(ResourcePackModelExecutor.sameNumericContents(
                expected, java.util.Arrays.asList(first.clone(), new ItemStack(Material.AIR), second.clone()), 1));
        Assertions.assertFalse(ResourcePackModelExecutor.sameNumericContents(
                expected, java.util.Arrays.asList(second, null, first), 1));
        Assertions.assertFalse(ResourcePackModelExecutor.sameNumericContents(
                expected, java.util.Arrays.asList(first, second, null), 1));
        Assertions.assertFalse(ResourcePackModelExecutor.sameNumericContents(
                expected, java.util.Arrays.asList(first, null, new ItemStack(Material.DIAMOND, 2)), 1));
    }

    @Test
    void bundledNumericRefreshPlanKeepsInfinityAndSupremeModelsDistinct() throws IOException {
        NumericPackRefreshPlan plan = NumericPackRefreshPlan.load();
        Assertions.assertEquals(2596, plan.targets().size());
        Assertions.assertEquals(106, plan.previous().size());
        Assertions.assertEquals(2302210, plan.targets().get("IE_INFINITY_SWORD").intValue());
        Assertions.assertEquals(
                2201900, plan.targets().get("SUPREME_SWORD_SUPREME").intValue());
        Assertions.assertEquals(
                2305143, plan.previous().get("IE_INFINITY_SWORD").intValue());
        Assertions.assertTrue(plan.isPrevious("IE_INFINITY_SWORD", 2305143.0f));
        Assertions.assertFalse(plan.isPrevious("IE_INFINITY_SWORD", 2305144.0f));
        Assertions.assertFalse(plan.isPrevious("SUPREME_SWORD_SUPREME", 2305143.0f));
        Assertions.assertTrue(plan.allowsConfig("IE_INFINITY_SWORD", 2305143, false));
        Assertions.assertFalse(plan.allowsConfig("IE_INFINITY_SWORD", 2305143, true));
        Assertions.assertTrue(plan.allowsConfig("IE_INFINITY_SWORD", 2302210, true));
        Assertions.assertFalse(plan.allowsConfig("IE_INFINITY_SWORD", 2201900, false));
        Assertions.assertFalse(plan.allowsConfig("IE_INFINITY_SWORD", 99123, false));
        Assertions.assertTrue(plan.fingerprint().startsWith(NumericPackRefreshPlan.V84_MAP_SHA256 + ":"));
    }

    @Test
    void journalCompatibilityIsLimitedToTheProvenCommentOnlyCorrection() throws Exception {
        NumericPackRefreshPlan current = NumericPackRefreshPlan.load();
        String previous = "ba69b7f29ddbfd608d5abf62448ecef96efb19735d479f0e5930e630daa49757";
        String corrected = "5e02f116aa7b01fa1bf71a69297d42c8d5f0153975b8653e80e6119c9ac362cf";
        String beforeFallbacks = "78648fa6e35e4aa02e93d2eaf90179c2649975b08f13324abade4510a54bb30f";
        String oldJava = "bc54fc5a60f9b576e90c4b2ce102344f517aa88717f50dedc1a67b917e9867ee";
        String correctedJava = "63dc11366515823a842e8bfa4c15c6d7cd54e35b0b37b0c3566eda52713d3d18";
        String beforeParticles = "cf392988d127240cb9dd8a2c72ec87f8c7f8a04523b44ce189f8ba2d1a164805";
        String currentJava = "c0f4d9dc0c5044f655bfc12757246b6185ee06eea74248ed1b5db3997452cd21";
        try (var source = Slimefun.class.getResourceAsStream("/item-models.yml")) {
            String yaml = new String(source.readAllBytes(), StandardCharsets.UTF_8);
            var sha = java.security.MessageDigest.getInstance("SHA-256");
            var hex = java.util.HexFormat.of();
            String header = "# Java pack SHA-256: ";
            Assertions.assertEquals(
                    1,
                    yaml.split(java.util.regex.Pattern.quote(header + currentJava), -1).length - 1,
                    "The approved Java pack header must occur exactly once");
            String historical = yaml.replace(header + currentJava, header + correctedJava);
            Assertions.assertFalse(yaml.equals(historical), "No current Java pack header was replaced");
            Assertions.assertEquals(corrected, hex.formatHex(sha.digest(historical.getBytes(StandardCharsets.UTF_8))));
            String restored = historical.replace(header + correctedJava, header + oldJava);
            Assertions.assertFalse(historical.equals(restored), "No prior Java pack header was replaced");
            Assertions.assertEquals(previous, hex.formatHex(sha.digest(restored.getBytes(StandardCharsets.UTF_8))));
        }

        // Only the historical comment correction accepted its predecessor's refresh journal.
        String aliases = current.fingerprint().substring(64);
        var plan = new NumericPackRefreshPlan(current.targets(), current.previous(), corrected + aliases);
        String saved = previous + aliases;
        Assertions.assertTrue(plan.matchesJournal(plan.fingerprint()));
        Assertions.assertTrue(plan.matchesJournal(saved));
        Assertions.assertFalse(plan.matchesJournal(saved + "x"));
        Assertions.assertFalse(plan.matchesJournal(previous + ":" + "0".repeat(64)));
        Assertions.assertFalse(plan.matchesJournal("0".repeat(64) + aliases));
        Assertions.assertTrue(current.matchesJournal(current.fingerprint()));
        Assertions.assertFalse(current.matchesJournal(saved));
        Assertions.assertFalse(current.matchesJournal(plan.fingerprint()));
        var sync = current.forConfiguredModels(Map.of("IE_INFINITY_SWORD", 2302210));
        for (String prior : List.of(previous, corrected, beforeFallbacks, beforeParticles)) {
            Assertions.assertFalse(current.matchesJournal(prior + aliases));
            Assertions.assertFalse(
                    sync.matchesJournal(sync.fingerprint().replace(NumericPackRefreshPlan.V84_MAP_SHA256, prior)));
        }
        var later = new NumericPackRefreshPlan(plan.targets(), plan.previous(), "1".repeat(64) + aliases);
        Assertions.assertFalse(later.matchesJournal(saved));
        Assertions.assertFalse(later.matchesJournal(plan.fingerprint()));
    }

    @Test
    void bundledNumericRefreshPlanPreservesHotbarPetMappingsAndCustomOverrides() throws IOException {
        NumericPackRefreshPlan plan = NumericPackRefreshPlan.load();
        Map<String, Integer> pets = Map.of(
                "HOTBAR_PET_BED",
                2310100,
                "HOTBAR_PET_COPPER_GOLEM",
                2310162,
                "HOTBAR_PET_BREEZE",
                2310164,
                "HOTBAR_PET_NAUTILUS",
                2310166);
        for (var entry : pets.entrySet()) {
            String id = entry.getKey();
            int target = entry.getValue();
            Assertions.assertEquals(target, plan.targets().get(id).intValue());
            Assertions.assertFalse(plan.previous().containsKey(id));
            Assertions.assertTrue(plan.allowsConfig(id, 0, false));
            Assertions.assertFalse(plan.allowsConfig(id, 0, true));
            Assertions.assertTrue(plan.allowsConfig(id, target, true));
            Assertions.assertFalse(plan.allowsConfig(id, target + 1, false));
            Assertions.assertFalse(plan.isPrevious(id, target + 1.0f));
        }
    }

    @Test
    void bundledNumericRefreshPlanCoversInfernalExpansionAndProtectsCustomOverrides() throws IOException {
        NumericPackRefreshPlan plan = NumericPackRefreshPlan.load();
        Map<String, Integer> infernal = Map.of(
                "PIGLIN_TALISMAN", 2310500,
                "ENDER_PIGLIN_TALISMAN", 2310502,
                "ANCIENT_RUNE_THERMAL_WALK", 2310504,
                "ANCIENT_RUNE_BED", 2310506,
                "PORTABLE_NETHER_TELEPORTER", 2310508,
                "PYROMANIAC_BLAZE_ROD", 2310510,
                "FIREBALL_LAUNCHER", 2310512,
                "PIGLIN_ATTRACTOR", 2310514);
        for (var entry : infernal.entrySet()) {
            String id = entry.getKey();
            int target = entry.getValue();
            Assertions.assertEquals(target, plan.targets().get(id).intValue());
            Assertions.assertFalse(plan.previous().containsKey(id));
            Assertions.assertTrue(plan.allowsConfig(id, 0, false));
            Assertions.assertFalse(plan.allowsConfig(id, 0, true));
            Assertions.assertTrue(plan.allowsConfig(id, target, true));
            Assertions.assertFalse(plan.allowsConfig(id, target + 1, false));
            Assertions.assertFalse(plan.isPrevious(id, target + 1.0f));
        }
    }

    @Test
    void numericRefreshScanAndRestartBarrierNeverRewrite() {
        NumericPackRefreshPlan plan = new NumericPackRefreshPlan(Map.of(ID, 2200080), Map.of(ID, 2305060), "test");
        ItemStack item = modeled(this.item(), 2305060.0f);
        ItemStack before = item.clone();
        this.mappings.setValue(ID, (Object) 2305060);
        ItemDoctorReport scan = new ItemDoctorReport(false);
        ResourcePackModelExecutor preview = new ResourcePackModelExecutor(
                false,
                (identity, original) -> Assertions.fail("Scan wrote backup"),
                new ItemModelEnableExecutor(false, plan));
        Assertions.assertFalse(preview.inspectItem(item, scan));
        Assertions.assertEquals(1L, scan.getItemModelCandidates());
        Assertions.assertEquals(before, item);
        this.mappings.setValue(ID, (Object) 2200080);
        ResourcePackModelExecutor repair = new ResourcePackModelExecutor(
                true,
                (identity, original) -> Assertions.fail("Stale template must not be changed"),
                new ItemModelEnableExecutor(true, plan));
        ItemDoctorReport report = new ItemDoctorReport(true);
        Assertions.assertFalse(repair.inspectItem(item, report));
        Assertions.assertEquals(before, item);
        Assertions.assertEquals(1L, report.getItemModelConflicts());
    }

    @Test
    void configuredSyncUsesOnlyExactEnabledIntegerSettings() {
        this.mappings.setValue(ID, 730001);
        this.mappings.setValue("STRING_MODEL", "12345");
        this.mappings.setValue("FRACTIONAL_MODEL", 12.75);
        this.mappings.setValue("LOSSY_MODEL", 16777217);
        this.mappings.setValue("NEGATIVE_MODEL", -1);
        this.mappings.setValue("ZERO_MODEL", 0);
        var snapshot = Slimefun.getItemTextureService().snapshotConfiguredModels();
        this.mappings.setValue(ID, 0);
        Assertions.assertEquals(Map.of(ID, 730001), snapshot);
    }

    @Test
    void networksDrawerProposalPreservesHistoricalAmountAndRejectsUnknownOrForeignModels() throws Exception {
        var plan = new NumericPackRefreshPlan(Map.of(ID, 2200080), Map.of(ID, 2305060), "test");
        this.mappings.setValue(ID, 2200080);
        this.registerTemplate(true);
        var definition = SlimefunItem.getById(ID);
        setDefinitionState(definition, ItemState.ENABLED);
        for (int amount : List.of(1, 17, 64)) {
            var source = modeled(this.item(), 2305060F);
            source.setAmount(amount);
            var original = source.clone();
            var proposal = ResourcePackDoctorService.drawerCandidate(plan, source);
            Assertions.assertNotNull(proposal);
            Assertions.assertNotSame(source, proposal);
            Assertions.assertTrue(ResourcePackModelExecutor.sameNumericSlot(original, source));
            Assertions.assertTrue(ResourcePackModelExecutor.sameNumericSlot(modeled(source, MODEL), proposal));
            Assertions.assertNull(ResourcePackDoctorService.drawerCandidate(plan, proposal));
            Assertions.assertNull(ResourcePackDoctorService.drawerCandidate(plan, modeled(source, 987654F)));
        }
        this.mappings.setValue(ID, 0);
        Assertions.assertNull(ResourcePackDoctorService.drawerCandidate(plan, modeled(this.item(), 2305060F)));
        this.mappings.setValue(ID, 2200080);
        setDefinitionState(definition, ItemState.DISABLED);
        Assertions.assertNull(ResourcePackDoctorService.drawerCandidate(plan, modeled(this.item(), 2305060F)));
    }

    @Test
    void configuredSyncPreviewsAndJournalsOnlyRecognizedSourcesForTheSameItem() throws Exception {
        var bundled = new NumericPackRefreshPlan(Map.of(ID, 2200080), Map.of(ID, 2305060), "test");
        var plan = bundled.forConfiguredModels(Map.of(ID, 730001));
        this.mappings.setValue(ID, 730001);
        this.registerTemplate(ID, modeled(this.item(), 730001F));
        setDefinitionState(SlimefunItem.getById(ID), ItemState.ENABLED);
        var preview = new ResourcePackModelExecutor(
                false,
                (key, before) -> Assertions.fail("Preview created a backup"),
                new ItemModelEnableExecutor(false, plan));
        for (ItemStack stack : List.of(
                new ModernMetaStack(this.item()),
                modeled(this.item(), 0F),
                modeled(this.item(), MODEL),
                modeled(this.item(), 2305060F))) {
            ItemStack original = stack.clone();
            var scan = new ItemDoctorReport(false);
            Assertions.assertFalse(preview.inspectItem(stack, scan));
            Assertions.assertEquals(1L, scan.getItemModelCandidates());
            Assertions.assertTrue(ResourcePackModelExecutor.sameNumericSlot(original, stack));

            var backups = new AtomicInteger();
            var repair = new ResourcePackModelExecutor(
                    true,
                    (key, before) -> {
                        Assertions.assertTrue(ResourcePackModelExecutor.sameNumericSlot(original, before));
                        Assertions.assertTrue(ResourcePackModelExecutor.sameNumericSlot(original, stack));
                        backups.incrementAndGet();
                    },
                    new ItemModelEnableExecutor(true, plan));
            var report = new ItemDoctorReport(true);
            Assertions.assertTrue(repair.inspectItem(stack, report));
            Assertions.assertTrue(ResourcePackModelExecutor.sameNumericSlot(modeled(original, 730001F), stack));
            Assertions.assertFalse(repair.inspectItem(stack, report));
            Assertions.assertEquals(1, backups.get());
            Assertions.assertEquals(1L, report.getItemModelRepairs());
            Assertions.assertEquals(0L, report.getFailures());
        }
    }

    @Test
    void configuredSyncSkipsForeignModelsAndRejectsStaleRegistrationInBothModes() throws Exception {
        var bundled = new NumericPackRefreshPlan(
                Map.of(ID, 2200080, "OTHER_ITEM", 2200081), Map.of(ID, 2305060, "OTHER_ITEM", 2305061), "test");
        var plan = bundled.forConfiguredModels(Map.of(ID, 730001, "OTHER_ITEM", 730002));
        this.mappings.setValue(ID, 730001);
        this.mappings.setValue("OTHER_ITEM", 730002);
        this.registerTemplate(ID, modeled(this.item(), 730001F));
        SlimefunItem definition = SlimefunItem.getById(ID);
        setDefinitionState(definition, ItemState.ENABLED);
        for (float foreign : List.of(99123F, 2200081F, 2305061F, 730002F)) {
            assertConfiguredSyncRefused(plan, modeled(this.item(), foreign));
        }
        ItemStack source = modeled(this.item(), MODEL);
        for (int changedMapping : List.of(0, 2305060, 730003)) {
            this.mappings.setValue(ID, changedMapping);
            assertConfiguredSyncRefused(plan, source);
        }
        this.mappings.setValue(ID, 730001);
        for (ItemState state : List.of(ItemState.DISABLED, ItemState.UNREGISTERED)) {
            setDefinitionState(definition, state);
            assertConfiguredSyncRefused(plan, source);
        }
        this.registerTemplate(true);
        setDefinitionState(SlimefunItem.getById(ID), ItemState.ENABLED);
        assertConfiguredSyncRefused(plan, source);
    }

    private static void assertConfiguredSyncRefused(NumericPackRefreshPlan plan, ItemStack source) {
        ItemStack original = source.clone();
        for (boolean repair : List.of(false, true)) {
            var report = new ItemDoctorReport(repair);
            var executor = new ResourcePackModelExecutor(
                    repair,
                    (key, before) -> Assertions.fail("Refused item created a backup"),
                    new ItemModelEnableExecutor(repair, plan));
            Assertions.assertFalse(executor.inspectItem(source, report));
            Assertions.assertEquals(0L, report.getItemModelCandidates());
            Assertions.assertEquals(0L, report.getItemModelRepairs());
            Assertions.assertEquals(0L, report.getFailures());
            Assertions.assertTrue(ResourcePackModelExecutor.sameNumericSlot(original, source));
        }
    }

    @Test
    void configuredSyncSupportsAnEnabledAddonIdOutsideTheBundledMap() throws Exception {
        String id = "UNBUNDLED_ADDON_ITEM";
        var bundled = new NumericPackRefreshPlan(Map.of(ID, 2200080), Map.of(ID, 2305060), "test");
        var plan = bundled.forConfiguredModels(Map.of(id, 730001));
        this.mappings.setValue(id, 730001);
        ItemStack stack = new ModernMetaStack(this.item());
        ItemMeta meta = stack.getItemMeta();
        Slimefun.getItemDataService().setItemData(meta, id);
        stack.setItemMeta(meta);
        ItemStack expected = modeled(stack, 730001F);
        this.registerTemplate(id, expected);
        setDefinitionState(SlimefunItem.getById(id), ItemState.ENABLED);
        var repair = new ResourcePackModelExecutor(true, (key, before) -> {}, new ItemModelEnableExecutor(true, plan));
        Assertions.assertTrue(repair.inspectItem(stack, new ItemDoctorReport(true)));
        Assertions.assertTrue(ResourcePackModelExecutor.sameNumericSlot(expected, stack));
        assertConfiguredSyncRefused(plan, modeled(stack, MODEL));
    }

    @Test
    void configuredSyncUsesVerifiedMobVariantAndPreservesTheGenericCardIdentity() throws Exception {
        String generic = "IE_MOB_DATA_CARD";
        String cow = "IE_MOB_DATA_CARD_COW";
        var bundled = new NumericPackRefreshPlan(Map.of(generic, 2303000, cow, 2302106), Map.of(cow, 2305210), "test");
        var plan = bundled.forConfiguredModels(Map.of(generic, 2303000, cow, 730002));
        this.mappings.setValue(generic, 2303000);
        this.mappings.setValue(cow, 730002);
        this.registerCardTemplate(generic, null, 2303000F);
        this.registerCardTemplate(cow, "cow", 730002F);
        ItemStack stack = card(generic, "cow", 2303000F);
        var original = SlimefunItem.getById(generic);
        for (var state : List.of(ItemState.DISABLED, ItemState.UNREGISTERED)) {
            setDefinitionState(original, state);
            assertConfiguredSyncRefused(plan, stack);
        }
        setDefinitionState(original, ItemState.ENABLED);
        var scan = new ItemDoctorReport(false);
        Assertions.assertFalse(new ItemModelEnableExecutor(false, plan).inspectItem(stack, scan));
        Assertions.assertEquals(Map.of(cow, 1L), scan.getItemModelCandidateCounts());
        var repair = new ResourcePackModelExecutor(true, (key, before) -> {}, new ItemModelEnableExecutor(true, plan));
        Assertions.assertTrue(repair.inspectItem(stack, new ItemDoctorReport(true)));
        Assertions.assertTrue(ResourcePackModelExecutor.sameNumericSlot(card(generic, "cow", 730002F), stack));
        assertConfiguredSyncRefused(plan, card(cow, "sheep", 2305210F));
    }

    @Test
    void mappingOperationsNeverCoerceMissingInvalidOrNegativeValues() throws IOException {
        var textures = Slimefun.getItemTextureService();
        var targets = Map.of(ID, 2200080);
        var aliases = Map.of(ID, 2305060);
        for (Object value : new Object[] {null, false, "0", "2200080", 0.5, 2200080.25, 2305060.75, -1, 4294967296L}) {
            mappings.getConfiguration().set(ID, value);
            Path backup = Files.createTempDirectory(directory, "exact");
            Assertions.assertEquals(0, textures.getHostedPackRemovalCandidateCount());
            Assertions.assertEquals(0, textures.getHostedPackEnabledMappingCount());
            Assertions.assertEquals(0, textures.getHostedPackEnableCandidateCount());
            Assertions.assertEquals(0, textures.enableHostedPackMappings());
            Assertions.assertEquals(0, textures.removeHostedPackMappings());
            Assertions.assertEquals(0, textures.removeHostedPackMappingsChecked(backup));
            Assertions.assertEquals(0, textures.refreshHostedPackMappingsChecked(backup, targets, aliases));
            Assertions.assertEquals(0, textures.refreshHostedPackMappingsChecked(backup, targets, Map.of()));
            Assertions.assertEquals(value, mappings.getConfiguration().get(ID));

            var old = modeled(item(), MODEL);
            var original = old.clone();
            Assertions.assertFalse(new ItemModelRepairExecutor(true).inspectItem(old, new ItemDoctorReport(true)));
            Assertions.assertTrue(ResourcePackModelExecutor.sameNumericSlot(original, old));
            var bare = new ModernMetaStack(item());
            Assertions.assertFalse(new ItemModelEnableExecutor(true).inspectItem(bare, new ItemDoctorReport(true)));
            Assertions.assertFalse(bare.getItemMeta().hasCustomModelDataComponent());
        }
    }

    @Test
    void refreshRetryRequiresOriginalAndCurrentMappingToBeTheSameInteger() throws IOException {
        var textures = Slimefun.getItemTextureService();
        var targets = Map.of(ID, 2200080);
        var previous = Map.of(ID, 2305060);
        mappings.setValue(ID, 2305060.5);
        Assertions.assertEquals(0, textures.refreshHostedPackMappingsChecked(directory, targets, previous));
        mappings.setValue(ID, 2305060);
        Assertions.assertEquals(0, textures.refreshHostedPackMappingsChecked(directory, targets, previous));
        Assertions.assertEquals(2305060, mappings.getInt(ID));
        var prior = YamlConfiguration.loadConfiguration(
                directory.resolve("item-models-before-refresh.yml").toFile());
        Assertions.assertEquals(2305060.5, prior.get(ID));
        mappings.setValue(ID, 2200080.25);
        registerTemplate(true);
        var executor = new ItemModelEnableExecutor(true, new NumericPackRefreshPlan(targets, previous, "test"));
        var legacy = modeled(item(), 2305060F);
        var before = legacy.clone();
        var report = new ItemDoctorReport(true);
        Assertions.assertFalse(executor.inspectItem(legacy, report));
        Assertions.assertEquals(1, report.getItemModelConflicts());
        Assertions.assertTrue(ResourcePackModelExecutor.sameNumericSlot(before, legacy));
    }

    @Test
    void explicitEnableAndRemovalUseTheSameMobWithoutTouchingOtherArtwork() throws Exception {
        String generic = "IE_MOB_DATA_CARD";
        String cow = generic + "_COW";
        registerCardTemplate(generic, null, 2303000F);
        registerCardTemplate(cow, "cow", 2302106F);
        clearCardTemplateModel(generic);
        clearCardTemplateModel(cow);
        mappings.setValue(generic, 2303000);
        mappings.setValue(cow, 2302106);
        var enable = new ItemModelEnableExecutor(true);
        var input = card(generic, "cow", 2302106F);
        var original = input.clone();
        var blank = input.getItemMeta();
        blank.setCustomModelDataComponent(null);
        input.setItemMeta(blank);
        var stripped = input.clone();
        Assertions.assertTrue(enable.inspectItem(input, new ItemDoctorReport(true)));
        Assertions.assertTrue(ResourcePackModelExecutor.sameNumericSlot(original, input));
        Assertions.assertFalse(enable.inspectItem(input, new ItemDoctorReport(true)));
        mappings.setValue(generic, 0);
        mappings.setValue(cow, 0);
        Assertions.assertTrue(new ItemModelRepairExecutor(true).inspectItem(input, new ItemDoctorReport(true)));
        Assertions.assertTrue(ResourcePackModelExecutor.sameNumericSlot(stripped, input));

        var artwork = original.getItemMeta();
        artwork.setItemModel(NamespacedKey.fromString("addon:custom"));
        original.setItemMeta(artwork);
        assertCardCleanupRefused(original);
        input.setItemMeta(artwork);
        var custom = input.getItemMeta();
        custom.setCustomModelDataComponent(null);
        input.setItemMeta(custom);
        Assertions.assertFalse(enable.inspectItem(input, new ItemDoctorReport(true)));
        Assertions.assertTrue(input.getItemMeta().hasItemModel());
        Assertions.assertFalse(input.getItemMeta().hasCustomModelDataComponent());
    }

    @Test
    void numericRefreshMappingUpdatePreservesUnrecognizedCustomValue() throws IOException {
        this.mappings.setValue(ID, (Object) 2305060);
        this.mappings.setValue("MY_ADDON_ITEM", (Object) 654321);
        var targets = Map.of(ID, 2200080);
        var previous = Map.of(ID, 2305060);
        Assertions.assertEquals(
                1,
                Slimefun.getItemTextureService().refreshHostedPackMappingsChecked(this.directory, targets, previous));
        Assertions.assertEquals(2200080, this.mappings.getInt(ID));
        Assertions.assertEquals(654321, this.mappings.getInt("MY_ADDON_ITEM"));
        Assertions.assertEquals(
                0,
                Slimefun.getItemTextureService().refreshHostedPackMappingsChecked(this.directory, targets, previous));
        this.mappings.setValue(ID, (Object) 99123);
        Assertions.assertEquals(
                0,
                Slimefun.getItemTextureService().refreshHostedPackMappingsChecked(this.directory, targets, previous));
        Assertions.assertEquals(99123, this.mappings.getInt(ID));
    }

    @Test
    void numericRefreshDefersPrivatePortableMarkersEvenWhenMalformedOrMissingSlimefunId() {
        this.mappings.setValue(ID, 2200080);
        this.registerTemplate(true);
        NumericPackRefreshPlan plan = new NumericPackRefreshPlan(Map.of(ID, 2200080), Map.of(ID, 2305060), "test");
        Map<String, List<String>> keys = Map.of(
                "danktech2", List.of("dank_instance", "trash_instance"),
                "betterchests",
                        List.of(
                                "drawer_portable_item_v2",
                                "drawer_portable_count_v2",
                                "item",
                                "stored",
                                "display",
                                "empty"));
        for (boolean repair : List.of(false, true)) {
            ResourcePackModelExecutor executor = new ResourcePackModelExecutor(
                    repair,
                    (identity, before) -> Assertions.fail("Private record must not be journaled as an ordinary item"),
                    new ItemModelEnableExecutor(repair, plan));
            for (var entry : keys.entrySet()) {
                String reason = entry.getKey().equals("danktech2")
                        ? "DankTech2 private pack or filter requires owner migration"
                        : "BetterChests private portable record or display requires owner migration";
                for (String key : entry.getValue()) {
                    for (ItemStack item :
                            List.of(modeled(this.item(), 2305060.0f), new ItemStack(Material.IRON_INGOT, 3))) {
                        ItemMeta meta = item.getItemMeta();
                        // Deliberately invalid type; key presence is enough to defer.
                        meta.getPersistentDataContainer()
                                .set(new NamespacedKey(entry.getKey(), key), PersistentDataType.STRING, "opaque");
                        item.setItemMeta(meta);
                        ItemStack before = item.clone();
                        ItemDoctorReport report = new ItemDoctorReport(repair);
                        Assertions.assertFalse(executor.inspectItem(item, report));
                        Assertions.assertTrue(ResourcePackModelExecutor.sameNumericSlot(before, item));
                        Assertions.assertEquals(Map.of(reason, 1L), report.getItemModelReadinessDeferralCounts());
                        Assertions.assertEquals(0L, report.getItemModelCandidates());
                        Assertions.assertEquals(0L, report.getItemModelRepairs());
                        Assertions.assertEquals(0L, report.getFailures());
                    }
                }
            }
        }
    }

    @Test
    void numericRefreshDoesNotDeferUnrelatedKeysWithSimilarNames() {
        this.mappings.setValue(ID, 2200080);
        this.registerTemplate(true);
        NumericPackRefreshPlan plan = new NumericPackRefreshPlan(Map.of(ID, 2200080), Map.of(ID, 2305060), "test");
        ItemStack item = modeled(this.item(), 2305060.0f);
        ItemMeta meta = item.getItemMeta();
        for (NamespacedKey key : List.of(
                new NamespacedKey("external", "dank_instance"),
                new NamespacedKey("danktech2", "dank_instance_other"),
                new NamespacedKey("betterchests", "display_other"),
                new NamespacedKey("external", "stored"))) {
            meta.getPersistentDataContainer().set(key, PersistentDataType.STRING, "keep");
        }
        item.setItemMeta(meta);
        ItemStack expected = modeled(item, 2200080.0f);
        ItemDoctorReport report = new ItemDoctorReport(true);
        ResourcePackModelExecutor executor =
                new ResourcePackModelExecutor(true, (identity, before) -> {}, new ItemModelEnableExecutor(true, plan));
        Assertions.assertTrue(executor.inspectItem(item, report));
        Assertions.assertTrue(ResourcePackModelExecutor.sameNumericSlot(expected, item));
        Assertions.assertEquals(0L, report.getItemModelReadinessDeferrals());
        Assertions.assertEquals(1L, report.getItemModelRepairs());
    }

    @Test
    void numericRefreshNeverWritesIe2PrivateDisplayTemplateDirectly() {
        this.mappings.setValue(ID, (Object) 2200080);
        this.registerTemplate(true);
        NumericPackRefreshPlan plan = new NumericPackRefreshPlan(Map.of(ID, 2200080), Map.of(ID, 2305060), "test");
        ItemStack item = modeled(this.item(), 2305060.0f);
        ItemMeta meta = item.getItemMeta();
        meta.getPersistentDataContainer()
                .set(ItemModelEnableExecutor.IE2_STORAGE_DISPLAY, PersistentDataType.BYTE, (byte) 42);
        item.setItemMeta(meta);
        ItemStack original = item.clone();
        ResourcePackModelExecutor executor = new ResourcePackModelExecutor(
                true,
                (identity, before) -> Assertions.fail("Private storage slot needs the owning adapter"),
                new ItemModelEnableExecutor(true, plan));
        ItemDoctorReport report = new ItemDoctorReport(true);
        Assertions.assertFalse(executor.inspectItem(item, report));
        Assertions.assertEquals(original, item);
        Assertions.assertEquals(1L, report.getItemModelConflicts());
        Assertions.assertEquals(0L, report.getItemModelRepairs());
    }

    @Test
    void ie2ZeroReservePreparationCannotInventAnIdentityOrTouchAnEmptyOwner() {
        NumericPackRefreshPlan plan = new NumericPackRefreshPlan(Map.of(ID, 2200080), Map.of(ID, 2305060), "test");
        ItemModelEnableExecutor models = new ItemModelEnableExecutor(true, plan);
        Assertions.assertNull(ResourcePackDoctorService.prepareIe2ZeroReserveSlots(null, null, models));
        Assertions.assertNull(
                ResourcePackDoctorService.prepareIe2ZeroReserveSlots(new ItemStack[] {null, null}, null, models));
        Assertions.assertNull(ResourcePackDoctorService.prepareIe2ZeroReserveSlots(
                new ItemStack[] {new ItemStack(Material.BARRIER), null, null}, null, models));
        Assertions.assertNull(ResourcePackDoctorService.prepareIe2ZeroReserveSlots(
                new ItemStack[] {null, null, new ItemStack(Material.DIAMOND)},
                new ItemStack(Material.DIAMOND, 2),
                models));
        ItemStack icon = new ItemStack(Material.BARRIER);
        ItemStack output = new ItemStack(Material.DIAMOND, 7);
        ItemStack[] prepared = ResourcePackDoctorService.prepareIe2ZeroReserveSlots(
                new ItemStack[] {icon, null, output}, null, models);
        Assertions.assertNotNull(prepared);
        Assertions.assertNull(prepared[0]);
        Assertions.assertEquals(icon, prepared[1]);
        Assertions.assertNull(prepared[2]);
        Assertions.assertEquals(output, prepared[3]);
        Assertions.assertNotSame(output, prepared[3]);
        Assertions.assertEquals(7, output.getAmount());
    }

    @Test
    void numericRefreshProtectsFluffyPrivateMarkerAndRejectsUnqualifiedBarrelGroups() {
        this.mappings.setValue(ID, (Object) 2200080);
        this.registerTemplate(true);
        NumericPackRefreshPlan plan = new NumericPackRefreshPlan(Map.of(ID, 2200080), Map.of(ID, 2305060), "test");
        ItemModelEnableExecutor models = new ItemModelEnableExecutor(true, plan);
        ItemStack encoded = modeled(this.item(), 2305060.0f);
        encoded.setAmount(1);
        ItemMeta meta = encoded.getItemMeta();
        meta.getPersistentDataContainer()
                .set(ItemModelEnableExecutor.FLUFFY_STORAGE_DISPLAY, PersistentDataType.INTEGER, 1);
        encoded.setItemMeta(meta);
        ItemStack original = encoded.clone();
        ResourcePackModelExecutor generic = new ResourcePackModelExecutor(
                true, (identity, before) -> Assertions.fail("Private Barrel template requires its owner"), models);
        ItemDoctorReport report = new ItemDoctorReport(true);
        Assertions.assertFalse(generic.inspectItem(encoded, report));
        Assertions.assertEquals(original, encoded);
        Assertions.assertEquals(1L, report.getItemModelConflicts());
        Assertions.assertEquals(0L, report.getItemModelRepairs());
        Assertions.assertNull(ResourcePackDoctorService.prepareFluffySlots(
                new ItemStack[] {encoded, null, null, null, null}, -1, models));
        Assertions.assertNull(ResourcePackDoctorService.prepareFluffySlots(
                new ItemStack[] {encoded, null, null, null, null}, 0, models));
        Assertions.assertNull(ResourcePackDoctorService.prepareFluffySlots(
                new ItemStack[] {null, null, null, new ItemStack(Material.DIRT), null}, 10, models));
        ItemStack badMarker = encoded.clone();
        ItemMeta wrong = badMarker.getItemMeta();
        wrong.getPersistentDataContainer()
                .set(ItemModelEnableExecutor.FLUFFY_STORAGE_DISPLAY, PersistentDataType.INTEGER, 2);
        badMarker.setItemMeta(wrong);
        Assertions.assertNull(ResourcePackDoctorService.prepareFluffySlots(
                new ItemStack[] {badMarker, null, null, null, null}, 10, models));
        Assertions.assertEquals(original, encoded);
    }

    private SlimefunItem infuserCow() throws Exception {
        String generic = "IE_MOB_DATA_CARD";
        String cow = generic + "_COW";
        mappings.setValue(generic, 2303000);
        mappings.setValue(cow, 2302106);
        registerCardTemplate(generic, null, 2303000F);
        registerCardTemplate(cow, "cow", 2302106F);
        var item = SlimefunItem.getById(cow);
        item.setRecipeType(new RecipeType(
                NamespacedKey.fromString("infinityexpansion2:mob_data_infuser"), new ItemStack(Material.LODESTONE)));
        item.setRecipeOutput(card(generic, "cow", 2303000F));
        return item;
    }

    @Test
    void infuserCopiesVariantModelWithoutReidentifyingTheGenericRecipeOutput() throws Exception {
        String generic = "IE_MOB_DATA_CARD";
        var cow = infuserCow();
        var source = card(generic, "cow", 2303000F);
        var output = source.getItemMeta();
        var component = output.getCustomModelDataComponent();
        component.setFloats(List.of(2303000F, 42.5F));
        component.setStrings(List.of("opaque"));
        component.setFlags(List.of(true));
        component.setColors(List.of(Color.RED));
        output.setCustomModelDataComponent(component);
        output.getPersistentDataContainer().set(NamespacedKey.fromString("addon:owner"), PersistentDataType.LONG, 91L);
        source.setItemMeta(output);
        cow.setRecipeOutput(source);

        // MockBukkit drops modern model lanes when attaching to a plain stack. Inspect the detached
        // metadata directly here and verify native stack clones on the full server.
        var template = cow.getItem().getItemMeta();
        var textures = Slimefun.getItemTextureService();
        Assertions.assertTrue(textures.applyMobCardRecipeModel(cow.getId(), template, output));
        var applied = output.getCustomModelDataComponent();
        Assertions.assertEquals(List.of(2302106F, 42.5F), applied.getFloats());
        Assertions.assertEquals(List.of("opaque"), applied.getStrings());
        Assertions.assertEquals(List.of(true), applied.getFlags());
        Assertions.assertEquals(List.of(Color.RED), applied.getColors());
        Assertions.assertFalse(textures.applyMobCardRecipeModel(cow.getId(), template, output));

        var actual = cow.getRecipeOutput();
        Assertions.assertFalse(actual instanceof ModernMetaStack);
        Assertions.assertEquals(16, actual.getAmount());
        Assertions.assertEquals(source.getType(), actual.getType());
        Assertions.assertEquals(
                generic,
                Slimefun.getItemDataService().getItemData(actual.clone()).orElseThrow());
        Assertions.assertEquals(
                source.getItemMeta().getPersistentDataContainer(),
                actual.getItemMeta().getPersistentDataContainer());
        Assertions.assertEquals(
                List.of(2303000F, 42.5F),
                source.getItemMeta().getCustomModelDataComponent().getFloats());
        Assertions.assertEquals(
                List.of(2302106F), template.getCustomModelDataComponent().getFloats());
    }

    @Test
    void infuserLeavesCustomAndUnverifiedOutputsOnTheirOriginalClonePath() throws Exception {
        String generic = "IE_MOB_DATA_CARD";
        var cow = infuserCow();
        var registry = Slimefun.getRegistry().getSlimefunItemIds();
        var placeholder = registry.get(generic);
        for (String key : List.of(generic, cow.getId())) {
            var previous = mappings.getConfiguration().get(key);
            for (Object custom : new Object[] {null, 0, 730002, previous.toString(), ((Integer) previous) + 0.5}) {
                mappings.getConfiguration().set(key, custom);
                Assertions.assertInstanceOf(ModernMetaStack.class, cow.getRecipeOutput());
            }
            mappings.getConfiguration().set(key, previous);
        }
        for (var definition : List.of(placeholder, cow)) {
            setDefinitionState(definition, ItemState.DISABLED);
            Assertions.assertInstanceOf(ModernMetaStack.class, cow.getRecipeOutput());
            setDefinitionState(definition, ItemState.ENABLED);
        }
        registry.put(generic, cow);
        Assertions.assertInstanceOf(ModernMetaStack.class, cow.getRecipeOutput());
        registry.put(generic, placeholder);
        registry.put(cow.getId(), placeholder);
        Assertions.assertInstanceOf(ModernMetaStack.class, cow.getRecipeOutput());
        registry.put(cow.getId(), cow);
        var wrongType = card(generic, "cow", 2303000F);
        var meta = wrongType.getItemMeta();
        meta.getPersistentDataContainer().set(ItemModelEnableExecutor.IE2_MOB_ID, PersistentDataType.INTEGER, 1);
        wrongType.setItemMeta(meta);
        var artwork = card(generic, "cow", 2303000F);
        meta = artwork.getItemMeta();
        meta.setItemModel(NamespacedKey.fromString("addon:custom"));
        artwork.setItemMeta(meta);
        Assertions.assertTrue(artwork.getItemMeta().hasItemModel());
        for (var source : List.of(
                wrongType,
                artwork,
                card(generic, "cow", 99123F),
                card(generic, null, 2303000F),
                card(generic, "sheep", 2303000F),
                card(generic, "Cow", 2303000F),
                card("COW_DATA_CARD", "cow", 2303000F))) {
            cow.setRecipeOutput(source);
            Assertions.assertInstanceOf(
                    ModernMetaStack.class,
                    cow.getRecipeOutput(),
                    () -> "Unexpected conversion of " + source.getItemMeta().getAsString());
        }
        cow.setRecipeOutput(card(generic, "cow", 2303000F));
        cow.setRecipeType(RecipeType.NULL);
        Assertions.assertInstanceOf(ModernMetaStack.class, cow.getRecipeOutput());
    }

    @Test
    void numericRefreshUsesMobPdcNotGenericCardTexture() throws Exception {
        String generic = "IE_MOB_DATA_CARD";
        String cow = "IE_MOB_DATA_CARD_COW";
        String sheep = "IE_MOB_DATA_CARD_SHEEP";
        this.mappings.setValue(generic, (Object) 2303000);
        this.mappings.setValue(cow, (Object) 2302106);
        this.mappings.setValue(sheep, (Object) 2302126);
        this.registerCardTemplate(generic, null, 2303000.0f);
        this.registerCardTemplate(cow, "cow", 2302106.0f);
        this.registerCardTemplate(sheep, "sheep", 2302126.0f);
        NumericPackRefreshPlan plan = new NumericPackRefreshPlan(
                Map.of(generic, 2303000, cow, 2302106, sheep, 2302126), Map.of(cow, 2305210, sheep, 2305211), "test");
        ResourcePackModelExecutor executor =
                new ResourcePackModelExecutor(true, (identity, before) -> {}, new ItemModelEnableExecutor(true, plan));
        for (float prior : List.of(2305210.0f, 2303000.0f)) {
            ItemStack item = card(generic, "cow", prior);
            ItemDoctorReport report = new ItemDoctorReport(true);
            Assertions.assertTrue(
                    executor.inspectItem(item, report),
                    () -> "Mob card " + prior + ": candidates=" + report.getItemModelCandidates() + ", conflicts="
                            + report.getItemModelConflicts() + ", failures=" + report.getFailures());
            Assertions.assertEquals(
                    List.of(2302106.0f),
                    item.getItemMeta().getCustomModelDataComponent().getFloats());
            Assertions.assertEquals(
                    generic, Slimefun.getItemDataService().getItemData(item).orElseThrow());
            Assertions.assertEquals(
                    "cow",
                    item.getItemMeta()
                            .getPersistentDataContainer()
                            .get(ItemModelEnableExecutor.IE2_MOB_ID, PersistentDataType.STRING));
            Assertions.assertEquals(16, item.getAmount());
            Assertions.assertFalse(executor.inspectItem(item, report));
        }
        ItemStack conflict = card(cow, "sheep", 2305211.0f);
        ItemStack original = conflict.clone();
        Assertions.assertFalse(executor.inspectItem(conflict, new ItemDoctorReport(true)));
        Assertions.assertEquals(original, conflict);

        // The registry test fixture has no production plugin lifecycle. Model
        // both an actually enabled definition and the explicit disabled/unregistered states.
        for (ItemState state : List.of(ItemState.DISABLED, ItemState.UNREGISTERED)) {
            setDefinitionState(SlimefunItem.getById(cow), state);
            ItemStack disabled = card(generic, "cow", 2305210.0f);
            ItemStack before = disabled.clone();
            ItemDoctorReport rejected = new ItemDoctorReport(true);
            Assertions.assertFalse(executor.inspectItem(disabled, rejected));
            Assertions.assertEquals(before, disabled);
            Assertions.assertEquals(1L, rejected.getItemModelConflicts());
            Assertions.assertEquals(0L, rejected.getFailures());
        }
        setDefinitionState(SlimefunItem.getById(cow), ItemState.ENABLED);
        for (String mob : List.of("unregistered_mob", "Cow")) {
            ItemStack unknown = card(generic, mob, 2305210.0f);
            ItemStack before = unknown.clone();
            ItemDoctorReport rejected = new ItemDoctorReport(true);
            Assertions.assertFalse(executor.inspectItem(unknown, rejected));
            Assertions.assertEquals(before, unknown);
            Assertions.assertEquals(1L, rejected.getItemModelConflicts());
        }
    }

    @Test
    void numericRefreshIncludesNormalAndGlowFramesWithoutChangingEntityProperties() {
        this.mappings.setValue(ID, (Object) 2200080);
        this.registerTemplate(true);
        NumericPackRefreshPlan plan = new NumericPackRefreshPlan(Map.of(ID, 2200080), Map.of(ID, 2305060), "test");
        for (Class<? extends ItemFrame> type : List.of(ItemFrame.class, GlowItemFrame.class)) {
            ItemStack old = modeled(this.item(), 2305060.0f);
            old.setAmount(1);
            AtomicReference<ItemStack> live = new AtomicReference<>(old);
            AtomicInteger writes = new AtomicInteger();
            AtomicInteger backups = new AtomicInteger();
            UUID id = UUID.randomUUID();
            ItemFrame frame = (ItemFrame) Proxy.newProxyInstance(
                    type.getClassLoader(), new Class<?>[] {type}, (proxy, method, args) -> switch (method.getName()) {
                        case "isValid" -> true;
                        case "getUniqueId" -> id;
                        case "getItem" -> live.get().clone();
                        case "setItem" -> {
                            Assertions.assertEquals(2, args.length);
                            Assertions.assertEquals(false, args[1]);
                            writes.incrementAndGet();
                            live.set(((ItemStack) args[0]).clone());
                            yield null;
                        }
                        default -> throw new AssertionError("Unexpected frame mutation: " + method.getName());
                    });
            ResourcePackModelExecutor scan = new ResourcePackModelExecutor(
                    false,
                    (identity, before) -> Assertions.fail("Frame scan wrote backup"),
                    new ItemModelEnableExecutor(false, plan));
            ItemDoctorReport preview = new ItemDoctorReport(false);
            scan.inspectFrame(frame, preview, () -> true);
            Assertions.assertEquals(1L, preview.getItemModelCandidates());
            Assertions.assertEquals(0, writes.get());
            ResourcePackModelExecutor repair = new ResourcePackModelExecutor(
                    true,
                    (identity, before) -> {
                        Assertions.assertEquals("frame:" + id, identity);
                        Assertions.assertEquals(
                                List.of(2305060.0f),
                                before.getItemMeta()
                                        .getCustomModelDataComponent()
                                        .getFloats());
                        Assertions.assertEquals(0, writes.get());
                        backups.incrementAndGet();
                    },
                    new ItemModelEnableExecutor(true, plan));
            ItemDoctorReport report = new ItemDoctorReport(true);
            repair.inspectFrame(frame, report, () -> true);
            Assertions.assertEquals(
                    List.of(2200080.0f),
                    live.get().getItemMeta().getCustomModelDataComponent().getFloats());
            Assertions.assertEquals(1, live.get().getAmount());
            Assertions.assertEquals(
                    old.getItemMeta().getPersistentDataContainer(),
                    live.get().getItemMeta().getPersistentDataContainer());
            Assertions.assertEquals(1L, report.getItemModelRepairs());
            repair.inspectFrame(frame, report, () -> true);
            Assertions.assertEquals(1, backups.get());
            Assertions.assertEquals(1, writes.get());
        }
    }

    @Test
    void numericFrameRollbackRequiresAnAttemptedWriteAndVerifiedRestoration() {
        this.mappings.setValue(ID, (Object) 2200080);
        this.registerTemplate(true);
        NumericPackRefreshPlan plan = new NumericPackRefreshPlan(Map.of(ID, 2200080), Map.of(ID, 2305060), "test");
        for (Class<? extends ItemFrame> type : List.of(ItemFrame.class, GlowItemFrame.class)) {
            for (String mode : List.of(
                    "replaced-before-write",
                    "ignore",
                    "throw-before",
                    "throw-after",
                    "invalidate-write",
                    "invalidate-readback")) {
                ItemStack original = modeled(this.item(), 2305060.0f);
                original.setAmount(1);
                ItemStack expected = modeled(original, 2200080.0f);
                AtomicReference<ItemStack> live = new AtomicReference<>(original);
                AtomicInteger writes = new AtomicInteger();
                AtomicInteger backups = new AtomicInteger();
                AtomicBoolean valid = new AtomicBoolean(true);
                UUID id = UUID.randomUUID();
                ItemFrame frame = (ItemFrame) Proxy.newProxyInstance(
                        type.getClassLoader(),
                        new Class<?>[] {type},
                        (proxy, method, args) -> switch (method.getName()) {
                            case "isValid" -> valid.get();
                            case "getUniqueId" -> id;
                            case "getItem" -> {
                                if (mode.equals("invalidate-readback") && writes.get() == 1) {
                                    valid.set(false);
                                }
                                yield live.get().clone();
                            }
                            case "setItem" -> {
                                Assertions.assertEquals(2, args.length);
                                Assertions.assertEquals(false, args[1]);
                                int attempt = writes.incrementAndGet();
                                if (mode.equals("throw-before")) {
                                    throw new IllegalStateException("rejected before installation");
                                }
                                if (!mode.equals("ignore")) {
                                    live.set(((ItemStack) args[0]).clone());
                                }
                                if (mode.equals("invalidate-write")) {
                                    valid.set(false);
                                }
                                if (mode.equals("throw-after") && attempt == 1) {
                                    throw new IllegalStateException("installed, then rejected");
                                }
                                yield null;
                            }
                            default -> throw new AssertionError("Unexpected frame mutation: " + method.getName());
                        });
                ResourcePackModelExecutor executor = new ResourcePackModelExecutor(
                        true,
                        (identity, before) -> {
                            Assertions.assertEquals("frame:" + id, identity);
                            Assertions.assertEquals(original, before);
                            backups.incrementAndGet();
                            if (mode.equals("replaced-before-write")) {
                                live.set(expected.clone());
                            }
                        },
                        new ItemModelEnableExecutor(true, plan));
                ItemDoctorReport report = new ItemDoctorReport(true);
                executor.inspectFrame(frame, report, () -> true);
                Assertions.assertEquals(1, backups.get(), mode);
                int expectedWrites =
                        switch (mode) {
                            case "replaced-before-write" -> 0;
                            case "throw-after" -> 2;
                            default -> 1;
                        };
                Assertions.assertEquals(expectedWrites, writes.get(), mode);
                Assertions.assertEquals(1L, report.getItemModelCandidates(), mode);
                Assertions.assertEquals(0L, report.getItemModelRepairs(), mode);
                Assertions.assertEquals(1L, report.getFailures(), mode);
                ItemStack finalExpected =
                        mode.equals("replaced-before-write") || mode.startsWith("invalidate-") ? expected : original;
                Assertions.assertEquals(finalExpected, live.get(), mode);
                Assertions.assertEquals(
                        finalExpected
                                .getItemMeta()
                                .getCustomModelDataComponent()
                                .getFloats(),
                        live.get().getItemMeta().getCustomModelDataComponent().getFloats(),
                        mode);
                Assertions.assertEquals(
                        original.getItemMeta().getPersistentDataContainer(),
                        live.get().getItemMeta().getPersistentDataContainer(),
                        mode);
                Assertions.assertEquals(1, live.get().getAmount(), mode);
            }
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void deferredFrameLoadCannotSwitchToAnotherDoctorJob(boolean chunkEvent) {
        var scheduler = Mockito.mock(SlimefunScheduler.class);
        var service = Mockito.mock(ResourcePackDoctorService.class);
        var listener = new ResourcePackDoctorListener(plugin, service);
        var first = Mockito.mock(ResourcePackModelExecutor.class);
        var second = Mockito.mock(ResourcePackModelExecutor.class);
        var active = new AtomicReference<>(first);
        Mockito.when(service.deferredExecutor()).thenAnswer(call -> active.get());
        var frame = Mockito.mock(GlowItemFrame.class);
        Mockito.when(frame.isValid()).thenReturn(true);
        Mockito.when(scheduler.isOwnedByCurrentRegion(frame)).thenReturn(true);
        var tasks = new ArrayDeque<Runnable>();
        var chunk = Mockito.mock(Chunk.class);
        var anchor = new Location(MockBukkit.getMock().addSimpleWorld("frames"), 0, 0, 0);
        anchor.getChunk().load();
        Mockito.when(chunk.getWorld()).thenReturn(anchor.getWorld());
        Mockito.when(scheduler.isOwnedByCurrentRegion(anchor)).thenReturn(true);
        Mockito.when(chunk.isLoaded()).thenReturn(true);
        Mockito.when(chunk.getTileEntities()).thenReturn(new BlockState[0]);
        Mockito.when(chunk.getEntities()).thenReturn(new Entity[] {frame});
        org.mockito.stubbing.Answer<Object> queue = call -> {
            tasks.add(call.getArgument(1));
            return null;
        };
        Mockito.when(scheduler.runAt(Mockito.eq(anchor), Mockito.any(Runnable.class)))
                .thenAnswer(queue);
        Mockito.when(scheduler.runFor(Mockito.same(frame), Mockito.any(Runnable.class)))
                .thenAnswer(queue);
        Mockito.when(scheduler.runForLater(Mockito.same(frame), Mockito.any(Runnable.class), Mockito.eq(1L)))
                .thenAnswer(queue);
        var chunks = Mockito.mock(ChunkLoadEvent.class);
        Mockito.when(chunks.getChunk()).thenReturn(chunk);
        var entities = Mockito.mock(EntitiesLoadEvent.class);
        Mockito.when(entities.getEntities()).thenReturn(List.of(frame));
        try (var slimefun = Mockito.mockStatic(Slimefun.class)) {
            slimefun.when(Slimefun::getSchedulerService).thenReturn(scheduler);
            Runnable load = () -> {
                if (chunkEvent) {
                    listener.onChunkLoad(chunks);
                    tasks.remove().run();
                } else {
                    listener.onEntitiesLoad(entities);
                }
                Assertions.assertEquals(1, tasks.size());
            };
            load.run();
            active.set(second);
            tasks.remove().run();
            // The chunk dispatcher selects its policy before enqueueing the entity.
            if (chunkEvent) Mockito.verify(first).isNumericRefresh();
            Mockito.verifyNoMoreInteractions(first);
            Mockito.verifyNoInteractions(second, frame);

            // Work scheduled by the replacement job itself must still be delivered.
            load.run();
            tasks.remove().run();
            Mockito.verify(second).inspectFrame(Mockito.same(frame), Mockito.any(), Mockito.any());
            Mockito.verifyNoMoreInteractions(first);
            Assertions.assertTrue(tasks.isEmpty());
            if (chunkEvent) {
                listener.onChunkLoad(chunks);
                active.set(first);
                tasks.remove().run();
                Assertions.assertTrue(tasks.isEmpty());
                Mockito.verify(chunk, Mockito.times(2)).getEntities();
            }
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"off", "unload", "unowned", "continue"})
    void numericChunkWorkIsSlicedAndRechecksTheCurrentJob(String action) {
        var scheduler = Mockito.mock(SlimefunScheduler.class);
        var service = Mockito.mock(ResourcePackDoctorService.class);
        var listener = new ResourcePackDoctorListener(plugin, service);
        var active = Mockito.mock(ResourcePackModelExecutor.class);
        Mockito.when(active.isNumericRefresh()).thenReturn(true);
        Mockito.when(service.deferredExecutor()).thenReturn(active);
        var tasks = new ArrayDeque<Runnable>();
        var chunk = Mockito.mock(Chunk.class);
        var block = Mockito.mock(Block.class);
        var anchor = new Location(MockBukkit.getMock().addSimpleWorld("tiles"), 0, 0, 0);
        anchor.getChunk().load();
        Mockito.when(chunk.getWorld()).thenReturn(anchor.getWorld());
        var state = Mockito.mock(BlockState.class);
        Mockito.when(state.getBlock()).thenReturn(block);
        Mockito.when(block.getState(false)).thenReturn(state);
        Mockito.when(chunk.isLoaded()).thenReturn(true);
        Mockito.when(chunk.getTileEntities(false)).thenReturn(new BlockState[] {state, state, state, state, state});
        Mockito.when(chunk.getEntities()).thenReturn(new Entity[0]);
        Mockito.when(scheduler.isOwnedByCurrentRegion(anchor)).thenReturn(true);
        org.mockito.stubbing.Answer<Object> queue = call -> {
            tasks.add(call.getArgument(1));
            return null;
        };
        Mockito.when(scheduler.runAt(Mockito.eq(anchor), Mockito.any(Runnable.class)))
                .thenAnswer(queue);
        Mockito.when(scheduler.runAtLater(Mockito.eq(anchor), Mockito.any(Runnable.class), Mockito.eq(1L)))
                .thenAnswer(queue);
        var event = Mockito.mock(ChunkLoadEvent.class);
        Mockito.when(event.getChunk()).thenReturn(chunk);
        try (var slimefun = Mockito.mockStatic(Slimefun.class)) {
            slimefun.when(Slimefun::getSchedulerService).thenReturn(scheduler);
            listener.onChunkLoad(event);
            Mockito.verify(chunk, Mockito.never()).getBlock(Mockito.anyInt(), Mockito.anyInt(), Mockito.anyInt());
            tasks.remove().run();
            Mockito.verify(chunk).getTileEntities(false);
            Mockito.verify(block, Mockito.times(4)).getState(false);
            Assertions.assertEquals(1, tasks.size());
            if (action.equals("off")) Mockito.when(service.deferredExecutor()).thenReturn(null);
            if (action.equals("unload")) Mockito.when(chunk.isLoaded()).thenReturn(false);
            if (action.equals("unowned"))
                Mockito.when(scheduler.isOwnedByCurrentRegion(anchor)).thenReturn(false);
            tasks.remove().run();
            Mockito.verify(block, Mockito.times(action.equals("continue") ? 5 : 4))
                    .getState(false);
            Mockito.verify(chunk, Mockito.never()).getTileEntities();
            Mockito.verify(block, Mockito.never()).getState();
            Assertions.assertTrue(tasks.isEmpty());
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void delayedPlayerWorkCannotBorrowReplacementJob(boolean opening) {
        var scheduler = Mockito.mock(SlimefunScheduler.class);
        var service = Mockito.mock(ResourcePackDoctorService.class);
        var listener = new ResourcePackDoctorListener(plugin, service);
        var first = Mockito.mock(ResourcePackModelExecutor.class);
        var second = Mockito.mock(ResourcePackModelExecutor.class);
        var active = new AtomicReference<>(first);
        Mockito.when(service.deferredExecutor()).thenAnswer(call -> active.get());
        var player = Mockito.mock(org.bukkit.entity.Player.class);
        var inventory = Mockito.mock(org.bukkit.inventory.PlayerInventory.class);
        var ender = Mockito.mock(Inventory.class);
        var opened = Mockito.mock(Inventory.class);
        Mockito.when(player.isOnline()).thenReturn(true);
        Mockito.when(player.getInventory()).thenReturn(inventory);
        Mockito.when(player.getEnderChest()).thenReturn(ender);
        Mockito.when(player.getUniqueId()).thenReturn(UUID.randomUUID());
        Mockito.when(opened.getHolder()).thenReturn(player);
        var join = Mockito.mock(org.bukkit.event.player.PlayerJoinEvent.class);
        var open = Mockito.mock(org.bukkit.event.inventory.InventoryOpenEvent.class);
        Mockito.when(join.getPlayer()).thenReturn(player);
        Mockito.when(open.getPlayer()).thenReturn(player);
        Mockito.when(open.getInventory()).thenReturn(opened);
        var tasks = new ArrayDeque<Runnable>();
        org.mockito.stubbing.Answer<Object> queue = call -> {
            tasks.add(call.getArgument(1));
            return null;
        };
        Mockito.when(scheduler.runFor(Mockito.same(player), Mockito.any(Runnable.class)))
                .thenAnswer(queue);
        Mockito.when(scheduler.runForLater(Mockito.same(player), Mockito.any(Runnable.class), Mockito.eq(20L)))
                .thenAnswer(queue);
        try (var slimefun = Mockito.mockStatic(Slimefun.class)) {
            slimefun.when(Slimefun::getSchedulerService).thenReturn(scheduler);
            Runnable submit = () -> {
                if (opening) listener.onOpen(open);
                else listener.onJoin(join);
                Assertions.assertEquals(opening ? 2 : 1, tasks.size());
            };
            submit.run();
            active.set(second);
            Mockito.clearInvocations(first, second);
            while (!tasks.isEmpty()) tasks.remove().run();
            Mockito.verifyNoInteractions(first, second);
            submit.run();
            while (!tasks.isEmpty()) tasks.remove().run();
            Mockito.verify(second).inspectInventory(Mockito.same(inventory), Mockito.any(), Mockito.anyString());
            if (opening) {
                Mockito.verify(second).inventoryIdentity(opened);
            } else {
                Mockito.verify(second).inspectInventory(Mockito.same(ender), Mockito.any(), Mockito.anyString());
            }
            Mockito.verifyNoInteractions(first);
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"normal", "logout", "changed", "off-on", "swap", "retired", "disk-failure", "moved-region"})
    void numericJoinBatchesMainAndEnderWritesAndRevokesStaleWork(String action) throws Exception {
        this.mappings.setValue(ID, 2200080);
        this.registerTemplate(true);
        var plan = new NumericPackRefreshPlan(Map.of(ID, 2200080), Map.of(ID, 2305060), "test");
        var backup = ResourcePackDoctorBackup.create(directory, "refresh");
        var log = backup.directory().resolve("items.tsv");
        var active =
                new AtomicReference<>(new ResourcePackModelExecutor(backup, new ItemModelEnableExecutor(true, plan)));
        var service = Mockito.mock(ResourcePackDoctorService.class);
        Mockito.when(service.deferredExecutor()).thenAnswer(call -> active.get());
        var report = new ItemDoctorReport(true);
        Mockito.when(service.numericPlayerReport()).thenReturn(report);
        var scheduler = Mockito.mock(SlimefunScheduler.class);
        var player = Mockito.mock(org.bukkit.entity.Player.class);
        var key = UUID.randomUUID();
        Mockito.when(player.getUniqueId()).thenReturn(key);
        Mockito.when(player.isOnline()).thenReturn(true);
        Mockito.when(player.isValid()).thenReturn(true);
        Mockito.when(scheduler.isOwnedByCurrentRegion(player)).thenReturn(true);
        var inventory = Mockito.mock(org.bukkit.inventory.PlayerInventory.class);
        var ender = Mockito.mock(Inventory.class);
        Mockito.when(player.getInventory()).thenReturn(inventory);
        Mockito.when(player.getEnderChest()).thenReturn(ender);
        var original = modeled(this.item(), 2305060.0f);
        var slots = new ItemStack[2][9];
        var owner = Thread.currentThread();
        for (int group = 0; group < 2; group++) {
            var items = slots[group];
            java.util.Arrays.setAll(items, ignored -> original.clone());
            var store = group == 0 ? inventory : ender;
            Mockito.when(store.getHolder()).thenReturn(player);
            Mockito.when(store.getSize()).thenReturn(items.length);
            Mockito.when(store.getItem(Mockito.anyInt())).thenAnswer(call -> {
                Assertions.assertSame(owner, Thread.currentThread());
                return items[(int) call.getArgument(0)].clone();
            });
            Mockito.doAnswer(call -> {
                        Assertions.assertSame(owner, Thread.currentThread());
                        items[(int) call.getArgument(0)] = call.getArgument(1);
                        return null;
                    })
                    .when(store)
                    .setItem(Mockito.anyInt(), Mockito.any());
        }
        var scheduled = new ArrayDeque<Runnable>();
        var workers = new ArrayDeque<Runnable>();
        var handle = Mockito.mock(TaskHandle.class);
        Mockito.when(scheduler.runForLater(Mockito.same(player), Mockito.any(Runnable.class), Mockito.eq(20L)))
                .thenAnswer(call -> {
                    scheduled.add(call.getArgument(1));
                    return handle;
                });
        Mockito.when(scheduler.runForLater(
                        Mockito.same(player), Mockito.any(Runnable.class), Mockito.any(Runnable.class), Mockito.eq(1L)))
                .thenAnswer(call -> {
                    scheduled.add(call.getArgument(action.equals("retired") ? 2 : 1));
                    return handle;
                });
        Mockito.when(scheduler.runAsync(Mockito.any(Runnable.class))).thenAnswer(call -> {
            workers.add(call.getArgument(0));
            return handle;
        });
        var listener = new ResourcePackDoctorListener(plugin, service);
        var join = Mockito.mock(org.bukkit.event.player.PlayerJoinEvent.class);
        Mockito.when(join.getPlayer()).thenReturn(player);
        try (var slimefun = Mockito.mockStatic(Slimefun.class, Mockito.CALLS_REAL_METHODS);
                var pool = java.util.concurrent.Executors.newSingleThreadExecutor()) {
            slimefun.when(Slimefun::getSchedulerService).thenReturn(scheduler);
            listener.onJoin(join);
            listener.onJoin(join);
            scheduled.remove().run();
            scheduled.remove().run();
            Assertions.assertEquals(2, workers.size());
            Assertions.assertEquals(2, report.getInventories());
            Assertions.assertTrue(report.getScannedStacks() > 0 && report.getScannedStacks() <= 8);
            Assertions.assertFalse(Files.exists(log));
            if (action.equals("disk-failure")) Files.createDirectory(log);
            while (!workers.isEmpty()) pool.submit(workers.remove()).get(5, java.util.concurrent.TimeUnit.SECONDS);
            Assertions.assertEquals(0, report.getItemModelRepairs());
            Mockito.verify(inventory, Mockito.never()).setItem(Mockito.anyInt(), Mockito.any());
            Mockito.verify(ender, Mockito.never()).setItem(Mockito.anyInt(), Mockito.any());
            if (!action.equals("disk-failure")) {
                var first = Files.readAllLines(log);
                Assertions.assertEquals(report.getScannedStacks(), first.size());
                Assertions.assertTrue(
                        first.contains(ResourcePackDoctorBackup.itemLine("player:" + key + ":inventory:0", original)
                                .strip()));
                Assertions.assertTrue(
                        first.contains(ResourcePackDoctorBackup.itemLine("player:" + key + ":ender-chest:0", original)
                                .strip()));
            }
            switch (action) {
                case "logout" -> Mockito.when(player.isOnline()).thenReturn(false);
                case "changed" -> slots[0][0].setAmount(original.getAmount() + 1);
                case "off-on" ->
                    active.set(new ResourcePackModelExecutor(backup, new ItemModelEnableExecutor(true, plan)));
                case "moved-region" ->
                    Mockito.when(scheduler.isOwnedByCurrentRegion(player)).thenReturn(false);
                case "swap" -> {
                    Mockito.when(player.getInventory())
                            .thenReturn(Mockito.mock(org.bukkit.inventory.PlayerInventory.class));
                    Mockito.when(player.getEnderChest()).thenReturn(Mockito.mock(Inventory.class));
                }
            }
            int steps = 0;
            while (!scheduled.isEmpty() || !workers.isEmpty()) {
                Assertions.assertTrue(++steps < 100, "Unbounded player repair");
                if (!scheduled.isEmpty()) scheduled.remove().run();
                if (!workers.isEmpty()) pool.submit(workers.remove()).get(5, java.util.concurrent.TimeUnit.SECONDS);
            }
        }
        boolean success = action.equals("normal") || action.equals("changed");
        Assertions.assertEquals(action.equals("disk-failure") ? 2 : 0, report.getFailures());
        Assertions.assertEquals(success ? (action.equals("normal") ? 18 : 17) : 0, report.getItemModelRepairs());
        if (success) {
            Assertions.assertEquals(
                    18, Files.readAllLines(log).stream().distinct().count());
            Assertions.assertEquals(18, report.getScannedStacks());
        }
        var updated = modeled(this.item(), MODEL);
        for (int group = 0; group < 2; group++) {
            for (int index = 0; index < 9; index++) {
                if (action.equals("changed") && group == 0 && index == 0) {
                    var changed = original.clone();
                    changed.setAmount(original.getAmount() + 1);
                    Assertions.assertEquals(changed, slots[group][index]);
                } else Assertions.assertEquals(success ? updated : original, slots[group][index]);
            }
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"offline", "invalid", "foreign"})
    void numericOpenCannotReadDepartedPlayerOrCursor(String action) {
        var service = Mockito.mock(ResourcePackDoctorService.class);
        var expected = Mockito.mock(ResourcePackModelExecutor.class);
        Mockito.when(service.deferredExecutor()).thenReturn(expected);
        Mockito.when(expected.isNumericRefresh()).thenReturn(true);
        Mockito.when(service.numericOpenReport()).thenReturn(new ItemDoctorReport(true));
        var player = Mockito.mock(org.bukkit.entity.Player.class);
        var scheduler = Mockito.mock(SlimefunScheduler.class);
        Mockito.when(scheduler.isOwnedByCurrentRegion(player)).thenReturn(true);
        Mockito.when(player.isOnline()).thenReturn(true);
        Mockito.when(player.isValid()).thenReturn(true);
        var event = Mockito.mock(org.bukkit.event.inventory.InventoryOpenEvent.class);
        Mockito.when(event.getPlayer()).thenReturn(player);
        var top = Mockito.mock(Inventory.class);
        Mockito.when(event.getInventory()).thenReturn(top);
        Mockito.when(top.getHolder(false)).thenReturn(player);
        var tasks = new ArrayDeque<Runnable>();
        org.mockito.stubbing.Answer<Object> queue = call -> {
            tasks.add(call.getArgument(1));
            return null;
        };
        Mockito.when(scheduler.runFor(Mockito.same(player), Mockito.any(Runnable.class)))
                .thenAnswer(queue);
        Mockito.when(scheduler.runFor(Mockito.same(player), Mockito.any(Runnable.class), Mockito.any(Runnable.class)))
                .thenAnswer(queue);
        try (var slimefun = Mockito.mockStatic(Slimefun.class)) {
            slimefun.when(Slimefun::getSchedulerService).thenReturn(scheduler);
            new ResourcePackDoctorListener(plugin, service).onOpen(event);
            Assertions.assertEquals(2, tasks.size());
            if (action.equals("invalid")) Mockito.when(player.isValid()).thenReturn(false);
            if (action.equals("offline")) Mockito.when(player.isOnline()).thenReturn(false);
            if (action.equals("foreign"))
                Mockito.when(scheduler.isOwnedByCurrentRegion(player)).thenReturn(false);
            while (!tasks.isEmpty()) tasks.remove().run();
        }
        Mockito.verify(player, Mockito.never()).getInventory();
        Mockito.verify(player, Mockito.never()).getEnderChest();
        Mockito.verify(player, Mockito.never()).getItemOnCursor();
        Mockito.verify(player, Mockito.never()).getOpenInventory();
        Mockito.verify(top, Mockito.never()).getItem(Mockito.anyInt());
        Mockito.verify(scheduler, Mockito.never()).runAsync(Mockito.any(Runnable.class));
    }

    @ParameterizedTest
    @ValueSource(strings = {"before-read", "before-write", "reopen", "same", "moved-item"})
    void liveCursorIsBoundToTheOpeningViewAndExactItem(String action) throws Exception {
        this.mappings.setValue(ID, 2200080);
        this.registerTemplate(true);
        var plan = new NumericPackRefreshPlan(Map.of(ID, 2200080), Map.of(ID, 2305060), "test");
        var backup = ResourcePackDoctorBackup.create(directory, "refresh");
        var log = backup.directory().resolve("items.tsv");
        var executor = new ResourcePackModelExecutor(backup, new ItemModelEnableExecutor(true, plan));
        var service = Mockito.mock(ResourcePackDoctorService.class);
        Mockito.when(service.deferredExecutor()).thenReturn(executor);
        var report = new ItemDoctorReport(true);
        Mockito.when(service.numericPlayerReport()).thenReturn(report);
        Mockito.when(service.numericOpenReport()).thenReturn(new ItemDoctorReport(true));
        var player = Mockito.mock(org.bukkit.entity.Player.class);
        var playerInventory = Mockito.mock(org.bukkit.inventory.PlayerInventory.class);
        Mockito.when(playerInventory.getHolder()).thenReturn(player);
        Mockito.when(player.getInventory()).thenReturn(playerInventory);
        Mockito.when(player.isOnline()).thenReturn(true);
        Mockito.when(player.isValid()).thenReturn(true);
        var uuid = UUID.randomUUID();
        Mockito.when(player.getUniqueId()).thenReturn(uuid);
        var scheduler = Mockito.mock(SlimefunScheduler.class);
        Mockito.when(scheduler.isOwnedByCurrentRegion(player)).thenReturn(true);
        var viewA = Mockito.mock(org.bukkit.inventory.InventoryView.class);
        var viewB = Mockito.mock(org.bukkit.inventory.InventoryView.class);
        var current = new AtomicReference<>(viewA);
        Mockito.when(player.getOpenInventory()).thenAnswer(call -> current.get());
        var event = Mockito.mock(org.bukkit.event.inventory.InventoryOpenEvent.class);
        Mockito.when(event.getPlayer()).thenReturn(player);
        Mockito.when(event.getView()).thenAnswer(call -> current.get());
        // The top never authorizes a stock repair. Only the player's own cursor is eligible.
        Mockito.when(event.getInventory()).thenReturn(Mockito.mock(org.bukkit.inventory.DoubleChestInventory.class));
        var item = modeled(this.item(), 2305060.0f);
        var cursor = new AtomicReference<>(item.clone());
        Mockito.when(player.getItemOnCursor()).thenAnswer(call -> cursor.get().clone());
        Mockito.doAnswer(call -> {
                    cursor.set(call.getArgument(0));
                    return null;
                })
                .when(player)
                .setItemOnCursor(Mockito.any());
        var workers = new ArrayDeque<Runnable>();
        var owners = new ArrayDeque<Runnable>();
        var handle = Mockito.mock(TaskHandle.class);
        Mockito.when(scheduler.runFor(Mockito.same(player), Mockito.any(Runnable.class)))
                .thenAnswer(call -> {
                    owners.add(call.getArgument(1));
                    return handle;
                });
        Mockito.when(scheduler.runForLater(
                        Mockito.same(player), Mockito.any(Runnable.class), Mockito.any(Runnable.class), Mockito.eq(1L)))
                .thenAnswer(call -> {
                    owners.add(call.getArgument(1));
                    return handle;
                });
        Mockito.when(scheduler.runAsync(Mockito.any(Runnable.class))).thenAnswer(call -> {
            workers.add(call.getArgument(0));
            return handle;
        });
        try (var slimefun = Mockito.mockStatic(Slimefun.class, Mockito.CALLS_REAL_METHODS)) {
            slimefun.when(Slimefun::getSchedulerService).thenReturn(scheduler);
            var listener = new ResourcePackDoctorListener(plugin, service);
            listener.onOpen(event);
            if (action.equals("before-read")) current.set(viewB);
            owners.remove().run();
            if (action.equals("before-read")) {
                Mockito.verify(player, Mockito.never()).getItemOnCursor();
                Assertions.assertTrue(workers.isEmpty());
                Assertions.assertFalse(Files.exists(log));
                return;
            }
            Assertions.assertFalse(Files.exists(log));
            workers.remove().run();
            Assertions.assertEquals(
                    List.of(ResourcePackDoctorBackup.itemLine("player:" + uuid + ":cursor", item)
                            .strip()),
                    Files.readAllLines(log));
            if (action.equals("before-write") || action.equals("reopen")) current.set(viewB);
            if (action.equals("moved-item") || action.equals("reopen"))
                cursor.get().setAmount(17);
            if (action.equals("reopen")) {
                listener.onOpen(event);
                owners.removeLast().run();
                Assertions.assertEquals(1, workers.size());
                workers.remove().run();
                owners.remove().run();
                Mockito.verify(player, Mockito.never()).setItemOnCursor(Mockito.any());
            }
            owners.remove().run();
        }
        boolean repaired = action.equals("same") || action.equals("reopen");
        Assertions.assertEquals(repaired ? 1 : 0, report.getItemModelRepairs());
        Assertions.assertEquals(0, report.getFailures());
        var expected = repaired ? modeled(this.item(), MODEL) : item.clone();
        if (action.equals("moved-item") || action.equals("reopen")) expected.setAmount(17);
        Assertions.assertEquals(expected, cursor.get());
        Mockito.verify(player, Mockito.times(repaired ? 1 : 0)).setItemOnCursor(Mockito.any());
        Assertions.assertTrue(owners.isEmpty() && workers.isEmpty());
    }

    @ParameterizedTest
    @ValueSource(strings = {"closed", "fake", "late-close", "accepted", "retired", "disabled"})
    void numericListenerProvesOpenBackingAndRevokesDuringJournalWrite(String mode) {
        this.mappings.setValue(ID, (Object) 2200080);
        this.registerTemplate(true);
        var scheduler = Mockito.mock(SlimefunScheduler.class);
        var service = Mockito.mock(ResourcePackDoctorService.class);
        var listener = new ResourcePackDoctorListener(plugin, service);
        var live = new ItemDoctorReport(true);
        Mockito.when(service.numericOpenReport()).thenReturn(live);
        Mockito.when(service.numericPlayerReport()).thenReturn(new ItemDoctorReport(true));
        var player = Mockito.mock(org.bukkit.entity.Player.class);
        var playerInventory = Mockito.mock(org.bukkit.inventory.PlayerInventory.class);
        var top = Mockito.mock(Inventory.class);
        var other = Mockito.mock(Inventory.class);
        var view = Mockito.mock(org.bukkit.inventory.InventoryView.class);
        var event = Mockito.mock(org.bukkit.event.inventory.InventoryOpenEvent.class);
        Mockito.when(event.getPlayer()).thenReturn(player);
        Mockito.when(event.getInventory()).thenReturn(top);
        Mockito.when(player.getInventory()).thenReturn(playerInventory);
        Mockito.when(player.getEnderChest()).thenReturn(mode.equals("fake") ? other : top);
        Mockito.when(event.getView()).thenReturn(view);
        Mockito.when(player.getOpenInventory()).thenReturn(view);
        Mockito.when(player.isValid()).thenReturn(true);
        Mockito.when(player.isOnline()).thenReturn(true);
        Mockito.when(player.getUniqueId()).thenReturn(UUID.randomUUID());
        Mockito.when(playerInventory.getHolder()).thenReturn(player);
        Mockito.when(top.getHolder(false)).thenReturn(player);
        Mockito.when(top.getHolder()).thenReturn(player);
        Mockito.when(top.getType()).thenReturn(org.bukkit.event.inventory.InventoryType.ENDER_CHEST);
        Mockito.when(top.getSize()).thenReturn(2);
        var visible = new AtomicReference<>(top);
        Mockito.when(view.getTopInventory()).thenAnswer(call -> visible.get());
        Mockito.when(scheduler.isOwnedByCurrentRegion(player)).thenReturn(true);
        var tasks = new ArrayDeque<Runnable>();
        org.mockito.stubbing.Answer<Object> queue = call -> {
            tasks.add(call.getArgument(1));
            return null;
        };
        Mockito.when(scheduler.runFor(Mockito.same(player), Mockito.any(Runnable.class)))
                .thenAnswer(queue);
        Mockito.when(scheduler.runFor(Mockito.same(player), Mockito.any(Runnable.class), Mockito.any(Runnable.class)))
                .thenAnswer(queue);
        var acceptedHandle = Mockito.mock(TaskHandle.class);
        Mockito.when(scheduler.runForLater(
                        Mockito.same(player), Mockito.any(Runnable.class), Mockito.any(Runnable.class), Mockito.eq(1L)))
                .thenAnswer(call -> {
                    tasks.add(call.getArgument(1));
                    return acceptedHandle;
                });
        var original = modeled(this.item(), 2305060.0f);
        var slot = new AtomicReference<>(original.clone());
        Mockito.when(top.getItem(0)).thenAnswer(call -> slot.get().clone());
        Mockito.doAnswer(call -> {
                    slot.set(call.getArgument(1));
                    return null;
                })
                .when(top)
                .setItem(Mockito.eq(0), Mockito.any());
        var backups = new AtomicInteger();
        var active = new AtomicBoolean(true);
        var plan = new NumericPackRefreshPlan(Map.of(ID, 2200080), Map.of(ID, 2305060), "test");
        var executor = new ResourcePackModelExecutor(
                true,
                (key, before) -> {
                    Assertions.assertEquals(original, before);
                    Assertions.assertEquals("player:" + player.getUniqueId() + ":ENDER_CHEST:0", key);
                    backups.incrementAndGet();
                    if (mode.equals("late-close")) visible.set(other);
                    if (mode.equals("disabled")) active.set(false);
                },
                new ItemModelEnableExecutor(true, plan));
        Mockito.when(service.deferredExecutor()).thenAnswer(call -> active.get() ? executor : null);
        try (var slimefun = Mockito.mockStatic(Slimefun.class, Mockito.CALLS_REAL_METHODS)) {
            slimefun.when(Slimefun::getSchedulerService).thenReturn(scheduler);
            listener.onOpen(event);
            Assertions.assertEquals(2, tasks.size());
            if (mode.equals("closed")) visible.set(other);
            if (mode.equals("retired")) active.set(false);
            while (!tasks.isEmpty()) tasks.remove().run();
        }
        boolean accepted = mode.equals("accepted");
        boolean journaled = accepted || mode.equals("late-close") || mode.equals("disabled");
        Assertions.assertEquals(journaled ? 1 : 0, backups.get());
        Assertions.assertEquals(accepted ? 1 : 0, live.getItemModelRepairs());
        Assertions.assertEquals(accepted ? 0 : 1, live.getItemModelUnresolvedOwnerDeferrals());
        Assertions.assertEquals(journaled && !accepted ? 1 : 0, live.getFailures());
        Mockito.verify(top, Mockito.times(accepted ? 1 : 0)).setItem(Mockito.anyInt(), Mockito.any());
        if (!journaled) Mockito.verify(top, Mockito.never()).getItem(Mockito.anyInt());
        if (!accepted) {
            Mockito.verify(top, Mockito.never()).getItem(1);
            Assertions.assertTrue(ResourcePackModelExecutor.sameNumericSlot(original, slot.get()));
        } else {
            Assertions.assertEquals(original.getAmount(), slot.get().getAmount());
            Assertions.assertEquals(
                    List.of(MODEL),
                    slot.get().getItemMeta().getCustomModelDataComponent().getFloats());
        }
        if (active.get()) Mockito.verify(player).getItemOnCursor();
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void frameAuthorizationLossStopsReadsWritesAndCompensation(boolean numeric) {
        if (numeric) {
            this.mappings.setValue(ID, (Object) 2200080);
            this.registerTemplate(true);
        }
        NumericPackRefreshPlan plan = new NumericPackRefreshPlan(Map.of(ID, 2200080), Map.of(ID, 2305060), "test");
        for (Class<? extends ItemFrame> type : List.of(ItemFrame.class, GlowItemFrame.class)) {
            for (String mode : List.of("initial", "read", "backup", "after-write", "success")) {
                ItemStack plain = this.item();
                plain.setAmount(1);
                ItemStack original = modeled(plain, numeric ? 2305060.0f : MODEL);
                ItemStack target = numeric ? modeled(plain, MODEL) : plain;
                AtomicReference<ItemStack> live = new AtomicReference<>(original);
                AtomicBoolean loseOnce = new AtomicBoolean(mode.equals("initial"));
                AtomicInteger reads = new AtomicInteger();
                AtomicInteger writes = new AtomicInteger();
                AtomicInteger backups = new AtomicInteger();
                AtomicInteger validityChecks = new AtomicInteger();
                UUID id = UUID.randomUUID();
                ItemFrame frame = (ItemFrame) Proxy.newProxyInstance(
                        type.getClassLoader(),
                        new Class<?>[] {type},
                        (proxy, method, args) -> switch (method.getName()) {
                            case "isValid" -> {
                                validityChecks.incrementAndGet();
                                yield true;
                            }
                            case "getUniqueId" -> id;
                            case "getItem" -> {
                                if (reads.incrementAndGet() == 1 && mode.equals("read")) {
                                    loseOnce.set(true);
                                }
                                yield live.get().clone();
                            }
                            case "setItem" -> {
                                Assertions.assertEquals(2, args.length);
                                Assertions.assertEquals(false, args[1]);
                                writes.incrementAndGet();
                                live.set(((ItemStack) args[0]).clone());
                                if (mode.equals("after-write")) loseOnce.set(true);
                                yield null;
                            }
                            default -> throw new AssertionError("Unexpected frame mutation: " + method.getName());
                        });
                ResourcePackModelExecutor executor = new ResourcePackModelExecutor(
                        true,
                        (identity, before) -> {
                            Assertions.assertEquals("frame:" + id, identity);
                            Assertions.assertEquals(original, before);
                            backups.incrementAndGet();
                            if (mode.equals("backup")) loseOnce.set(true);
                        },
                        numeric
                                ? new ItemModelEnableExecutor(true, plan)
                                : new ItemModelRepairExecutor(true, false, true));
                ItemDoctorReport report = new ItemDoctorReport(true);
                // One negative authorization is terminal for this visit even if
                // the caller would immediately report positive ownership again.
                executor.inspectFrame(frame, report, () -> !loseOnce.getAndSet(false));
                int expectedReads =
                        switch (mode) {
                            case "initial" -> 0;
                            case "after-write" -> 2;
                            case "success" -> 3;
                            default -> 1;
                        };
                Assertions.assertEquals(expectedReads, reads.get(), mode);
                boolean success = mode.equals("success");
                boolean written = success || mode.equals("after-write");
                boolean journaled = written || mode.equals("backup");
                Assertions.assertEquals(written ? 1 : 0, writes.get(), mode);
                Assertions.assertEquals(journaled ? 1 : 0, backups.get(), mode);
                Assertions.assertEquals(journaled && !success ? 1L : 0L, report.getFailures(), mode);
                Assertions.assertEquals(journaled ? 1L : 0L, report.getItemModelCandidates(), mode);
                Assertions.assertEquals(success ? 0L : 1L, report.getItemModelUnresolvedOwnerDeferrals(), mode);
                Assertions.assertEquals(success ? 1L : 0L, report.getItemModelRepairs(), mode);
                if (mode.equals("initial")) Assertions.assertEquals(0, validityChecks.get(), mode);
                Assertions.assertEquals(written ? target : original, live.get(), mode);
            }
        }
    }

    private ItemStack card(String id, String mob, float model) {
        ItemStack stack = new ItemStack(Material.IRON_CHESTPLATE, 16);
        ItemMeta meta = stack.getItemMeta();
        Slimefun.getItemDataService().setItemData(meta, id);
        if (mob != null) {
            meta.getPersistentDataContainer().set(ItemModelEnableExecutor.IE2_MOB_ID, PersistentDataType.STRING, mob);
        }
        stack.setItemMeta(meta);
        return modeled(stack, model);
    }

    private void registerCardTemplate(String id, String mob, float model) throws Exception {
        ItemStack template = card(id, mob, model);
        SlimefunItem definition =
                new SlimefunItem(
                        new ItemGroup(
                                new NamespacedKey((Plugin) this.plugin, "doctor_card_test"),
                                new ItemStack(Material.CHEST)),
                        new SlimefunItemStack(id, template),
                        RecipeType.NULL,
                        new ItemStack[9]) {
                    @Override
                    public ItemStack getItem() {
                        return template;
                    }
                };
        setDefinitionState(definition, ItemState.ENABLED);
        Slimefun.getRegistry().getSlimefunItemIds().put(id, definition);
        Assertions.assertEquals(ItemState.ENABLED, definition.getState());
    }

    private static void setDefinitionState(SlimefunItem definition, ItemState state) throws Exception {
        Field field = SlimefunItem.class.getDeclaredField("state");
        field.setAccessible(true);
        field.set(definition, state);
    }

    private void registerTemplate(boolean oldModel) {
        this.registerTemplate(ID, oldModel ? modeled(this.item(), MODEL) : this.item());
    }

    private void registerTemplate(String id, ItemStack template) {
        SlimefunItemStack stack = new SlimefunItemStack(id, template);
        SlimefunItem definition =
                new SlimefunItem(
                        new ItemGroup(
                                new NamespacedKey((Plugin) this.plugin, "doctor_test"), new ItemStack(Material.CHEST)),
                        stack,
                        RecipeType.NULL,
                        new ItemStack[9]) {

                    @Override
                    public ItemStack getItem() {
                        return template;
                    }
                };
        Slimefun.getRegistry().getSlimefunItemIds().put(id, definition);
    }

    private ItemStack item() {
        ItemStack item = new ItemStack(Material.IRON_INGOT, 32);
        ItemMeta meta = item.getItemMeta();
        meta.displayName((Component) Component.text((String) "Existing steel ingot"));
        meta.lore(List.of(Component.text((String) "Original lore")));
        PersistentDataContainer pdc = meta.getPersistentDataContainer();
        Slimefun.getItemDataService().setItemData(meta, ID);
        pdc.set(
                NamespacedKey.fromString((String) "slimefun:item_charge"),
                PersistentDataType.FLOAT,
                Float.valueOf(123.4567f));
        pdc.set(NamespacedKey.fromString((String) "slimefun:b_uuid"), PersistentDataType.STRING, "backpack-uuid");
        pdc.set(NamespacedKey.fromString((String) "slimefun:owner_uuid"), PersistentDataType.STRING, "owner-uuid");
        pdc.set(
                NamespacedKey.fromString((String) "itemsadder:opaque"),
                PersistentDataType.STRING,
                "opaque original metadata");
        item.setItemMeta(meta);
        return item;
    }

    private static ItemStack modeled(ItemStack item, float model) {
        ModernMetaStack copy = new ModernMetaStack(item);
        ItemMeta meta = copy.getItemMeta();
        CustomModelDataComponent component = meta.getCustomModelDataComponent();
        component.setFloats(List.of(Float.valueOf(model)));
        meta.setCustomModelDataComponent(component);
        copy.setItemMeta(meta);
        return copy;
    }

    /** MockBukkit 4.110 drops modern model lanes on clone; real Paper is checked by the native probe. */
    private static class ModernMetaStack extends ItemStack {
        private ItemMeta modernMeta;

        ModernMetaStack(ItemStack source) {
            super(source.getType(), source.getAmount());
            this.setItemMeta(source.getItemMeta());
        }

        public ItemMeta getItemMeta() {
            return ModernMetaStack.copyMeta(this.modernMeta);
        }

        public boolean hasItemMeta() {
            return this.modernMeta != null;
        }

        public boolean setItemMeta(ItemMeta meta) {
            this.modernMeta = ModernMetaStack.copyMeta(meta);
            return super.setItemMeta(meta);
        }

        public ItemStack clone() {
            return new ModernMetaStack(this);
        }

        private static ItemMeta copyMeta(ItemMeta source) {
            if (source == null) {
                return null;
            }
            ItemMeta copy = source.clone();
            if (source.hasItemModel()) {
                copy.setItemModel(source.getItemModel());
            }
            if (source.hasCustomModelDataComponent()) {
                CustomModelDataComponent original = source.getCustomModelDataComponent();
                CustomModelDataComponent component = copy.getCustomModelDataComponent();
                component.setFloats(original.getFloats());
                component.setFlags(original.getFlags());
                component.setStrings(original.getStrings());
                component.setColors(original.getColors());
                copy.setCustomModelDataComponent(component);
            }
            return copy;
        }
    }
}
