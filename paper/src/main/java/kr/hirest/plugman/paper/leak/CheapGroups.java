package kr.hirest.plugman.paper.leak;

import java.util.List;

/**
 * The groups of the cheap probe, which runs on the main thread in 2 ms, and of the deep probe, which runs off it. Only what
 * the server changes on the main thread and a plain read cannot follow stays on main, in the order of its importance:
 * the command tree (a linked map that the main thread changes), the worlds (the same, with their generators and
 * populators), the netty pipelines of the players, and the permission attachments (plain lists in the permission base).
 * Everything else is read-only and safe for other threads, and runs in the deep probe: the thread groups (enumeration is
 * thread-safe; only final methods and the context loader of JDK and server threads are asked), the Bukkit workers (the
 * scheduler keeps its tasks in a concurrent map and guards each worker list), the async scheduler tasks (a concurrent
 * set), the event handlers (the handler lists are copied under their own lock and baked arrays are volatile; baking
 * on first use is synchronised and idempotent, the same thing that the first event does), the services and incoming
 * plugin channels (synchronised by their owners), the outgoing channels (a plain map that is read once and may be changed
 * meanwhile: a concurrent change gives "not checked"), and JMX, Log4j and JUL (concurrent by design).
 */
final class CheapGroups {
    static final List<Group> ALL = List.of(
        new Group(HolderText.GROUP_COMMANDS, CommandChecks::nodes),
        new Group(HolderText.GROUP_WORLDS, WorldChecks::generators),
        new Group(HolderText.GROUP_NETTY, ConnectionChecks::handlers),
        new Group(HolderText.GROUP_ATTACHMENTS, ServiceChecks::attachments));

    /**
     * The groups of the deep probe, which runs off the main thread: they only read, and what they read is safe for any
     * thread. The JMX server is thread-safe by its specification; the Log4j appenders sit in a concurrent map of the
     * configuration; the JUL logger names and handlers are concurrent collections of the log manager.
     */
    static final List<Group> ASYNC = List.of(
        new Group(HolderText.GROUP_THREADS, ThreadChecks::threads),
        new Group(HolderText.GROUP_WORKERS, ThreadChecks::workers),
        new Group(HolderText.GROUP_ASYNC_TASKS, ThreadChecks::asyncTasks),
        new Group(HolderText.GROUP_LISTENERS, ListenerChecks::listeners),
        new Group(HolderText.GROUP_SERVICES, ServiceChecks::services),
        new Group(HolderText.GROUP_CHANNELS, ServiceChecks::channels),
        new Group(HolderText.GROUP_APPENDERS, JvmChecks::appenders),
        new Group(HolderText.GROUP_JUL, JvmChecks::julHandlers),
        new Group(HolderText.GROUP_JMX, JvmChecks::mbeans));

    private CheapGroups() {
    }
}
