package kr.hirest.plugman.paper.engine;

import io.papermc.paper.plugin.bootstrap.BootstrapContext;
import io.papermc.paper.plugin.bootstrap.PluginBootstrap;
import io.papermc.paper.plugin.bootstrap.PluginBootstrapContextImpl;
import io.papermc.paper.plugin.configuration.PluginMeta;
import io.papermc.paper.plugin.entrypoint.dependency.DependencyContextHolder;
import io.papermc.paper.plugin.lifecycle.event.types.LifecycleEventType;
import io.papermc.paper.plugin.provider.PluginProvider;
import io.papermc.paper.plugin.provider.entrypoint.DependencyContext;
import io.papermc.paper.plugin.provider.type.PluginFileType;
import kr.hirest.plugman.core.model.CleanCount;
import kr.hirest.plugman.core.model.DependentsMode;
import kr.hirest.plugman.core.model.OpOptions;
import kr.hirest.plugman.core.model.PluginId;
import kr.hirest.plugman.core.model.PluginKind;
import kr.hirest.plugman.core.model.Step;
import kr.hirest.plugman.core.platform.JarDescriptor;
import kr.hirest.plugman.core.platform.Scope;
import kr.hirest.plugman.core.platform.StepRecorder;
import kr.hirest.plugman.paper.testkit.FakePlugins;
import org.bukkit.event.Event;
import org.bukkit.event.HandlerList;
import org.bukkit.permissions.Permission;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.RegisteredListener;

import java.lang.reflect.Proxy;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Deque;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.logging.Level;
import java.util.logging.Logger;

/** A load without a server: every server call and every piece of plugin code writes a line, and any line can throw. */
final class LoadRig implements LoadServer, LoadCommands, StepRecorder {
    final List<String> log = new ArrayList<>();
    final Map<String, Plugin> listed = new HashMap<>();
    final Map<String, Permission> registered = new LinkedHashMap<>();
    final List<Plugin> enabledOthers = new ArrayList<>();
    Object table = new Object();
    final List<Object> recipes = new ArrayList<>();
    final List<RegisteredListener> serverLoad = new ArrayList<>();
    final List<LifecycleEventType<?, ?, ?>> bootstrapTypes = new ArrayList<>();
    final List<String> warnings = new ArrayList<>();
    final EnableMark mark = new EnableMark();
    final Logger logger = Logger.getAnonymousLogger();
    final Permission own = new Permission("target.own");
    final PluginMeta meta = withVersion(FakePlugins.meta("Target", own));
    final Plugin instance;
    final boolean bootstrapper;
    Set<PluginId> required = Set.of();
    Set<String> provides = Set.of();
    List<String> missingInTree = List.of();
    List<String> missingInBootstrap = List.of();
    boolean disablesItself;
    /** What the registry check does; absent as in an engine without one. */
    Optional<RegistryGate> gate = Optional.empty();
    /** The line that throws, and what it throws. */
    String failAt;
    Throwable failure = new IllegalStateException("boom");
    private boolean enabled;
    private final Deque<String> scopes = new ArrayDeque<>();
    private PluginBootstrapContextImpl context;

    LoadRig(boolean bootstrapper) {
        this.bootstrapper = bootstrapper;
        logger.setUseParentHandlers(false);
        logger.addHandler(new java.util.logging.Handler() {
            @Override
            public void publish(java.util.logging.LogRecord record) {
                if (record.getLevel().intValue() >= Level.WARNING.intValue()) warnings.add(record.getMessage());
            }

            @Override
            public void flush() {
            }

            @Override
            public void close() {
            }
        });
        instance = (Plugin) Proxy.newProxyInstance(LoadRig.class.getClassLoader(), new Class<?>[]{Plugin.class}, (proxy, method, args) -> switch (method.getName()) {
            case "getName" -> "Target";
            case "getPluginMeta" -> meta;
            case "isEnabled" -> enabled;
            case "getLogger" -> logger;
            case "onLoad" -> code("onLoad");
            case "hashCode" -> System.identityHashCode(proxy);
            case "equals" -> proxy == args[0];
            case "toString" -> "Target";
            default -> throw new UnsupportedOperationException(method.toString());
        });
    }

    PluginActivator activator() {
        return activator(StepTrace.OFF);
    }

    PluginActivator activator(StepTrace trace) {
        var features = new BootstrapFeatures(c -> {
            line("features");
            return bootstrapTypes;
        }, gate);
        var builder = new ProviderBuilder(parent -> null, List::of, loader -> {
        });
        return new PluginActivator(this, this, builder, new LoaderFinder(loader -> null, List::of), features, mark, new PluginActivator.Windows() {
            @Override
            public void baseline(Collection<Permission> permissions, Collection<?> held) {
                line("baseline");
            }

            @Override
            public void begun(String plugin, Collection<Permission> permissions, Collection<?> held) {
                line("begun " + permissions.stream().map(Permission::getName).toList() + " " + held);
            }
        }, reason -> reason.key().path() + reason.args(), EngineProblem::english, trace);
    }

    LoadProgress progress() {
        var plugin = provider(PluginProvider.class, "plugin", missingInTreeSupplier(), () -> {
            code("constructor");
            return instance;
        });
        var bootstrap = bootstrapper ? provider(PluginProvider.class, "bootstrap", () -> missingInBootstrap, () -> (PluginBootstrap) c -> code("bootstrap")) : null;
        @SuppressWarnings("unchecked")
        var providers = new Providers((PluginProvider<Plugin>) plugin, (PluginProvider<PluginBootstrap>) bootstrap, null);
        return new LoadProgress(descriptor(), new PaperPreparedJar.Contents(PluginFileType.PAPER, Path.of("target.jar"), null, meta, providers, List.of("tp.Main")));
    }

    JarDescriptor descriptor() {
        return new JarDescriptor(new PluginId("Target"), "1", PluginKind.PAPER, required, Set.of(), Set.of(), provides, "tp.Main", 69);
    }

    static OpOptions options(boolean data) {
        return new OpOptions(data, false, DependentsMode.LINKED);
    }

    PluginBootstrapContextImpl context() {
        return context;
    }

    boolean balanced() {
        return scopes.isEmpty();
    }

    /** The lines without scopes. */
    List<String> calls() {
        return log.stream().filter(line -> !line.startsWith("[") && !line.startsWith("]")).toList();
    }

    private java.util.function.Supplier<List<String>> missingInTreeSupplier() {
        return () -> missingInTree;
    }

    private PluginProvider<?> provider(Class<?> type, String name, java.util.function.Supplier<List<String>> missing, java.util.function.Supplier<Object> create) {
        return (PluginProvider<?>) Proxy.newProxyInstance(LoadRig.class.getClassLoader(), new Class<?>[]{type, DependencyContextHolder.class},
            (proxy, method, args) -> switch (method.getName()) {
                case "getMeta" -> meta;
                case "createInstance" -> create.get();
                case "validateDependencies" -> {
                    line("validate " + name);
                    yield missing.get();
                }
                case "setContext" -> {
                    line("context " + name);
                    yield null;
                }
                case "hashCode" -> System.identityHashCode(proxy);
                case "equals" -> proxy == args[0];
                default -> throw new UnsupportedOperationException(method.toString());
            });
    }

    static PluginMeta withVersion(PluginMeta plain) {
        return (PluginMeta) Proxy.newProxyInstance(LoadRig.class.getClassLoader(), new Class<?>[]{PluginMeta.class}, (proxy, method, args) -> switch (method.getName()) {
            case "getVersion" -> "1";
            case "getDisplayName" -> "Target v1";
            case "equals" -> proxy == args[0];
            default -> method.invoke(plain, args);
        });
    }

    private void line(String text) {
        log.add(text);
        if (text.equals(failAt)) sneaky(failure);
    }

    /** Plugin code: only legal inside a plugin code scope. */
    private Object code(String text) {
        if (scopes.isEmpty() || !scopes.peek().endsWith(" code")) throw new AssertionError(text + " is not timed as plugin code");
        line(text);
        return null;
    }

    @SuppressWarnings("unchecked")
    private static <T extends Throwable> void sneaky(Throwable thrown) throws T {
        throw (T) thrown;
    }

    // ---- server ----

    @Override
    public Plugin plugin(String name) {
        line("plugin " + name);
        return listed.get(name);
    }

    @Override
    public void register(Providers providers) {
        line("register");
    }

    @Override
    public DependencyContext bootstrapTree(Providers providers) {
        line("bootstrapTree");
        return null;
    }

    @Override
    public PluginBootstrapContextImpl bootstrapContext(PluginProvider<? extends PluginBootstrap> provider) {
        line("bootstrapContext");
        return context = new PluginBootstrapContextImpl(meta, Path.of("data"), null, Path.of("target.jar"));
    }

    @Override
    public void addToTree(PluginMeta added) {
        line("addToTree");
    }

    @Override
    public DependencyContext tree() {
        return null;
    }

    @Override
    public void groupsChanged() {
        line("groups");
    }

    @Override
    public void list(Plugin plugin) {
        line("list");
        listed.put("Target", plugin);
    }

    @Override
    public Permission permission(String name) {
        return registered.get(name);
    }

    @Override
    public void addPermissions(List<Permission> permissions) {
        line("addPermissions " + permissions.stream().map(Permission::getName).toList());
        permissions.forEach(p -> registered.put(p.getName(), p));
    }

    @Override
    public Collection<Permission> permissions() {
        return registered.values();
    }

    @Override
    public Collection<Plugin> enabledPlugins() {
        return enabledOthers;
    }

    @Override
    public Object recipeTable() {
        return table;
    }

    @Override
    public Collection<?> recipes() {
        return recipes;
    }

    @Override
    public void enable(Plugin plugin) {
        line("enable");
        try {
            enabled = true;
            code("onEnable");
            if (disablesItself) enabled = false;
        } catch (Throwable e) {
            enabled = false;
            logger.log(Level.SEVERE, "Error occurred while enabling " + meta.getDisplayName() + " (Is it up to date?)", e);
            return;
        }
        mark.enabled(plugin);
        line("other enable listeners");
    }

    @Override
    public Logger logger() {
        return logger;
    }

    @Override
    public Event serverLoadEvent() {
        return new Event(false) {
            @Override
            public HandlerList getHandlers() {
                throw new AssertionError("nobody else may get the event");
            }
        };
    }

    @Override
    public RegisteredListener[] serverLoadListeners() {
        line("serverLoadListeners");
        return serverLoad.toArray(RegisteredListener[]::new);
    }

    @Override
    public void recomputeBlockFlag() {
        line("blockFlag");
    }

    // ---- commands ----

    @Override
    public Session begin(PluginId id, StepRecorder rec) {
        line("commands begin");
        return new Session() {
            @Override
            public void pause(TargetRef target) {
                line("commands pause");
            }

            @Override
            public void resume(TargetRef target) {
                line("commands resume");
            }

            @Override
            public void fire(BootstrapContext owner, TargetRef target) {
                line("commands bootstrap " + (owner == context) + " " + (target.plugin() == instance));
            }

            @Override
            public void fire(Plugin owner, TargetRef target) {
                line("commands plugin " + (owner == instance) + " " + (target.plugin() == instance));
            }

            @Override
            public List<CleanCount> apply(TargetRef target) {
                line("commands apply");
                return List.of(new CleanCount("displaced-labels", 1));
            }

            @Override
            public OperationCommands.Gone abandon(TargetRef target) {
                throw new AssertionError("the activator never cleans");
            }
        };
    }

    // ---- recorder ----

    @Override
    public Scope enter(Step s, PluginId id) {
        return open(s + "");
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
        throw new AssertionError("a load has no async part");
    }

    @Override
    public void clean(String what, int n) {
        throw new AssertionError("the activator never cleans");
    }
}
