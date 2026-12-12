package io.github.thebusybiscuit.slimefun4.core.networks.cargo;

import java.util.Objects;
import java.util.concurrent.atomic.AtomicReference;

/** Publishes a complete filter snapshot only if its invalidation generation is still current. */
final class CargoFilterPublication<T> {

    record State<T>(T snapshot) {}

    private final AtomicReference<State<T>> state = new AtomicReference<>(new State<>(null));

    State<T> current() {
        return state.get();
    }

    void invalidate() {
        state.set(new State<>(null));
    }

    boolean publish(State<T> expected, T snapshot) {
        Objects.requireNonNull(snapshot);
        return expected.snapshot() == null && state.compareAndSet(expected, new State<>(snapshot));
    }

    boolean isCurrent(State<T> expected) {
        return state.get() == expected;
    }
}
