package kr.hirest.plugman.velocity.engine;

import com.velocitypowered.api.plugin.PluginContainer;
import kr.hirest.plugman.velocity.clean.CleanLog;
import kr.hirest.plugman.velocity.clean.CleanTarget;
import kr.hirest.plugman.velocity.clean.CommandOwner;

import java.util.ArrayList;
import java.util.List;

/**
 * The label guards that are still needed: those of the loads of this operation until it finishes, and those of plugins that
 * are still initialising. A plugin that is unloaded is forgotten by all of them. Engine thread.
 */
final class LabelGuards {
    private static final class Entry {
        private final LabelGuard guard;
        private PluginContainer container;
        private boolean initialising;

        private Entry(LabelGuard guard) {
            this.guard = guard;
        }
    }

    private final EngineEnv env;
    private final CommandOwner owner;
    private final List<Entry> open = new ArrayList<>();

    LabelGuards(EngineEnv env) {
        this.env = env;
        owner = new CommandOwner(env.internals());
    }

    LabelGuard open() {
        var server = env.server();
        var guard = new LabelGuard(env.internals().commands(), server.getCommandManager(), server.getPluginManager(), owner);
        open.add(new Entry(guard));
        return guard;
    }

    /** The load did not succeed. */
    void close(LabelGuard guard) {
        open.removeIf(entry -> entry.guard == guard);
    }

    /** The plugin is loaded; its guard is kept until the operation finishes, or until its init is over. */
    void loaded(LabelGuard guard, PluginContainer container, boolean initialising) {
        for (var entry : open) {
            if (entry.guard != guard) continue;
            entry.container = container;
            entry.initialising = initialising;
        }
    }

    /** Whether the plugin's init event is still running. */
    boolean initialising(PluginContainer container) {
        return open.stream().anyMatch(entry -> entry.container == container && entry.initialising);
    }

    /** The slow init of a plugin is over: a last look at its commands. */
    void initialised(PluginContainer container, CleanLog log) {
        for (var entry : List.copyOf(open)) {
            if (entry.container != container || !entry.initialising) continue;
            entry.guard.restore(CleanTarget.of(container), log);
            open.remove(entry);
        }
    }

    /** The operation is over: a last look at the commands of what it loaded. Plugins still initialising keep their guard. */
    void finish(CleanLog log) {
        for (var entry : List.copyOf(open)) {
            if (entry.initialising) continue;
            if (entry.container != null) entry.guard.restore(CleanTarget.of(entry.container), log);
            open.remove(entry);
        }
    }

    /** The plugin is being unloaded. */
    void forget(CleanTarget gone) {
        open.removeIf(entry -> entry.container == gone.container());
        open.forEach(entry -> entry.guard.forget(gone));
    }
}
