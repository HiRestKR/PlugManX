package kr.hirest.plugman.velocity.probe;

import java.util.concurrent.locks.LockSupport;

/** Classes that a test lets a throw-away class loader define, so that their objects are owned by that loader only. */
public final class Owned {
    private Owned() {
    }

    public static final Class<?>[] ALL = {Runner.class, Parker.class};

    public static class Runner implements Runnable {
        @Override
        public void run() {
        }
    }

    public static class Parker implements Runnable {
        @Override
        public void run() {
            while (!Thread.currentThread().isInterrupted()) LockSupport.park(this);
        }
    }

    /** A thread class of another plugin that counts the calls the probe must not make. */
    public static class Foreign extends Thread {
        public Foreign() {
            setDaemon(true);
        }

        @Override
        public void run() {
            while (!isInterrupted()) LockSupport.park(this);
        }

        @Override
        public StackTraceElement[] getStackTrace() {
            Graph.Flags.HOSTILE_CALLS.incrementAndGet();
            return super.getStackTrace();
        }
    }
}
