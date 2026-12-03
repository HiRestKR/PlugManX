package kr.hirest.plugman.paper.engine;

import kr.hirest.plugman.core.model.MessageKey;
import kr.hirest.plugman.paper.clean.CleanRun;
import kr.hirest.plugman.paper.clean.CleanStep;
import kr.hirest.plugman.paper.lifecycle.EnableWindowListener;

import java.util.Objects;
import java.util.function.BooleanSupplier;

/**
 * Design step 16: PlugManX forgets what it remembered about the plugin, its enable window and its class names. A plugin
 * whose registrations could not be told apart is reported before that. Main thread.
 */
final class LedgerStep implements CleanStep {
    private final EnableWindowListener windows;
    private final BooleanSupplier othersEnabled;
    private final String mixed;
    private final Runnable dropped;

    /**
     * @param othersEnabled another plugin was enabled during the failed load, so its registrations are mixed in
     * @param mixed         the text for that
     */
    LedgerStep(EnableWindowListener windows, BooleanSupplier othersEnabled, String mixed, Runnable dropped) {
        this.windows = Objects.requireNonNull(windows, "windows");
        this.othersEnabled = Objects.requireNonNull(othersEnabled, "othersEnabled");
        this.mixed = Objects.requireNonNull(mixed, "mixed");
        this.dropped = Objects.requireNonNull(dropped, "dropped");
    }

    @Override
    public String name() {
        return "ledger";
    }

    @Override
    public void run(CleanRun run) {
        var name = run.target().name();
        if (othersEnabled.getAsBoolean() || windows.unattributed(name)) {
            run.residue(MessageKey.RESIDUE_REMAINING, mixed, "?", name);
        }
        windows.forget(name);
        dropped.run();
    }
}
