package kr.hirest.plugman.core.wire;

import kr.hirest.plugman.core.PlugManCore;
import kr.hirest.plugman.core.model.MessageKey;
import kr.hirest.plugman.core.model.PluginInfo;
import kr.hirest.plugman.core.model.PluginState;
import kr.hirest.plugman.core.model.Reason;
import kr.hirest.plugman.core.plan.PluginFiles;
import kr.hirest.plugman.core.platform.Platform;
import kr.hirest.plugman.core.report.Reports;
import kr.hirest.plugman.core.store.JarStamp;
import kr.hirest.plugman.core.store.JarStore;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

/**
 * What happens once after the start: the self-check line (main), then the jar store is read and pruned and an interrupted
 * update is settled (async), the
 * running plugins are listed (main), recorded and captured (async). {@link #ready} completes after the recording, also
 * when a step failed; the failed step is logged. An end in between stops the rest. A copy of all running jars may take long and is not waited for.
 */
record StartTasks(Platform platform, JarStore store, Runnable recoverUpdates, ReplacedJars replaced, PluginFiles files, Reports reports, Consumer<Reason> console,
                  CompletableFuture<Void> ready, BooleanSupplier closed, ReentrantLock writing) {
    private static final Logger LOG = LoggerFactory.getLogger(StartTasks.class);

    void start() {
        step(() -> platform.tasks().main(() -> step(this::selfCheck)));
        hop(() -> platform.tasks().async(() -> hop(() -> {
            if (over()) return;
            writes(store::start);
            writes(recoverUpdates);
            platform.tasks().main(() -> hop(() -> {
                if (over()) return;
                var plugins = List.copyOf(platform.plugins());
                var running = plugins.stream().filter(info -> info.state() == PluginState.ENABLED).toList();
                var listed = plugins.stream().map(PluginInfo::id).toList();
                platform.tasks().async(() -> hop(() -> {
                    files.noteLoaded(listed);
                    record(running);
                }));
            }));
        })));
    }

    /**
     * After the end nothing more is recorded, stored or pruned.
     */
    private boolean over() {
        return closed.getAsBoolean();
    }

    /**
     * The file on disk is only the running one when nothing was done to it since the plugin was loaded.
     */
    private boolean isRunningJar(PluginInfo info) {
        var loaded = platform.loadedAt(info.id());
        try {
            var stamp = JarStamp.read(info.jar());
            return !stamp.modified().toInstant().isAfter(loaded) && !stamp.changed().toInstant().isAfter(loaded);
        } catch (IOException e) {
            LOG.debug("The jar of {} cannot be read", info.id(), e);
            return false;
        }
    }

    /**
     * A step that writes into the jar store: the end waits a moment for it.
     */
    private void writes(Runnable job) {
        writing.lock();
        try {
            if (!over()) step(job);
        } finally {
            writing.unlock();
        }
    }

    /**
     * Waits for a step that is writing; after that none begins. Call it with {@code closed} set.
     */
    void awaitWriting(Duration limit) {
        try {
            if (writing.tryLock(limit.toNanos(), TimeUnit.NANOSECONDS)) writing.unlock();
            else LOG.warn("A copy into the jar store is still running");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private void selfCheck() {
        if (over()) return;
        var check = platform.selfCheck();
        if (!check.ok()) {
            console.accept(Reason.of(MessageKey.ERROR_SELF_CHECK, String.join(", ", check.missingRequired())));
            return;
        }
        console.accept(Reason.of(MessageKey.START_READY, PlugManCore.VERSION, check.verifiedAgainst()));
        if (!check.missingOptional().isEmpty())
            console.accept(Reason.of(MessageKey.START_OPTIONAL_MISSING, String.join(", ", check.missingOptional())));
    }

    private void record(List<PluginInfo> running) {
        var recorded = new ArrayList<PluginInfo>();
        for (var info : running) {
            if (over()) return;
            step(() -> {
                if (isRunningJar(info)) {
                    store.recordEnabled(info.id(), info.jar());
                    recorded.add(info);
                } else replaced.add(info.id());
            });
        }
        ready.complete(null);
        if (over()) return;
        step(reports::prune);
        step(files::scan);
        for (var info : recorded) {
            if (over()) return;
            writes(() -> store.captureRunning(info));
        }
    }

    /**
     * A step that the rest does not depend on.
     */
    private void step(Runnable job) {
        try {
            job.run();
        } catch (Throwable t) {
            failed(t);
        }
    }

    /**
     * A link of the chain: when it breaks, nothing more comes, so nobody may wait for it.
     */
    private void hop(Runnable job) {
        try {
            job.run();
        } catch (Throwable t) {
            failed(t);
            ready.complete(null);
        }
    }

    private void failed(Throwable t) {
        LOG.error("A start step failed", t);
        console.accept(Reason.of(MessageKey.ERROR_INTERNAL, t.toString()));
    }
}
