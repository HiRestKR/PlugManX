package kr.hirest.plugman.core.command;

import kr.hirest.plugman.core.testkit.FakePlugin;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The "file" line of {@code /plugman info}: a plugin that runs from the jar store shows the short name of the stored file.
 */
class InfoJarTest {
    static final String SHA = "12ab34cd" + "0123456789abcdef".repeat(3) + "01234567";

    @TempDir
    Path root;

    @AfterEach
    void closeCores() {
        CoreFixture.closeAll();
    }

    private Path jars() {
        return root.resolve("plugins").resolve("PlugManX").resolve("jars");
    }

    private CoreFixture start(FakePlugin... plugins) {
        var f = CoreFixture.server(root, FakePlugin.of("Plain"));
        for (var plugin : plugins) f.platform.runningFrom(plugin, jars().resolve(plugin.name().equals("Stored") ? SHA + ".jar" : "loads/1-2/" + SHA + "-0a1b2c3d.jar"));
        return f.start();
    }

    @Test
    void aStoredJarIsShownByTheStartOfItsHash() {
        var f = start(FakePlugin.of("Stored"));
        assertTrue(f.ask("info Stored").endsWith("파일: 되돌린 이전 파일 (12ab34cd….jar)"), f.ask("info Stored"));
    }

    @Test
    void aLoadCopyOfAStoredJarIsShownTheSame() {
        var f = start(FakePlugin.of("Copied"));
        assertTrue(f.ask("info Copied").endsWith("파일: 되돌린 이전 파일 (12ab34cd….jar)"), f.ask("info Copied"));
    }

    @Test
    void anOrdinaryJarKeepsItsPath() {
        var f = start();
        assertTrue(f.ask("info Plain").endsWith("파일: plugins/Plain.jar"), f.ask("info Plain"));
    }

    @Test
    void aFileOfAnotherNameInsideTheStoreFolderKeepsItsPath() {
        var f = CoreFixture.server(root);
        f.platform.runningFrom(FakePlugin.of("Odd"), jars().resolve("loads/1-2/Odd-0a1b2c3d.jar"));
        f.start();
        assertEquals("파일: plugins/PlugManX/jars/loads/1-2/Odd-0a1b2c3d.jar", f.ask("info Odd").lines().reduce((a, b) -> b).orElseThrow());
    }
}
