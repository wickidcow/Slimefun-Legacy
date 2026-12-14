package io.github.thebusybiscuit.slimefun4.core.networks.energy;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.CALLS_REAL_METHODS;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.when;

import com.xzavier0722.mc.plugin.slimefun4.storage.controller.ASlimefunDataContainer;
import com.xzavier0722.mc.plugin.slimefun4.storage.util.StorageCacheUtils;
import io.github.thebusybiscuit.slimefun4.api.SlimefunAddon;
import io.github.thebusybiscuit.slimefun4.api.items.SlimefunItem;
import io.github.thebusybiscuit.slimefun4.api.network.NetworkComponent;
import io.github.thebusybiscuit.slimefun4.core.attributes.EnergyNetComponent;
import io.github.thebusybiscuit.slimefun4.core.attributes.EnergyNetProvider;
import io.github.thebusybiscuit.slimefun4.core.networks.NetworkManager;
import io.github.thebusybiscuit.slimefun4.core.services.scheduling.SlimefunScheduler;
import io.github.thebusybiscuit.slimefun4.implementation.Slimefun;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.math.BigInteger;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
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
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.MockedStatic;

/** Real source, consumer and remainder phases with controlled registration/storage; native runtime proof is separate. */
class EnergyNetAggregateConservationTest {
    private static final String ID = "AGGREGATE_ENERGY_TEST";
    private static final long MAX = Long.MAX_VALUE;
    private static final BigInteger BIG_MAX = BigInteger.valueOf(MAX);

    private final Map<Location, Node> nodes = new LinkedHashMap<>();
    private MockedStatic<StorageCacheUtils> storage;
    private MockedStatic<Slimefun> slimefun;
    private EnergyNet network;
    // Location holds its World weakly; retain it for the full test transaction.
    private World world;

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
        network = new EnergyNet(new Location(world, 0, 64, 1));
    }

    @AfterEach
    void tearDown() {
        if (slimefun != null) slimefun.close();
        if (storage != null) storage.close();
    }

    @ParameterizedTest
    @MethodSource("fullSourceCases")
    void fullSourcesPreserveEveryRawBalanceWithoutDemand(SourceKind kind, long first, long second) throws Throwable {
        Node a = source(kind, first, "00" + first);
        Node b = source(kind, second, "00" + second);
        BigInteger before = totalStored();

        Transaction result = transact();

        assertEquals(before.min(BIG_MAX).longValueExact(), result.supply);
        assertEquals("00" + first, a.data.peek("energy-charge"));
        assertEquals("00" + second, b.data.peek("energy-charge"));
        assertEquals(0, a.data.writes + b.data.writes);
        assertEquals(before, totalStored());
        assertEquals(BigInteger.ZERO, result.unstored);
        assertAllMetadata();
    }

    static Stream<Arguments> fullSourceCases() {
        return Stream.of(SourceKind.values())
                .flatMap(kind -> Stream.of(
                        Arguments.of(kind, MAX / 2L, MAX / 2L),
                        Arguments.of(kind, MAX / 2L, MAX - MAX / 2L),
                        Arguments.of(kind, MAX / 2L + 1L, MAX / 2L + 1L),
                        Arguments.of(kind, MAX, MAX)));
    }

    @Test
    void mixedFullCapacitorAndGeneratorBuffersKeepTheirExactCombinedTotal() throws Throwable {
        Node capacitor = source(SourceKind.CAPACITOR, MAX, "00" + MAX);
        Node generator = source(SourceKind.GENERATOR, MAX, "00" + MAX);

        Transaction result = transact();

        assertEquals(BIG_MAX.multiply(BigInteger.TWO), totalStored());
        assertEquals(BigInteger.ZERO, result.unstored);
        assertEquals("00" + MAX, capacitor.data.peek("energy-charge"));
        assertEquals("00" + MAX, generator.data.peek("energy-charge"));
        assertEquals(0, capacitor.data.writes + generator.data.writes);
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("demandCases")
    void consumersAndRemaindersConserveEnergyAcrossTheLongBoundary(String name, long[] demands) throws Throwable {
        source(SourceKind.CAPACITOR, MAX, Long.toString(MAX));
        source(SourceKind.CAPACITOR, MAX, Long.toString(MAX));
        for (long demand : demands) {
            consumer(demand, "0");
        }
        List<Node> consumerOrder = ordered(network.getConsumers());
        List<Node> sourceOrder = ordered(network.getCapacitors());
        BigInteger initial = BIG_MAX.multiply(BigInteger.TWO);
        Map<Node, Long> expectedConsumers = new LinkedHashMap<>();
        BigInteger expectedRemainder = initial;
        BigInteger demand = BigInteger.ZERO;
        for (Node node : consumerOrder) {
            BigInteger request = BigInteger.valueOf(node.capacity);
            BigInteger accepted = expectedRemainder.min(request);
            expectedConsumers.put(node, accepted.longValueExact());
            expectedRemainder = expectedRemainder.subtract(accepted);
            demand = demand.add(request);
        }

        Transaction result = transact();

        assertEquals(MAX, result.supply);
        assertEquals(demand.min(BIG_MAX).longValueExact(), result.demand);
        for (Map.Entry<Node, Long> entry : expectedConsumers.entrySet()) {
            assertEquals(entry.getValue().longValue(), entry.getKey().charge(), "existing consumer iteration order");
        }
        assertEquals(
                expectedRemainder.min(BIG_MAX).longValueExact(),
                sourceOrder.get(0).charge());
        assertEquals(
                expectedRemainder.subtract(expectedRemainder.min(BIG_MAX)).longValueExact(),
                sourceOrder.get(1).charge());
        assertEquals(initial, totalStored());
        assertEquals(BigInteger.ZERO, result.unstored);
        assertAllMetadata();
    }

    static Stream<Arguments> demandCases() {
        return Stream.of(
                Arguments.of("MAX - 1", new long[] {MAX - 1L}),
                Arguments.of("MAX", new long[] {MAX}),
                Arguments.of("MAX + 1", new long[] {MAX, 1L}),
                Arguments.of("2 * MAX - 1", new long[] {MAX, MAX - 1L}),
                Arguments.of("2 * MAX", new long[] {MAX, MAX}),
                Arguments.of("2 * MAX + 1", new long[] {MAX, MAX, 1L}));
    }

    @Test
    void insufficientOverflowedSupplyStillServesConsumersInTheirExistingOrder() throws Throwable {
        source(SourceKind.CAPACITOR, MAX, Long.toString(MAX));
        source(SourceKind.CAPACITOR, 1L, "1");
        consumer(MAX, "0");
        consumer(MAX, "0");
        consumer(MAX, "0");
        List<Node> order = ordered(network.getConsumers());

        Transaction result = transact();

        assertEquals(MAX, order.get(0).charge());
        assertEquals(1L, order.get(1).charge());
        assertEquals(0L, order.get(2).charge());
        assertEquals(BIG_MAX.add(BigInteger.ONE), totalStored());
        assertEquals(BigInteger.ZERO, result.unstored);
    }

    @Test
    void oneProvidersGenerationAndBufferAreCombinedWithoutAnIntermediateSaturation() throws Throwable {
        Node provider = generator(MAX, "00" + MAX, MAX);
        Node consumer = consumer(MAX, "0");

        Transaction result = transact();

        assertEquals(MAX, consumer.charge());
        assertEquals("00" + MAX, provider.data.peek("energy-charge"));
        assertEquals(0, provider.data.writes, "generation funds demand without draining the full buffer");
        assertEquals(BIG_MAX.multiply(BigInteger.TWO), totalStored());
        assertEquals(BigInteger.ZERO, result.unstored);
    }

    @Test
    void multipleGeneratorsCanSupplyMoreThanOneLongOfConsumerDemand() throws Throwable {
        Node first = generator(MAX, "0", MAX);
        Node second = generator(MAX, "0", MAX);
        Node a = consumer(MAX, "0");
        Node b = consumer(MAX, "0");

        Transaction result = transact();

        assertEquals(MAX, a.charge());
        assertEquals(MAX, b.charge());
        assertEquals(0L, first.charge());
        assertEquals(0L, second.charge());
        assertEquals(BIG_MAX.multiply(BigInteger.TWO), totalStored());
        assertEquals(BigInteger.ZERO, result.unstored);
    }

    @Test
    void mixedSourcesAndGenerationRetainThreeFullLongsAcrossDistribution() throws Throwable {
        Node capacitor = source(SourceKind.CAPACITOR, MAX, Long.toString(MAX));
        Node provider = generator(MAX, Long.toString(MAX), MAX);
        Node first = consumer(MAX, "0");
        Node second = consumer(MAX, "0");
        Node third = consumer(1L, "0");

        Transaction result = transact();

        assertEquals(MAX, first.charge());
        assertEquals(MAX, second.charge());
        assertEquals(1L, third.charge());
        assertEquals(MAX - 1L, capacitor.charge());
        assertEquals(0L, provider.charge());
        assertEquals(BIG_MAX.multiply(BigInteger.valueOf(3L)), totalStored());
        assertEquals(BigInteger.ZERO, result.unstored);
    }

    @Test
    void capacitorRefillKeepsPriorityOverGeneratorBuffersEvenAboveTheLongRange() throws Throwable {
        Node capacitor = source(SourceKind.CAPACITOR, MAX, "0");
        source(SourceKind.GENERATOR, MAX, "00" + MAX);
        source(SourceKind.GENERATOR, MAX, "00" + MAX);
        List<Node> generatorOrder = ordered(network.getGenerators());

        Transaction result = transact();

        assertEquals(MAX, capacitor.charge());
        assertEquals("00" + MAX, generatorOrder.get(0).data.peek("energy-charge"));
        assertEquals(0L, generatorOrder.get(1).charge());
        assertEquals(BIG_MAX.multiply(BigInteger.TWO), totalStored());
        assertEquals(BigInteger.ZERO, result.unstored);
    }

    @ParameterizedTest
    @EnumSource(SourceKind.class)
    void overflowedSupplyKeepsEachSourcesNontransferableReserve(SourceKind kind) throws Throwable {
        source(kind, MAX - 64L, "00" + MAX);
        source(kind, MAX - 64L, "00" + MAX);
        Node consumer = consumer(128L, "0");
        List<Node> order =
                kind == SourceKind.CAPACITOR ? ordered(network.getCapacitors()) : ordered(network.getGenerators());

        Transaction result = transact();

        assertEquals(128L, consumer.charge());
        assertEquals("00" + MAX, order.get(0).data.peek("energy-charge"));
        assertEquals(MAX - 128L, order.get(1).charge());
        assertEquals(BIG_MAX.multiply(BigInteger.TWO), totalStored());
        assertEquals(BigInteger.ZERO, result.unstored);
        assertAllMetadata();
    }

    @Test
    void customStorageStillReceivesTheExactRemainderThroughItsSetter() throws Throwable {
        CustomStoredComponent first = mock(CustomStoredComponent.class, CALLS_REAL_METHODS);
        CustomStoredComponent second = mock(CustomStoredComponent.class, CALLS_REAL_METHODS);
        first.balance = MAX;
        second.balance = MAX;
        node(EnergyNetComponentType.CAPACITOR, first, MAX, "KEEP_CUSTOM_STORAGE", 0L);
        node(EnergyNetComponentType.CAPACITOR, second, MAX, "KEEP_CUSTOM_STORAGE", 0L);
        Node consumer = consumer(1L, "0");
        List<Node> order = ordered(network.getCapacitors());

        Transaction result = transact();

        assertEquals(1L, consumer.charge());
        assertEquals(MAX, order.get(0).charge());
        assertEquals(MAX - 1L, order.get(1).charge());
        assertEquals(1, first.setterCalls + second.setterCalls);
        for (Node source : order) {
            assertEquals("KEEP_CUSTOM_STORAGE", source.data.peek("energy-charge"));
            assertEquals(0, source.data.writes);
        }
        assertEquals(BIG_MAX.multiply(BigInteger.TWO), totalStored());
        assertEquals(BigInteger.ZERO, result.unstored);
    }

    @Test
    void ordinaryGenerationDemandAndRefillKeepTheExistingResults() throws Throwable {
        Node capacitor = source(SourceKind.CAPACITOR, 512L, "200");
        Node generator = generator(128L, "64", 32L);
        Node consumer = consumer(100L, "20");

        Transaction result = transact();

        assertEquals(296L, result.supply);
        assertEquals(80L, result.demand);
        assertEquals(216L, capacitor.charge());
        assertEquals(0L, generator.charge());
        assertEquals(100L, consumer.charge());
        assertEquals(BigInteger.valueOf(316L), totalStored());
        assertEquals(BigInteger.ZERO, result.unstored);
        assertAllMetadata();
    }

    @ParameterizedTest
    @EnumSource(SourceKind.class)
    void partialSourcesRetainTheirExistingRedistributionPolicy(SourceKind kind) throws Throwable {
        source(kind, 512L, "128");
        source(kind, 512L, "256");
        List<Node> order =
                kind == SourceKind.CAPACITOR ? ordered(network.getCapacitors()) : ordered(network.getGenerators());

        Transaction result = transact();

        assertEquals(384L, order.get(0).charge());
        assertEquals(0L, order.get(1).charge());
        assertEquals(BigInteger.valueOf(384L), totalStored());
        assertEquals(BigInteger.ZERO, result.unstored);
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void unavailableConsumersCannotSpendAnyOfTheExactPool(boolean removed) throws Throwable {
        source(SourceKind.CAPACITOR, MAX, Long.toString(MAX));
        source(SourceKind.CAPACITOR, MAX, Long.toString(MAX));
        Node unavailable = consumer(MAX, "0");
        if (removed) unavailable.data.setPendingRemove(true);
        else unavailable.data.loaded(false);
        Node available = consumer(1L, "0");

        Transaction result = transact();

        assertEquals(0L, unavailable.charge());
        assertEquals(0, unavailable.data.writes);
        assertEquals(1L, available.charge());
        storage.verify(() -> StorageCacheUtils.requestLoad(unavailable.data), removed ? never() : times(1));
        assertEquals(BIG_MAX.multiply(BigInteger.TWO), totalStored());
        assertEquals(BigInteger.ZERO, result.unstored);
    }

    @Test
    void generationBeyondAllAvailableStorageDoesNotEraseExistingBalances() throws Throwable {
        Node provider = generator(MAX, "00" + MAX, MAX);

        Transaction result = transact();

        assertEquals("00" + MAX, provider.data.peek("energy-charge"));
        assertEquals(0, provider.data.writes);
        assertEquals(BIG_MAX, result.unstored, "only excess new generation remains unstored");
        assertEquals(BIG_MAX.multiply(BigInteger.TWO), totalStored().add(result.unstored));
    }

    /**
     * Actual EnergyNet NEGATIVE witness: source debit precedes acknowledgement
     * of receiver setCharge. Identical thrown exceptions yield lost or
     * successfully credited energy; neither allows an automatic replay.
     */
    @ParameterizedTest(name = "receiver-setter-{index}-{0}")
    @ValueSource(booleans = {false, true})
    void receiverSetterFailureHasAmbiguousPaidEnergyOutcome(boolean throwsAfterMutation) throws Throwable {
        Node source = source(SourceKind.CAPACITOR, 128L, "73");
        Node receiver = consumer(37L, "0");
        failChargeWrite(receiver, throwsAfterMutation);

        Transaction result = transact();

        assertEquals(73L, result.supply());
        assertEquals(37L, result.demand());
        assertEquals(36L, source.charge());
        assertEquals(throwsAfterMutation ? 37L : 0L, receiver.charge());
        assertEquals(throwsAfterMutation ? BigInteger.valueOf(73L) : BigInteger.valueOf(36L),
                totalStored().add(result.unstored()));
        assertAllMetadata();
    }

    /**
     * Mirror NEGATIVE witness: a source setter can throw before or after
     * mutation, with a receiver already credited. The same exception cannot
     * distinguish duplicated energy from a completely settled transfer.
     */
    @ParameterizedTest(name = "source-setter-{index}-{0}")
    @ValueSource(booleans = {false, true})
    void sourceSetterFailureHasAmbiguousPaidEnergyOutcome(boolean throwsAfterMutation) throws Throwable {
        Node source = source(SourceKind.CAPACITOR, 128L, "73");
        Node receiver = consumer(37L, "0");
        failChargeWrite(source, throwsAfterMutation);

        Transaction result = transact();

        assertEquals(73L, result.supply());
        assertEquals(37L, result.demand());
        assertEquals(37L, receiver.charge());
        assertEquals(throwsAfterMutation ? 36L : 73L, source.charge());
        assertEquals(throwsAfterMutation ? BigInteger.valueOf(73L) : BigInteger.valueOf(110L),
                totalStored().add(result.unstored()));
        assertAllMetadata();
    }

    private static void failChargeWrite(Node node, boolean throwsAfterMutation) {
        // The real ErrorReport immediately queries the component's registered
        // addon before scheduling its log. Supply an isolated test-only addon
        // identity; otherwise an UnregisteredItemException masks the actual
        // charge-write failure and makes the network observation impossible.
        node.component().installFailureReportAddon(mock(SlimefunAddon.class));
        doAnswer(invocation -> {
            long charge = invocation.getArgument(1, Long.class);
            if (throwsAfterMutation) {
                node.data().setData("energy-charge", Long.toString(charge));
            }
            throw new IllegalStateException("test-only network setter failure");
        }).when(node.component()).setCharge(
                any(Location.class), anyLong(), any(ASlimefunDataContainer.class));
    }

    private Transaction transact() throws Throwable {
        EnergyNetBalance balance = new EnergyNetBalance();
        invoke("tickAllGenerators", new Class<?>[] {boolean.class, EnergyNetBalance.class}, false, balance);
        invoke("tickAllCapacitors", new Class<?>[] {EnergyNetBalance.class}, balance);
        long supply = balance.saturatedValue();
        long demand = (long) invoke("distributeEnergy", new Class<?>[] {EnergyNetBalance.class}, balance);
        invoke("storeRemainingEnergy", new Class<?>[] {EnergyNetBalance.class}, balance);
        BigInteger unstored = BigInteger.ZERO;
        long remaining;
        while ((remaining = balance.take(MAX)) != 0L) {
            unstored = unstored.add(BigInteger.valueOf(remaining));
        }
        return new Transaction(supply, demand, unstored);
    }

    private Object invoke(String name, Class<?>[] types, Object... arguments) throws Throwable {
        Method method = EnergyNet.class.getDeclaredMethod(name, types);
        method.setAccessible(true);
        try {
            return method.invoke(network, arguments);
        } catch (InvocationTargetException failure) {
            throw failure.getCause();
        }
    }

    private Node source(SourceKind kind, long capacity, String charge) {
        return kind == SourceKind.CAPACITOR
                ? node(
                        EnergyNetComponentType.CAPACITOR,
                        mock(StoredComponent.class, CALLS_REAL_METHODS),
                        capacity,
                        charge,
                        0L)
                : generator(capacity, charge, 0L);
    }

    private Node generator(long capacity, String charge, long generated) {
        return node(
                EnergyNetComponentType.GENERATOR,
                mock(StoredProvider.class, CALLS_REAL_METHODS),
                capacity,
                charge,
                generated);
    }

    private Node consumer(long capacity, String charge) {
        return node(
                EnergyNetComponentType.CONSUMER, mock(StoredComponent.class, CALLS_REAL_METHODS), capacity, charge, 0L);
    }

    private Node node(
            EnergyNetComponentType type, StoredComponent component, long capacity, String charge, long generated) {
        Location location = new Location(world, nodes.size() + 1, 64, 1);
        RecordingData data = new RecordingData(location.toString(), capacity, charge);
        doReturn(ID).when(component).getId();
        doReturn(type).when(component).getEnergyComponentType();
        doReturn((int) Math.min(Integer.MAX_VALUE, capacity)).when(component).getCapacity();
        doReturn(capacity).when(component).getCapacityLong();
        storage.when(() -> StorageCacheUtils.getDataContainer(location)).thenReturn(data);
        storage.when(() -> StorageCacheUtils.getSlimefunItem(location)).thenReturn(component);
        if (component instanceof StoredProvider provider) {
            doReturn(generated).when(provider).getGeneratedOutputLong(location, data);
            doReturn(false).when(provider).willExplode(location, data);
        }
        Node node = new Node(location, component, data, capacity);
        nodes.put(location, node);
        network.onClassificationChange(
                location,
                null,
                type == EnergyNetComponentType.CAPACITOR ? NetworkComponent.CONNECTOR : NetworkComponent.TERMINUS);
        return node;
    }

    private List<Node> ordered(Map<Location, ?> components) {
        List<Node> order = new ArrayList<>();
        for (Location location : components.keySet()) {
            order.add(nodes.get(location));
        }
        return order;
    }

    private BigInteger totalStored() {
        return nodes.values().stream()
                .map(node -> BigInteger.valueOf(node.charge()))
                .reduce(BigInteger.ZERO, BigInteger::add);
    }

    private void assertAllMetadata() {
        for (Node node : nodes.values()) {
            assertEquals(ID, node.data.getSfId());
            assertEquals("KEEP_OWNER", node.data.peek("owner"));
            assertEquals("KEEP_UPGRADE", node.data.peek("upgrade"));
            assertEquals(Long.toString(node.capacity), node.data.peek("capacity"));
        }
    }

    private enum SourceKind {
        CAPACITOR,
        GENERATOR
    }

    private record Transaction(long supply, long demand, BigInteger unstored) {}

    private record Node(Location location, StoredComponent component, RecordingData data, long capacity) {
        private long charge() {
            return component instanceof CustomStoredComponent custom
                    ? custom.balance
                    : Long.parseLong(data.peek("energy-charge"));
        }
    }

    /** Constructors are not invoked; real production default energy methods operate on the recorded containers. */
    abstract static class StoredComponent extends SlimefunItem implements EnergyNetComponent {
        StoredComponent() {
            super(null, null, null, null);
        }

        void installFailureReportAddon(SlimefunAddon testAddon) {
            this.addon = testAddon;
        }

        @Override
        public long getCapacityLong(Location location, ASlimefunDataContainer data) {
            return Long.parseLong(data.getData("capacity"));
        }
    }

    abstract static class StoredProvider extends StoredComponent implements EnergyNetProvider {}

    abstract static class CustomStoredComponent extends StoredComponent {
        private long balance;
        private int setterCalls;

        @Override
        public long getChargeLong(Location location, ASlimefunDataContainer data) {
            return balance;
        }

        @Override
        public void setCharge(Location location, long charge, ASlimefunDataContainer data) {
            balance = charge;
            setterCalls++;
        }
    }

    private static final class RecordingData extends ASlimefunDataContainer {
        private int writes;

        private RecordingData(String key, long capacity, String charge) {
            super(key, ID);
            loaded(true);
            setCacheInternal("capacity", Long.toString(capacity), true);
            setCacheInternal("energy-charge", charge, true);
            setCacheInternal("owner", "KEEP_OWNER", true);
            setCacheInternal("upgrade", "KEEP_UPGRADE", true);
        }

        private void loaded(boolean loaded) {
            setIsDataLoaded(loaded);
        }

        private String peek(String key) {
            return getCacheInternal(key);
        }

        @Override
        public void scheduleUpdateData(String key) {
            assertEquals("energy-charge", key);
            writes++;
        }
    }
}
