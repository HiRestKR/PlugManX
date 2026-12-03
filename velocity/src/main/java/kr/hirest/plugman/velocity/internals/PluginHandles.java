package kr.hirest.plugman.velocity.internals;

import com.google.common.cache.LoadingCache;
import com.google.inject.Module;
import com.velocitypowered.api.plugin.PluginContainer;
import com.velocitypowered.api.plugin.PluginDescription;
import com.velocitypowered.api.plugin.PluginManager;
import com.velocitypowered.api.proxy.ProxyServer;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.VarHandle;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Path;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;

/**
 * The plugin registry, the plugin class loaders, the plugin loader and the plugin container of the proxy. The registry
 * collections are the proxy's live objects; after {@link ConcurrentRegistries#install} they are thread safe, and
 * iterating the synchronized maps needs {@code synchronized (map)}. Thread: the engine thread unless stated. The
 * handles of the class loaders and of {@code findLoadedClass} may be used from any thread.
 */
public final class PluginHandles {
    private static final String LOADER = Handles.P + "plugin.PluginClassLoader";
    private static final String MANAGER = Handles.P + "plugin.VelocityPluginManager";
    private static final String JAVA_LOADER = Handles.P + "plugin.loader.java.JavaPluginLoader";
    private static final String CONTAINER = Handles.P + "plugin.loader.VelocityPluginContainer";
    private static final String VIRTUAL = Handles.P + "plugin.virtual.VelocityVirtualPlugin";
    private static final String GUICE = "com.google.inject.internal.util.StackTraceElements";

    private final Class<?> loaderType;
    private final VarHandle loaders;
    private final MethodHandle findLoaded;
    private final MethodHandle newPluginLoader;
    private final MethodHandle joinLoaders;
    private final MethodHandle register;
    private final VarHandle byId;
    private final VarHandle instances;
    private final VarHandle plugins;
    private final MethodHandle setInstances;
    private final MethodHandle setById;
    private final MethodHandle setPlugins;
    private final MethodHandle newLoader;
    private final MethodHandle loadCandidate;
    private final MethodHandle describe;
    private final MethodHandle createModule;
    private final MethodHandle createPlugin;
    private final MethodHandle newContainer;
    private final VarHandle service;
    private final MethodHandle hasService;
    private final MethodHandle setInstance;
    private final MethodHandle virtual;
    private final VarHandle lineNumbers;

    PluginHandles(Handles h) {
        loaderType = h.type(LOADER);
        loaders = h.field(LOADER, "loaders", true);
        findLoaded = h.method(LOADER, "findLoadedClass", true, "String");
        newPluginLoader = h.constructor(LOADER, true, "URL[]");
        joinLoaders = h.method(LOADER, "addToClassloaders", true);
        register = h.method(MANAGER, "registerPlugin", true, "PluginContainer");
        byId = h.field(MANAGER, "pluginsById", true);
        instances = h.field(MANAGER, "pluginInstances", true);
        plugins = h.field(MANAGER, "plugins", true);
        setInstances = h.setter(MANAGER, "pluginInstances", true);
        setById = h.setter(MANAGER, "pluginsById", false);
        setPlugins = h.setter(MANAGER, "plugins", false);
        newLoader = h.constructor(JAVA_LOADER, true, "ProxyServer", "Path");
        loadCandidate = h.method(JAVA_LOADER, "loadCandidate", true, "Path");
        describe = h.method(JAVA_LOADER, "createDescription", true, "JavaVelocityPluginDescriptionCandidate", "Class");
        createModule = h.method(JAVA_LOADER, "createModule", true, "PluginContainer");
        createPlugin = h.method(JAVA_LOADER, "createPlugin", true, "PluginContainer", "Module[]").asFixedArity();
        newContainer = h.constructor(CONTAINER, true, "PluginDescription");
        service = h.field(CONTAINER, "service", true);
        hasService = h.method(CONTAINER, "hasExecutorService", true);
        setInstance = h.method(CONTAINER, "setInstance", true, "Object");
        virtual = h.staticGetter(VIRTUAL, "INSTANCE", true);
        lineNumbers = h.field(GUICE, "lineNumbersCache", false);
    }

    // ---- class loaders ----

    /** Every plugin class loader that is alive; a copy-on-write set, so it can be iterated from any thread. */
    @SuppressWarnings("unchecked")
    public Set<ClassLoader> loaders() {
        return (Set<ClassLoader>) (Set<?>) loaders.get();
    }

    /** Whether {@code loader} is a {@code PluginClassLoader}, the only kind {@link #findLoadedClass} accepts. */
    public boolean isPluginLoader(ClassLoader loader) {
        return loaderType.isInstance(loader);
    }

    /**
     * The class if {@code loader} has loaded it or is recorded as its initiating loader, otherwise null. Never loads a
     * class. Any thread.
     *
     * @throws ClassCastException {@code loader} is not a plugin class loader
     */
    public Class<?> findLoadedClass(ClassLoader loader, String name) {
        try {
            return (Class<?>) findLoaded.invoke(loader, name);
        } catch (Throwable thrown) {
            throw Handles.unwrap(thrown);
        }
    }

    /** A new plugin class loader over one jar that no other plugin can see yet. Any thread. */
    public URLClassLoader newPluginLoader(URL jar) {
        return (URLClassLoader) Handles.call(newPluginLoader, (Object) new URL[] {jar});
    }

    /** Puts a plugin class loader into the set that all plugins look classes up in; its {@code close()} takes it out. */
    public void joinLoaders(ClassLoader loader) {
        Handles.call(joinLoaders, loader);
    }

    // ---- registry ----

    public void registerPlugin(PluginManager manager, PluginContainer container) {
        Handles.call(register, manager, container);
    }

    @SuppressWarnings("unchecked")
    public Map<String, PluginContainer> pluginsById(PluginManager manager) {
        return (Map<String, PluginContainer>) byId.get(manager);
    }

    @SuppressWarnings("unchecked")
    public Map<Object, PluginContainer> pluginInstances(PluginManager manager) {
        return (Map<Object, PluginContainer>) instances.get(manager);
    }

    @SuppressWarnings("unchecked")
    public Set<PluginContainer> plugins(PluginManager manager) {
        return (Set<PluginContainer>) plugins.get(manager);
    }

    public void setPluginInstances(PluginManager manager, Map<Object, PluginContainer> value) {
        Handles.call(setInstances, manager, value);
    }

    /** @throws MissingInternalException the proxy has no writer for this field */
    public void setPluginsById(PluginManager manager, Map<String, PluginContainer> value) {
        Handles.call(Handles.need(setById, MANAGER + "#pluginsById="), manager, value);
    }

    /** @throws MissingInternalException the proxy has no writer for this field */
    public void setPlugins(PluginManager manager, Set<PluginContainer> value) {
        Handles.call(Handles.need(setPlugins, MANAGER + "#plugins="), manager, value);
    }

    // ---- loading ----

    /** A {@code JavaPluginLoader}; {@code base} is the proxy's plugin directory. */
    public Object newLoader(ProxyServer server, Path base) {
        return Handles.call(newLoader, server, base);
    }

    public PluginDescription loadCandidate(Object loader, Path jar) {
        return (PluginDescription) Handles.call(loadCandidate, loader, jar);
    }

    /** The description of a plugin whose main class is loaded, from the candidate of {@link #loadCandidate}. */
    public PluginDescription createDescription(Object loader, PluginDescription candidate, Class<?> main) {
        return (PluginDescription) Handles.call(describe, loader, candidate, main);
    }

    public Module createModule(Object loader, PluginContainer container) {
        return (Module) Handles.call(createModule, loader, container);
    }

    /** Constructs the plugin instance; the caller supplies the thread and the timeout. */
    public void createPlugin(Object loader, PluginContainer container, Module... modules) {
        Handles.call(createPlugin, loader, container, modules);
    }

    // ---- container ----

    public PluginContainer newContainer(PluginDescription description) {
        return (PluginContainer) Handles.call(newContainer, description);
    }

    public boolean hasExecutorService(PluginContainer container) {
        return (boolean) Handles.call(hasService, container);
    }

    /** Gives the container the plugin object that {@code getInstance()} answers. */
    public void setInstance(PluginContainer container, Object instance) {
        Handles.call(setInstance, container, instance);
    }

    /** The executor the container hands out now, or null when it has made none. */
    public ExecutorService service(PluginContainer container) {
        return (ExecutorService) service.getVolatile(container);
    }

    /** Replaces the executor of a container; callers that read the old one still hold it. */
    public void replaceService(PluginContainer container, ExecutorService executor) {
        service.setVolatile(container, executor);
    }

    /** The plugin object of the virtual {@code velocity} plugin; its container is {@code getPlugin("velocity")}. */
    public Object virtualPlugin() {
        return Handles.call(virtual);
    }

    /** The guice cache from classes to line numbers; it holds classes softly. Optional. */
    public LoadingCache<?, ?> lineNumbersCache() {
        return (LoadingCache<?, ?>) Handles.need(lineNumbers, GUICE + "#lineNumbersCache").get();
    }
}
