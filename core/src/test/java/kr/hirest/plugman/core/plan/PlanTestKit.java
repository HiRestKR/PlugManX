package kr.hirest.plugman.core.plan;

import kr.hirest.plugman.core.model.PluginId;
import kr.hirest.plugman.core.model.PluginInfo;
import kr.hirest.plugman.core.model.PluginKind;
import kr.hirest.plugman.core.model.PluginState;
import kr.hirest.plugman.core.testkit.FakePlatform;

import java.nio.file.Path;
import java.util.Arrays;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Small helpers for the tests of the plan package.
 */
final class PlanTestKit {
    private PlanTestKit() {
    }

    /**
     * A plugin for tests that need no server: only names, states and what it declares.
     */
    static final class Spec {
        private final String name;
        private PluginState state = PluginState.ENABLED;
        private boolean protectedPlugin;
        private Set<PluginId> required = Set.of();
        private Set<PluginId> optional = Set.of();
        private Set<PluginId> loadBefore = Set.of();
        private Set<String> provides = Set.of();

        private Spec(String name) {
            this.name = name;
        }

        Spec required(String... names) {
            required = idSet(names);
            return this;
        }

        Spec optional(String... names) {
            optional = idSet(names);
            return this;
        }

        Spec loadBefore(String... names) {
            loadBefore = idSet(names);
            return this;
        }

        Spec provides(String... names) {
            provides = new LinkedHashSet<>(Arrays.asList(names));
            return this;
        }

        Spec disabled() {
            state = PluginState.DISABLED;
            return this;
        }

        Spec protect() {
            protectedPlugin = true;
            return this;
        }

        PluginInfo info() {
            return new PluginInfo(new PluginId(name), "1.0", PluginKind.PAPER, state, protectedPlugin, List.of(), "",
                Path.of(name + ".jar"), required, optional, loadBefore, provides, List.of());
        }
    }

    static Spec spec(String name) {
        return new Spec(name);
    }

    static DependencyGraph graph(Spec... specs) {
        return DependencyGraph.of(Arrays.stream(specs).map(Spec::info).toList());
    }

    static PluginId id(String name) {
        return new PluginId(name);
    }

    static List<PluginId> ids(String... names) {
        return Arrays.stream(names).map(PluginId::new).toList();
    }

    static Set<PluginId> idSet(String... names) {
        return new LinkedHashSet<>(ids(names));
    }

    static List<String> names(Collection<PluginId> ids) {
        return ids.stream().map(PluginId::name).collect(Collectors.toList());
    }

    /**
     * The plugin list as the planner takes it: on the main thread.
     */
    static List<PluginInfo> snapshot(FakePlatform platform) throws Exception {
        return platform.tasks().callMain(() -> List.copyOf(platform.plugins()));
    }

    /**
     * Runs all queued tasks, then returns the result of a future that must be done by then.
     */
    static <T> T await(FakePlatform platform, CompletableFuture<T> future) throws Throwable {
        platform.tasks().runUntilIdle();
        assertTrue(future.isDone(), "the future is still open after all tasks ran");
        try {
            return future.get();
        } catch (ExecutionException e) {
            throw e.getCause();
        }
    }
}
