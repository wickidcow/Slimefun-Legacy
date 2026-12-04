package io.github.thebusybiscuit.slimefun4.core.attributes;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;

import com.xzavier0722.mc.plugin.slimefun4.storage.controller.ASlimefunDataContainer;
import com.xzavier0722.mc.plugin.slimefun4.storage.util.StorageCacheUtils;
import io.github.thebusybiscuit.slimefun4.core.networks.energy.EnergyNetComponentType;
import io.github.thebusybiscuit.slimefun4.implementation.Slimefun;
import java.lang.reflect.Method;
import java.util.HashMap;
import java.util.Map;
import java.util.logging.Logger;
import java.util.stream.Stream;
import me.mrCookieSlime.CSCoreLibPlugin.Configuration.Config;
import org.bukkit.Location;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.mockito.MockedStatic;

/** Exercises the real energy defaults against loaded containers, with only storage discovery controlled. */
@SuppressWarnings("deprecation")
class EnergyNetComponentLocationTest {
    private static final Location LOW = new Location(null, 1, 64, 1);
    private static final Location HIGH = new Location(null, 2, 64, 1);
    private static final String OWNER = "00000000-0000-0000-0000-000000000690";

    private MockedStatic<StorageCacheUtils> storage;
    private MockedStatic<Slimefun> slimefun;
    private Config legacyConfig;

    @BeforeEach
    void setUp() {
        storage = mockStatic(StorageCacheUtils.class);
        slimefun = mockStatic(Slimefun.class);
        slimefun.when(Slimefun::logger).thenReturn(Logger.getLogger(getClass().getName()));
        legacyConfig = mock(Config.class);
    }

    @AfterEach
    void tearDown() {
        if (slimefun != null) slimefun.close();
        if (storage != null) storage.close();
    }

    @Test
    void newDefaultsRetainBothLegacyCapacityAndExplicitChargeability() throws ReflectiveOperationException {
        Method capacity = assertDoesNotThrow(() ->
                EnergyNetComponent.class.getMethod("getCapacityLong", Location.class, ASlimefunDataContainer.class));
        Method chargeable = assertDoesNotThrow(
                () -> EnergyNetComponent.class.getMethod("isChargeable", Location.class, ASlimefunDataContainer.class));
        RecordingData data = data(LOW, 128, "57");

        assertTrue(capacity.isDefault());
        assertTrue(chargeable.isDefault());
        assertEquals(3_000_000_000L, capacity.invoke(new LegacyComponent(3_000_000_000L), LOW, data));
        assertEquals(true, chargeable.invoke(new ExplicitChargeability(0, true), LOW, data));
        assertEquals(false, chargeable.invoke(new ExplicitChargeability(128, false), LOW, data));
    }

    @ParameterizedTest
    @EnumSource(ReadPath.class)
    void locationAwareReadsAdmitStoredEnergyWhenLegacyCapacityIsZero(ReadPath path) {
        LocalComponent component = new LocalComponent(0);
        RecordingData data = data(LOW, 128, "00057");

        assertEquals(57, read(path, component, LOW, data));
        assertEquals("00057", data.peek("energy-charge"));
        assertEquals(0, data.writes);
    }

    @ParameterizedTest
    @EnumSource(ReadPath.class)
    void zeroLocalCapacityPausesOnlyTheCorrespondingLocation(ReadPath path) {
        LocalComponent component = new LocalComponent(128);
        RecordingData low = data(LOW, 0, "00057");
        RecordingData high = data(HIGH, 256, "00057");

        assertEquals(0, read(path, component, LOW, low));
        assertEquals(57, read(path, component, HIGH, high));
        assertEquals(0, read(path, component, LOW, low));
        assertEquals("00057", low.peek("energy-charge"));
        assertEquals("00057", high.peek("energy-charge"));
        assertEquals(0, low.writes + high.writes);
    }

    @ParameterizedTest
    @MethodSource("legacyChargeabilityCases")
    void legacyExplicitChargeabilityRemainsAuthoritative(ReadPath path, long capacity, boolean allowed) {
        ExplicitChargeability component = new ExplicitChargeability(capacity, allowed);
        RecordingData data = data(LOW, 128, "00057");

        assertEquals(allowed ? 57 : 0, read(path, component, LOW, data));
        assertEquals("00057", data.peek("energy-charge"));
        assertEquals(0, data.writes);
    }

    static Stream<Arguments> legacyChargeabilityCases() {
        return Stream.of(ReadPath.values())
                .flatMap(path -> Stream.of(
                        Arguments.of(path, 0L, true),
                        Arguments.of(path, 128L, true),
                        Arguments.of(path, 0L, false),
                        Arguments.of(path, 128L, false)));
    }

    @ParameterizedTest
    @EnumSource(ReadPath.class)
    void readsPreserveAnExistingBalanceAboveCapacity(ReadPath path) {
        LegacyComponent component = new LegacyComponent(512);
        RecordingData data = data(LOW, 512, "001024");

        assertEquals(1024, read(path, component, LOW, data));
        assertEquals("001024", data.peek("energy-charge"));
        assertEquals(0, data.writes);
    }

    @ParameterizedTest
    @MethodSource("unavailableReadCases")
    void locationReadPathsDoNotAccessMissingUnloadedOrRemovedContainers(ReadPath path, String state) {
        LocalComponent component = new LocalComponent(0);
        RecordingData data = data(LOW, 128, "00057");
        if (state.equals("missing")) {
            storage.when(() -> StorageCacheUtils.getDataContainer(LOW)).thenReturn(null);
        } else if (state.equals("unloaded")) {
            data.loaded(false);
        } else {
            data.setPendingRemove(true);
        }

        assertEquals(0, read(path, component, LOW, data));
        assertEquals(0, component.capacityReads);
        assertEquals("00057", data.peek("energy-charge"));
        assertEquals(0, data.writes);
        storage.verify(() -> StorageCacheUtils.requestLoad(data), state.equals("unloaded") ? times(1) : never());
    }

    static Stream<Arguments> unavailableReadCases() {
        return Stream.of(ReadPath.LOCATION, ReadPath.LEGACY_CONFIG)
                .flatMap(path -> Stream.of("missing", "unloaded", "removed").map(state -> Arguments.of(path, state)));
    }

    @Test
    void setUsesTheActualLocationsCapacityRegardlessOfVisitOrder() {
        LocalComponent component = new LocalComponent(128);
        RecordingData low = data(LOW, 128, "0");
        RecordingData high = data(HIGH, 256, "0");

        component.setCharge(HIGH, 200L, high);
        component.setCharge(LOW, 200L, low);
        assertEquals("200", high.peek("energy-charge"));
        assertEquals("128", low.peek("energy-charge"));

        component.setCharge(LOW, 30L, low);
        component.setCharge(HIGH, 256L, high);
        assertEquals("30", low.peek("energy-charge"));
        assertEquals("256", high.peek("energy-charge"));
        assertUnrelatedState(low, 128);
        assertUnrelatedState(high, 256);
    }

    @Test
    void addUsesTheActualLocationsAvailableSpace() {
        LocalComponent component = new LocalComponent(128);
        RecordingData low = data(LOW, 128, "120");
        RecordingData high = data(HIGH, 256, "240");

        component.addCharge(HIGH, 20L, high);
        component.addCharge(LOW, 20L, low);

        assertEquals("128", low.peek("energy-charge"));
        assertEquals("256", high.peek("energy-charge"));
        assertUnrelatedState(low, 128);
        assertUnrelatedState(high, 256);
    }

    @Test
    void removalFromALocallyChargeableMachinePreservesItsExistingExcess() {
        LocalComponent component = new LocalComponent(0);
        RecordingData data = data(LOW, 128, "002000");

        component.removeCharge(LOW, 20L, data);

        assertEquals("1980", data.peek("energy-charge"));
        assertEquals(1, data.writes);
        assertUnrelatedState(data, 128);
    }

    @ParameterizedTest
    @EnumSource(Mutation.class)
    void zeroLocalCapacityDoesNotRewriteSavedEnergy(Mutation mutation) {
        LocalComponent component = new LocalComponent(128);
        RecordingData data = data(LOW, 0, "00057");

        mutation.loaded(component, LOW, data);

        assertEquals("00057", data.peek("energy-charge"));
        assertEquals(0, data.writes);
        assertUnrelatedState(data, 0);
    }

    @ParameterizedTest
    @MethodSource("unavailableMutationCases")
    void loadedContainerMutationsCheckLifecycleBeforeResolvingCapacity(Mutation mutation, boolean removed) {
        LocalComponent component = new LocalComponent(128);
        RecordingData data = data(LOW, 128, "00057");
        if (removed) data.setPendingRemove(true);
        else data.loaded(false);

        mutation.loaded(component, LOW, data);

        assertEquals(0, component.capacityReads, "The local hook must not touch an unavailable container");
        assertEquals("00057", data.peek("energy-charge"));
        assertEquals(0, data.writes);
    }

    static Stream<Arguments> unavailableMutationCases() {
        return Stream.of(Mutation.values())
                .flatMap(mutation -> Stream.of(true, false).map(removed -> Arguments.of(mutation, removed)));
    }

    @ParameterizedTest
    @EnumSource(Mutation.class)
    void locationMutationWrappersUseTheResolvedLocalBudget(Mutation mutation) {
        LocalComponent component = new LocalComponent(0);
        RecordingData data = data(LOW, 128, "60");

        mutation.location(component, LOW);

        long expected =
                switch (mutation) {
                    case SET -> 128;
                    case ADD -> 70;
                    case REMOVE -> 50;
                };
        assertEquals(Long.toString(expected), data.peek("energy-charge"));
        storage.verify(() -> StorageCacheUtils.getDataContainer(LOW), times(1));
        assertUnrelatedState(data, 128);
    }

    @Test
    void setterCanReduceAnExistingOverCapacityBalanceWithoutDiscardingTheReserve() {
        LegacyComponent component = new LegacyComponent(512);
        RecordingData data = data(LOW, 512, "001024");

        component.setCharge(LOW, 768L, data);

        assertEquals("768", data.peek("energy-charge"));
        assertEquals(1, data.writes);
        assertUnrelatedState(data, 512);
    }

    @Test
    void setterCannotIncreaseAnExistingOverCapacityBalance() {
        LegacyComponent component = new LegacyComponent(512);
        RecordingData data = data(LOW, 512, "001024");

        component.setCharge(LOW, 2048L, data);

        assertEquals("001024", data.peek("energy-charge"));
        assertEquals(0, data.writes);
    }

    @Test
    void settingTheSameOverCapacityBalancePreservesItsOriginalText() {
        LegacyComponent component = new LegacyComponent(512);
        RecordingData data = data(LOW, 512, "001024");

        component.setCharge(LOW, 1024L, data);

        assertEquals("001024", data.peek("energy-charge"));
        assertEquals(0, data.writes);
    }

    @Test
    void reducingBelowCapacityDoesNotLeaveAnUntouchableReserve() {
        LegacyComponent component = new LegacyComponent(512);
        RecordingData data = data(LOW, 512, "001024");

        component.setCharge(LOW, 256L, data);

        assertEquals("256", data.peek("energy-charge"));
        assertEquals(1, data.writes);
    }

    @Test
    void ordinarySetterStillCapsNewEnergyAtTheLocalCapacity() {
        LocalComponent component = new LocalComponent(128);
        RecordingData data = data(HIGH, 512, "00032");

        component.setCharge(HIGH, Long.MAX_VALUE, data);

        assertEquals("512", data.peek("energy-charge"));
        assertEquals(1, data.writes);
    }

    @Test
    void preservedBalancesRetainTheFullLongRange() {
        LegacyComponent component = new LegacyComponent(512);
        RecordingData data = data(LOW, 512, Long.toString(Long.MAX_VALUE));

        component.setCharge(LOW, Long.MAX_VALUE - 256L, data);
        assertEquals(Long.toString(Long.MAX_VALUE - 256L), data.peek("energy-charge"));
        component.setCharge(LOW, Long.MAX_VALUE, data);
        assertEquals(Long.toString(Long.MAX_VALUE - 256L), data.peek("energy-charge"));
        assertEquals(1, data.writes);
    }

    @Test
    void addingChargeNeverGrowsAnExistingExcessOrChangesItsText() {
        LegacyComponent component = new LegacyComponent(512);
        RecordingData data = data(LOW, 512, "001024");

        component.addCharge(LOW, Long.MAX_VALUE, data);

        assertEquals("001024", data.peek("energy-charge"));
        assertEquals(0, data.writes);
    }

    @Test
    void localLongCapacityAdditionDoesNotWrap() {
        LocalComponent component = new LocalComponent(128);
        RecordingData data = data(HIGH, Long.MAX_VALUE, Long.toString(Long.MAX_VALUE - 5L));

        component.addCharge(HIGH, 10L, data);

        assertEquals(Long.toString(Long.MAX_VALUE), data.peek("energy-charge"));
        assertEquals(1, data.writes);
    }

    @Test
    void negativeAndZeroMutationArgumentsRetainTheirValidation() {
        LocalComponent component = new LocalComponent(128);
        RecordingData data = data(LOW, 128, "00057");

        assertThrows(IllegalArgumentException.class, () -> component.setCharge(LOW, -1L, data));
        assertThrows(IllegalArgumentException.class, () -> component.addCharge(LOW, 0L, data));
        assertThrows(IllegalArgumentException.class, () -> component.removeCharge(LOW, 0L, data));
        assertEquals("00057", data.peek("energy-charge"));
        assertEquals(0, data.writes);
    }

    @Test
    void legacyLocationSetterStillDispatchesToCustomLoadedStorage() {
        CustomStorage component = new CustomStorage();
        RecordingData data = data(LOW, 512, "00017");
        component.balances.put(LOW, 1024L);

        component.setCharge(LOW, 768L);

        assertEquals(768L, component.getChargeLong(LOW));
        assertEquals(1, component.setterCalls);
        assertSame(data, component.lastContainer);
        assertEquals("00017", data.peek("energy-charge"));
        assertEquals(0, data.writes, "A custom setter must not be replaced with a direct storage-key write");
    }

    @Test
    void legacyIntegerSetterStillDispatchesToCustomLoadedStorage() {
        CustomStorage component = new CustomStorage();
        RecordingData data = data(LOW, 512, "00017");

        component.setCharge(LOW, 123);

        assertEquals(123L, component.balances.get(LOW));
        assertEquals(1, component.setterCalls);
        assertSame(data, component.lastContainer);
        assertEquals("00017", data.peek("energy-charge"));
        assertEquals(0, data.writes);
    }

    private RecordingData data(Location location, long capacity, String charge) {
        RecordingData data = new RecordingData(location.toString());
        data.seed("local-capacity", Long.toString(capacity));
        data.seed("energy-charge", charge);
        data.seed("owner", OWNER);
        data.seed("upgrade-id", "KEEP_EXISTING_UPGRADE");
        storage.when(() -> StorageCacheUtils.getDataContainer(location)).thenReturn(data);
        return data;
    }

    private long read(ReadPath path, EnergyNetComponent component, Location location, RecordingData data) {
        return switch (path) {
            case LOADED -> component.getChargeLong(location, data);
            case LOCATION -> component.getChargeLong(location);
            case LEGACY_CONFIG -> component.getCharge(location, legacyConfig);
        };
    }

    private static void assertUnrelatedState(RecordingData data, long capacity) {
        assertEquals(OWNER, data.peek("owner"));
        assertEquals("KEEP_EXISTING_UPGRADE", data.peek("upgrade-id"));
        assertEquals(Long.toString(capacity), data.peek("local-capacity"));
        assertEquals("LOCATION_ENERGY_TEST", data.getSfId());
        assertEquals(4, data.getAllData().size());
        assertFalse(data.isPendingRemove());
    }

    private enum ReadPath {
        LOADED,
        LOCATION,
        LEGACY_CONFIG
    }

    private enum Mutation {
        SET,
        ADD,
        REMOVE;

        void loaded(EnergyNetComponent component, Location location, RecordingData data) {
            switch (this) {
                case SET -> component.setCharge(location, 200L, data);
                case ADD -> component.addCharge(location, 10L, data);
                case REMOVE -> component.removeCharge(location, 10L, data);
            }
        }

        void location(EnergyNetComponent component, Location location) {
            switch (this) {
                case SET -> component.setCharge(location, 200L);
                case ADD -> component.addCharge(location, 10L);
                case REMOVE -> component.removeCharge(location, 10L);
            }
        }
    }

    private static class LegacyComponent implements EnergyNetComponent {
        private final long capacity;

        LegacyComponent(long capacity) {
            this.capacity = capacity;
        }

        @Override
        public int getCapacity() {
            return (int) Math.min(Integer.MAX_VALUE, capacity);
        }

        @Override
        public long getCapacityLong() {
            return capacity;
        }

        @Override
        public EnergyNetComponentType getEnergyComponentType() {
            return EnergyNetComponentType.CONSUMER;
        }

        @Override
        public String getId() {
            return "LOCATION_ENERGY_TEST";
        }
    }

    private static final class ExplicitChargeability extends LegacyComponent {
        private final boolean allowed;

        ExplicitChargeability(long capacity, boolean allowed) {
            super(capacity);
            this.allowed = allowed;
        }

        @Override
        public final boolean isChargeable() {
            return allowed;
        }
    }

    private static final class LocalComponent extends LegacyComponent {
        private int capacityReads;

        LocalComponent(long legacyCapacity) {
            super(legacyCapacity);
        }

        // Deliberately no @Override: this fixture also compiles against the unchanged baseline API.
        public long getCapacityLong(Location location, ASlimefunDataContainer data) {
            capacityReads++;
            assertTrue(location.equals(LOW) || location.equals(HIGH));
            return Long.parseLong(data.getData("local-capacity"));
        }

        public boolean isChargeable(Location location, ASlimefunDataContainer data) {
            return getCapacityLong(location, data) > 0;
        }
    }

    private static final class CustomStorage extends LegacyComponent {
        private final Map<Location, Long> balances = new HashMap<>();
        private int setterCalls;
        private ASlimefunDataContainer lastContainer;

        CustomStorage() {
            super(512);
        }

        @Override
        public long getChargeLong(Location location, ASlimefunDataContainer data) {
            return balances.getOrDefault(location, 0L);
        }

        @Override
        public void setCharge(Location location, long charge, ASlimefunDataContainer data) {
            balances.put(location, charge);
            setterCalls++;
            lastContainer = data;
        }
    }

    private static final class RecordingData extends ASlimefunDataContainer {
        private int writes;

        RecordingData(String key) {
            super(key, "LOCATION_ENERGY_TEST");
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
            assertEquals("energy-charge", key, "An energy operation must only change its own charge key");
            writes++;
        }
    }
}
