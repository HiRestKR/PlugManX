package kr.hirest.plugman.paper.inspect;

/**
 * What one class file refers to that matters for a feature. A hit is a reference in the constant pool, not proof that the
 * code runs.
 */
enum Hit {
    /** {@code LifecycleEvents.COMMANDS}. */
    COMMANDS_EVENT,
    /** {@code JavaPlugin.registerCommand(..., BasicCommand)}. */
    REGISTER_COMMAND,
    /** {@code LifecycleEvents.TAGS}, {@code preFlatten}, {@code postFlatten}. */
    TAGS,
    /** {@code LifecycleEvents.DATAPACK_DISCOVERY}. */
    DATAPACK_EVENT,
    /** {@code RegistryEventProvider.compose} or the older {@code freeze}. */
    REGISTRY_COMPOSE,
    /** {@code RegistryEventProvider.entryAdd}. */
    REGISTRY_ENTRY_ADD,
    /** A brigadier dispatcher or CommandAPI used directly. */
    RAW_COMMANDS,
    /** {@code Server.addRecipe}. */
    RECIPES,
    /** {@code ServicesManager.register}. */
    SERVICES,
    /** {@code System.load}, {@code loadLibrary}, the foreign function API, JNA. */
    NATIVE,
    /** A change of a netty channel pipeline. */
    NETTY,
    /** A thread or an executor is created. */
    THREADS,
    /** {@code DriverManager.registerDriver}. */
    JDBC,
    /** {@code Runtime.addShutdownHook}. */
    SHUTDOWN,
    /** {@code register} or {@code registerAll} of WorldGuard's {@code FlagRegistry}. */
    WORLDGUARD_FLAGS
}
