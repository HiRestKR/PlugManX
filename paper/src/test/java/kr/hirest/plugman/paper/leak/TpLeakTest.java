package kr.hirest.plugman.paper.leak;

import kr.hirest.plugman.paper.testkit.IsolatedLoader;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tp.leak.TpLeak;

import java.io.IOException;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The real-server case {@code leak-thread-forever}: the plugin {@code tp-leak} (jar {@code tp-leak-1.jar} still in the
 * plugins folder, main class {@code tp.leak.TpLeak}) started {@code new Thread(lambda)} that never ends, and was unloaded.
 * The thread is a plain {@code java.lang.Thread} with the server's context loader; only its stack, whose frame is the
 * lambda body in the main class's package, shows whose code it runs.
 */
class TpLeakTest {
    @TempDir
    Path folder;
    private Thread thread;

    @AfterEach
    void stop() throws InterruptedException {
        if (thread != null) {
            thread.interrupt();
            thread.join(60_000);
        }
    }

    private Path jar() throws IOException {
        var file = folder.resolve("tp-leak-1.jar");
        try (var out = new JarOutputStream(Files.newOutputStream(file))) {
            out.putNextEntry(new JarEntry("plugin.yml"));
            out.write("name: tp-leak\nversion: 1\nmain: tp.leak.TpLeak\n".getBytes(StandardCharsets.UTF_8));
            out.putNextEntry(new JarEntry("tp/leak/TpLeak.class"));
        }
        return file;
    }

    private java.util.List<kr.hirest.plugman.core.platform.Holder> unloadedAndProbed(ClassLoader loader, Function<Class<?>, Object> make, boolean reloaded) throws Exception {
        var plugin = make.apply(TpLeak.class);
        Method start = plugin.getClass().getMethod("start");
        thread = (Thread) start.invoke(plugin);
        var end = System.nanoTime() + Duration.ofSeconds(60).toNanos();
        while (thread.getState() != Thread.State.WAITING && System.nanoTime() < end) Thread.onSpinWait();
        var view = new TestView();
        view.threads.add(thread);
        if (reloaded) view.loaded.add("target");
        return new PaperLeakProbe(view).deep(OwnedWorld.ticket(jar(), loader), Duration.ofSeconds(20)).get(60, TimeUnit.SECONDS);
    }

    @Test
    void theThreadOfAnUnloadedPluginWithAnUnnamedLoaderIsNamedAndCertain() throws Exception {
        var loader = new IsolatedLoader(TpLeak.class);
        var holders = unloadedAndProbed(loader, loader::instance, false);
        assertEquals(1, holders.size(), holders.toString());
        assertEquals("thread tp-leak-forever", holders.getFirst().where());
        assertTrue(holders.getFirst().detail().startsWith("runs tp.leak.TpLeak.lambda$start$"), holders.getFirst().detail());
        assertTrue(holders.getFirst().certain());
        java.lang.ref.Reference.reachabilityFence(loader);
    }

    @Test
    void theSameWithALoaderThatHasANameLikeTheServersPluginLoaders() throws Exception {
        var loader = new NamedLoader("tp-leak", TpLeak.class);
        var holders = unloadedAndProbed(loader, loader::instance, false);
        assertEquals(1, holders.size(), holders.toString());
        assertEquals("thread tp-leak-forever", holders.getFirst().where());
        assertTrue(holders.getFirst().certain());
        java.lang.ref.Reference.reachabilityFence(loader);
    }

    @Test
    void afterAReloadThePluginOfTheSameNameMayRunTheSameCode() throws Exception {
        var loader = new IsolatedLoader(TpLeak.class);
        var holders = unloadedAndProbed(loader, loader::instance, true);
        assertEquals(1, holders.size(), holders.toString());
        assertEquals("thread tp-leak-forever", holders.getFirst().where());
        assertTrue(!holders.getFirst().certain(), "old or new instance");
        java.lang.ref.Reference.reachabilityFence(loader);
    }
}
