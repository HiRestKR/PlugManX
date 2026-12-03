package kr.hirest.plugman.velocity.clean;

import kr.hirest.plugman.velocity.testkit.ProxyJar;
import kr.hirest.plugman.velocity.testkit.ProxyWorld;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;

/** A fresh {@link ProxyWorld} for each test; skipped without the proxy jar. */
abstract class CleanerTest {
    ProxyWorld world;

    @BeforeAll
    static void proxyJar() {
        ProxyJar.require();
    }

    @BeforeEach
    void freshProxy() throws Exception {
        world = ProxyWorld.create();
    }

    @AfterEach
    void endProxy() throws Exception {
        world.close();
    }

    static CleanTarget target(ProxyWorld.Loaded plugin) {
        return CleanTarget.of(plugin.container());
    }
}
