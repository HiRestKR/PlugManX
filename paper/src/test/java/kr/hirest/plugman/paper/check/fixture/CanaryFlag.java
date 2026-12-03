package kr.hirest.plugman.paper.check.fixture;

/** Set by the static initialiser of {@link Canary}; tells whether anything initialised it. */
public final class CanaryFlag {
    public static volatile boolean initialised;

    private CanaryFlag() {
    }
}
