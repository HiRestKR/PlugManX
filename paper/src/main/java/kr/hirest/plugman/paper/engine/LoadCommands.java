package kr.hirest.plugman.paper.engine;

import io.papermc.paper.plugin.bootstrap.BootstrapContext;
import kr.hirest.plugman.core.model.CleanCount;
import kr.hirest.plugman.core.model.PluginId;
import kr.hirest.plugman.core.platform.StepRecorder;
import org.bukkit.plugin.Plugin;

import java.util.List;

/**
 * The command work of a load. One session per load, several may be paused; it holds the marks of the command tree and therefore lives only
 * until {@link Session#apply} or {@link Session#abandon}, after which it refers to no node. Main thread.
 */
interface LoadCommands {
    /** Load step 1: takes the marks, before anything of the new instance exists. */
    Session begin(PluginId id, StepRecorder rec);

    interface Session {
        /** Delivers COMMANDS to the bootstrap context only. */
        void fire(BootstrapContext owner, TargetRef target);

        /** End of the first phase of a load in two: what the target registered so far stands, the marks are over. */
        void pause(TargetRef target);

        /** Start of the second phase: takes the marks again, without what the target registered in the first one. */
        void resume(TargetRef target);

        /** Delivers COMMANDS to the plugin only. */
        void fire(Plugin owner, TargetRef target);

        /** Load steps 13 and 14: label precedence and help topics. Returns what gave way, for {@code LoadedPlugin.displaced}. */
        List<CleanCount> apply(TargetRef target);

        /** After a failure: the target's nodes go and every marked node is back as the same object. */
        OperationCommands.Gone abandon(TargetRef target);
    }
}
