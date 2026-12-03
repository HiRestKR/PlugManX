package kr.hirest.plugman.paper.engine;

import kr.hirest.plugman.core.platform.Scope;

import java.util.Objects;

/** A scope that may be closed from two places and is closed once. Main thread. */
final class OnceScope implements Scope {
    private Scope open;

    OnceScope(Scope open) {
        this.open = Objects.requireNonNull(open, "open");
    }

    @Override
    public void close() {
        var scope = open;
        open = null;
        if (scope != null) scope.close();
    }
}
