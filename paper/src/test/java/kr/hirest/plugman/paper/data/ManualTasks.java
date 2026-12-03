package kr.hirest.plugman.paper.data;

import kr.hirest.plugman.core.platform.Tasks;

import java.time.Duration;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;

/** Runs nothing by itself. */
final class ManualTasks implements Tasks {
    record Later(Duration delay, Runnable task) {
    }

    final Deque<Runnable> main = new ArrayDeque<>();
    final List<Later> later = new ArrayList<>();
    boolean closed;

    /** Everything that is due later, then every main task. */
    void round() {
        var due = List.copyOf(later);
        later.clear();
        due.forEach(l -> l.task().run());
        while (!main.isEmpty()) main.poll().run();
    }

    @Override
    public void main(Runnable r) {
        if (closed) throw new IllegalStateException("tasks are closed");
        main.add(r);
    }

    @Override
    public void async(Runnable r) {
        throw new UnsupportedOperationException();
    }

    @Override
    public void asyncLater(Duration d, Runnable r) {
        later.add(new Later(d, r));
    }

    @Override
    public boolean onMain() {
        return true;
    }
}
