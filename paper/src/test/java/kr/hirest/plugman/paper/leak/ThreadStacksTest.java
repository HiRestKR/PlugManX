package kr.hirest.plugman.paper.leak;

import kr.hirest.plugman.core.platform.Holder;
import kr.hirest.plugman.paper.check.Internals;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.lang.ref.Reference;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Code of the old plugin that runs on a plain {@code Thread}, as {@code new Thread(task)} makes it: only the stack shows
 * whose code it is. The deep probe samples the stacks of the live platform threads.
 */
class ThreadStacksTest {
    private static final String PARKER = Owned.Parker.class.getName();
    private final OwnedWorld world = new OwnedWorld();
    private final TestView view = new TestView();
    private final List<Thread> started = new ArrayList<>();

    @BeforeEach
    void reset() {
        Graph.Flags.HOSTILE_CALLS.set(0);
    }

    @AfterEach
    void stop() throws InterruptedException {
        for (var thread : started) {
            thread.interrupt();
            thread.join(60_000);
        }
        view.clear();
    }

    private Thread run(String name, Runnable task) {
        var thread = new Thread(task, name);
        thread.setDaemon(true);
        thread.start();
        started.add(thread);
        var end = System.nanoTime() + Duration.ofSeconds(60).toNanos();
        while (thread.getState() != Thread.State.WAITING && System.nanoTime() < end) Thread.onSpinWait();
        return thread;
    }

    private List<Holder> deep(kr.hirest.plugman.core.platform.UnloadTicket ticket) throws Exception {
        return new PaperLeakProbe(view).deep(ticket, Duration.ofSeconds(20)).get(60, TimeUnit.SECONDS);
    }

    @Test
    void aPlainThreadThatRunsCodeOfThePluginIsNamedWithTheTopFrameOfThePlugin() throws Exception {
        view.threads.add(run("forever", (Runnable) world.make(Owned.Parker.class)));
        view.threads.add(run("unrelated", () -> java.util.concurrent.locks.LockSupport.park()));
        var holders = deep(world.ticket());
        var stack = holders.stream().filter(h -> h.where().startsWith("thread ")).toList();
        assertEquals(1, stack.size(), holders.toString());
        assertEquals("thread forever", stack.getFirst().where());
        assertEquals("runs " + PARKER + ".run", stack.getFirst().detail());
        assertTrue(stack.getFirst().certain(), "no plugin of that name is loaded");
    }

    @Test
    void whenAPluginOfTheSameNameIsLoadedNowTheThreadMayBelongToTheNewInstance() throws Exception {
        view.threads.add(run("forever", (Runnable) world.make(Owned.Parker.class)));
        view.loaded.add("target");
        var holders = deep(world.ticket());
        assertFalse(holders.stream().filter(h -> h.where().equals("thread forever")).findFirst().orElseThrow().certain());
    }

    @Test
    void aFrameOfAnotherLoaderWithTheSameClassNameDoesNotCount() throws Exception {
        var other = new NamedLoader("other-plugin", Owned.Parker.class);
        view.threads.add(run("elsewhere", (Runnable) other.instance(Owned.Parker.class)));
        var holders = deep(world.ticket());
        assertTrue(holders.stream().noneMatch(h -> h.where().equals("thread elsewhere")), holders.toString());
        Reference.reachabilityFence(other);
    }

    @Test
    void aFrameOfTheOldLoaderCountsByItsNameToo() throws Exception {
        var old = new NamedLoader("old-plugin", Owned.Parker.class);
        view.threads.add(run("named", (Runnable) old.instance(Owned.Parker.class)));
        var holders = deep(OwnedWorld.ticket(OwnedWorld.jar(), old));
        assertTrue(holders.stream().anyMatch(h -> h.where().equals("thread named") && h.certain()), holders.toString());
        Reference.reachabilityFence(old);
    }

    @Test
    void aThreadClassOfAnotherPluginIsNotAskedForItsStack() throws Exception {
        Thread foreign = (Thread) new kr.hirest.plugman.paper.testkit.IsolatedLoader(Foreign.ALL).instance(Foreign.Parked.class);
        foreign.start();
        started.add(foreign);
        view.threads.add(foreign);
        deep(world.ticket());
        assertEquals(0, Graph.Flags.HOSTILE_CALLS.get(), "a method of a plugin thread was called");
    }

    @Test
    void virtualThreadsAreABlindSpotOfTheThreadGroups() throws Exception {
        var live = new LiveServerView(Internals.resolve());
        var task = (Runnable) world.make(Owned.Parker.class);
        var virtual = Thread.ofVirtual().name("virtual-forever").start(task);
        started.add(virtual);
        var platform = run("platform-forever", (Runnable) world.make(Owned.Parker.class));
        var view = new TestView() {
            @Override
            public List<Thread> threads() {
                return live.threads();
            }
        };
        var holders = new PaperLeakProbe(view).deep(world.ticket(), Duration.ofSeconds(20)).get(60, TimeUnit.SECONDS);
        assertTrue(holders.stream().anyMatch(h -> h.where().equals("thread " + platform.getName())), holders.toString());
        assertTrue(holders.stream().noneMatch(h -> h.where().equals("thread virtual-forever")), holders.toString());
        assertTrue(HolderText.BLIND_SPOTS.text().contains("virtual threads"));
    }

    @Test
    void withoutAReadableJarTheStacksAreNotCheckedAndSaySo() throws Exception {
        view.threads.add(run("forever", (Runnable) world.make(Owned.Parker.class)));
        var holders = deep(world.ticketWithoutJar());
        assertEquals(1, holders.stream().filter(h -> h.detail().startsWith("not checked: thread stacks")).count(), holders.toString());
        assertTrue(holders.stream().noneMatch(h -> h.where().equals("thread forever")));
    }

    @Test
    void theSamplingStopsWhenTheTimeIsUp() {
        var names = JarNames.read(OwnedWorld.jar()).orElseThrow();
        var threads = new ArrayList<Thread>();
        for (var i = 0; i < 5; i++) threads.add(run("t" + i, (Runnable) world.make(Owned.Parker.class)));
        var pacer = new Pacer(3_000_000L, 0L, System::nanoTime, () -> false);
        assertEquals(0, ThreadStacks.sample(threads, LoaderSet.of(world.ticket()), names, true, pacer, () -> true).size());
        assertEquals(5, ThreadStacks.sample(threads, LoaderSet.of(world.ticket()), names, true, pacer, () -> false).size());
    }

    @Test
    void theJobStopsWhenItIsCancelledAndTheRestIsOnlyAPause() throws Exception {
        var polls = new java.util.concurrent.atomic.AtomicInteger();
        // the chunk is used up at once and the rest would last a minute; it is cancelled at the sixth look, in the rest
        var pacer = new Pacer(0L, 60_000_000_000L, System::nanoTime, () -> polls.incrementAndGet() > 5);
        org.junit.jupiter.api.Assertions.assertTimeoutPreemptively(Duration.ofSeconds(30), () -> assertFalse(pacer.step(), "cancelled while resting"));
        assertTrue(polls.get() > 5);
    }
}
