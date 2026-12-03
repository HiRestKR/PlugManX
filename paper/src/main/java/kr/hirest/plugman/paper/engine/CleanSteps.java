package kr.hirest.plugman.paper.engine;

import kr.hirest.plugman.core.model.PluginId;
import kr.hirest.plugman.core.model.Reason;
import kr.hirest.plugman.paper.clean.CleanStep;

import java.lang.ref.WeakReference;
import java.util.List;

/** Makes the cleaning steps of one target. {@link LiveCleanSteps} builds them from the cleaners. Main thread. */
interface CleanSteps {
    enum Mode {
        UNLOAD,
        /** Everything but the entry in the plugin list. */
        DISABLE,
        /** The undo of a load that stopped half way. */
        FAILED_LOAD,
        /** The same, but the entry in the plugin list stays. */
        FAILED_LOAD_LISTED;

        boolean failedLoad() {
            return this == FAILED_LOAD || this == FAILED_LOAD_LISTED;
        }

        boolean keepsEntry() {
            return this == DISABLE || this == FAILED_LOAD_LISTED;
        }
    }

    /** The steps of one target; they share state, so a work is used once. */
    interface Work {
        /** While the plugin is still enabled: its own close handlers may run. */
        List<CleanStep> before();

        /** After the disable, the loaders last. */
        List<CleanStep> after();

        /** The loaders the last step closed. */
        List<WeakReference<ClassLoader>> closed();

        /** At finish, when the new instance is enabled. */
        List<CleanStep> finish();

        /** True when merged command children were left because a client tree was being built. */
        boolean prunePending();

        /** Tries the pruning again. Returns true when it is still pending. */
        boolean prune();

        /** Takes tasks of the target out of the global scheduler's table again. Returns how many there were. */
        int sweep();
    }

    /**
     * @param failed the progress of the load for {@link Mode#failedLoad}, otherwise null
     */
    Work begin(PluginId id, TargetRef target, Mode mode, LoadProgress failed);

    /** What of the target is still registered although every step ran. Reads only. */
    List<Reason> left(TargetRef target, Mode mode);
}
