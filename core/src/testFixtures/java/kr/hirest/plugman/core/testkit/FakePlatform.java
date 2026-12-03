package kr.hirest.plugman.core.testkit;

import kr.hirest.plugman.core.model.PluginId;
import kr.hirest.plugman.core.model.PluginInfo;
import kr.hirest.plugman.core.model.PluginKind;
import kr.hirest.plugman.core.model.PluginState;
import kr.hirest.plugman.core.platform.Platform;
import kr.hirest.plugman.core.platform.ScreenSink;
import kr.hirest.plugman.core.platform.SelfCheck;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * A server without a server. Plugins live in memory, their jars in real files under the given folder. Nothing runs by
 * itself: use {@link #tasks()}. Call {@link #assertClean()} at the end of every test.
 */
public final class FakePlatform implements Platform {
    /**
     * A plugin in the plugin list.
     */
    static final class Entry {
        private final FakePlugin plugin;
        private final Path jar;
        private final Instant loadedAt;
        private volatile ClassLoader loader;

        private Entry(FakePlugin plugin, Path jar, Instant loadedAt, ClassLoader loader) {
            this.plugin = plugin;
            this.jar = jar;
            this.loadedAt = loadedAt;
            this.loader = loader;
        }

        FakePlugin plugin() {
            return plugin;
        }

        Path jar() {
            return jar;
        }

        ClassLoader loader() {
            return loader;
        }

        PluginState state() {
            return loader == null ? PluginState.DISABLED : PluginState.ENABLED;
        }

        void disable() {
            loader = null;
        }
    }

    private static final class StartLoader extends ClassLoader {
    }

    private final PluginKind kind;
    private final Path plugins;
    private final VirtualClock clock = new VirtualClock();
    private final Violations violations = new Violations();
    private final CallLog log = new CallLog();
    private final FakeTasks tasks = new FakeTasks(clock, violations);
    private final FakeEngine engine = new FakeEngine(this, tasks, clock, violations, log);
    private final FakeInspector inspector = new FakeInspector(tasks, log);
    private final FakeLinkage linkage = new FakeLinkage(tasks, log);
    private final FakeLeakProbe leakProbe = new FakeLeakProbe(tasks, log);
    private final FakeHooks hooks = new FakeHooks(tasks, log, engine);
    private final FakeStateTypes stateTypes = new FakeStateTypes();
    private final FakeScreens screens = new FakeScreens(log);
    private final List<Entry> entries = new CopyOnWriteArrayList<>();
    private final Set<PluginId> protectedPlugins = new HashSet<>();
    private final Instant started = clock.instant();
    private SelfCheck selfCheck = new SelfCheck(true, List.of(), List.of(), "fake");
    private volatile boolean stopping;

    private FakePlatform(PluginKind kind, Path root) {
        this.kind = kind;
        plugins = root.resolve("plugins");
        try {
            Files.createDirectories(plugins.resolve("PlugManX"));
            if (kind != PluginKind.VELOCITY) Files.createDirectories(plugins.resolve("update"));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /**
     * Leaf or Paper.
     */
    public static FakePlatform server(Path root) {
        return new FakePlatform(PluginKind.PAPER, root);
    }

    public static FakePlatform velocity(Path root) {
        return new FakePlatform(PluginKind.VELOCITY, root);
    }

    // ---- set up ----

    /**
     * Writes the jar to {@code plugins/<Name>.jar} without loading it.
     */
    public Path install(FakePlugin plugin) {
        return plugin.write(plugins.resolve(plugin.name() + ".jar"));
    }

    /**
     * Writes the jar to {@code plugins/update/<Name>.jar}.
     */
    public Path installUpdate(FakePlugin plugin) {
        return plugin.write(plugins.resolve("update").resolve(plugin.name() + ".jar"));
    }

    /**
     * Adds plugins that came with the server start, in this order.
     */
    public FakePlatform running(FakePlugin... list) {
        for (var plugin : list) entries.add(new Entry(plugin, install(plugin), started, new StartLoader()));
        return this;
    }

    /**
     * Adds a plugin that came with the server start from a jar at another place than plugins/, for example the jar store.
     */
    public FakePlatform runningFrom(FakePlugin plugin, Path jar) {
        entries.add(new Entry(plugin, plugin.write(jar), started, new StartLoader()));
        return this;
    }

    /**
     * Adds a plugin that is listed but disabled.
     */
    public FakePlatform disabled(FakePlugin plugin) {
        entries.add(new Entry(plugin, install(plugin), started, null));
        return this;
    }

    public FakePlatform protect(String... names) {
        for (var name : names) protectedPlugins.add(new PluginId(name));
        return this;
    }

    public FakePlatform selfCheck(SelfCheck result) {
        selfCheck = result;
        return this;
    }

    public FakePlatform stopping(boolean value) {
        stopping = value;
        return this;
    }

    // ---- results ----

    public VirtualClock clock() {
        return clock;
    }

    public CallLog log() {
        return log;
    }

    public Violations violations() {
        return violations;
    }

    public PluginKind kind() {
        return kind;
    }

    /**
     * State of a plugin, for checks from any thread.
     */
    public PluginState state(String name) {
        return entry(new PluginId(name)).map(Entry::state).orElse(PluginState.NOT_LOADED);
    }

    /**
     * Version of a listed plugin, for checks from any thread.
     */
    public String version(String name) {
        return entry(new PluginId(name)).orElseThrow().plugin().version();
    }

    /**
     * Jar that a listed plugin was loaded from, for checks from any thread.
     */
    public Path jar(String name) {
        return entry(new PluginId(name)).orElseThrow().jar();
    }

    /**
     * Listed plugins in server order, for checks from any thread.
     */
    public List<String> order() {
        return entries.stream().map(entry -> entry.plugin().name()).toList();
    }

    /**
     * Ends an operation of a test that uses the engine without {@link #hooks()}.
     */
    public void endOperation() {
        engine.endOperation();
    }

    /**
     * No rule was broken, every prepared jar was used up, every operation was finished.
     */
    public void assertClean() {
        var problems = new ArrayList<>(violations.found());
        problems.addAll(engine.leftovers());
        if (!problems.isEmpty()) throw new AssertionError(String.join("\n", problems));
    }

    // ---- platform ----

    @Override
    public SelfCheck selfCheck() {
        tasks.requireMain("platform.selfCheck");
        return selfCheck;
    }

    private int listings;
    private int planListings;

    /**
     * How often the plugins were listed, and how often for a plan.
     */
    public int listings() {
        return listings;
    }

    public int planListings() {
        return planListings;
    }

    @Override
    public Collection<PluginInfo> pluginsForPlan() {
        planListings++;
        return plugins();
    }

    @Override
    public Collection<PluginInfo> plugins() {
        listings++;
        tasks.requireMain("platform.plugins");
        return entries.stream().map(this::info).toList();
    }

    @Override
    public Optional<PluginInfo> plugin(PluginId id) {
        tasks.requireMain("platform.plugin");
        return entry(id).map(this::info);
    }

    @Override
    public FakeInspector inspector() {
        return inspector;
    }

    @Override
    public FakeLinkage linkage() {
        return linkage;
    }

    @Override
    public FakeEngine engine() {
        return engine;
    }

    @Override
    public FakeTasks tasks() {
        return tasks;
    }

    @Override
    public FakeLeakProbe leakProbe() {
        return leakProbe;
    }

    @Override
    public FakeHooks hooks() {
        return hooks;
    }

    @Override
    public FakeStateTypes stateTypes() {
        return stateTypes;
    }

    @Override
    public Optional<ScreenSink> screens() {
        return kind == PluginKind.VELOCITY ? Optional.empty() : Optional.of(screens);
    }

    /**
     * The sink behind {@link #screens()}.
     */
    public FakeScreens fakeScreens() {
        return screens;
    }

    @Override
    public Path pluginsDirectory() {
        return plugins;
    }

    @Override
    public Optional<Path> updateDirectory() {
        return kind == PluginKind.VELOCITY ? Optional.empty() : Optional.of(plugins.resolve("update"));
    }

    @Override
    public Path dataDirectory() {
        return plugins.resolve("PlugManX");
    }

    @Override
    public String gameVersion() {
        return "26.3";
    }

    @Override
    public String serverBuild() {
        return "fake-1";
    }

    @Override
    public List<String> modrinthLoaders() {
        return kind == PluginKind.VELOCITY ? List.of("velocity") : List.of("paper", "purpur", "folia", "spigot", "bukkit");
    }

    @Override
    public String hangarPlatform() {
        return kind == PluginKind.VELOCITY ? "VELOCITY" : "PAPER";
    }

    @Override
    public boolean stopping() {
        return stopping;
    }

    @Override
    public Instant loadedAt(PluginId id) {
        return entry(id).orElseThrow(() -> new NoSuchElementException(id + " is not listed")).loadedAt;
    }

    @Override
    public Map<String, PluginId> commandOwners() {
        tasks.requireMain("platform.commandOwners");
        var owners = new LinkedHashMap<String, PluginId>();
        for (var entry : entries) {
            if (entry.state() != PluginState.ENABLED) continue;
            for (var label : entry.plugin().commands()) owners.putIfAbsent(label, entry.plugin().id());
        }
        return Map.copyOf(owners);
    }

    // ---- engine side ----

    List<Entry> entries() {
        return entries;
    }

    Optional<Entry> entry(PluginId id) {
        return entries.stream().filter(entry -> entry.plugin().id().equals(id)).findFirst();
    }

    void add(FakePlugin plugin, Path jar, ClassLoader loader) {
        entries.add(new Entry(plugin, jar, clock.instant(), loader));
    }

    void enable(Entry entry, ClassLoader loader) {
        entry.loader = loader;
    }

    void remove(Entry entry) {
        entries.remove(entry);
    }

    private PluginInfo info(Entry entry) {
        var plugin = entry.plugin();
        return new PluginInfo(plugin.id(), plugin.version(), plugin.kind(), entry.state(),
            protectedPlugins.contains(plugin.id()), plugin.authors(), "", entry.jar(), plugin.ids(plugin.required()),
            plugin.ids(plugin.optional()), plugin.ids(plugin.loadBefore()), new LinkedHashSet<>(plugin.provides()),
            plugin.commands());
    }
}
