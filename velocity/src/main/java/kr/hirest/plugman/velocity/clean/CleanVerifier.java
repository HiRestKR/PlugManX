package kr.hirest.plugman.velocity.clean;

import kr.hirest.plugman.core.model.MessageKey;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Objects;
import java.time.Duration;
import java.util.function.IntSupplier;

/**
 * Recounts what the target may still have in the proxy after the cleaners ran. Whatever it finds it removes with the same
 * cleaner and counts like any other removal; what is still there after that is a residue ("what, how many, where"). The
 * plugin registries, the loader set, the executor pool, the caches, the commands, the listeners, the tasks, the permission
 * functions, the static leftovers and the JDBC drivers are checked, and a netty channel initializer of the target is reported (never removed); the packet registries are cleaned only for a forced
 * operation and otherwise only reported. Engine thread; may block as the cleaners do (the retired executor pool is
 * waited for at most one second; it is the pool that was taken away, not a thread name, that is asked).
 */
public final class CleanVerifier {
    /**
     * @param found        entries that were still there and were removed now
     * @param left         entries that could not be removed
     * @param registered   the plugin is still in a registry of the plugin manager
     * @param loaderListed the class loader is still in {@code PluginClassLoader.loaders}
     */
    public record Verified(int found, int left, boolean registered, boolean loaderListed) {
    }

    private static final long THREAD_WAIT_MILLIS = 1000;

    private final Cleaners cleaners;

    public CleanVerifier(Cleaners cleaners) {
        this.cleaners = Objects.requireNonNull(cleaners, "cleaners");
    }

    public Verified verify(CleanTarget target, boolean force, CleanLog log) {
        var c = cleaners;
        var totals = new int[2];
        var loader = target.loader();
        step(log, totals, target, MessageKey.CLEAN_COMMANDS, () -> c.commands().remaining(target), () -> c.commands().clean(target, log));
        step(log, totals, target, MessageKey.CLEAN_LISTENERS, () -> c.listeners().remaining(target), () -> c.listeners().clean(target, log));
        step(log, totals, target, MessageKey.CLEAN_EVENT_CACHES, () -> c.caches().remaining(loader, target.container()), () -> c.caches().purge(target, log));
        step(log, totals, target, MessageKey.CLEAN_TASKS, () -> c.tasks().remaining(target), () -> c.tasks().clean(target, log));
        step(log, totals, target, MessageKey.CLEAN_EXECUTORS, () -> c.executors().holdsOwnPool(target) ? 1 : 0, () -> c.executors().retire(target, log));
        step(log, totals, target, MessageKey.CLEAN_PERMISSION_FUNCTIONS, () -> c.permissions().remaining(loader), () -> c.permissions().clean(target, log));
        step(log, totals, target, MessageKey.CLEAN_STATIC_REFERENCES, () -> c.statics().remaining(loader), () -> c.statics().clean(target, log));
        log.guard(MessageKey.CLEAN_CHANNEL_INITIALIZERS, () -> totals[1] += c.initializers().report(target, log));
        if (force) step(log, totals, target, MessageKey.CLEAN_PACKETS, () -> c.packets().remaining(loader), () -> c.packets().clean(target, log));
        else log.guard(MessageKey.CLEAN_PACKETS, () -> {
            var left = c.packets().remaining(loader);
            if (left > 0) log.residue(MessageKey.RESIDUE_REMAINING, MessageKey.CLEAN_PACKETS, left, target.id());
        });
        log.guard(MessageKey.CLEAN_JDBC_DRIVERS, () -> totals[0] += c.jdbc().deregister(target, log));
        step(log, totals, target, MessageKey.CLEAN_PLUGIN_LIST, () -> c.registries().remaining(target), () -> c.registries().clean(target, log));
        step(log, totals, target, MessageKey.CLEAN_LOADERS, () -> listed(target) ? 1 : 0, () -> {
            c.internals().plugins().loaders().remove(loader);
            log.count(MessageKey.CLEAN_LOADERS, 1);
        });
        pool(target, log, totals);
        var registered = new boolean[2];
        log.guard(MessageKey.CLEAN_PLUGIN_LIST, () -> registered[0] = c.registries().remaining(target) > 0);
        log.guard(MessageKey.CLEAN_LOADERS, () -> registered[1] = listed(target));
        return new Verified(totals[0], totals[1], registered[0], registered[1]);
    }

    private boolean listed(CleanTarget target) {
        return cleaners.internals().plugins().loaders().contains(target.loader());
    }

    /** Counts, removes what is found, counts again; what remains is a residue. */
    private static void step(CleanLog log, int[] totals, CleanTarget target, MessageKey what, IntSupplier remaining, Runnable remove) {
        var before = new int[1];
        if (!log.guard(what, () -> before[0] = remaining.getAsInt()) || before[0] <= 0) return;
        totals[0] += before[0];
        log.guard(what, remove::run);
        var after = new int[1];
        log.guard(what, () -> after[0] = remaining.getAsInt());
        if (after[0] <= 0) return;
        totals[1] += after[0];
        log.residue(MessageKey.RESIDUE_REMAINING, what, after[0], target.id());
    }

    /** The retired pool needs a moment to end after {@code shutdown()}; ask it once, for at most a second. */
    private void pool(CleanTarget target, CleanLog log, int[] totals) {
        var running = new boolean[1];
        log.guard(MessageKey.CLEAN_EXECUTORS, () -> running[0] = cleaners.executors().stillRunning(target, Duration.ofMillis(THREAD_WAIT_MILLIS), log));
        if (running[0]) totals[1]++;
    }
}
