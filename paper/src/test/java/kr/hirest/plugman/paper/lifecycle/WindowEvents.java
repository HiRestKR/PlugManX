package kr.hirest.plugman.paper.lifecycle;

/** Plays the enable event to a window listener, for tests outside of this package. */
public final class WindowEvents {
    private WindowEvents() {
    }

    public static void enabled(EnableWindowListener listener, String plugin) {
        listener.enableEnded(plugin);
        listener.listenersDone();
    }
}
