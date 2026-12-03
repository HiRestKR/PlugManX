package kr.hirest.plugman.velocity.engine;

import com.velocitypowered.api.proxy.ProxyServer;
import kr.hirest.plugman.core.model.Reason;
import kr.hirest.plugman.core.platform.Tasks;
import kr.hirest.plugman.velocity.clean.Cleaners;
import kr.hirest.plugman.velocity.internals.VelocityInternals;
import kr.hirest.plugman.velocity.platform.ClassIndex;
import kr.hirest.plugman.velocity.platform.LoadingPlugin;
import kr.hirest.plugman.velocity.platform.PlatformParts;
import kr.hirest.plugman.velocity.platform.PluginInfos;
import kr.hirest.plugman.velocity.platform.ProxyPhase;
import kr.hirest.plugman.velocity.platform.VelocityJarInspector;
import kr.hirest.plugman.velocity.platform.VelocityLinkage;
import kr.hirest.plugman.velocity.probe.DeepSearch;
import kr.hirest.plugman.velocity.probe.HolderText;
import kr.hirest.plugman.velocity.probe.HolderTexts;
import kr.hirest.plugman.velocity.tree.CommandTreeResender;

import java.nio.file.Path;
import java.util.Optional;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Supplier;

/** Makes the engine. Nothing may touch this class before the self-check passed: it links the proxy's internals. */
public final class EngineFactory {
    private EngineFactory() {
    }

    /**
     * Once per proxy, in the constructor of PlugManX: the packets that plugins register later must not be taken for the
     * proxy's.
     *
     * @param plugins the proxy's plugin folder, as the proxy names it
     * @param phase   whether the proxy stops; any thread
     * @param loading is told which plugin is being loaded
     * @param text    turns a reason into plain text; called when the engine works
     * @param notes   gets lines for the console; any thread
     * @param debug   whether every step is printed with its time, to {@code debugLines}
     */
    public static PlatformParts create(ProxyServer server, VelocityInternals internals, Tasks tasks, Path plugins, PluginInfos infos,
                                       ClassIndex index, Supplier<ProxyPhase> phase, LoadingPlugin loading,
                                       Function<Reason, String> text, Consumer<String> notes, BooleanSupplier debug, Consumer<String> debugLines) {
        var cleaners = Cleaners.create(internals, server);
        var env = new EngineEnv(server, internals, cleaners, tasks, plugins, new LiveEndpoints(server, internals), phase, loading, text, notes,
            new DebugSteps(debug, text, debugLines), Timeouts.standard());
        var linkage = new VelocityLinkage(server.getPluginManager(), internals.plugins(), index, tasks);
        var trees = CommandTreeResender.enabled() && CommandTreeResender.possible(internals)
            ? Optional.of(CommandTreeResender.create(internals, server, tasks, thrown -> notes.accept(PlainCause.text(thrown)))) : Optional.<CommandTreeResender>empty();
        var engine = new VelocityEngine(env, infos, index, linkage, new VelocityJarInspector(),
            trees.<CommandTrees>map(sender -> sender).orElse(CommandTrees.KEPT_BY_NOBODY));
        HolderText.catalogue(new HolderTexts(text));
        return new PlatformParts(engine, linkage, new VelocityLeakProbe(cleaners, DeepSearch.of(server, internals)::look),
            trees.map(CommandTreeResender::cache));
    }
}
