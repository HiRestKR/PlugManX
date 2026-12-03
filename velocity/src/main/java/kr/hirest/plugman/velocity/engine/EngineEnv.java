package kr.hirest.plugman.velocity.engine;

import com.velocitypowered.api.event.proxy.ListenerBoundEvent;
import com.velocitypowered.api.proxy.ProxyServer;
import kr.hirest.plugman.core.model.MessageKey;
import kr.hirest.plugman.core.model.PluginId;
import kr.hirest.plugman.core.model.Reason;
import kr.hirest.plugman.core.platform.Tasks;
import kr.hirest.plugman.velocity.clean.CleanLog;
import kr.hirest.plugman.velocity.clean.Cleaners;
import kr.hirest.plugman.velocity.internals.VelocityInternals;
import kr.hirest.plugman.velocity.platform.LoadingPlugin;
import kr.hirest.plugman.velocity.platform.ProxyPhase;

import java.nio.file.Path;
import java.util.List;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Supplier;

/**
 * What the engine works with. Holds no plugin.
 *
 * @param plugins   the proxy's plugin folder; a plugin's data folder is {@code <plugins>/<id>}, also for a jar from elsewhere
 * @param endpoints the listeners that are bound now, as the events the proxy fired for them
 * @param phase     whether the proxy stops
 * @param loading   told which plugin is being loaded
 * @param text      turns a reason into plain text of the message catalogue
 * @param notes     gets what an operation has no field for, for the console ("still initialising", late passes); any thread
 * @param debug     prints the steps with their times when the config says so
 */
record EngineEnv(ProxyServer server, VelocityInternals internals, Cleaners cleaners, Tasks tasks, Path plugins,
                 Supplier<List<ListenerBoundEvent>> endpoints, Supplier<ProxyPhase> phase, LoadingPlugin loading, Function<Reason, String> text, Consumer<String> notes, DebugSteps debug, Timeouts timeouts) {
    /** The text of a problem. */
    String problem(EngineProblem problem, String... args) {
        return text.apply(problem.reason(args));
    }

    /** Writes what an operation has no field for. */
    void note(PluginId id, MessageKey key, Object... args) {
        notes.accept(prefix(id) + text.apply(Reason.of(key, args)));
    }

    /** Writes the residues of a step that has no field for them. */
    void note(PluginId id, CleanLog log) {
        for (var line : log.residues()) notes.accept(prefix(id) + line);
    }

    private static String prefix(PluginId id) {
        return id.equals(PluginId.OPERATION) ? "" : id.name() + ": ";
    }
}
