package kr.hirest.plugman.velocity.engine;

import kr.hirest.plugman.velocity.testkit.ProxyJar;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;

/** A fresh {@link EngineWorld} for each test; skipped without the proxy jar. */
abstract class EngineTest {
    @TempDir
    Path dir;
    EngineWorld world;

    @BeforeAll
    static void proxyJar() {
        ProxyJar.require();
    }

    @BeforeEach
    void freshWorld() throws Exception {
        world = new EngineWorld(Files.createDirectory(dir.resolve("plugins")));
    }

    @AfterEach
    void endWorld() throws Exception {
        world.close();
    }
}
