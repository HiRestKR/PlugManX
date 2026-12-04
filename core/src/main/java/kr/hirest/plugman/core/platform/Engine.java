package kr.hirest.plugman.core.platform;

import kr.hirest.plugman.core.model.CleanCount;
import kr.hirest.plugman.core.model.OpOptions;
import kr.hirest.plugman.core.model.PluginId;

import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CompletableFuture;

/**
 * Loads and unloads plugins. Everything is called on {@link Tasks#main} unless it says async.
 *
 * <p>There is no enable: ENABLE is the unload of the dead entry and a load. The data folder is always
 * {@code <plugins>/<Name>}. Every {@link PreparedJar} is loaded or discarded exactly once.
 */
public interface Engine {
    /**
     * Called off the main thread: libraries and the PluginLoader run here. The jar may lie outside the plugins folder. Decides only what the
     * jar alone decides (readable, descriptor, class version, CRC). Fails
     * by completing the future with an {@link EngineException} at PREPARE, left INTACT.
     */
    CompletableFuture<PreparedJar> prepare(Path jar, OpOptions o);

    /**
     * For any prepared jar that is not loaded.
     */
    void discard(PreparedJar p);

    /**
     * Called off the main thread, once at the start of PREPARE of every bundle and before any main step of it is queued, so
     * that an engine can make the code of its main steps ready without costing the main thread anything. It may take a
     * few hundred milliseconds, and the operation starts after it. It must not read or change anything of the platform
     * and not throw; whatever it does, the result of the operation is the same. The default does nothing.
     */
    default void warmBeforeMain() {
    }

    /**
     * Has no policy guards: force, protected and gentle are decided by the planner and in GATE. The unload of a DISABLED
     * entry drops the entry and returns an empty ticket.
     *
     * @throws EngineException {@link EngineException#left()} says what is left of the plugin
     */
    UnloadTicket unload(PluginId id, StepRecorder rec) throws EngineException;

    /**
     * Asked at most once per tick and plugin. False while async tasks or threads of the old instance still execute code of the target.
     */
    boolean quiet(PluginId id);

    /**
     * Failure-atomic: a failed load leaves nothing behind (REMOVED). The prepared jar is used up either way.
     */
    LoadedPlugin load(PreparedJar p, OpOptions o, StepRecorder rec) throws EngineException;

    /**
     * Whether {@link #begin}, {@link #complete} and {@link #withdraw} work. If so, core loads a bundle of several plugins
     * in two phases, as a server start does: every constructor and onLoad first, then every enable.
     */
    default boolean staged() {
        return false;
    }

    /**
     * The first phase of {@link #load}: constructor to onLoad and the permissions of the descriptor. Required plugins must
     * be enabled or begun. Failure-atomic like {@link #load}; the prepared jar is used up either way. What is begun is
     * completed or withdrawn in the same main task, so that nobody else sees it.
     */
    default void begin(PreparedJar p, OpOptions o, StepRecorder rec) throws EngineException {
        throw new IllegalStateException("not staged");
    }

    /**
     * The second phase: enables a plugin that was begun. Required plugins must be enabled. Failure-atomic like {@link #load};
     * either way the plugin is not begun any more.
     */
    default LoadedPlugin complete(PluginId id, StepRecorder rec) throws EngineException {
        throw new IllegalStateException("not staged");
    }

    /**
     * Takes a plugin down that was begun and not completed, like the undo of a failed load, with a ticket of its loaders.
     *
     * @param keepListed the plugin stays listed as DISABLED
     */
    default UnloadTicket withdraw(PluginId id, boolean keepListed, StepRecorder rec) throws EngineException {
        throw new IllegalStateException("not staged");
    }

    /**
     * Like {@link #unload}, but the plugin stays listed as DISABLED.
     */
    UnloadTicket disable(PluginId id, StepRecorder rec) throws EngineException;

    /**
     * Exactly once per operation that passed GATE, also after a failure, a rollback or a data reload; never for a refused
     * one. Nothing is loaded or unloaded between this and {@link Hooks#after}. Does the single command resend.
     */
    FinishReport finishOperation(StepRecorder rec);

    /**
     * Reloads the data of the server. Never called on Velocity. Fails by completing the future with an
     * {@link EngineException} at DATA, left INTACT.
     */
    CompletableFuture<List<CleanCount>> dataReload(StepRecorder rec);
}
