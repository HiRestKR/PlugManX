package kr.hirest.plugman.velocity.testkit;

import kr.hirest.plugman.core.platform.Tasks;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

/** {@link Tasks} that queues what it is given, so a test runs the delayed and the main work by hand. */
public final class RecordingTasks implements Tasks {
    private final List<Runnable> later = new ArrayList<>();
    private final List<Runnable> main = new ArrayList<>();
    private final List<Duration> delays = new ArrayList<>();

    @Override
    public synchronized void main(Runnable r) {
        main.add(r);
    }

    @Override
    public synchronized void async(Runnable r) {
        later.add(r);
    }

    @Override
    public synchronized void asyncLater(Duration d, Runnable r) {
        delays.add(d);
        later.add(r);
    }

    @Override
    public boolean onMain() {
        return false;
    }

    public synchronized int pending() {
        return later.size() + main.size();
    }

    public synchronized List<Duration> delays() {
        return List.copyOf(delays);
    }

    /** Runs what was queued as delayed, then what that queued for the main thread. */
    public void runAll() {
        List<Runnable> first;
        synchronized (this) {
            first = List.copyOf(later);
            later.clear();
        }
        first.forEach(Runnable::run);
        List<Runnable> second;
        synchronized (this) {
            second = List.copyOf(main);
            main.clear();
        }
        second.forEach(Runnable::run);
    }
}
