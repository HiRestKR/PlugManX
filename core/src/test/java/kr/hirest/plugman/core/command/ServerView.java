package kr.hirest.plugman.core.command;

import kr.hirest.plugman.core.model.PluginId;
import kr.hirest.plugman.core.platform.Platform;
import kr.hirest.plugman.core.platform.Tasks;
import kr.hirest.plugman.core.testkit.FakePlatform;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * The fake server as core sees it, with what the fake cannot do: plugins that were loaded after their jars were written
 * (the fake's clock stands before any real file), and the schedulers of a plugin that is being disabled.
 */
public final class ServerView {
    private static final Instant AFTER_EVERY_FILE = Instant.parse("2100-01-01T00:00:00Z");

    public final Map<PluginId, Instant> loadedAt = new ConcurrentHashMap<>();
    /**
     * As in onDisable: the thread is the main one, but not inside a task, and no task is taken any more.
     */
    public volatile boolean disabling;
    public volatile boolean asyncRefused;
    public volatile boolean laterRefused;
    public final Platform platform;

    ServerView(FakePlatform real) {
        var tasks = new Tasks() {
            @Override
            public void main(Runnable r) {
                refuseIf(disabling);
                real.tasks().main(r);
            }

            @Override
            public void async(Runnable r) {
                refuseIf(disabling || asyncRefused);
                real.tasks().async(r);
            }

            @Override
            public void asyncLater(Duration d, Runnable r) {
                refuseIf(disabling || laterRefused);
                real.tasks().asyncLater(d, r);
            }

            @Override
            public boolean onMain() {
                return !disabling && real.tasks().onMain();
            }
        };
        platform = (Platform) Proxy.newProxyInstance(getClass().getClassLoader(), new Class<?>[]{Platform.class}, (proxy, method, args) -> {
            switch (method.getName()) {
                case "tasks" -> {
                    return tasks;
                }
                case "loadedAt" -> {
                    return loadedAt.getOrDefault((PluginId) args[0], AFTER_EVERY_FILE);
                }
                default -> {
                    try {
                        return method.invoke(real, args);
                    } catch (InvocationTargetException e) {
                        throw e.getCause();
                    }
                }
            }
        });
    }

    private static void refuseIf(boolean refused) {
        if (refused) throw new IllegalStateException("the plugin is disabled");
    }
}
