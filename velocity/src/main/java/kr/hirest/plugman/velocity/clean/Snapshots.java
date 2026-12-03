package kr.hirest.plugman.velocity.clean;

import java.util.ArrayList;
import java.util.Collection;
import java.util.ConcurrentModificationException;
import java.util.List;
import java.util.function.Supplier;

/** Copies of the proxy's live collections: a copy that meets a concurrent change is taken again, a few times. */
final class Snapshots {
    private static final int TRIES = 5;

    private Snapshots() {
    }

    static <T> List<T> copy(Supplier<? extends Collection<? extends T>> source) {
        for (var attempt = 1; ; attempt++) {
            try {
                return new ArrayList<>(source.get());
            } catch (ConcurrentModificationException changing) {
                if (attempt >= TRIES) throw changing;
            }
        }
    }
}
