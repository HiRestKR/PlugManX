package kr.hirest.plugman.paper.command;

import kr.hirest.plugman.core.platform.Tasks;
import org.bukkit.entity.Player;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CommandResendTest {
    /** Ticks only when told to; {@code main} never runs inline. */
    private static final class FakeTasks implements Tasks {
        final ArrayDeque<Runnable> queue = new ArrayDeque<>();
        boolean onMain = true;
        boolean closed;

        @Override
        public void main(Runnable r) {
            if (closed) throw new IllegalStateException("closed");
            queue.add(r);
        }

        @Override
        public void async(Runnable r) {
            throw new UnsupportedOperationException();
        }

        @Override
        public void asyncLater(Duration d, Runnable r) {
            throw new UnsupportedOperationException();
        }

        @Override
        public boolean onMain() {
            return onMain;
        }

        void tick() {
            queue.poll().run();
        }
    }

    private static final class Fake {
        final UUID id = UUID.randomUUID();
        final AtomicInteger resends = new AtomicInteger();
        boolean online = true;
        boolean connected = true;
        RuntimeException failure;
        final Player player = (Player) Proxy.newProxyInstance(Player.class.getClassLoader(), new Class<?>[]{Player.class}, (proxy, method, args) -> switch (method.getName()) {
            case "getUniqueId" -> id;
            case "isOnline" -> online;
            case "isConnected" -> connected;
            case "updateCommands" -> {
                if (failure != null) throw failure;
                resends.incrementAndGet();
                yield null;
            }
            case "hashCode" -> System.identityHashCode(proxy);
            case "equals" -> proxy == args[0];
            default -> throw new UnsupportedOperationException(method.getName());
        });
    }

    private final FakeTasks tasks = new FakeTasks();
    private final CommandResend resend = new CommandResend(tasks);

    private static List<Fake> players(int count) {
        var out = new ArrayList<Fake>();
        for (int i = 0; i < count; i++) out.add(new Fake());
        return out;
    }

    private static List<Player> of(List<Fake> fakes) {
        return fakes.stream().map(f -> f.player).toList();
    }

    @Test
    void everyPlayerGetsExactlyOneResendInSlicesOf25PerTick() {
        var fakes = players(60);
        var progress = resend.start(of(fakes));
        assertEquals(60, progress.planned());
        assertEquals(25, progress.sent());
        assertFalse(progress.done());
        assertEquals(1, tasks.queue.size());
        tasks.tick();
        assertEquals(50, progress.sent());
        tasks.tick();
        assertEquals(60, progress.sent());
        assertTrue(progress.done());
        assertTrue(tasks.queue.isEmpty());
        for (var fake : fakes) assertEquals(1, fake.resends.get());
        assertEquals(0, progress.skipped());
    }

    @Test
    void aPlayerListedTwiceCountsOnce() {
        var fakes = players(3);
        var listed = new ArrayList<>(of(fakes));
        listed.addAll(of(fakes));
        var progress = resend.start(listed);
        assertEquals(3, progress.planned());
        for (var fake : fakes) assertEquals(1, fake.resends.get());
    }

    @Test
    void aPlayerWhoLeftBeforeTheSliceIsSkippedAndOneWhoJoinedLaterIsNotInTheSnapshot() {
        var fakes = players(30);
        var progress = resend.start(of(fakes));
        var late = new Fake();
        fakes.get(27).connected = false;
        tasks.tick();
        assertTrue(progress.done());
        assertEquals(29, progress.sent());
        assertEquals(1, progress.skipped());
        assertEquals(0, fakes.get(27).resends.get());
        assertEquals(0, late.resends.get());
    }

    @Test
    void aPlayerWhoLeftAndCameBackBetweenSlicesIsSkippedBecauseTheOldHandleIsNoLongerConnected() {
        var fakes = players(30);
        var progress = resend.start(of(fakes));
        fakes.get(27).connected = false;
        fakes.get(27).online = true;
        tasks.tick();
        assertEquals(29, progress.sent());
        assertEquals(1, progress.skipped());
        assertEquals(0, fakes.get(27).resends.get());
    }

    @Test
    void nothingRunsInlineWhenTheCallerIsNotOnTheMainThread() {
        tasks.onMain = false;
        var fakes = players(2);
        var progress = resend.start(of(fakes));
        assertEquals(0, progress.sent());
        assertEquals(1, tasks.queue.size());
        tasks.tick();
        assertEquals(2, progress.sent());
    }

    @Test
    void aFailingPlayerIsRecordedAndTheRestStillGetTheirs() {
        var fakes = players(3);
        fakes.get(1).failure = new IllegalStateException("boom");
        var progress = resend.start(of(fakes));
        assertEquals(2, progress.sent());
        assertEquals(1, progress.skipped());
        assertEquals(1, progress.failures().size());
        assertTrue(progress.failures().getFirst().contains("boom"));
    }

    @Test
    void closedTasksSkipTheRestAndStillFinish() {
        var progress = resend.start(of(players(60)));
        tasks.closed = true;
        tasks.tick();
        assertEquals(50, progress.sent());
        assertEquals(10, progress.skipped());
        assertTrue(progress.done());
    }

    @Test
    void anEmptySnapshotIsDoneAtOnceAndCallbacksRunWhenTheLastSliceDid() {
        var nobody = resend.start(List.of());
        assertTrue(nobody.done());
        var ran = new AtomicInteger();
        nobody.onDone(ran::incrementAndGet);
        assertEquals(1, ran.get());

        var progress = resend.start(of(players(30)));
        progress.onDone(ran::incrementAndGet);
        assertEquals(1, ran.get());
        tasks.tick();
        assertEquals(2, ran.get());
    }

    @Test
    void nothingElseInThePackageResendsCommands() throws IOException {
        try (var files = Files.list(Path.of("src/main/java/kr/hirest/plugman/paper/command"))) {
            for (var file : files.filter(f -> f.toString().endsWith(".java")).toList()) {
                var text = Files.readString(file);
                boolean resends = text.contains("updateCommands(") || text.contains("syncCommands(");
                assertEquals(file.getFileName().toString().equals("CommandResend.java"), resends, file.toString());
            }
        }
    }
}
