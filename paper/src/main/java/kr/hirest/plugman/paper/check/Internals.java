package kr.hirest.plugman.paper.check;

import java.util.Map;
import java.util.Set;

/**
 * Typed access to every private member of the server that the Paper engine needs. Built once by {@link #resolve()},
 * after {@link InternalsSelfCheck} passed: loading this class links server classes, so nothing may touch it before.
 * A required member that is missing makes {@code resolve} throw; an optional one is listed in {@link #absentOptional()}
 * and its accessor throws {@link MissingInternalException} naming {@code class#member}. The accessors work on the
 * server's live objects, so they follow the thread rule of the member (main thread unless stated).
 */
public final class Internals {
    private static Internals instance;

    private final Handles handles;
    private final PluginLists plugins;
    private final SchedulerInternals schedulers;
    private final CommandInternals commands;
    private final ClassLoaderInternals classLoaders;
    private final RegistryInternals registries;
    private final PackInternals packs;
    private final EntityInternals entities;
    private final MiscInternals misc;

    private Internals(Handles handles) {
        this.handles = handles;
        plugins = new PluginLists(handles);
        schedulers = new SchedulerInternals(handles);
        commands = new CommandInternals(handles);
        classLoaders = new ClassLoaderInternals(handles);
        registries = new RegistryInternals(handles);
        packs = new PackInternals(handles);
        entities = new EntityInternals(handles);
        misc = new MiscInternals(handles);
    }

    /**
     * The one instance, made on first use.
     *
     * @throws MissingInternalException when a required member is absent or cannot be reached
     */
    public static synchronized Internals resolve() {
        if (instance == null) instance = new Internals(new Handles());
        return instance;
    }

    public PluginLists plugins() {
        return plugins;
    }

    public SchedulerInternals schedulers() {
        return schedulers;
    }

    public CommandInternals commands() {
        return commands;
    }

    public ClassLoaderInternals classLoaders() {
        return classLoaders;
    }

    public PackInternals packs() {
        return packs;
    }

    public RegistryInternals registries() {
        return registries;
    }

    public EntityInternals entities() {
        return entities;
    }

    public MiscInternals misc() {
        return misc;
    }

    /** {@code class#member} of every handle, each with whether it is required. */
    public Map<String, Boolean> handleKeys() {
        return handles.asked();
    }

    /** Optional {@code class#member} entries this server does not have. */
    public Set<String> absentOptional() {
        return handles.absent();
    }
}
