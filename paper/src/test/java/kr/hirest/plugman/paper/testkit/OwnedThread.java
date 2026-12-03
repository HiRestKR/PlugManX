package kr.hirest.plugman.paper.testkit;

import java.util.concurrent.locks.LockSupport;

/** A thread class of a plugin that runs until it is interrupted. */
public class OwnedThread extends Thread {
    public OwnedThread() {
        setDaemon(true);
    }

    @Override
    public void run() {
        while (!isInterrupted()) LockSupport.park(this);
    }
}
