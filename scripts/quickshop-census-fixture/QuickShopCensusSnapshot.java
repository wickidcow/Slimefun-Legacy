import java.util.Collection;
import java.util.SortedSet;
import java.util.TreeSet;
import java.util.function.Supplier;
import java.util.function.ToLongFunction;
import java.util.stream.Collectors;

/** Detached fixture helper; no Bukkit, database or shop mutation. */
final class QuickShopCensusSnapshot {
    static final int MAX_ROWS = 100_000;

    private QuickShopCensusSnapshot() {}

    static <T> String capture(Supplier<? extends Collection<T>> registered,
            Supplier<? extends Collection<T>> loaded, ToLongFunction<T> id) {
        var first = ids(registered.get(), id);
        var firstLoaded = ids(loaded.get(), id);
        var second = ids(registered.get(), id);
        var secondLoaded = ids(loaded.get(), id);
        if (!first.equals(second) || !firstLoaded.equals(secondLoaded) || !first.containsAll(firstLoaded)) {
            throw new IllegalStateException("unstable shop census");
        }
        return "{\"version\":\"6.3.0.4\",\"registered\":[" + jsonIds(first)
                + "],\"loaded\":[" + jsonIds(firstLoaded) + "]}\n";
    }

    private static <T> SortedSet<Long> ids(Collection<T> shops, ToLongFunction<T> id) {
        if (shops == null || shops.size() > MAX_ROWS) {
            throw new IllegalStateException("unavailable or oversized shop census");
        }
        SortedSet<Long> result = new TreeSet<>();
        for (T shop : shops) {
            if (shop == null || result.size() >= MAX_ROWS) {
                throw new IllegalStateException("invalid shop census entry");
            }
            long value = id.applyAsLong(shop);
            if (value <= 0 || !result.add(value)) {
                throw new IllegalStateException("invalid or duplicate stable shop ID");
            }
        }
        return result;
    }

    private static String jsonIds(SortedSet<Long> ids) {
        return ids.stream().map(id -> "\"" + id + "\"").collect(Collectors.joining(","));
    }
}
