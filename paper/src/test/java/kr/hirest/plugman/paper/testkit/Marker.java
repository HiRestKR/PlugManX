package kr.hirest.plugman.paper.testkit;

import java.util.function.Consumer;

/** An object whose class can be defined by an {@link IsolatedLoader}: a callback of a plugin. */
public class Marker implements Consumer<Object>, Runnable {
    @Override
    public void accept(Object ignored) {
    }

    @Override
    public void run() {
    }
}
