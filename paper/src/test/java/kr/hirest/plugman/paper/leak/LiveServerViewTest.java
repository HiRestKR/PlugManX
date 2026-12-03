package kr.hirest.plugman.paper.leak;

import kr.hirest.plugman.core.platform.Holder;
import kr.hirest.plugman.paper.check.Internals;
import kr.hirest.plugman.paper.testkit.OwnedThread;
import org.junit.jupiter.api.Test;

import javax.management.ObjectName;
import java.lang.management.ManagementFactory;
import java.time.Duration;
import java.util.Collection;
import java.util.List;
import java.util.logging.Handler;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The suppliers of {@link LiveServerView} that need no server, run against the JVM of the test. */
class LiveServerViewTest {
    @Test
    void threadsHandlerListsJmxDriversLogAppendersAndJulHandlersAreReadFromTheJvm() throws Exception {
        var world = new OwnedWorld();
        var live = new LiveServerView(Internals.resolve());
        var view = new TestView() {
            @Override
            public List<Thread> threads() {
                return live.threads();
            }

            @Override
            public Collection<org.bukkit.event.HandlerList> handlerLists() {
                return live.handlerLists();
            }

            @Override
            public javax.management.MBeanServer mbeans() {
                return live.mbeans();
            }

            @Override
            public Collection<org.apache.logging.log4j.core.Appender> appenders() {
                return live.appenders();
            }

            @Override
            public Collection<Handler> julHandlers() {
                return live.julHandlers();
            }
        };
        var thread = (Thread) world.make(OwnedThread.class);
        thread.setName("live-owned");
        thread.start();
        var logger = Logger.getLogger("plugman.leaktest");
        var handler = (Handler) world.make(Owned.LogHandler.class);
        var bean = new ObjectName("plugman.livetest:type=Owned");
        var server = ManagementFactory.getPlatformMBeanServer();
        server.registerMBean(world.make(Owned.Bean.class), bean);
        logger.addHandler(handler);
        try {
            var probe = new PaperLeakProbe(view, System::nanoTime, Duration.ofSeconds(30));
            var holders = new java.util.ArrayList<>(probe.cheap(world.ticket()));
            holders.addAll(probe.deep(world.ticket(), Duration.ofSeconds(20)).get(60, java.util.concurrent.TimeUnit.SECONDS));
            assertEquals(3, holders.size(), holders.toString());
            assertTrue(holders.stream().anyMatch(h -> h.where().equals("thread live-owned")));
            assertTrue(holders.stream().anyMatch(h -> h.where().equals("JUL handler")));
            assertTrue(holders.stream().anyMatch(h -> h.where().equals("JMX bean plugman.livetest:type=Owned")));
            assertTrue(holders.stream().allMatch(Holder::certain));
        } finally {
            logger.removeHandler(handler);
            server.unregisterMBean(bean);
            thread.interrupt();
            thread.join(60_000);
        }
    }
}
