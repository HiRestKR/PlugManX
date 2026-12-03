package kr.hirest.plugman.paper.leak;

import com.mojang.brigadier.tree.CommandNode;
import kr.hirest.plugman.core.platform.Holder;
import kr.hirest.plugman.paper.testkit.IsolatedLoader;
import org.bukkit.command.Command;
import org.bukkit.event.EventPriority;
import org.bukkit.event.HandlerList;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.RegisteredListener;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;
import java.time.Duration;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Review finding 12: the cheap probe runs on the main thread, so it calls only code of the server and the JDK. Methods
 * that a plugin can override are not called on classes of another plugin, and not on classes of the old plugin either
 * (its loader may be closed); their class names are used instead.
 */
class UntrustedCodeTest {
    private final OwnedWorld world = new OwnedWorld();
    private final IsolatedLoader foreign = new IsolatedLoader(Foreign.ALL);
    private final TestView view = new TestView();

    @BeforeEach
    void reset() {
        Graph.Flags.HOSTILE_CALLS.set(0);
    }

    @AfterEach
    void drop() throws InterruptedException {
        view.clear();
    }

    private List<Holder> run() {
        return Groups.all(view, world.ticket());
    }

    @SuppressWarnings("unchecked")
    private <T> T other(Class<?> fixture) {
        return (T) foreign.instance(fixture);
    }

    @Test
    void theContextLoaderOfAThreadOfAnotherPluginIsNotAsked() {
        Thread thread = other(Foreign.Parked.class);
        thread.start();
        view.threads.add(thread);
        assertEquals(List.of(), run());
        assertEquals(0, Graph.Flags.HOSTILE_CALLS.get(), "getContextClassLoader of a plugin thread was called");
    }

    @Test
    void aBukkitCommandOfAnotherPluginIsNotAskedForItsPlugin() {
        Command command = other(Foreign.Identified.class);
        assertNull(CommandChecks.bukkitPart(command, LoaderSet.of(world.ticket())));
        assertEquals(0, Graph.Flags.HOSTILE_CALLS.get(), "getPlugin of a plugin command was called");
    }

    @Test
    void aCommandNodeOfAnotherPluginIsNotAskedForItsParts() {
        CommandNode<?> node = other(Foreign.Node.class);
        view.roots.add(node);
        assertEquals(List.of(), run());
        assertEquals(0, Graph.Flags.HOSTILE_CALLS.get(), "a getter of a plugin command node was called");
    }

    @Test
    void anAppenderOfTheOldPluginIsNamedByItsClassAndNotAsked() throws Exception {
        view.appenders.add((org.apache.logging.log4j.core.Appender) world.make(Owned.Appender.class));
        var holders = new PaperLeakProbe(view).deep(world.ticket(), Duration.ofSeconds(20)).get(60, java.util.concurrent.TimeUnit.SECONDS);
        assertEquals(1, holders.size(), holders.toString());
        assertEquals("Log4j appender " + Owned.Appender.class.getName(), holders.getFirst().where());
        assertEquals(0, Graph.Flags.HOSTILE_CALLS.get(), "getName of an old appender was called");
    }

    private Plugin countingPlugin(ClassLoader definedBy, String name) {
        return (Plugin) Proxy.newProxyInstance(definedBy, new Class<?>[]{Plugin.class}, (proxy, method, args) -> {
            if (method.getName().equals("getName")) {
                Graph.Flags.HOSTILE_CALLS.incrementAndGet();
                return name;
            }
            return method.getName().equals("hashCode") ? System.identityHashCode(proxy) : method.getName().equals("equals") ? proxy == args[0] : null;
        });
    }

    @Test
    void thePluginNamesInATextComeFromTheTicketOrAreClassNamesAndNotFromAskingPlugins() {
        var list = new HandlerList();
        view.lists.add(list);
        var elsewhere = countingPlugin(foreign, "Elsewhere");
        var listener = (org.bukkit.event.Listener) world.make(Owned.Listener.class);
        list.register(new RegisteredListener(listener, (l, e) -> {
        }, EventPriority.NORMAL, elsewhere, false));
        list.register(new RegisteredListener(listener, (l, e) -> {
        }, EventPriority.HIGH, world.plugin("Renamed"), false));
        try {
            var holders = run();
            assertEquals(2, holders.size(), holders.toString());
            assertTrue(holders.stream().anyMatch(h -> h.detail().endsWith("registered for plugin " + elsewhere.getClass().getName())), holders.toString());
            assertTrue(holders.stream().anyMatch(h -> h.detail().endsWith("registered for plugin Target")), holders.toString());
            assertEquals(0, Graph.Flags.HOSTILE_CALLS.get(), "getName of a plugin was called");
        } finally {
            kr.hirest.plugman.paper.check.Internals.resolve().misc().handlerLists().remove(list);
        }
    }
}
