package kr.hirest.plugman.velocity.internals;

import java.util.Map;
import java.util.Set;

/**
 * Typed access to every private member of the proxy that PlugManX Velocity needs. Built by {@link #resolve} after
 * {@link VelocitySelfCheck} passed: nothing may touch this class or its parts before, so that a proxy that lacks an
 * internal gets a message and not an error. A required member that is missing makes {@code resolve} throw; an optional
 * one is listed in {@link #absentOptional()} and its accessor throws {@link MissingInternalException} naming
 * {@code class#member}. The accessors work on the proxy's live objects and follow the thread rule of their class.
 */
public final class VelocityInternals {
    private final Handles handles;
    private final PluginHandles plugins;
    private final EventHandles events;
    private final CommandHandles commands;
    private final SchedulerHandles schedulers;
    private final PlayerHandles players;
    private final PacketHandles packets;

    private VelocityInternals(Handles handles) {
        this.handles = handles;
        plugins = new PluginHandles(handles);
        events = new EventHandles(handles);
        commands = new CommandHandles(handles);
        schedulers = new SchedulerHandles(handles);
        players = new PlayerHandles(handles);
        packets = new PacketHandles(handles);
    }

    /**
     * @param proxy the class loader that holds the proxy classes
     * @throws MissingInternalException when a required member is absent or cannot be reached
     */
    public static VelocityInternals resolve(ClassLoader proxy) {
        return new VelocityInternals(new Handles(proxy));
    }

    public PluginHandles plugins() {
        return plugins;
    }

    public EventHandles events() {
        return events;
    }

    public CommandHandles commands() {
        return commands;
    }

    public SchedulerHandles schedulers() {
        return schedulers;
    }

    public PlayerHandles players() {
        return players;
    }

    public PacketHandles packets() {
        return packets;
    }

    /** {@code class#member} of every handle, each with whether it is required. */
    public Map<String, Boolean> handleKeys() {
        return handles.asked();
    }

    /** Optional {@code class#member} entries this proxy does not have. */
    public Set<String> absentOptional() {
        return handles.absent();
    }
}
