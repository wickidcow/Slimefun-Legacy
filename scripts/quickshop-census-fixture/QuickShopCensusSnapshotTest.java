import java.util.Collections;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

/** Run with java -ea QuickShopCensusSnapshotTest after compiling both files. */
public final class QuickShopCensusSnapshotTest {
    private static int checks;

    public static void main(String[] args) {
        check(QuickShopCensusSnapshot.capture(() -> List.of(Long.MAX_VALUE, 1L), () -> List.of(1L), v -> v)
                .equals("{\"version\":\"6.3.0.4\",\"registered\":[\"1\",\"9223372036854775807\"],\"loaded\":[\"1\"]}\n"));
        check(QuickShopCensusSnapshot.capture(() -> List.<Long>of(), () -> List.<Long>of(), v -> v)
                .contains("\"registered\":[],\"loaded\":[]"));
        refuse(() -> QuickShopCensusSnapshot.capture(() -> List.of(1L, 1L), () -> List.of(1L), v -> v));
        refuse(() -> QuickShopCensusSnapshot.capture(() -> List.of(-1L), () -> List.<Long>of(), v -> v));
        refuse(() -> QuickShopCensusSnapshot.capture(() -> List.of(0L), () -> List.<Long>of(), v -> v));
        refuse(() -> QuickShopCensusSnapshot.capture(() -> List.of(1L), () -> List.of(2L), v -> v));
        refuse(() -> QuickShopCensusSnapshot.capture(() -> Collections.nCopies(100_001, 1L), () -> List.<Long>of(), v -> v));
        refuse(() -> QuickShopCensusSnapshot.capture(() -> null, () -> List.<Long>of(), v -> v));
        refuse(() -> QuickShopCensusSnapshot.capture(() -> Collections.<Long>singletonList(null), () -> List.<Long>of(), v -> v));
        AtomicInteger calls = new AtomicInteger();
        refuse(() -> QuickShopCensusSnapshot.capture(() -> List.of((long) calls.incrementAndGet()), () -> List.<Long>of(), v -> v));
        calls.set(0);
        refuse(() -> QuickShopCensusSnapshot.capture(() -> List.of(1L, 2L), () -> List.of((long) calls.incrementAndGet()), v -> v));
        System.out.println(checks + " census capture controls passed");
    }

    private static void check(boolean condition) {
        if (!condition) throw new AssertionError("unexpected capture result");
        checks++;
    }

    private static void refuse(Runnable operation) {
        try {
            operation.run();
        } catch (IllegalStateException expected) {
            checks++;
            return;
        }
        throw new AssertionError("capture should refuse");
    }
}
