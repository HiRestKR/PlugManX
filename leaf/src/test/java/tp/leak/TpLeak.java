package tp.leak;

import java.util.concurrent.locks.LockSupport;

/** The main class of a plugin that leaks a thread: {@code new Thread(lambda)} that never ends, as the test plugin of the server does. */
public class TpLeak {
    public Thread start() {
        var thread = new Thread(() -> {
            while (!Thread.currentThread().isInterrupted()) LockSupport.park(this);
        }, "tp-leak-forever");
        thread.setDaemon(true);
        thread.start();
        return thread;
    }
}
