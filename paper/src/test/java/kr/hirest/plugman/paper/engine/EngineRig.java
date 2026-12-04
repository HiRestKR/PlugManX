package kr.hirest.plugman.paper.engine;

import kr.hirest.plugman.core.model.CleanCount;
import kr.hirest.plugman.core.model.MessageKey;
import kr.hirest.plugman.core.model.PluginId;
import kr.hirest.plugman.core.model.Reason;
import kr.hirest.plugman.core.model.Step;
import kr.hirest.plugman.core.platform.Scope;
import kr.hirest.plugman.core.platform.StepRecorder;
import kr.hirest.plugman.core.platform.Tasks;
import kr.hirest.plugman.paper.clean.CleanRun;
import kr.hirest.plugman.paper.clean.CleanStep;
import kr.hirest.plugman.paper.clean.QuietCheck;
import kr.hirest.plugman.paper.testkit.FakePlugins;
import kr.hirest.plugman.paper.testkit.IsolatedLoader;
import kr.hirest.plugman.paper.testkit.Marker;
import org.bukkit.plugin.Plugin;

import java.io.IOException;
import java.lang.ref.WeakReference;
import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.jar.JarFile;
import java.util.logging.Logger;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/** The engine on recording fakes: the server, the cleaning steps, the commands, the tasks and, for loads, a {@link LoadRig}. */
final class EngineRig implements Tasks, EngineServer, CleanSteps, OperationCommands, StepRecorder {
    static final PluginId ID = new PluginId("Target");

    final List<String> log = new ArrayList<>();
    final List<String> problems = new ArrayList<>();
    final List<CleanCount> counted = new ArrayList<>();
    final List<Runnable> queued = new ArrayList<>();
    final List<Plugin> plugins = new ArrayList<>();
    final List<Reason> left = new ArrayList<>();
    final List<Mode> modes = new ArrayList<>();
    final Map<Object, Boolean> busy = new LinkedHashMap<>();
    final LoadRig load;
    final EnableMark mark;
    final List<String> enabled = new ArrayList<>();
    private final List<JarFile> jars = new ArrayList<>();
    boolean main = true;
    StepTrace trace = StepTrace.OFF;
    final List<Path> running = new ArrayList<>();
    String failStep = "";
    boolean entryStays;
    boolean tasksClosed;
    boolean prunePending;
    int pruneRounds;
    boolean serverLeavesEnabled;
    /** The line that throws, and what. */
    String failAt;
    Throwable failure = new IllegalStateException("boom");
    Optional<DataReloader> data = Optional.empty();
    private final Deque<String> scopes = new ArrayDeque<>();
    final List<Boolean> quietAnswers = new ArrayList<>();
    final OperationState state = new OperationState(this::beginOperation, snapshot -> {
        line("asked quiet");
        return quietAnswers.isEmpty() || quietAnswers.removeFirst();
    });
    final LoadTimes times = new LoadTimes(Clock.fixed(Instant.EPOCH.plusSeconds(50), ZoneOffset.UTC), Instant.EPOCH);

    EngineRig() {
        this(false);
    }

    EngineRig(boolean bootstrapper) {
        load = new LoadRig(bootstrapper);
        mark = load.mark;
    }

    PluginEngine engine() {
        return engine(ReloadWarm.off());
    }

    PluginEngine engine(ReloadWarm warm) {
        EngineProblem.Texts texts = EngineProblem::english;
        java.util.function.Function<Reason, String> text = reason -> reason.key().path() + reason.args();
        var builder = new ProviderBuilder(parent -> null, List::of, loader -> {
        });
        var unloader = new Unloader(this, this, mark, text, texts, trace);
        var finish = new OperationFinish(this, this, this, text, texts, problems::add, trace);
        var preparer = new JarPreparer(builder, new Prewarm(d -> null), texts);
        return new PluginEngine(this, preparer, builder, load.activator(trace), unloader, finish, state,
            new PluginEngine.Parts(this, new LoaderFinder(loader -> null, List::of), times, data,
                (id, jar, classes, loaders) -> line("listener " + classes), texts, text, problems::add, trace), warm);
    }

    /** A listed plugin; its instance says whether it is enabled. */
    Plugin plugin(boolean on) {
        var meta = FakePlugins.meta("Target");
        var held = new Plugin[1];
        held[0] = (Plugin) Proxy.newProxyInstance(EngineRig.class.getClassLoader(), new Class<?>[]{Plugin.class}, (proxy, method, args) -> switch (method.getName()) {
            case "getName" -> "Target";
            case "getPluginMeta" -> LoadRig.withVersion(meta);
            case "isEnabled" -> on && !enabled.contains("off " + System.identityHashCode(proxy));
            case "hashCode" -> 1;
            case "equals" -> args[0] instanceof Plugin;
            case "toString" -> "Target";
            default -> throw new UnsupportedOperationException(method.toString());
        });
        plugins.add(held[0]);
        return held[0];
    }

    /** A jar that is ready; the load then runs on the {@link LoadRig}. */
    PaperPreparedJar prepared(Path folder) throws IOException {
        var file = folder.resolve("target.jar");
        if (!Files.exists(file)) {
            try (var zip = new ZipOutputStream(Files.newOutputStream(file))) {
                zip.putNextEntry(new ZipEntry("a.txt"));
            }
        }
        var progress = load.progress();
        var c = progress.contents();
        var open = new JarFile(file.toFile());
        jars.add(open);
        return new PaperPreparedJar(file, load.descriptor(), new PaperPreparedJar.Contents(c.type(), file, open, c.meta(), c.providers(), c.classNames()));
    }

    /** On a server the loader of the plugin would close them. */
    void closeJars() throws IOException {
        for (var jar : jars) jar.close();
    }

    List<JarFile> jars() {
        return jars;
    }

    boolean balanced() {
        return scopes.isEmpty() && load.balanced();
    }

    void tick() {
        var now = List.copyOf(queued);
        queued.clear();
        now.forEach(Runnable::run);
    }

    void line(String text) {
        log.add(text);
        if (text.equals(failAt)) sneaky(failure);
    }

    @SuppressWarnings("unchecked")
    private static <T extends Throwable> void sneaky(Throwable thrown) throws T {
        throw (T) thrown;
    }

    // ---- tasks ----

    @Override
    public void main(Runnable r) {
        if (tasksClosed) throw new IllegalStateException("closed");
        queued.add(r);
    }

    @Override
    public void async(Runnable r) {
        throw new AssertionError("the engine starts no async work");
    }

    @Override
    public void asyncLater(Duration d, Runnable r) {
        throw new AssertionError("the engine starts no async work");
    }

    @Override
    public boolean onMain() {
        return main;
    }

    // ---- server ----

    @Override
    public Plugin find(PluginId id) {
        line("find");
        for (var plugin : plugins) if (new PluginId(plugin.getName()).equals(id)) return plugin;
        return null;
    }

    @Override
    public boolean listed(Plugin plugin) {
        for (var listed : plugins) if (listed == plugin) return true;
        return false;
    }

    @Override
    public Path jar(Plugin plugin) {
        return Path.of("running.jar");
    }

    @Override
    public java.util.Collection<Path> runningJars() {
        return running;
    }

    @Override
    public void disable(Plugin plugin) {
        line("other disable listeners");
        mark.disabling(plugin);
        line("onDisable");
        if (!serverLeavesEnabled) enabled.add("off " + System.identityHashCode(plugin));
    }

    @Override
    public void disableDirectly(Plugin plugin) {
        enabled.add("off " + System.identityHashCode(plugin));
        line("direct onDisable");
    }

    @Override
    public void recalculatePermissions() {
        line("recalculate");
    }

    @Override
    public void releaseScheduler() {
        line("release-scheduler");
    }

    @Override
    public void refreshRecipes() {
        line("recipes");
    }

    // ---- steps ----

    private CleanStep step(String name, boolean fatal, MessageKey counts, Runnable body) {
        return new CleanStep() {
            @Override
            public String name() {
                return name;
            }

            @Override
            public boolean fatal() {
                return fatal;
            }

            @Override
            public void run(CleanRun run) {
                line(name);
                body.run();
                if (counts != null) run.count(counts, 1);
            }
        };
    }

    @Override
    public Work begin(PluginId id, TargetRef target, Mode mode, LoadProgress failed) {
        line("begin " + mode);
        modes.add(mode);
        return new Work() {
            @Override
            public List<CleanStep> before() {
                return List.of(step("ui", false, null, () -> {
                }));
            }

            @Override
            public List<CleanStep> after() {
                return List.of(
                    step("permissions", false, MessageKey.CLEAN_PERMISSIONS, () -> {
                    }),
                    step("plugin-list", true, MessageKey.CLEAN_PLUGIN_LIST, () -> {
                        if (failStep.equals("plugin-list")) throw new IllegalStateException("list");
                        if (!mode.keepsEntry() && !entryStays) plugins.removeIf(p -> p == target.plugin());
                    }),
                    step("providers", true, null, () -> {
                        if (failStep.equals("providers")) throw new IllegalStateException("providers");
                    }),
                    step("commands", true, null, () -> {
                        if (failStep.equals("commands")) throw new IllegalStateException("commands");
                    }),
                    step("loaders", false, MessageKey.CLEAN_LOADERS, () -> {
                    }));
            }

            @Override
            public List<WeakReference<ClassLoader>> closed() {
                return List.of(new WeakReference<>(LOADER));
            }

            @Override
            public List<CleanStep> finish() {
                return List.of(step("hidden", false, MessageKey.CLEAN_HIDDEN_ENTITIES, () -> {
                }));
            }

            @Override
            public boolean prunePending() {
                return prunePending;
            }

            @Override
            public boolean prune() {
                line("prune");
                return pruneRounds-- > 0;
            }

            @Override
            public int sweep() {
                line("sweep");
                return 0;
            }
        };
    }

    static final ClassLoader LOADER = new IsolatedLoader(Marker.class);

    @Override
    public List<Reason> left(TargetRef target, Mode mode) {
        line("verify");
        return left;
    }

    // ---- commands ----

    @Override
    public void beginOperation() {
        line("begin operation");
    }

    @Override
    public Gone unload(TargetRef target) {
        throw new AssertionError("only the live steps call it");
    }

    @Override
    public Gone prune(TargetRef target) {
        throw new AssertionError("only the live steps call it");
    }

    @Override
    public void settle() {
        line("settle");
    }

    @Override
    public Resent resend() {
        line("resend");
        return new Resent(7, 2);
    }

    @Override
    public void endOperation() {
        line("end operation");
    }

    // ---- recorder ----

    @Override
    public Scope enter(Step s, PluginId id) {
        return open(String.valueOf(s));
    }

    @Override
    public Scope waiting(Step s, PluginId id) {
        throw new UnsupportedOperationException("the server engines never wait");
    }

    @Override
    public Scope pluginCode(Step s, PluginId id) {
        return open(s + " code");
    }

    private Scope open(String name) {
        log.add("[" + name);
        scopes.push(name);
        return () -> {
            if (!name.equals(scopes.peek())) throw new AssertionError("scope closed out of order: " + name + " in " + scopes);
            log.add("]" + scopes.pop());
        };
    }

    @Override
    public void async(Step s, PluginId id, long nanos) {
        throw new AssertionError("core records the async part");
    }

    @Override
    public void clean(String what, int n) {
        counted.add(new CleanCount(what, n));
    }

    static QuietCheck.Snapshot snapshot(TargetRef target) {
        return new QuietCheck.Snapshot(target);
    }

    Logger logger() {
        return load.logger;
    }
}
