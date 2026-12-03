package kr.hirest.plugman.paper.engine;

import kr.hirest.plugman.paper.testkit.FakePlugins;
import org.junit.jupiter.api.Test;

import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.List;
import java.util.logging.Level;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The small helpers: failure capture, enable mark, scope that closes once, text copy of an exception. */
class EngineScopesTest {
    private final Logger logger = Logger.getLogger("plugman-test-server");

    EngineScopesTest() {
        logger.setUseParentHandlers(false);
    }

    @Test
    void theServersMessageAboutThisPluginGivesTheCause() {
        try (var capture = EnableFailureCapture.open(logger, "Target v1")) {
            assertTrue(capture.cause().isEmpty());
            logger.log(Level.SEVERE, "Error occurred while enabling Target v1 (Is it up to date?)", new IllegalStateException("boom"));
            assertEquals("java.lang.IllegalStateException: boom", capture.cause().orElseThrow().getMessage());
        }
        assertEquals(0, logger.getHandlers().length);
    }

    @Test
    void theOtherMessageOfTheServerCountsToo() {
        try (var capture = EnableFailureCapture.open(logger, "Target v1")) {
            logger.log(Level.SEVERE, "Error occurred (in the plugin loader) while enabling Target v1 (Is it up to date?)", new Error("late"));
            assertEquals("java.lang.Error: late", capture.cause().orElseThrow().getMessage());
        }
    }

    @Test
    void whatThePluginOrAnotherPluginOrAnotherThreadLogsIsNotTheCause() throws InterruptedException {
        var child = Logger.getLogger("plugman-test-server.child");
        var message = "Error occurred while enabling Target v1 (Is it up to date?)";
        try (var capture = EnableFailureCapture.open(logger, "Target v1")) {
            logger.log(Level.SEVERE, "cannot reach the database", new IllegalStateException("handled by the plugin"));
            logger.log(Level.WARNING, message, new IllegalStateException("not severe"));
            logger.log(Level.SEVERE, "Error occurred while enabling Other v1 (Is it up to date?)", new IllegalStateException("inner plugin"));
            child.log(Level.SEVERE, message, new IllegalStateException("another logger"));
            var thread = new Thread(() -> logger.log(Level.SEVERE, message, new IllegalStateException("another thread")));
            thread.start();
            thread.join();
            assertTrue(capture.cause().isEmpty());
        }
    }

    @Test
    void theMarkRunsOnceAndOnlyForTheVeryInstance() {
        var mark = new EnableMark();
        var plugin = FakePlugins.plugin("Target");
        var seen = new ArrayList<String>();
        try (var watch = mark.onEnabled(plugin, () -> seen.add("enabled"))) {
            mark.enabled(FakePlugins.plugin("Target"));
            mark.disabling(plugin);
            assertEquals(List.of(), seen, "another instance of the same name, or another event");
            mark.enabled(plugin);
            mark.enabled(plugin);
            assertThrows(IllegalStateException.class, () -> mark.onEnabled(plugin, () -> seen.add("second watch")));
        }
        mark.enabled(plugin);
        try (var watch = mark.onDisabling(plugin, () -> seen.add("disabling"))) {
            mark.disabling(plugin);
        }
        assertEquals(List.of("enabled", "disabling"), seen);
    }

    @Test
    void aScopeClosesOnce() {
        var closed = new int[1];
        var scope = new OnceScope(() -> closed[0]++);
        scope.close();
        scope.close();
        assertEquals(1, closed[0]);
    }

    static final class Hostile extends RuntimeException {
        @Override
        public String getMessage() {
            throw new NoClassDefFoundError("tp/Gone");
        }

        @Override
        public Throwable getCause() {
            throw new IllegalStateException("closed");
        }

        @Override
        public StackTraceElement[] getStackTrace() {
            throw new IllegalStateException("closed");
        }
    }

    @Test
    void aCopyHoldsTextAndNoObjectOfTheOriginal() throws Exception {
        Throwable original = new IllegalStateException("outer", new IllegalArgumentException("root"));
        assertEquals("java.lang.IllegalStateException: outer / java.lang.IllegalArgumentException: root", PlainCause.text(original));
        var copy = PlainCause.of(original);
        assertEquals("java.lang.IllegalStateException: outer", copy.getMessage());
        assertEquals("java.lang.IllegalArgumentException: root", assertInstanceOf(PlainCause.class, copy.getCause()).getMessage());
        assertEquals(original.getStackTrace()[0], copy.getStackTrace()[0]);
        assertTrue(copy.getStackTrace().length <= 40);
        assertEquals(PlainCause.text(copy), PlainCause.text(original));
        var held = new WeakReference<>(original);
        original = null;
        for (var end = System.nanoTime() + 30_000_000_000L; System.nanoTime() < end && held.get() != null; ) {
            var pressure = new byte[16 << 20];
            assertFalse(pressure.length == 0);
            Thread.sleep(5);
        }
        assertTrue(held.get() == null, "the copy keeps the original alive");
    }

    @Test
    void anExceptionWhoseOwnMethodsThrowIsCopiedByItsClass() {
        var copy = PlainCause.of(new Hostile());
        assertEquals(Hostile.class.getName() + " (its message could not be read)", copy.getMessage());
        assertEquals(0, copy.getStackTrace().length);
    }

    @Test
    void aCircleOfCausesEnds() {
        var a = new RuntimeException("a");
        var b = new RuntimeException("b", a);
        a.initCause(b);
        assertTrue(PlainCause.text(a).startsWith("java.lang.RuntimeException: a"));
        assertEquals("java.lang.RuntimeException: a", PlainCause.of(a).getMessage());
    }
}
