package kr.hirest.plugman.velocity.engine;

import com.velocitypowered.api.plugin.PluginContainer;
import com.velocitypowered.api.plugin.PluginManager;
import kr.hirest.plugman.core.model.Feature;
import kr.hirest.plugman.core.model.MessageKey;
import kr.hirest.plugman.core.model.Op;
import kr.hirest.plugman.core.model.PluginId;
import kr.hirest.plugman.core.model.PluginInfo;
import kr.hirest.plugman.core.model.PluginState;
import kr.hirest.plugman.core.model.Reason;
import kr.hirest.plugman.core.model.Step;
import kr.hirest.plugman.core.platform.EngineException;
import kr.hirest.plugman.core.platform.JarInspector;
import kr.hirest.plugman.core.platform.Left;
import kr.hirest.plugman.core.platform.Linkage;
import kr.hirest.plugman.core.platform.StepRecorder;
import kr.hirest.plugman.core.platform.UnloadTicket;
import kr.hirest.plugman.velocity.clean.CleanLog;
import kr.hirest.plugman.velocity.clean.CleanTarget;
import kr.hirest.plugman.velocity.clean.CleanVerifier.Verified;
import kr.hirest.plugman.velocity.platform.PluginInfos;

import java.lang.ref.WeakReference;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

/**
 * Unloads or disables a plugin (03-velocity-design section 2, 06-amendments B2, B3, B8 to B16). Until the first registration
 * is removed a problem leaves the plugin INTACT; after that every step runs, problems are residues, and only a plugin that is
 * still registered or whose loader is still listed is a failure. A plugin that is only remembered as DISABLED is forgotten.
 * Nothing of the plugin is kept, the loader only weakly. Engine thread.
 */
final class VelocityUnloader {
    private static final long LINKED_SECONDS = 2;
    private static final long NAMES_SECONDS = 2;

    private final EngineEnv env;
    private final PluginManager manager;
    private final PluginInfos infos;
    private final Linkage linkage;
    private final JarInspector inspector;
    private final ClassNames names;
    private final TargetedEvents events;
    private final Teardown teardown;
    private final LabelGuards guards;
    private final QuietWatch quiet;

    VelocityUnloader(EngineEnv env, PluginInfos infos, Linkage linkage, JarInspector inspector, ClassNames names, TargetedEvents events,
                     Teardown teardown, LabelGuards guards, QuietWatch quiet) {
        this.env = env;
        manager = env.server().getPluginManager();
        this.infos = infos;
        this.linkage = linkage;
        this.inspector = inspector;
        this.names = names;
        this.events = events;
        this.teardown = teardown;
        this.guards = guards;
        this.quiet = quiet;
    }

    UnloadTicket unload(PluginId id, StepRecorder rec) throws EngineException {
        var info = infos.find(id).orElseThrow(() -> intact(id, env.problem(EngineProblem.NOT_LISTED, id.name()), null));
        if (info.state() == PluginState.DISABLED) {
            infos.forget(id);
            return new UnloadTicket(info.id(), info.version(), info.jar(), List.of(), List.of(), List.of());
        }
        return takeDown(info, rec, false);
    }

    UnloadTicket disable(PluginId id, StepRecorder rec) throws EngineException {
        var info = infos.find(id).orElseThrow(() -> intact(id, env.problem(EngineProblem.NOT_LISTED, id.name()), null));
        if (info.state() == PluginState.DISABLED) throw intact(id, env.problem(EngineProblem.ALREADY_DISABLED, id.name()), null);
        return takeDown(info, rec, true);
    }

    private UnloadTicket takeDown(PluginInfo info, StepRecorder rec, boolean keepListed) throws EngineException {
        var id = info.id();
        var log = new CleanLog(env.text());
        CleanTarget target;
        Teardown.Mode mode;
        CompletableFuture<Set<String>> unique;
        try (var scope = rec.enter(Step.DISABLE, id)) {
            target = target(id);
            unique = names.unique(id, info.jar());
            try (var wait = rec.waiting(Step.DISABLE, id)) {
                stillLinked(info, log);
            }
            mode = mode(info, target, unique, log);
        } catch (EngineException e) {
            throw e;
        } catch (Throwable thrown) {
            throw intact(id, PlainCause.text(thrown), PlainCause.of(thrown));
        }
        guards.forget(target);
        var loader = target.weakLoader();
        var pool = env.internals().plugins().service(target.container());
        Verified verified;
        PlainCause defect = null;
        try {
            verified = teardown.run(target, mode, rec, log);
        } catch (Throwable thrown) {
            defect = PlainCause.of(thrown);
            verified = new Verified(0, 0, manager.getPlugin(id.name()).orElse(null) == target.container(),
                env.internals().plugins().loaders().contains(target.loader()));
        }
        quiet.watch(id, pool, unique);
        names.drop(id);
        if (verified.registered() || verified.loaderListed() || defect != null) throw notClean(info, loader, verified, defect, log);
        if (keepListed) infos.remember(info);
        return new UnloadTicket(id, info.version(), info.jar(), List.of(loader), log.counts(), log.residues());
    }

    private CleanTarget target(PluginId id) throws EngineException {
        var container = manager.getPlugin(id.name()).orElseThrow(() -> intact(id, env.problem(EngineProblem.NOT_LISTED, id.name()), null));
        var plugin = container.getInstance().filter(instance -> env.internals().plugins().isPluginLoader(instance.getClass().getClassLoader()));
        if (plugin.isEmpty()) throw intact(id, env.problem(EngineProblem.NOT_A_PLUGIN, id.name()), null);
        return CleanTarget.of(container);
    }

    /** A plugin that stays up and uses classes of this one keeps the loader alive; the planner decided that, so it is only said. */
    private void stillLinked(PluginInfo info, CleanLog log) {
        log.guard(MessageKey.CLEAN_LOADERS, () -> {
            var report = linkage.users(info, info.jar(), infos.all()).get(LINKED_SECONDS, TimeUnit.SECONDS);
            for (var user : report.users().keySet()) log.residue(MessageKey.RESIDUE_STILL_LINKED, user.name());
        });
    }

    private Teardown.Mode mode(PluginInfo info, CleanTarget target, CompletableFuture<Set<String>> unique, CleanLog log) {
        var handles = env.internals().events();
        var container = target.container();
        var loginPath = LoginPath.in(handles, env.server().getEventManager(), container);
        var lifecycle = lifecycle(container, target.instance());
        return new Teardown.Mode(packets(info, target, log), lifecycle, true, loginPath, () -> unique.completeOnTimeout(Set.of(), NAMES_SECONDS, TimeUnit.SECONDS).join(), true);
    }

    /** The main instance of a plugin that is still initialising is not registered; its shutdown handlers are its own all the same. */
    private Teardown.Lifecycle lifecycle(PluginContainer container, Object instance) {
        if (guards.initialising(container)) env.internals().events().registerInternally(env.server().getEventManager(), container, instance);
        return Teardown.Lifecycle.of(events, container);
    }

    /**
     * The packet registries are changed only for a forced operation, and the engine is not told: a plugin whose jar shows its
     * use of them came this far only with {@code --force} (rule 16). One that hid it is reported by the verifier.
     */
    private boolean packets(PluginInfo info, CleanTarget target, CleanLog log) {
        var forced = new boolean[1];
        log.guard(MessageKey.CLEAN_PACKETS, () -> forced[0] = env.cleaners().packets().remaining(target.loader()) > 0
            && inspector.inspect(info.jar(), Op.UNLOAD, Optional.of(info)).stream().anyMatch(finding -> finding.feature() == Feature.PACKET_REGISTRY));
        return forced[0];
    }

    /** Counts are in the ticket, residues in the exception: core adds both up. */
    private EngineException notClean(PluginInfo info, WeakReference<ClassLoader> loader, Verified verified, PlainCause defect, CleanLog log) {
        var left = verified.registered() ? Left.DISABLED_LISTED : Left.REMOVED;
        var message = defect != null ? PlainCause.text(defect)
            : verified.registered() ? env.text().apply(Reason.of(MessageKey.FAILURE_STILL_LISTED, info.id().name()))
            : env.problem(EngineProblem.LOADER_STAYS, info.id().name());
        var ticket = new UnloadTicket(info.id(), info.version(), info.jar(), List.of(loader), log.counts(), List.of());
        return new EngineException(Step.VERIFY_CLEAN, info.id(), left, Optional.of(ticket), log.residues(), message, defect);
    }

    private static EngineException intact(PluginId id, String message, PlainCause cause) {
        return new EngineException(Step.PLAN, id, Left.INTACT, Optional.empty(), List.of(), message, cause);
    }
}
