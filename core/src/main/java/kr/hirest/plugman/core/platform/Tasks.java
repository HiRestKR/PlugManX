package kr.hirest.plugman.core.platform;

import java.time.Duration;

/**
 * Where work runs. Every method may be called from any thread and returns at once.
 */
public interface Tasks {
    /**
     * Runs later on the main thread: a GlobalRegionScheduler tick on Leaf and Paper, the PlugManX-Engine thread on
     * Velocity. Never inline, never inside an event handler, a click, a command or the server's managedBlock.
     */
    void main(Runnable r);

    void async(Runnable r);

    void asyncLater(Duration d, Runnable r);

    boolean onMain();
}
