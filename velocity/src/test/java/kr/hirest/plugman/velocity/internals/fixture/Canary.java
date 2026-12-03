package kr.hirest.plugman.velocity.internals.fixture;

/** A class that records when it is initialised. */
public class Canary {
    static {
        CanaryFlag.initialised = true;
    }

    @SuppressWarnings("unused")
    private static Object hidden;
    @SuppressWarnings("unused")
    private Object visible;

    @SuppressWarnings("unused")
    private void secret() {
    }
}
