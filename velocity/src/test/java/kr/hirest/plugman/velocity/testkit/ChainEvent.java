package kr.hirest.plugman.velocity.testkit;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

/** An event class that the application class loader defines, so the test plugins in their own loaders can all handle it. */
public final class ChainEvent {
    /** The ids of the plugins whose handler ran, in order. */
    public final List<String> trace = new CopyOnWriteArrayList<>();
}
