package kr.hirest.plugman.core.op;

import kr.hirest.plugman.core.model.MessageKey;
import kr.hirest.plugman.core.model.PluginId;
import kr.hirest.plugman.core.model.PluginKind;
import kr.hirest.plugman.core.model.Reason;
import kr.hirest.plugman.core.model.Step;
import kr.hirest.plugman.core.platform.PreparedJar;
import kr.hirest.plugman.core.store.StoredJar;

import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * PREPARE of one bundle, off the main thread: waits for the capture that TRACK of an earlier operation still owes for a
 * member (at most 30 s, never by blocking a thread), moves update files into plugins/ (K11), picks and verifies the
 * stored old jars, and has the engine prepare the new jars (and, for plugin.yml plugins, the old ones too, so that their
 * rollback needs no second async step). The first problem ends it, also one raised from outside (cancel, shutdown):
 * nothing more is asked of the engine then, and every jar that arrives later is discarded.
 */
final class BundlePrepare {
    private static final Duration CAPTURE_WAIT = Duration.ofSeconds(30);
    private final BundleState s;

    BundlePrepare(BundleState s) {
        this.s = s;
    }

    void run() {
        try {
            for (var id : s.plan.loadOrder()) {
                if (s.plan.jars().get(id) == null) {
                    s.problem(Reason.of(MessageKey.REFUSED_JAR_MISSING, id.name()));
                    return;
                }
            }
            var captures = s.run.captures();
            var owed = captures.of(s.members());
            if (owed.isDone()) {
                prepare();
                return;
            }
            var once = new AtomicBoolean();
            var tasks = s.env.platform().tasks();
            tasks.asyncLater(CAPTURE_WAIT, () -> {
                if (!once.compareAndSet(false, true)) return;
                for (var id : captures.owed(s.members())) {
                    s.unstored.add(id);
                    s.env.console().accept(Reason.of(MessageKey.STORE_SKIPPED, id.name(), s.text(MessageKey.REASON_NOT_CAPTURED)));
                }
                prepare();
            });
            owed.whenComplete((nothing, error) -> {
                if (!once.compareAndSet(false, true)) return;
                try {
                    tasks.async(this::prepare);
                } catch (Throwable t) {
                    s.problem(Reason.of(MessageKey.ERROR_INTERNAL, Fault.text(t)));
                }
            });
        } catch (Throwable t) {
            s.prepareDone = true;
            s.problem(Reason.of(MessageKey.ERROR_INTERNAL, Fault.text(t)));
        }
    }

    private void prepare() {
        try {
            if (s.hasProblem()) return;
            warmEngine();
            try {
                s.files.install(s.plan, s.loadedFrom);
            } catch (UpdateFiles.UpdateException e) {
                s.problem(Reason.of(MessageKey.REFUSED_UPDATE_FAILED, e.file().getFileName().toString(), e.getMessage()));
                return;
            }
            for (var id : s.plan.unloadOrder()) {
                if (s.hasProblem()) return;
                pick(id);
            }
            var current = s.files.current(s.plan.jars());
            for (var id : s.plan.loadOrder()) {
                if (s.hasProblem()) return;
                s.book.expect();
                prepare(current.get(id), null, new PreparedBook.Key(PreparedBook.Role.NEW, id), s.env.nanos().getAsLong());
            }
        } catch (Throwable t) {
            s.problem(Reason.of(MessageKey.ERROR_INTERNAL, Fault.text(t)));
        } finally {
            s.prepareDone = true;
            s.settleIfDone();
        }
    }

    /**
     * The engine may use the time before the main steps to make its code ready. It records its own failures; what leaks
     * out is a line on the console and changes nothing of the operation.
     */
    private void warmEngine() {
        try {
            s.env.platform().engine().warmBeforeMain();
        } catch (RuntimeException | LinkageError e) {
            s.env.console().accept(Reason.of(MessageKey.HOOK_FAILED, "warm", Fault.text(e)));
        }
    }

    private void pick(PluginId id) {
        if (s.unstored.contains(id)) return;
        try {
            for (var stored : s.env.store().running(id).stream().toList()) {
                if (!s.sources.take(id, stored)) s.damaged.add(id);
            }
        } catch (Throwable t) {
            s.damaged.add(id);
            s.hookFailed("store", t);
        }
    }

    /**
     * Asks for the old jar of a member, off the main thread. The book must already expect it.
     */
    void prepareOld(PluginId id, StoredJar source) {
        var key = new PreparedBook.Key(PreparedBook.Role.OLD, id);
        try {
            s.env.platform().tasks().async(() -> prepare(source.path(), source, key, s.env.nanos().getAsLong()));
        } catch (Throwable t) {
            arrived(key, null, t, 0);
        }
    }

    private void prepare(Path jar, StoredJar old, PreparedBook.Key key, long started) {
        CompletableFuture<PreparedJar> future;
        try {
            var options = key.role() == PreparedBook.Role.NEW ? s.plan.options() : s.plainOptions();
            future = s.env.platform().engine().prepare(s.copies.source(key, jar, old), options);
            if (future == null) future = CompletableFuture.failedFuture(new NullPointerException("prepare returned no future"));
        } catch (Throwable t) {
            future = CompletableFuture.failedFuture(t);
        }
        future.whenComplete((prepared, error) -> arrived(key, prepared, error, started));
    }

    /**
     * Any thread. The jar is booked before anything else can fail, so that it is always loaded or discarded (contract
     * rule 1) and nothing waits for it for ever.
     */
    private void arrived(PreparedBook.Key key, PreparedJar jar, Throwable error, long started) {
        Throwable broken = null;
        StoredJar old = null;
        try {
            if (started != 0) s.clock.async(Step.PREPARE, key.id(), s.env.nanos().getAsLong() - started);
            var source = s.sources.get(key.id());
            if (error == null && jar != null && key.role() == PreparedBook.Role.NEW && source != null && !s.hasProblem()
                && jar.descriptor().kind() == PluginKind.BUKKIT) old = source;
        } catch (Throwable t) {
            broken = t;
            old = null;
        }
        if (old != null) s.book.expect();
        var failed = error != null || jar == null;
        s.guard("copies", () -> {
            if (failed) s.copies.failed(key);
            else s.copies.arrived(key, jar);
        });
        if (!s.book.arrived(key, failed ? null : jar)) s.discardLater(List.of(jar));
        if (broken != null) {
            s.problem(Reason.of(MessageKey.ERROR_INTERNAL, Fault.text(broken)));
        } else if (failed && key.role() == PreparedBook.Role.NEW) {
            s.problem(Reason.of(MessageKey.REFUSED_PREPARE_FAILED, key.id().name(),
                Fault.text(error == null ? new NullPointerException("prepare returned no jar") : unwrap(error))));
        }
        if (old != null) prepareOld(key.id(), old);
        s.settleIfDone();
    }

    private static Throwable unwrap(Throwable error) {
        return error instanceof CompletionException && error.getCause() != null ? error.getCause() : error;
    }
}
