package kr.hirest.plugman.paper.leak;

import kr.hirest.plugman.paper.check.Internals;
import org.bukkit.command.Command;
import org.bukkit.command.PluginCommand;
import org.bukkit.event.EventPriority;
import org.bukkit.event.HandlerList;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.RegisteredListener;
import org.bukkit.plugin.RegisteredServiceProvider;
import org.bukkit.plugin.ServicePriority;
import org.bukkit.scheduler.BukkitTask;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The objects that the server holds for plugins are starts of the walk, so that the statics of their classes are reached. */
class ExtraRootsTest {
    private final OwnedWorld world = new OwnedWorld();
    private final List<HandlerList> created = new ArrayList<>();
    private final Plugin other = OwnedWorld.outsider("Other");

    @AfterEach
    void drop() {
        Internals.resolve().misc().handlerLists().removeAll(created);
    }

    @Test
    void theListenerAndTheExecutorOfEveryEntryAreStartsOnceAndOnlyWhenTheyBelongToAPlugin() {
        var list = new HandlerList();
        created.add(list);
        var listener = (org.bukkit.event.Listener) world.make(Owned.Listener.class);
        var executor = (org.bukkit.plugin.EventExecutor) world.make(Owned.Executor.class);
        org.bukkit.plugin.EventExecutor ofTheServer = (l, e) -> {
        };
        list.register(new RegisteredListener(listener, ofTheServer, EventPriority.NORMAL, other, false));
        list.register(new RegisteredListener(listener, executor, EventPriority.HIGH, other, false));
        var extra = new ExtraRoots();
        extra.listeners(List.of(list));
        assertEquals(2, extra.roots().size(), "the listener once, the executor once, the lambda of the server never");
        assertSame(listener, extra.roots().get(0).start());
        assertEquals("plugin Other", extra.roots().get(0).label());
        assertEquals(WalkRoot.UNLIMITED, extra.roots().get(0).maxDepth());
        assertSame(executor, extra.roots().get(1).start());
    }

    @Test
    void theProviderOfAServiceIsAStartAndAProviderOfTheServerIsNot() {
        var view = new TestView();
        var provider = world.make(Owned.Runner.class);
        view.registrations.add(new RegisteredServiceProvider<Runnable>(Runnable.class, (Runnable) provider, ServicePriority.Normal, other));
        view.registrations.add(new RegisteredServiceProvider<CharSequence>(CharSequence.class, "text", ServicePriority.Normal, other));
        var extra = new ExtraRoots();
        extra.services(view.services());
        assertEquals(1, extra.roots().size());
        assertSame(provider, extra.roots().getFirst().start());
        assertEquals("plugin Other", extra.roots().getFirst().label());
    }

    private static PluginCommand pluginCommand(String name, Plugin owner) throws ReflectiveOperationException {
        var constructor = PluginCommand.class.getDeclaredConstructor(String.class, Plugin.class);
        constructor.setAccessible(true);
        return constructor.newInstance(name, owner);
    }

    @Test
    void theExecutorAndTheTabCompleterOfAPluginCommandAreStarts() throws Exception {
        var command = pluginCommand("home", other);
        var executor = (org.bukkit.command.CommandExecutor) world.make(Owned.CommandRunner.class);
        command.setExecutor(executor);
        command.setTabCompleter((org.bukkit.command.TabCompleter) executor);
        var plain = (Command) world.make(Owned.BukkitCommand.class);
        var extra = new ExtraRoots();
        extra.commands(List.of(command, plain));
        assertEquals(2, extra.roots().size(), "the executor and the completer are one object; the plain command itself is a start");
        assertSame(executor, extra.roots().get(0).start());
        assertSame(plain, extra.roots().get(1).start());
    }

    private BukkitTask task(Plugin owner) {
        return (BukkitTask) Proxy.newProxyInstance(getClass().getClassLoader(), new Class<?>[]{BukkitTask.class}, (proxy, method, args) -> switch (method.getName()) {
            case "getOwner" -> owner;
            case "hashCode" -> System.identityHashCode(proxy);
            case "equals" -> proxy == args[0];
            default -> throw new UnsupportedOperationException(method.getName());
        });
    }

    @Test
    void pendingTasksAreStartsAndTheNumberOfStartsIsBounded() {
        var extra = new ExtraRoots();
        var tasks = new ArrayList<BukkitTask>();
        for (var i = 0; i < ExtraRoots.MAX + 5000; i++) tasks.add(task(other));
        extra.tasks(tasks);
        assertEquals(ExtraRoots.MAX, extra.roots().size());
        assertTrue(extra.roots().stream().allMatch(root -> root.label().equals("plugin Other")));
    }
}
