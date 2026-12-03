package kr.hirest.plugman.paper.clean;

import io.papermc.paper.plugin.lifecycle.event.LifecycleEvent;
import io.papermc.paper.plugin.lifecycle.event.LifecycleEventOwner;
import io.papermc.paper.plugin.lifecycle.event.types.MonitorableLifecycleEventType;
import io.papermc.paper.threadedregions.scheduler.AsyncScheduler;
import io.papermc.paper.threadedregions.scheduler.FoliaGlobalRegionScheduler;
import kr.hirest.plugman.core.model.CleanCount;
import kr.hirest.plugman.paper.check.Internals;
import kr.hirest.plugman.paper.engine.TargetRef;
import kr.hirest.plugman.paper.lifecycle.LifecycleHandlers;
import kr.hirest.plugman.paper.testkit.FakePlugins;
import org.bukkit.World;
import org.bukkit.event.EventPriority;
import org.bukkit.event.HandlerList;
import org.bukkit.event.Listener;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.RegisteredListener;
import org.bukkit.plugin.ServicesManager;
import org.bukkit.plugin.messaging.StandardMessenger;
import org.bukkit.scheduler.BukkitScheduler;
import org.bukkit.scheduler.BukkitTask;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ResidualDisableTest {
    private static final Internals INTERNALS = Internals.resolve();
    private final List<String> calls = new ArrayList<>();
    private final Plugin target = FakePlugins.plugin("Target");
    private final Plugin lookalike = FakePlugins.plugin("Target");
    private final Plugin other = FakePlugins.plugin("Other");
    private final HandlerList list = new HandlerList();
    private final MonitorableLifecycleEventType<LifecycleEventOwner, LifecycleEvent> type =
        new MonitorableLifecycleEventType<>("residual-test", LifecycleEventOwner.class);
    private final StandardMessenger messenger = new StandardMessenger();
    private final FoliaGlobalRegionScheduler global = new FoliaGlobalRegionScheduler();

    @AfterEach
    void drop() {
        INTERNALS.misc().handlerLists().remove(list);
        INTERNALS.plugins().lifecycleEventTypes().remove(type);
    }

    private BukkitTask task(Plugin owner) {
        return (BukkitTask) Proxy.newProxyInstance(getClass().getClassLoader(), new Class<?>[]{BukkitTask.class}, (p, m, a) -> m.getName().equals("getOwner") ? owner : null);
    }

    private ResidualDisable.Server server() {
        var bukkit = (BukkitScheduler) Proxy.newProxyInstance(getClass().getClassLoader(), new Class<?>[]{BukkitScheduler.class}, (p, m, a) -> {
            if (m.getName().equals("getPendingTasks")) return List.of(task(target), task(other), task(target), task(lookalike));
            calls.add("bukkit." + m.getName());
            return null;
        });
        var async = (AsyncScheduler) Proxy.newProxyInstance(getClass().getClassLoader(), new Class<?>[]{AsyncScheduler.class}, (p, m, a) -> {
            calls.add("async." + m.getName());
            return null;
        });
        var services = (ServicesManager) Proxy.newProxyInstance(getClass().getClassLoader(), new Class<?>[]{ServicesManager.class}, (p, m, a) -> {
            if (m.getName().equals("getKnownServices")) return List.of();
            if (m.getName().equals("getRegistrations")) return java.util.Collections.nCopies(3, null);
            calls.add("services." + m.getName());
            return null;
        });
        var world = (World) Proxy.newProxyInstance(getClass().getClassLoader(), new Class<?>[]{World.class}, (p, m, a) -> {
            if (m.getName().equals("removePluginChunkTickets")) calls.add("tickets." + (a[0] == target));
            return null;
        });
        return new ResidualDisable.Server(bukkit, global, async, services, messenger, () -> List.of(world));
    }

    private ResidualDisable step() {
        return new ResidualDisable(server(), INTERNALS.misc(), new LifecycleHandlers(INTERNALS.plugins()));
    }

    @Test
    void everythingTheServerRegisteredForTheTargetIsCancelledOrUnregisteredByIdentity() {
        global.runDelayed(target, t -> {
        }, 5);
        messenger.registerOutgoingPluginChannel(target, "tp:one");
        messenger.registerOutgoingPluginChannel(target, "tp:two");
        messenger.registerOutgoingPluginChannel(other, "other:one");
        Listener listener = new Listener() {
        };
        list.register(new RegisteredListener(listener, (l, e) -> {
        }, EventPriority.NORMAL, target, false));
        list.register(new RegisteredListener(listener, (l, e) -> {
        }, EventPriority.NORMAL, lookalike, false));
        list.register(new RegisteredListener(listener, (l, e) -> {
        }, EventPriority.NORMAL, other, false));
        type.newHandler(event -> {
        }).registerFrom(target);
        type.newHandler(event -> {
        }).registerFrom(other);
        var ref = new TargetRef(target.getPluginMeta(), target, List.of());

        var report = new Cleaner(List.of(step()), reason -> "").run(ref);

        assertEquals(List.of(), report.failures());
        assertEquals(List.of(new CleanCount("lifecycle-handlers", 1), new CleanCount("tasks", 2), new CleanCount("services", 3),
            new CleanCount("listeners", 1), new CleanCount("channels", 2)), report.counts());
        assertEquals(List.of("bukkit.cancelTasks", "async.cancelTasks", "services.unregisterAll", "tickets.true"), calls);
        assertEquals(1, messenger.getOutgoingChannels(other).size());
        assertEquals(0, messenger.getOutgoingChannels(target).size());
        assertEquals(2, list.getRegisteredListeners().length, "the lookalike's and the other plugin's listeners stay");
        assertEquals(1, new LifecycleHandlers(INTERNALS.plugins()).ownedBy(owner -> owner == other).size());
        assertEquals(0, new LifecycleHandlers(INTERNALS.plugins()).ownedBy(owner -> owner == target).size());
    }

    @Test
    void withoutAPluginInstanceOnlyTheLifecycleHandlersGoByName() {
        type.newHandler(event -> {
        }).registerFrom(target);
        var ref = new TargetRef(target.getPluginMeta(), null, List.of());
        var report = new Cleaner(List.of(step()), reason -> "").run(ref);
        assertEquals(List.of(new CleanCount("lifecycle-handlers", 1)), report.counts());
        assertTrue(calls.isEmpty());
    }
}
