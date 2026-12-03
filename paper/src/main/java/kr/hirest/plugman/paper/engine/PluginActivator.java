package kr.hirest.plugman.paper.engine;

import io.papermc.paper.plugin.entrypoint.dependency.DependencyContextHolder;
import kr.hirest.plugman.core.model.MessageKey;
import kr.hirest.plugman.core.model.OpOptions;
import kr.hirest.plugman.core.model.Reason;
import kr.hirest.plugman.core.model.Step;
import kr.hirest.plugman.core.platform.StepRecorder;
import org.bukkit.permissions.Permission;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;
import java.util.logging.Level;

/**
 * Design section 3, load steps 1 to 16, as a fixed list of named points, run in one go or in two phases (K30). Before the first point that changes anything
 * it asks whether the name is free and the dependencies are there. It stops at the first Throwable, whatever it is, with
 * a {@link LoadFailure} and cleans nothing: the {@link LoadProgress} says what exists, and the engine undoes it. Main
 * thread, inside one task.
 */
final class PluginActivator {
    private interface Body {
        void run(LoadProgress progress, OpOptions options, StepRecorder rec) throws Exception;
    }

    private record Point(String name, Step step, boolean touches, Body body) {
    }

    /** The enable-window bookkeeping. */
    interface Windows {
        /** Takes the baseline: what is registered now is nobody's. */
        void baseline(Collection<Permission> permissions, Collection<?> recipes);

        /** What a plugin registered in the first phase of its load is its own. */
        void begun(String plugin, Collection<Permission> permissions, Collection<?> recipes);
    }

    /** The first phase ends before this point. */
    private static final String SECOND = "enable";

    /** A point that stops with a finished message. */
    private static final class Stop extends Exception {
        private final transient PlainCause known;

        private Stop(String message, PlainCause known) {
            super(message);
            this.known = known;
        }
    }

    private final LoadServer server;
    private final LoadCommands commands;
    private final ProviderBuilder builder;
    private final LoaderFinder finder;
    private final BootstrapFeatures features;
    private final EnableMark mark;
    private final Windows windows;
    private final Function<Reason, String> text;
    private final EngineProblem.Texts texts;
    private final StepTrace trace;
    private final List<Point> points;
    private final List<Point> first;
    private final List<Point> second;

    /**
     * @param text turns a reason into the finished line
     */
    PluginActivator(LoadServer server, LoadCommands commands, ProviderBuilder builder, LoaderFinder finder, BootstrapFeatures features,
                    EnableMark mark, Windows windows, Function<Reason, String> text, EngineProblem.Texts texts,
                    StepTrace trace) {
        this.server = Objects.requireNonNull(server, "server");
        this.commands = Objects.requireNonNull(commands, "commands");
        this.builder = Objects.requireNonNull(builder, "builder");
        this.finder = Objects.requireNonNull(finder, "finder");
        this.features = Objects.requireNonNull(features, "features");
        this.mark = Objects.requireNonNull(mark, "mark");
        this.windows = Objects.requireNonNull(windows, "windows");
        this.text = Objects.requireNonNull(text, "text");
        this.texts = Objects.requireNonNull(texts, "texts");
        this.trace = Objects.requireNonNull(trace, "trace");
        var bootstrap = new BootstrapRunner(server);
        points = List.of(
            new Point("name", Step.LOAD, false, this::name),
            new Point("dependencies", Step.LOAD, false, this::dependencies),
            new Point("marks", Step.LOAD, true, this::marks),
            new Point("providers", Step.LOAD, true, this::providers),
            new Point("bootstrap", Step.LOAD, true, (p, o, rec) -> bootstrap.run(p, rec)),
            new Point("features", Step.LOAD, true, this::checkFeatures),
            new Point("tree", Step.LOAD, true, this::tree),
            new Point("instance", Step.LOAD, true, this::instance),
            new Point("list", Step.LOAD, true, (p, o, rec) -> this.server.list(p.plugin())),
            new Point("commands-bootstrap", Step.COMMANDS, true, this::bootstrapCommands),
            new Point("on-load", Step.LOAD, true, this::onLoad),
            new Point("permissions", Step.LOAD, true, this::permissions),
            new Point("enable", Step.ENABLE, true, this::enable),
            new Point("commands-plugin", Step.COMMANDS, true, (p, o, rec) -> p.commands().fire(p.plugin(), target(p))),
            new Point("precedence", Step.COMMANDS, true, (p, o, rec) -> p.displaced().addAll(p.commands().apply(target(p)))),
            new Point("server-load", Step.ENABLE, true, this::serverLoad),
            new Point("block-flag", Step.ENABLE, true, (p, o, rec) -> this.server.recomputeBlockFlag()));
        var at = pointNames().indexOf(SECOND);
        first = new ArrayList<>(points.subList(0, at));
        first.add(new Point("commands-pause", Step.COMMANDS, true, (p, o, rec) -> p.commands().pause(target(p))));
        first.add(new Point("pause", Step.LOAD, true, this::pause));
        second = new ArrayList<>(List.of(
            new Point("dependencies-enabled", Step.ENABLE, true, this::dependencies),
            new Point("marks-again", Step.ENABLE, true, this::marksAgain),
            new Point("commands-resume", Step.COMMANDS, true, (p, o, rec) -> p.commands().resume(target(p)))));
        second.addAll(points.subList(at, points.size()));
    }

    /** The names of the points, in order. */
    List<String> pointNames() {
        return points.stream().map(Point::name).toList();
    }

    /**
     * @throws LoadFailure at the first point that fails; the progress stays with the caller
     */
    void activate(LoadProgress progress, OpOptions options, StepRecorder rec) throws LoadFailure {
        run(points, progress, options, rec);
    }

    /**
     * The points before the enable.
     *
     * @param peers the instances that are begun; a required plugin may be one of them
     */
    void begin(LoadProgress progress, OpOptions options, Set<Object> peers, StepRecorder rec) throws LoadFailure {
        progress.peers(peers);
        run(first, progress, options, rec);
    }

    /** The points from the enable on, after {@link #begin}. Required plugins must be enabled by now. */
    void complete(LoadProgress progress, OpOptions options, StepRecorder rec) throws LoadFailure {
        run(second, progress, options, rec);
    }

    private void run(List<Point> phase, LoadProgress progress, OpOptions options, StepRecorder rec) throws LoadFailure {
        for (var point : phase) {
            if (point.touches) progress.touch();
            try (var scope = rec.enter(point.step, progress.id()); var time = trace.enter(point.step, point.name, progress.id())) {
                point.body.run(progress, options, rec);
            } catch (Throwable thrown) {
                throw failure(point, progress, thrown);
            }
        }
    }

    private LoadFailure failure(Point point, LoadProgress progress, Throwable thrown) {
        return switch (thrown) {
            case Stop stop -> new LoadFailure(point.step, point.name, stop.getMessage(), stop.known);
            case LoadRefused refused -> new LoadFailure(point.step, point.name, refused.getMessage(), null, refused.residues());
            case MissingDependencies missing -> new LoadFailure(point.step, point.name,
                text.apply(Reason.of(MessageKey.FAILURE_MISSING_DEPENDENCY, progress.id().name(), missing.getMessage())), null);
            default -> new LoadFailure(point.step, point.name, PlainCause.text(thrown), PlainCause.of(thrown));
        };
    }

    private TargetRef target(LoadProgress progress) {
        return progress.target(finder);
    }

    /** The planner's rule again: two plugins may provide the same name, but nobody may provide the name of another. */
    private void name(LoadProgress p, OpOptions o, StepRecorder rec) throws Stop {
        if (server.plugin(p.contents().meta().getName()) != null) throw taken(p.id().name());
        for (var provided : p.provides()) {
            var other = server.plugin(provided);
            if (other != null && other.getName().equalsIgnoreCase(provided)) throw taken(provided);
        }
    }

    private Stop taken(String name) {
        return new Stop(text.apply(Reason.of(MessageKey.FAILURE_NAME_TAKEN, name)), null);
    }

    /** Asked of the descriptor, because an open class loader has no provider yet. */
    private void dependencies(LoadProgress p, OpOptions o, StepRecorder rec) throws MissingDependencies {
        var missing = new ArrayList<String>();
        for (var needed : p.required()) {
            var other = server.plugin(needed.name());
            if (other == null || !other.isEnabled() && !p.peer(other)) missing.add(needed.name());
        }
        if (!missing.isEmpty()) throw new MissingDependencies(missing);
    }

    private void marks(LoadProgress p, OpOptions o, StepRecorder rec) {
        var permissions = server.permissions();
        var recipes = server.recipes();
        windows.baseline(permissions, recipes);
        p.mark(permissions, recipes, server.recipeTable(), server.enabledPlugins());
        p.commands(commands.begin(p.id(), rec));
    }

    private void pause(LoadProgress p, OpOptions o, StepRecorder rec) {
        p.pause(server.permissions(), server.recipes(), server.recipeTable(), server.enabledPlugins());
        windows.begun(p.contents().meta().getName(), p.begunPermissions(), p.begunRecipes());
    }

    /** What others registered since the first phase is theirs. */
    private void marksAgain(LoadProgress p, OpOptions o, StepRecorder rec) {
        var permissions = server.permissions();
        var recipes = server.recipes();
        windows.baseline(permissions, recipes);
        p.resume(permissions, recipes, server.recipeTable(), server.enabledPlugins());
    }

    /** For an open class loader the plugin's PluginLoader runs here once more, after its prewarm: timed as plugin code. */
    private void providers(LoadProgress p, OpOptions o, StepRecorder rec) throws Exception {
        if (p.contents().providers() == null) {
            try (var code = rec.pluginCode(Step.LOAD, p.id())) {
                p.contents(p.contents().built(builder));
            }
        }
        server.register(p.contents().providers());
    }

    private void checkFeatures(LoadProgress p, OpOptions o, StepRecorder rec) throws Exception {
        if (p.context() != null) p.notApplied().addAll(features.check(p.context(), p.id(), o));
    }

    private void tree(LoadProgress p, OpOptions o, StepRecorder rec) throws MissingDependencies {
        server.addToTree(p.contents().meta());
        var missing = p.contents().providers().plugin().validateDependencies(server.tree());
        if (!missing.isEmpty()) throw new MissingDependencies(missing);
    }

    private void instance(LoadProgress p, OpOptions o, StepRecorder rec) {
        var provider = p.contents().providers().plugin();
        if (provider instanceof DependencyContextHolder holder) {
            holder.setContext(server.tree());
            server.groupsChanged();
        }
        try (var code = rec.pluginCode(Step.LOAD, p.id())) {
            p.plugin(provider.createInstance());
        }
    }

    private void bootstrapCommands(LoadProgress p, OpOptions o, StepRecorder rec) {
        if (p.context() != null) p.commands().fire(p.context(), target(p));
    }

    /** Unlike at start, an exception here fails the load. */
    private void onLoad(LoadProgress p, OpOptions o, StepRecorder rec) {
        p.plugin().getLogger().info("Loading server plugin " + p.contents().meta().getDisplayName());
        try (var code = rec.pluginCode(Step.LOAD, p.id())) {
            p.plugin().onLoad();
        }
    }

    private void permissions(LoadProgress p, OpOptions o, StepRecorder rec) {
        var fresh = new ArrayList<Permission>();
        for (var permission : p.contents().meta().getPermissions()) {
            if (server.permission(permission.getName()) == null) {
                fresh.add(permission);
            } else {
                server.logger().warning("Plugin " + p.contents().meta().getDisplayName() + " tried to register permission '"
                    + permission.getName() + "' but it's already registered");
            }
        }
        server.addPermissions(fresh);
    }

    private void enable(LoadProgress p, OpOptions o, StepRecorder rec) throws Stop {
        try (var capture = EnableFailureCapture.open(server.logger(), p.contents().meta().getDisplayName())) {
            var code = new OnceScope(rec.pluginCode(Step.ENABLE, p.id()));
            try (var watch = mark.onEnabled(p.plugin(), code::close)) {
                server.enable(p.plugin());
            } finally {
                code.close();
            }
            if (p.plugin().isEnabled()) return;
            var cause = capture.cause().orElse(null);
            throw new Stop(cause == null ? texts.apply(EngineProblem.DISABLED_ITSELF, List.of()) : PlainCause.text(cause), cause);
        }
    }

    /** Only the new instance gets the event; what a listener throws is logged, as the server does, and is no failure. */
    private void serverLoad(LoadProgress p, OpOptions o, StepRecorder rec) {
        var event = server.serverLoadEvent();
        for (var listener : server.serverLoadListeners()) {
            if (listener.getPlugin() != p.plugin()) continue;
            try (var code = rec.pluginCode(Step.ENABLE, p.id())) {
                listener.callEvent(event);
            } catch (Throwable thrown) {
                server.logger().log(Level.SEVERE, "Could not pass event ServerLoadEvent to " + p.contents().meta().getDisplayName(), thrown);
            }
        }
    }
}
