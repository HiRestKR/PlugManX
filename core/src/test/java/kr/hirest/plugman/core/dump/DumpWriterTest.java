package kr.hirest.plugman.core.dump;

import kr.hirest.plugman.core.model.PluginId;
import kr.hirest.plugman.core.model.PluginInfo;
import kr.hirest.plugman.core.model.PluginKind;
import kr.hirest.plugman.core.model.PluginState;
import kr.hirest.plugman.core.platform.Tasks;
import kr.hirest.plugman.core.testkit.FakePlatform;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Set;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DumpWriterTest {
    @TempDir
    Path root;

    private static PluginInfo plugin(String name, String version, PluginState state) {
        return new PluginInfo(new PluginId(name), version, PluginKind.PAPER, state, false, List.of(), "", Path.of("plugins/plugin.jar"),
            Set.of(), Set.of(), Set.of(), Set.of(), List.of());
    }

    @Test
    void linesAsPlugMan3WroteThem() throws IOException {
        var platform = FakePlatform.server(root);
        var file = root.resolve("plugins/PlugManX/versions.txt");
        var done = new DumpWriter(file, platform.tasks()).write(List.of(
            plugin("zeta", "2.0", PluginState.ENABLED), plugin("Alpha", "1.4.2", PluginState.ENABLED),
            plugin("Off", "0.1", PluginState.DISABLED), plugin("beta", "3", PluginState.ENABLED),
            plugin("Loose", "9", PluginState.NOT_LOADED), plugin("Aardvark", "1", PluginState.DISABLED)));
        platform.tasks().runAsync();
        assertEquals(file, done.join());
        assertEquals("Alpha v1.4.2 - Enabled\nbeta v3 - Enabled\nzeta v2.0 - Enabled\nAardvark v1 - Disabled\nOff v0.1 - Disabled\n",
            Files.readString(file));
    }

    @Test
    void nothingIsWrittenBeforeTheAsyncTaskRuns() throws Exception {
        var platform = FakePlatform.server(root);
        var file = root.resolve("plugins/PlugManX/versions.txt");
        var done = platform.tasks().callMain(() -> new DumpWriter(file, platform.tasks()).write(List.of(plugin("A", "1", PluginState.ENABLED))));
        assertFalse(Files.exists(file));
        assertFalse(done.isDone());
        platform.tasks().runAsync();
        assertTrue(Files.exists(file));
        assertTrue(done.isDone());
    }

    @Test
    void aColourCodeAndLineBreaksInANameCannotChangeTheShape() throws IOException {
        var platform = FakePlatform.server(root);
        var file = root.resolve("versions.txt");
        new DumpWriter(file, platform.tasks()).write(List.of(
            plugin("§aColoured", "1", PluginState.ENABLED), plugin("Two\nLines", "1\r\n2", PluginState.ENABLED)));
        platform.tasks().runAsync();
        assertEquals("Coloured v1 - Enabled\nTwo Lines v1  2 - Enabled\n", Files.readString(file));
    }

    @Test
    void anOldFileIsReplacedAndNoTemporaryFileStaysBehind() throws IOException {
        var platform = FakePlatform.server(root);
        var file = root.resolve("versions.txt");
        Files.writeString(file, "old\n");
        new DumpWriter(file, platform.tasks()).write(List.of());
        platform.tasks().runAsync();
        assertEquals("", Files.readString(file));
        try (Stream<Path> files = Files.list(root)) {
            assertEquals(List.of("versions.txt"), files.map(path -> path.getFileName().toString()).filter(name -> name.startsWith("versions")).toList());
        }
    }

    @Test
    void anIoErrorFailsTheFutureAndKeepsTheOldFile() throws IOException {
        var platform = FakePlatform.server(root);
        var blocker = root.resolve("blocker");
        Files.writeString(blocker, "I am a file");
        var done = new DumpWriter(blocker.resolve("versions.txt"), platform.tasks()).write(List.of(plugin("A", "1", PluginState.ENABLED)));
        platform.tasks().runAsync();
        assertTrue(done.isCompletedExceptionally());
        assertEquals("I am a file", Files.readString(blocker));
    }

    @Test
    void everyControlAndLineSeparatorCharacterBecomesASpace() throws IOException {
        var platform = FakePlatform.server(root);
        var file = root.resolve("versions.txt");
        new DumpWriter(file, platform.tasks()).write(List.of(plugin("Ne\u0085xt a b\u001bc", "1 ", PluginState.ENABLED)));
        platform.tasks().runAsync();
        assertEquals("Ne xt a b c v1  - Enabled\n", Files.readString(file));
    }

    @Test
    void aSchedulerThatThrowsFailsTheFutureInsteadOfTheCaller() {
        var tasks = new Tasks() {
            @Override
            public void main(Runnable r) {
                r.run();
            }

            @Override
            public void async(Runnable r) {
                throw new IllegalStateException("the plugin is disabled");
            }

            @Override
            public void asyncLater(Duration d, Runnable r) {
                r.run();
            }

            @Override
            public boolean onMain() {
                return false;
            }
        };
        var done = assertDoesNotThrow(() -> new DumpWriter(root.resolve("versions.txt"), tasks).write(List.of()));
        assertTrue(done.isCompletedExceptionally());
    }

    @Test
    void everyWriteHasATemporaryNameOfItsOwn() throws IOException {
        var platform = FakePlatform.server(root);
        var file = root.resolve("versions.txt");
        Files.createDirectory(root.resolve("versions.txt.tmp"));
        var done = new DumpWriter(file, platform.tasks()).write(List.of(plugin("A", "1", PluginState.ENABLED)));
        platform.tasks().runAsync();
        assertEquals(file, done.join());
        assertEquals("A v1 - Enabled\n", Files.readString(file));
    }
}
