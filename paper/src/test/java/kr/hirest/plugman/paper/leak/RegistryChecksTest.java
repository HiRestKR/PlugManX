package kr.hirest.plugman.paper.leak;

import io.papermc.paper.threadedregions.scheduler.ScheduledTask;
import kr.hirest.plugman.core.platform.Holder;
import kr.hirest.plugman.paper.check.Internals;
import org.bukkit.event.EventPriority;
import org.bukkit.event.HandlerList;
import org.bukkit.permissions.Permissible;
import org.bukkit.permissions.PermissionAttachment;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.RegisteredListener;
import org.bukkit.plugin.RegisteredServiceProvider;
import org.bukkit.plugin.ServicePriority;
import org.bukkit.plugin.messaging.PluginMessageListener;
import org.bukkit.scheduler.BukkitWorker;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.locks.LockSupport;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The groups of the cheap probe that look at threads, scheduler tasks, listeners, services, channels and attachments. */
class RegistryChecksTest {
    private final OwnedWorld world = new OwnedWorld();
    private final TestView view = new TestView();
    private final List<HandlerList> created = new ArrayList<>();

    @AfterEach
    void drop() throws InterruptedException {
        Internals.resolve().misc().handlerLists().removeAll(created);
        view.clear();
    }

    private List<Holder> run() {
        return Groups.all(view, world.ticket());
    }

    private static List<Holder> at(List<Holder> holders, String where) {
        return holders.stream().filter(h -> h.where().startsWith(where)).toList();
    }

    private static Thread parked(String name, ClassLoader context) {
        var thread = new Thread(LockSupport::park, name);
        thread.setDaemon(true);
        if (context != null) thread.setContextClassLoader(context);
        thread.start();
        return thread;
    }

    @Test
    void threadsOfAnOwnedClassAndWithAnOwnedContextLoaderAreHolders() {
        var owned = (Thread) world.make(kr.hirest.plugman.paper.testkit.OwnedThread.class);
        owned.setName("old-worker");
        owned.start();
        var neverStarted = (Thread) world.make(kr.hirest.plugman.paper.testkit.OwnedThread.class);
        neverStarted.setName("not-started");
        view.threads.addAll(List.of(owned, parked("pool-1", world.loader), parked("innocent", null), neverStarted));
        var holders = run();
        assertEquals(2, holders.size(), holders.toString());
        assertTrue(at(holders, "thread old-worker").getFirst().detail().contains("belongs to the old plugin"));
        assertTrue(at(holders, "thread pool-1").getFirst().detail().contains("context class loader"));
        assertTrue(holders.stream().allMatch(Holder::certain));
    }

    private static BukkitWorker worker(Plugin owner, int id) {
        return (BukkitWorker) Proxy.newProxyInstance(RegistryChecksTest.class.getClassLoader(), new Class<?>[]{BukkitWorker.class}, (p, m, a) -> switch (m.getName()) {
            case "getOwner" -> owner;
            case "getTaskId" -> id;
            case "getThread" -> null;
            default -> throw new UnsupportedOperationException(m.getName());
        });
    }

    private static ScheduledTask task(Plugin owner) {
        return (ScheduledTask) Proxy.newProxyInstance(RegistryChecksTest.class.getClassLoader(), new Class<?>[]{ScheduledTask.class}, (p, m, a) -> switch (m.getName()) {
            case "getOwningPlugin" -> owner;
            case "getExecutionState" -> ScheduledTask.ExecutionState.RUNNING;
            default -> throw new UnsupportedOperationException(m.getName());
        });
    }

    @Test
    void workersAndAsyncTasksAreMatchedByLoaderNotByPluginName() {
        view.workers.add(worker(world.plugin("Target"), 7));
        view.workers.add(worker(OwnedWorld.outsider("Target"), 8));
        view.asyncTasks.add(task(world.plugin("Target")));
        view.asyncTasks.add(task(OwnedWorld.outsider("Target")));
        var holders = run();
        assertEquals(2, holders.size(), holders.toString());
        assertEquals("Bukkit task 7", at(holders, "Bukkit task").getFirst().where());
        assertTrue(at(holders, "async scheduler task").getFirst().detail().contains("RUNNING"));
    }

    @Test
    void listenerEntriesAreHoldersWhateverPluginRegisteredThem() {
        var list = new HandlerList();
        created.add(list);
        var other = OwnedWorld.outsider("Other");
        var same = OwnedWorld.outsider("Target");
        var listenerOnly = (org.bukkit.event.Listener) world.make(Owned.Listener.class);
        var executorOnly = (org.bukkit.plugin.EventExecutor) world.make(Owned.Executor.class);
        org.bukkit.event.Listener plain = new org.bukkit.event.Listener() {
        };
        org.bukkit.plugin.EventExecutor plainExecutor = (l, e) -> {
        };
        list.register(new RegisteredListener(listenerOnly, plainExecutor, EventPriority.NORMAL, other, false));
        list.register(new RegisteredListener(plain, executorOnly, EventPriority.NORMAL, other, false));
        list.register(new RegisteredListener(plain, plainExecutor, EventPriority.NORMAL, world.plugin("Target"), false));
        list.register(new RegisteredListener(plain, plainExecutor, EventPriority.HIGH, same, false));
        view.lists.add(list);
        var holders = run();
        assertEquals(3, holders.size(), holders.toString());
        assertTrue(holders.stream().anyMatch(h -> h.detail().startsWith("listener ") && h.detail().endsWith("registered for plugin Other")));
        assertTrue(holders.stream().anyMatch(h -> h.detail().startsWith("executor ")));
        assertTrue(holders.stream().anyMatch(h -> h.detail().startsWith("an entry of the old plugin")));
    }

    @Test
    void aHostileListenerIsNeverAskedForText() {
        var list = new HandlerList();
        created.add(list);
        var hostile = (org.bukkit.event.Listener) world.make(Owned.Hostile.class);
        list.register(new RegisteredListener(hostile, (l, e) -> {
        }, EventPriority.NORMAL, OwnedWorld.outsider("Other"), false));
        view.lists.add(list);
        var holders = run();
        assertEquals(1, holders.size(), holders.toString());
        assertTrue(holders.getFirst().detail().contains("Owned$Hostile"));
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    private void register(Class<?> service, Object provider, Plugin plugin) {
        view.registrations.add(new RegisteredServiceProvider(service, provider, ServicePriority.Normal, plugin));
    }

    @Test
    void servicesAreHoldersByTheirTypeProviderOrPlugin() throws ClassNotFoundException {
        var other = OwnedWorld.outsider("Other");
        register(Runnable.class, world.make(Owned.Runner.class), other);
        register(CharSequence.class, "plain", world.plugin("Target"));
        register(world.loader.loadClass(Owned.BeanMBean.class.getName()), world.make(Owned.Bean.class), other);
        register(Comparable.class, "plain", OwnedWorld.outsider("Target"));
        var holders = run();
        assertEquals(3, holders.size(), holders.toString());
        assertTrue(at(holders, "service java.lang.Runnable").getFirst().detail().startsWith("its provider"));
        assertTrue(at(holders, "service java.lang.CharSequence").getFirst().detail().startsWith("its plugin"));
        assertTrue(holders.stream().anyMatch(h -> h.detail().startsWith("the service class")));
    }

    @Test
    void pluginChannelsAreHoldersIncomingByListenerAndOutgoingByPlugin() {
        var other = OwnedWorld.outsider("Other");
        view.messenger.registerIncomingPluginChannel(other, "plugman:in", (PluginMessageListener) world.make(Owned.MessageListener.class));
        PluginMessageListener plain = (channel, player, message) -> {
        };
        view.messenger.registerIncomingPluginChannel(other, "plugman:plain", plain);
        view.outgoing.put(world.plugin("Target"), Set.of("plugman:out"));
        view.outgoing.put(OwnedWorld.outsider("Target"), Set.of("plugman:plain-out"));
        var holders = run();
        assertEquals(2, holders.size(), holders.toString());
        assertEquals("plugin channel plugman:in", at(holders, "plugin channel plugman:in").getFirst().where());
        assertTrue(holders.stream().anyMatch(h -> h.detail().contains("plugman:out")));
    }

    @Test
    void permissionAttachmentsOfTheOldPluginAreHolders() {
        var permissible = (Permissible) Proxy.newProxyInstance(getClass().getClassLoader(), new Class<?>[]{Permissible.class}, (p, m, a) -> null);
        view.attachments.put("Steve", List.of(new PermissionAttachment(world.plugin("Target"), permissible),
            new PermissionAttachment(OwnedWorld.outsider("Target"), permissible)));
        view.console.add(new PermissionAttachment(world.plugin("Target"), permissible));
        var holders = run();
        assertEquals(2, holders.size(), holders.toString());
        assertTrue(holders.stream().anyMatch(h -> h.detail().contains("player Steve")));
        assertTrue(holders.stream().anyMatch(h -> h.detail().startsWith("of the console")));
        assertFalse(holders.getFirst().detail().contains("@"));
    }
}
