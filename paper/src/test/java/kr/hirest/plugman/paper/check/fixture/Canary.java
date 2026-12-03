package kr.hirest.plugman.paper.check.fixture;

/** A stand-in for a server class that is not initialised yet: the self-check must look at it without initialising it. */
public final class Canary {
    private static Object hidden;
    private Object visible;

    static {
        CanaryFlag.initialised = true;
    }

    private void secret() {
    }

    private Canary() {
    }
}
