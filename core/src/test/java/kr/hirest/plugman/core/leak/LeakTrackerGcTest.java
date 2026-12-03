package kr.hirest.plugman.core.leak;

import kr.hirest.plugman.core.model.PluginId;
import kr.hirest.plugman.core.platform.Holder;
import kr.hirest.plugman.core.platform.UnloadTicket;
import kr.hirest.plugman.core.state.PluginFixture;
import kr.hirest.plugman.core.testkit.FakePlatform;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.lang.ref.WeakReference;
import java.net.URISyntaxException;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Real plugin loaders and real canaries in the test JVM: what the tracker says must agree with what the collector did,
 * and the tracker itself must not be the reason that a loader is still there.
 */
class LeakTrackerGcTest {
    private static final Duration WAIT = Duration.ofSeconds(30);
    private static final Holder HOLDER = new Holder("plugin B", "com.b.Cache.map -> Arena", true);

    /**
     * The real canaries, with the references that they handed out noted for the test.
     */
    private static final class Recording implements CanarySource, AutoCloseable {
        final LeakCanary real = new LeakCanary();
        final List<WeakReference<ClassLoader>> released = new ArrayList<>();

        @Override
        public List<WeakReference<ClassLoader>> release(int count) {
            var refs = real.release(count);
            released.addAll(refs);
            return refs;
        }

        @Override
        public void close() {
            real.close();
        }
    }

    @TempDir
    static Path classes;
    static PluginFixture plugins;
    @TempDir
    Path root;
    private FakePlatform platform;
    private Recording canaries;
    private LeakTracker tracker;
    private final List<Object> holders = new ArrayList<>();

    @BeforeAll
    static void compilePlugin() throws IOException, URISyntaxException {
        plugins = PluginFixture.compile(classes);
    }

    @BeforeEach
    void setUp() {
        platform = FakePlatform.server(root);
        canaries = new Recording();
        tracker = new LeakTracker(platform.tasks(), platform.leakProbe(), canaries, platform.clock());
    }

    @AfterEach
    void tearDown() {
        tracker.close();
        canaries.close();
    }

    private UnloadTicket unloadedPlugin(boolean leaked) throws Exception {
        var plugin = plugins.start();
        if (leaked) holders.add(plugin);
        return new UnloadTicket(new PluginId("Leaky"), "1.0", root, List.of(plugin.loader()), List.of(), List.of());
    }

    @Test
    void aLoaderThatNobodyHoldsIsCollectedAndTheTrackerSaysSo() throws Exception {
        var ticket = unloadedPlugin(false);
        tracker.track(ticket);
        assertTrue(GcSupport.awaitCleared(WAIT, ticket.loaders()), "the tracker or the canaries pinned the plugin loader");
        platform.tasks().advance(Duration.ofSeconds(10));
        assertEquals(Verdict.COLLECTED, tracker.entries().getFirst().verdict());
    }

    @Test
    void aHeldLoaderIsSuspectAfterTwoCanariesAreFreedAndCollectedWhenTheHolderLetsGo() throws Exception {
        platform.leakProbe().cheap("Leaky", HOLDER);
        var ticket = unloadedPlugin(true);
        tracker.track(ticket);
        assertTrue(GcSupport.awaitCleared(WAIT, canaries.released), "the canaries were not freed");
        assertFalse(ticket.loaders().getFirst().refersTo(null));
        platform.tasks().advance(Duration.ofSeconds(10));
        var suspect = tracker.entries().getFirst();
        assertEquals(Verdict.SUSPECT, suspect.verdict());
        assertEquals(List.of(HOLDER), suspect.holders());
        holders.clear();
        assertTrue(GcSupport.awaitCleared(WAIT, ticket.loaders()), "the loader is still reachable");
        platform.tasks().advance(Duration.ofMinutes(1));
        var collected = tracker.entries().getFirst();
        assertEquals(Verdict.COLLECTED, collected.verdict());
        assertEquals(List.of(), collected.holders());
    }
}
