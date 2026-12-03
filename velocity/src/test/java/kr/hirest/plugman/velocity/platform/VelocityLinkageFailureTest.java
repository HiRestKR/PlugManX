package kr.hirest.plugman.velocity.platform;

import com.velocitypowered.api.plugin.PluginManager;
import kr.hirest.plugman.core.model.PluginId;
import kr.hirest.plugman.core.model.PluginInfo;
import kr.hirest.plugman.core.model.PluginKind;
import kr.hirest.plugman.core.model.PluginState;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;

/** Whatever goes wrong in the scan, also an error, completes the future exceptionally and never leaves it open. */
class VelocityLinkageFailureTest {
    private static final PluginInfo TARGET = new PluginInfo(new PluginId("t"), "1", PluginKind.VELOCITY, PluginState.ENABLED, false,
        List.of(), "", Path.of("t.jar"), Set.of(), Set.of(), Set.of(), Set.of(), List.of());

    private static PluginManager failing(Throwable error) {
        return (PluginManager) Proxy.newProxyInstance(VelocityLinkageFailureTest.class.getClassLoader(), new Class<?>[] {PluginManager.class}, (p, m, a) -> {
            throw error;
        });
    }

    @Test
    void anErrorInTheScanCompletesTheFutureExceptionally() throws Exception {
        var failures = new ArrayList<Throwable>();
        var tasks = new VelocityTasks(failures::add);
        var linkage = new VelocityLinkage(failing(new NoClassDefFoundError("gone")), null, new ClassIndex(), tasks);
        var future = linkage.users(TARGET, Path.of("t.jar"), List.of());
        var e = assertThrows(ExecutionException.class, () -> future.get(60, TimeUnit.SECONDS));
        assertInstanceOf(NoClassDefFoundError.class, e.getCause());
        tasks.close(Duration.ofSeconds(1));
        assertEquals(List.of(), failures);
    }

    @Test
    void closedTasksCompleteTheFutureExceptionally() throws Exception {
        var tasks = new VelocityTasks(thrown -> {
        });
        tasks.close(Duration.ofSeconds(1));
        var future = new VelocityLinkage(failing(new AssertionError()), null, new ClassIndex(), tasks).users(TARGET, Path.of("t.jar"), List.of());
        var e = assertThrows(ExecutionException.class, () -> future.get(60, TimeUnit.SECONDS));
        assertInstanceOf(IllegalStateException.class, e.getCause());
    }
}
