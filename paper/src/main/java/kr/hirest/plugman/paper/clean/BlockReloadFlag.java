package kr.hirest.plugman.paper.clean;

import kr.hirest.plugman.paper.lifecycle.LifecycleHandlers;

import java.util.Objects;

/**
 * Design step 15: after the target's lifecycle handlers are gone, sets the server's flag that blocks plugin reloading to
 * what the remaining handlers say, and writes only when it differs. Reports no count. Main thread.
 */
public final class BlockReloadFlag implements CleanStep {
    private final LifecycleHandlers handlers;

    public BlockReloadFlag(LifecycleHandlers handlers) {
        this.handlers = Objects.requireNonNull(handlers, "handlers");
    }

    @Override
    public String name() {
        return "block-reload-flag";
    }

    @Override
    public void run(CleanRun run) {
        handlers.recomputeBlockFlag();
    }
}
