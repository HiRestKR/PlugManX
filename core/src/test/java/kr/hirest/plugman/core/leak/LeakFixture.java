package kr.hirest.plugman.core.leak;

import kr.hirest.plugman.core.model.PluginId;
import kr.hirest.plugman.core.platform.UnloadTicket;
import kr.hirest.plugman.core.testkit.FakePlatform;

import java.lang.ref.WeakReference;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * A fake platform, a tracker on it, and canaries and loaders that the test decides about.
 */
final class LeakFixture {
    /**
     * Canaries that count as collected when the test clears their references. The loaders behind them stay in a list
     * here, so a collection in the test JVM cannot decide anything.
     */
    static final class FakeCanaries implements CanarySource {
        final List<WeakReference<ClassLoader>> released = new ArrayList<>();
        private final List<ClassLoader> keep = new ArrayList<>();
        int calls;

        @Override
        public List<WeakReference<ClassLoader>> release(int count) {
            calls++;
            var batch = new ArrayList<WeakReference<ClassLoader>>();
            for (var i = 0; i < count; i++) {
                var loader = new ClassLoader("fake-canary", null) {
                };
                keep.add(loader);
                batch.add(new WeakReference<>(loader));
            }
            released.addAll(batch);
            return batch;
        }

        void collect(int from, int to) {
            for (var i = from; i < to; i++) released.get(i).clear();
        }
    }

    final Path root;
    final FakePlatform platform;
    final FakeCanaries canaries = new FakeCanaries();
    final LeakTracker tracker;
    private final List<ClassLoader> loaders = new ArrayList<>();

    LeakFixture(Path root) {
        this.root = root;
        platform = FakePlatform.server(root);
        tracker = new LeakTracker(platform.tasks(), platform.leakProbe(), canaries, platform.clock());
    }

    /**
     * A ticket whose loader the test can drop with {@link #collect}. Index in the order of creation.
     */
    UnloadTicket ticket(String name) {
        var loader = new ClassLoader("fake-plugin", null) {
        };
        loaders.add(loader);
        return new UnloadTicket(new PluginId(name), "1.0", root, List.of(new WeakReference<>(loader)), List.of(), List.of());
    }

    void collect(UnloadTicket ticket) {
        ticket.loaders().forEach(WeakReference::clear);
    }

    List<String> calls(String call) {
        return platform.log().lines(call);
    }
}
