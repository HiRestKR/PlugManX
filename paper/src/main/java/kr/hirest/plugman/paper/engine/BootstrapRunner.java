package kr.hirest.plugman.paper.engine;

import io.papermc.paper.plugin.entrypoint.dependency.DependencyContextHolder;
import kr.hirest.plugman.core.model.Step;
import kr.hirest.plugman.core.platform.StepRecorder;

import java.util.Objects;

/**
 * Load step 3: runs the bootstrapper of a paper plugin as the server does at start, but keeps the exception. The context
 * is put into the progress before the bootstrapper runs, so the engine finds its handlers after a failure; it is locked
 * against late registrations in either case. Main thread.
 */
final class BootstrapRunner {
    private final LoadServer server;

    BootstrapRunner(LoadServer server) {
        this.server = Objects.requireNonNull(server, "server");
    }

    /**
     * Does nothing without a bootstrapper.
     *
     * @throws Exception a missing dependency of the bootstrapper, or whatever it throws
     */
    void run(LoadProgress progress, StepRecorder rec) throws Exception {
        var providers = progress.contents().providers();
        var provider = providers.bootstrap();
        if (provider == null) return;
        var tree = server.bootstrapTree(providers);
        var missing = provider.validateDependencies(tree);
        if (!missing.isEmpty()) throw new MissingDependencies(missing);
        if (provider instanceof DependencyContextHolder holder) {
            holder.setContext(tree);
            server.groupsChanged();
        }
        var context = server.bootstrapContext(provider);
        progress.context(context);
        try (var code = rec.pluginCode(Step.LOAD, progress.id())) {
            provider.createInstance().bootstrap(context);
        } finally {
            context.lockLifecycleEventRegistration();
        }
    }
}
