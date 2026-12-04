package io.github.thebusybiscuit.slimefun4.core.networks.energy;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.CALLS_REAL_METHODS;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.xzavier0722.mc.plugin.slimefun4.storage.controller.ASlimefunDataContainer;
import com.xzavier0722.mc.plugin.slimefun4.storage.util.StorageCacheUtils;
import io.github.thebusybiscuit.slimefun4.api.items.SlimefunItem;
import io.github.thebusybiscuit.slimefun4.api.network.NetworkComponent;
import io.github.thebusybiscuit.slimefun4.core.attributes.EnergyNetComponent;
import io.github.thebusybiscuit.slimefun4.core.attributes.EnergyNetProvider;
import io.github.thebusybiscuit.slimefun4.core.networks.NetworkManager;
import io.github.thebusybiscuit.slimefun4.core.services.scheduling.SlimefunScheduler;
import io.github.thebusybiscuit.slimefun4.implementation.Slimefun;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.logging.Logger;
import java.util.stream.Stream;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.mockito.MockedStatic;

/**
 * Invokes the actual network supply/remainder phases after normal node classification. Native tests independently
 * cover registered regulators, discovery, physical machines, complete inventory state and separate-JVM restart.
 */
class EnergyNetLocationStorageTest {
    private static final String ID = "LOCATION_ENERGY_SOURCE_TEST";

    private MockedStatic<StorageCacheUtils> storage;
    private MockedStatic<Slimefun> slimefun;
    private EnergyNet network;
    // Bukkit Location retains its world weakly. Keep the fixture world alive throughout each test.
    private World world;
    private Location first;
    private Location second;

    @BeforeEach
    void setUp() {
        storage = mockStatic(StorageCacheUtils.class);
        slimefun = mockStatic(Slimefun.class);
        slimefun.when(Slimefun::getNetworkManager).thenReturn(mock(NetworkManager.class));
        slimefun.when(Slimefun::getSchedulerService).thenReturn(mock(SlimefunScheduler.class));
        slimefun.when(Slimefun::logger).thenReturn(Logger.getLogger(getClass().getName()));

        world = mock(World.class);
        Block block = mock(Block.class);
        when(block.getType()).thenReturn(Material.STONE);
        when(world.isChunkLoaded(anyInt(), anyInt())).thenReturn(true);
        when(world.getBlockAt(anyInt(), anyInt(), anyInt())).thenReturn(block);
        when(world.getBlockAt(any(Location.class))).thenReturn(block);
        when(world.getGameTime()).thenReturn(10L);
        first = new Location(world, 1, 64, 1);
        second = new Location(world, 2, 64, 1);
        network = new EnergyNet(new Location(world, 0, 64, 1));
    }

    @AfterEach
    void tearDown() {
        if (slimefun != null) slimefun.close();
        if (storage != null) storage.close();
    }

    @ParameterizedTest
    @EnumSource(SourceKind.class)
    void aBoundedWithdrawalRetainsTheSourcesExistingReserve(SourceKind kind) throws Throwable {
        StoredComponent component = component(kind, 512, false);
        RecordingData data = source(kind, first, component, 512, "001024");

        assertEquals(512, collect(kind));
        store(256);

        assertEquals("768", data.peek("energy-charge"));
        assertEquals(1024, Long.parseLong(data.peek("energy-charge")) + 256L);
        assertEquals(1, data.writes);
        assertUnrelatedState(data, 512);
    }

    @ParameterizedTest
    @EnumSource(SourceKind.class)
    void noDemandKeepsTheExactOriginalEnergyText(SourceKind kind) throws Throwable {
        StoredComponent component = component(kind, 512, false);
        RecordingData data = source(kind, first, component, 512, "001024");

        long supply = collect(kind);
        assertEquals(512, supply);
        store(supply);

        assertEquals("001024", data.peek("energy-charge"));
        assertEquals(0, data.writes);
        assertUnrelatedState(data, 512);
    }

    @ParameterizedTest
    @EnumSource(SourceKind.class)
    void spendingAllTransferableEnergyKeepsTheReserveAtItsSource(SourceKind kind) throws Throwable {
        StoredComponent component = component(kind, 512, false);
        RecordingData data = source(kind, first, component, 512, "001024");

        assertEquals(512, collect(kind));
        store(0);

        assertEquals("512", data.peek("energy-charge"));
        assertEquals(1, data.writes);
    }

    @ParameterizedTest
    @EnumSource(SourceKind.class)
    void ordinarySourceRefillRemainsBoundedByCapacity(SourceKind kind) throws Throwable {
        StoredComponent component = component(kind, 512, false);
        RecordingData data = source(kind, first, component, 512, "00256");

        assertEquals(256, collect(kind));
        // The supplied remainder includes another 256 J of generation already admitted by the transaction.
        store(512);

        assertEquals("512", data.peek("energy-charge"));
        assertEquals(1, data.writes);
        assertUnrelatedState(data, 512);
    }

    @ParameterizedTest
    @EnumSource(SourceKind.class)
    void oneRegisteredComponentUsesEachLocationsCapacity(SourceKind kind) throws Throwable {
        StoredComponent component = component(kind, 128, false);
        RecordingData low = source(kind, first, component, 128, "00512");
        RecordingData high = source(kind, second, component, 256, "00512");

        assertEquals(384, collect(kind));
        store(384);

        assertEquals("00512", low.peek("energy-charge"));
        assertEquals("00512", high.peek("energy-charge"));
        assertEquals(0, low.writes + high.writes);
        verify(component, times(1)).getCapacityLong(first, low);
        verify(component, times(1)).getCapacityLong(second, high);
        assertUnrelatedState(low, 128);
        assertUnrelatedState(high, 256);
    }

    @ParameterizedTest
    @EnumSource(SourceKind.class)
    void anOptedInLocalBufferWorksWithZeroLegacyCapacity(SourceKind kind) throws Throwable {
        StoredComponent component = component(kind, 0, true);
        RecordingData data = source(kind, first, component, 512, "00256");

        assertEquals(256, collect(kind));
        store(128);

        assertEquals("128", data.peek("energy-charge"));
        assertEquals(1, data.writes);
        assertUnrelatedState(data, 512);
    }

    @Test
    void anExplicitlyNonChargeableProviderOnlySuppliesGeneration() throws Throwable {
        StoredProvider provider = (StoredProvider) component(SourceKind.GENERATOR, 512, false);
        doReturn(false).when(provider).isChargeable();
        RecordingData data = source(SourceKind.GENERATOR, first, provider, 512, "00128");
        doReturn(64L).when(provider).getGeneratedOutputLong(first, data);

        assertEquals(64, collect(SourceKind.GENERATOR));
        store(64);

        verify(provider, never()).getChargeLong(first, data);
        assertEquals("00128", data.peek("energy-charge"));
        assertEquals(0, data.writes);
        assertUnrelatedState(data, 512);
    }

    @Test
    void explicitLegacyChargeabilityDoesNotMakeZeroCapacityStoredEnergyTransferable() throws Throwable {
        StoredProvider provider = (StoredProvider) component(SourceKind.GENERATOR, 0, false);
        doReturn(true).when(provider).isChargeable();
        RecordingData data = source(SourceKind.GENERATOR, first, provider, 0, "001024");
        doReturn(64L).when(provider).getGeneratedOutputLong(first, data);

        assertEquals(64, collect(SourceKind.GENERATOR));
        store(64);

        verify(provider, never()).getChargeLong(first, data);
        assertEquals("001024", data.peek("energy-charge"));
        assertEquals(0, data.writes);
    }

    @ParameterizedTest
    @EnumSource(SourceKind.class)
    void longMaximumBalanceLosesOnlyTheActualDebit(SourceKind kind) throws Throwable {
        StoredComponent component = component(kind, 512, false);
        RecordingData data = source(kind, first, component, 512, Long.toString(Long.MAX_VALUE));

        assertEquals(512, collect(kind));
        store(256);

        assertEquals(Long.toString(Long.MAX_VALUE - 256L), data.peek("energy-charge"));
        assertEquals(1, data.writes);
    }

    @ParameterizedTest
    @EnumSource(SourceKind.class)
    void aLargeLegalCapacityDoesNotOverflowReserveArithmetic(SourceKind kind) throws Throwable {
        long capacity = Long.MAX_VALUE - 64L;
        StoredComponent component = component(kind, capacity, false);
        RecordingData data = source(kind, first, component, capacity, Long.toString(Long.MAX_VALUE));

        assertEquals(capacity, collect(kind));
        store(Long.MAX_VALUE - 128L);

        assertEquals(Long.toString(Long.MAX_VALUE - 64L), data.peek("energy-charge"));
        assertEquals(1, data.writes);
    }

    @Test
    void remainderUsesCustomGetterAndSetterWithoutInheritedDeltaStorageWrites() throws Throwable {
        CustomStoredComponent component = mock(CustomStoredComponent.class, CALLS_REAL_METHODS);
        configure(component, SourceKind.CAPACITOR, 512);
        component.balance = 1024;
        RecordingData data = source(SourceKind.CAPACITOR, first, component, 512, "KEEP_CUSTOM_STORAGE");

        assertEquals(512, collect(SourceKind.CAPACITOR));
        store(256);

        assertEquals(768, component.balance);
        assertEquals(1, component.setterCalls);
        assertSame(data, component.lastContainer);
        assertEquals("KEEP_CUSTOM_STORAGE", data.peek("energy-charge"));
        assertEquals(0, data.writes);
        verify(component, never()).addCharge(first, 256L, data);
        verify(component, never()).removeCharge(first, 256L, data);
    }

    @Test
    void unchangedCustomStorageDoesNotInvokeTheSetter() throws Throwable {
        CustomStoredComponent component = mock(CustomStoredComponent.class, CALLS_REAL_METHODS);
        configure(component, SourceKind.CAPACITOR, 512);
        component.balance = 1024;
        RecordingData data = source(SourceKind.CAPACITOR, first, component, 512, "KEEP_CUSTOM_STORAGE");

        assertEquals(512, collect(SourceKind.CAPACITOR));
        store(512);

        assertEquals(1024, component.balance);
        assertEquals(0, component.setterCalls);
        assertEquals("KEEP_CUSTOM_STORAGE", data.peek("energy-charge"));
        assertEquals(0, data.writes);
    }

    @ParameterizedTest
    @MethodSource("unavailableSourceCases")
    void unavailableSourcesAreSkippedBeforeCapacityOrChargeReads(SourceKind kind, boolean removed) throws Throwable {
        StoredComponent component = component(kind, 512, false);
        RecordingData data = source(kind, first, component, 512, "001024");
        if (removed) data.setPendingRemove(true);
        else data.loaded(false);

        assertEquals(0, collect(kind));
        store(0);

        verify(component, never()).getCapacityLong(first, data);
        verify(component, never()).getChargeLong(first, data);
        storage.verify(() -> StorageCacheUtils.requestLoad(data), removed ? never() : times(1));
        assertEquals("001024", data.peek("energy-charge"));
        assertEquals(0, data.writes);
    }

    static Stream<Arguments> unavailableSourceCases() {
        return Stream.of(SourceKind.values())
                .flatMap(kind -> Stream.of(true, false).map(removed -> Arguments.of(kind, removed)));
    }

    private StoredComponent component(SourceKind kind, long legacyCapacity, boolean localChargeability) {
        Class<? extends StoredComponent> type =
                switch (kind) {
                    case CAPACITOR -> localChargeability ? LocalStoredComponent.class : StoredComponent.class;
                    case GENERATOR -> localChargeability ? LocalStoredProvider.class : StoredProvider.class;
                };
        StoredComponent component = mock(type, CALLS_REAL_METHODS);
        configure(component, kind, legacyCapacity);
        return component;
    }

    private static void configure(StoredComponent component, SourceKind kind, long legacyCapacity) {
        doReturn(ID).when(component).getId();
        doReturn(kind.type).when(component).getEnergyComponentType();
        doReturn((int) Math.min(Integer.MAX_VALUE, legacyCapacity))
                .when(component)
                .getCapacity();
        doReturn(legacyCapacity).when(component).getCapacityLong();
    }

    private RecordingData source(
            SourceKind kind, Location location, StoredComponent component, long capacity, String charge) {
        RecordingData data = new RecordingData(location.toString());
        data.seed("local-capacity", Long.toString(capacity));
        data.seed("energy-charge", charge);
        data.seed("owner", "KEEP_EXISTING_OWNER");
        data.seed("upgrade-id", "KEEP_EXISTING_UPGRADE");
        storage.when(() -> StorageCacheUtils.getDataContainer(location)).thenReturn(data);
        storage.when(() -> StorageCacheUtils.getSlimefunItem(location)).thenReturn(component);
        if (component instanceof StoredProvider provider) {
            doReturn(0L).when(provider).getGeneratedOutputLong(location, data);
            doReturn(false).when(provider).willExplode(location, data);
        }
        network.onClassificationChange(
                location, null, kind == SourceKind.CAPACITOR ? NetworkComponent.CONNECTOR : NetworkComponent.TERMINUS);
        return data;
    }

    private long collect(SourceKind kind) throws Throwable {
        EnergyNetBalance balance = new EnergyNetBalance();
        if (kind == SourceKind.CAPACITOR) {
            invoke("tickAllCapacitors", new Class<?>[] {EnergyNetBalance.class}, balance);
        } else {
            invoke("tickAllGenerators", new Class<?>[] {boolean.class, EnergyNetBalance.class}, false, balance);
        }
        return balance.saturatedValue();
    }

    private void store(long remainder) throws Throwable {
        EnergyNetBalance balance = new EnergyNetBalance();
        balance.add(remainder);
        invoke("storeRemainingEnergy", new Class<?>[] {EnergyNetBalance.class}, balance);
    }

    private Object invoke(String name, Class<?>[] parameters, Object... arguments) throws Throwable {
        Method method = EnergyNet.class.getDeclaredMethod(name, parameters);
        method.setAccessible(true);
        try {
            return method.invoke(network, arguments);
        } catch (InvocationTargetException failure) {
            throw failure.getCause();
        }
    }

    private static void assertUnrelatedState(RecordingData data, long capacity) {
        assertEquals("KEEP_EXISTING_OWNER", data.peek("owner"));
        assertEquals("KEEP_EXISTING_UPGRADE", data.peek("upgrade-id"));
        assertEquals(Long.toString(capacity), data.peek("local-capacity"));
        assertEquals(ID, data.getSfId());
        assertEquals(4, data.getAllData().size());
    }

    private enum SourceKind {
        CAPACITOR(EnergyNetComponentType.CAPACITOR),
        GENERATOR(EnergyNetComponentType.GENERATOR);

        private final EnergyNetComponentType type;

        SourceKind(EnergyNetComponentType type) {
            this.type = type;
        }
    }

    /** The constructor is never invoked; Mockito supplies a registered-item stand-in with real interface defaults. */
    abstract static class StoredComponent extends SlimefunItem implements EnergyNetComponent {
        StoredComponent() {
            super(null, null, null, null);
        }

        // No @Override, so the exact fixture also compiles against the unchanged baseline API.
        public long getCapacityLong(Location location, ASlimefunDataContainer data) {
            return Long.parseLong(data.getData("local-capacity"));
        }

        public boolean isChargeable(Location location, ASlimefunDataContainer data) {
            return isChargeable();
        }
    }

    abstract static class LocalStoredComponent extends StoredComponent {
        @Override
        public boolean isChargeable(Location location, ASlimefunDataContainer data) {
            return getCapacityLong(location, data) > 0;
        }
    }

    abstract static class StoredProvider extends StoredComponent implements EnergyNetProvider {}

    abstract static class LocalStoredProvider extends StoredProvider {
        @Override
        public boolean isChargeable(Location location, ASlimefunDataContainer data) {
            return getCapacityLong(location, data) > 0;
        }
    }

    abstract static class CustomStoredComponent extends StoredComponent {
        private long balance;
        private int setterCalls;
        private ASlimefunDataContainer lastContainer;

        @Override
        public long getChargeLong(Location location, ASlimefunDataContainer data) {
            return balance;
        }

        @Override
        public void setCharge(Location location, long charge, ASlimefunDataContainer data) {
            balance = charge;
            setterCalls++;
            lastContainer = data;
        }
    }

    private static final class RecordingData extends ASlimefunDataContainer {
        private int writes;

        RecordingData(String key) {
            super(key, ID);
            loaded(true);
        }

        void loaded(boolean loaded) {
            setIsDataLoaded(loaded);
        }

        void seed(String key, String value) {
            setCacheInternal(key, value, true);
        }

        String peek(String key) {
            return getCacheInternal(key);
        }

        @Override
        public void scheduleUpdateData(String key) {
            assertEquals("energy-charge", key);
            writes++;
        }
    }
}
