package kr.hirest.plugman.paper.leak;

import io.netty.channel.ChannelInboundHandlerAdapter;
import io.netty.channel.embedded.EmbeddedChannel;
import kr.hirest.plugman.core.model.PluginId;
import kr.hirest.plugman.core.platform.Holder;
import kr.hirest.plugman.core.platform.UnloadTicket;
import kr.hirest.plugman.paper.check.Internals;
import kr.hirest.plugman.paper.testkit.OwnedThread;
import com.mojang.brigadier.Command;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import org.bukkit.plugin.messaging.StandardMessenger;
import org.junit.jupiter.api.Test;

import javax.management.ObjectName;
import java.lang.ref.WeakReference;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.concurrent.locks.LockSupport;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The deadline, the failure rule, the reference rule and the measured time of the cheap probe. */
class PaperLeakProbeTest {
    private final OwnedWorld world = new OwnedWorld();

    private PaperLeakProbe probe(TestView view, java.util.function.LongSupplier clock) {
        return new PaperLeakProbe(view, clock, Duration.ofMillis(2));
    }

    @Test
    void aBudgetThatEndsBetweenGroupsListsTheGroupsThatWereNotReached() {
        var now = new long[1];
        var view = new TestView() {
            @Override
            public java.util.Collection<org.bukkit.World> worlds() {
                now[0] += 5_000_000;
                return super.worlds();
            }
        };
        var holders = probe(view, () -> now[0]).cheap(world.ticket());
        assertEquals(1, holders.size(), holders.toString());
        var left = holders.getFirst();
        assertEquals("leak probe", left.where());
        assertFalse(left.certain());
        assertEquals("not checked: netty handlers, permission attachments (time limit)", left.detail());
    }

    @Test
    void aBudgetThatEndsInsideAGroupNamesThatGroupAsWell() {
        var now = new long[1];
        var reads = new int[1];
        var view = new TestView() {
            @Override
            public java.util.Collection<? extends com.mojang.brigadier.tree.CommandNode<?>> commandRoots() {
                return new java.util.AbstractList<com.mojang.brigadier.tree.CommandNode<Object>>() {
                    @Override
                    public com.mojang.brigadier.tree.CommandNode<Object> get(int index) {
                        reads[0]++;
                        return LiteralArgumentBuilder.<Object>literal("x").build();
                    }

                    @Override
                    public int size() {
                        return 100;
                    }
                };
            }
        };
        var holders = probe(view, () -> now[0] += 1_000_000).cheap(world.ticket());
        assertTrue(reads[0] < 100, "the group went on after the budget was used up: " + reads[0]);
        assertEquals(1, holders.size(), holders.toString());
        assertTrue(holders.getFirst().detail().startsWith("not checked: command nodes, world generators, "), holders.getFirst().detail());
        assertFalse(holders.getFirst().certain());
    }

    @Test
    void aGroupThatThrowsIsReportedAndTheOthersStillRun() throws Exception {
        var owned = (Thread) world.make(OwnedThread.class);
        owned.start();
        var view = new TestView() {
            @Override
            public org.bukkit.plugin.ServicesManager services() {
                throw new IllegalStateException("boom");
            }

            @Override
            public java.util.Collection<org.bukkit.World> worlds() {
                throw new NoClassDefFoundError("missing");
            }
        };
        view.threads.add(owned);
        try {
            var holders = Groups.all(view, world.ticket());
            assertEquals(3, holders.size(), holders.toString());
            assertTrue(holders.contains(new Holder("leak probe", "not checked: services (IllegalStateException)", false)));
            assertTrue(holders.contains(new Holder("leak probe", "not checked: world generators (NoClassDefFoundError)", false)));
            assertTrue(holders.stream().anyMatch(h -> h.where().equals("thread " + owned.getName()) && h.certain()));
        } finally {
            view.clear();
        }
    }

    @Test
    void aTicketWhoseLoadersAreGoneHasNothingToReport() {
        var gone = new UnloadTicket(new PluginId("Target"), "1.0", Path.of("t.jar"), List.of(new WeakReference<>(null)), List.of(), List.of());
        var none = new UnloadTicket(new PluginId("Target"), "1.0", Path.of("t.jar"), List.of(), List.of(), List.of());
        var view = new TestView();
        assertEquals(List.of(), new PaperLeakProbe(view).cheap(gone));
        assertEquals(List.of(), new PaperLeakProbe(view).cheap(none));
    }

    @Test
    void moreThanAHundredHoldersAreCutWithAnUncertainNote() throws Exception {
        var view = new TestView();
        for (var i = 0; i < 120; i++) {
            var thread = (Thread) world.make(OwnedThread.class);
            thread.start();
            view.threads.add(thread);
        }
        try {
            var holders = Groups.all(view, world.ticket());
            assertEquals(Scan.MAX_HOLDERS + 1, holders.size());
            assertEquals(new Holder("leak probe", "more holders were found than are listed", false), holders.getLast());
        } finally {
            view.clear();
        }
    }

    /** Fills the view with objects of every kind; returns a ticket that holds the loader weakly. The loader is out of scope on return. */
    private static UnloadTicket populate(TestView view) throws Exception {
        var world = new OwnedWorld();
        var other = OwnedWorld.outsider("Other");
        var thread = (Thread) world.make(OwnedThread.class);
        thread.start();
        view.threads.add(thread);
        var list = new org.bukkit.event.HandlerList();
        Internals.resolve().misc().handlerLists().remove(list);
        list.register(new org.bukkit.plugin.RegisteredListener((org.bukkit.event.Listener) world.make(Owned.Listener.class),
            (org.bukkit.plugin.EventExecutor) world.make(Owned.Executor.class), org.bukkit.event.EventPriority.NORMAL, world.plugin("Target"), false));
        view.lists.add(list);
        view.registrations.add(new org.bukkit.plugin.RegisteredServiceProvider<Runnable>(Runnable.class, (Runnable) world.make(Owned.Runner.class),
            org.bukkit.plugin.ServicePriority.Normal, other));
        view.messenger.registerIncomingPluginChannel(other, "plugman:in", (org.bukkit.plugin.messaging.PluginMessageListener) world.make(Owned.MessageListener.class));
        view.outgoing.put(world.plugin("Target"), Set.of("plugman:out"));
        view.roots.add(LiteralArgumentBuilder.<Object>literal("home").executes((Command<Object>) world.make(Owned.CommandBody.class)).build());
        var channel = new EmbeddedChannel();
        channel.pipeline().addLast("owned", (io.netty.channel.ChannelHandler) world.make(Owned.ChannelHandler.class));
        view.pipelines.put("Steve", channel.pipeline());
        view.appenders.add((org.apache.logging.log4j.core.Appender) world.make(Owned.Appender.class));
        view.handlers.add((java.util.logging.Handler) world.make(Owned.LogHandler.class));
        view.mbeans.registerMBean(world.make(Owned.Bean.class), new ObjectName("plugman.test:type=Owned"));
        view.walkRoots.add(new WalkRoot("plugin B", new Graph.Box(world.make(Owned.Runner.class)), WalkRoot.UNLIMITED));
        return world.ticket();
    }

    @Test
    void nothingOfThePluginIsKeptAfterTheProbesReturn() throws Exception {
        var view = new TestView();
        var ticket = populate(view);
        var probe = new PaperLeakProbe(view, System::nanoTime, Duration.ofSeconds(30));
        var found = probe.cheap(ticket);
        assertTrue(found.size() >= 2, found.toString());
        assertTrue(found.stream().allMatch(Holder::certain), found.toString());
        var deep = probe.deep(ticket, Duration.ofSeconds(10)).get(60, java.util.concurrent.TimeUnit.SECONDS);
        assertEquals(9, deep.size(), deep.toString());
        assertTrue(deep.stream().allMatch(Holder::certain), deep.toString());
        found = null;
        deep = null;
        view.clear();
        assertTrue(Gc.awaitCleared(Duration.ofSeconds(60), ticket.loaders().getFirst()), "the loader is still reachable after the probes returned");
    }

    @Test
    void theOutgoingChannelsOfAMessengerAreReadThroughTheHandle() {
        var messenger = new StandardMessenger();
        var plugin = OwnedWorld.outsider("Sender");
        messenger.registerOutgoingPluginChannel(plugin, "plugman:x");
        var channels = Internals.resolve().misc().outgoingChannels(messenger);
        assertEquals(Set.of("plugman:x"), channels.get(plugin));
    }

    @Test
    void theCheapProbeFitsTheBudgetWithTwentyPlayersTwoHundredThreadsAndFiveThousandNodes() throws Exception {
        var view = new TestView();
        var parked = new ArrayList<Thread>();
        for (var i = 0; i < 200; i++) {
            var thread = new Thread(() -> LockSupport.park(), "load-" + i);
            thread.setDaemon(true);
            thread.start();
            parked.add(thread);
        }
        view.threads.addAll(parked);
        Command<Object> command = context -> 1;
        for (var i = 0; i < 5000; i++) view.roots.add(LiteralArgumentBuilder.<Object>literal("cmd" + i).executes(command).build());
        var channels = new ArrayList<EmbeddedChannel>();
        for (var i = 0; i < 20; i++) {
            var channel = new EmbeddedChannel();
            for (var h = 0; h < 8; h++) channel.pipeline().addLast("handler-" + h, new ChannelInboundHandlerAdapter());
            channels.add(channel);
            view.pipelines.put("player" + i, channel.pipeline());
        }
        var ticket = world.ticket();
        var probe = new PaperLeakProbe(view);
        try {
            var first = nanosOf(probe, ticket);
            for (var i = 0; i < 400; i++) probe.cheap(ticket);
            var samples = new long[1500];
            for (var i = 0; i < samples.length; i++) samples[i] = nanosOf(probe, ticket);
            Arrays.sort(samples);
            var median = samples[samples.length / 2] / 1e6;
            var p95 = samples[samples.length * 95 / 100] / 1e6;
            System.out.printf("CHEAP-TIMING first=%.3f ms median=%.3f ms p95=%.3f ms max=%.3f ms%n", first / 1e6, median, p95, samples[samples.length - 1] / 1e6);
            assertEquals(List.of(), new PaperLeakProbe(view, System::nanoTime, Duration.ofSeconds(30)).cheap(ticket));
            assertTrue(median <= 20.0, "median " + median + " ms");
            assertTrue(p95 <= 40.0, "p95 " + p95 + " ms");
        } finally {
            channels.forEach(EmbeddedChannel::finishAndReleaseAll);
            parked.forEach(Thread::interrupt);
        }
    }

    private static long nanosOf(PaperLeakProbe probe, UnloadTicket ticket) {
        var start = System.nanoTime();
        probe.cheap(ticket);
        return System.nanoTime() - start;
    }
}
