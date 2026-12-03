package kr.hirest.plugman.paper.command;

import kr.hirest.plugman.core.platform.Tasks;
import org.bukkit.entity.Player;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.UUID;

/**
 * The one command resend of an operation (design section 7, F4). Every player online when {@link #start} is called gets
 * {@code updateCommands()} exactly once, 25 players per tick on the server's main thread; the first slice runs at once
 * when the caller is on the main thread. A player counts as gone when his own handle is no longer connected: {@code isOnline}
 * looks the player up by id, so it is true again for a player who left and came back. A player who joins meanwhile gets the tree from the server on joining and is
 * not in the snapshot. Nothing else in this package resends commands.
 */
public final class CommandResend {
    /** Players per tick. */
    public static final int SLICE = 25;

    /** Live counts of one resend. Main thread only. */
    public static final class Progress {
        private final int planned;
        private int sent;
        private int skipped;
        private boolean done;
        private final List<String> failures = new ArrayList<>();
        private final List<Runnable> afterwards = new ArrayList<>();

        private Progress(int planned) {
            this.planned = planned;
        }

        /** Players in the snapshot. */
        public int planned() {
            return planned;
        }

        public int sent() {
            return sent;
        }

        /** Players who were gone when their slice came, plus those never reached because the tasks were closed. */
        public int skipped() {
            return skipped;
        }

        /** Players whose resend threw, with the cause; they are counted in {@link #skipped()}. */
        public List<String> failures() {
            return List.copyOf(failures);
        }

        public boolean done() {
            return done;
        }

        /** Runs {@code task} when every slice has run, at once when that is already so. */
        public void onDone(Runnable task) {
            if (done) task.run();
            else afterwards.add(task);
        }

        private void finish() {
            done = true;
            var tasks = List.copyOf(afterwards);
            afterwards.clear();
            tasks.forEach(Runnable::run);
        }
    }

    private final Tasks tasks;

    public CommandResend(Tasks tasks) {
        this.tasks = tasks;
    }

    /** Resends to the given players, once each (a player listed twice counts once). Call on the main thread. */
    public Progress start(Collection<? extends Player> players) {
        var unique = new LinkedHashMap<UUID, Player>();
        for (var player : players) unique.putIfAbsent(player.getUniqueId(), player);
        var progress = new Progress(unique.size());
        var queue = new ArrayDeque<>(unique.values());
        if (queue.isEmpty()) {
            progress.finish();
            return progress;
        }
        if (tasks.onMain()) slice(queue, progress);
        else schedule(queue, progress);
        return progress;
    }

    private void slice(ArrayDeque<Player> queue, Progress progress) {
        for (int i = 0; i < SLICE && !queue.isEmpty(); i++) {
            var player = queue.poll();
            if (!player.isConnected()) {
                progress.skipped++;
                continue;
            }
            try {
                player.updateCommands();
                progress.sent++;
            } catch (RuntimeException e) {
                progress.skipped++;
                progress.failures.add(player.getUniqueId() + ": " + e);
            }
        }
        if (queue.isEmpty()) progress.finish();
        else schedule(queue, progress);
    }

    private void schedule(ArrayDeque<Player> queue, Progress progress) {
        try {
            tasks.main(() -> slice(queue, progress));
        } catch (RuntimeException closed) {
            progress.skipped += queue.size();
            progress.failures.add("tasks closed: " + closed.getMessage());
            queue.clear();
            progress.finish();
        }
    }
}
