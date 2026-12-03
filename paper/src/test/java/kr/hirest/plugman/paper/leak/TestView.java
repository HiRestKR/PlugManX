package kr.hirest.plugman.paper.leak;

import com.mojang.brigadier.tree.CommandNode;
import io.netty.channel.ChannelPipeline;
import io.papermc.paper.threadedregions.scheduler.ScheduledTask;
import org.apache.logging.log4j.core.Appender;
import org.bukkit.World;
import org.bukkit.event.HandlerList;
import org.bukkit.permissions.PermissionAttachment;
import org.bukkit.plugin.RegisteredServiceProvider;
import org.bukkit.plugin.ServicesManager;
import org.bukkit.plugin.messaging.Messenger;
import org.bukkit.plugin.messaging.StandardMessenger;
import org.bukkit.scheduler.BukkitWorker;

import javax.management.MBeanServer;
import javax.management.MBeanServerFactory;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.logging.Handler;

/** A server in the hand of a test: every list is empty until the test fills it. */
class TestView implements ServerView {
    final List<Thread> threads = new ArrayList<>();
    final List<BukkitWorker> workers = new ArrayList<>();
    final List<ScheduledTask> asyncTasks = new ArrayList<>();
    final Map<String, ChannelPipeline> pipelines = new LinkedHashMap<>();
    final List<CommandNode<?>> roots = new ArrayList<>();
    final List<RegisteredServiceProvider<?>> registrations = new ArrayList<>();
    Messenger messenger = new StandardMessenger();
    final Map<Object, Set<String>> outgoing = new LinkedHashMap<>();
    final List<HandlerList> lists = new ArrayList<>();
    final List<World> worlds = new ArrayList<>();
    final Map<String, List<PermissionAttachment>> attachments = new LinkedHashMap<>();
    final List<PermissionAttachment> console = new ArrayList<>();
    final Set<String> loaded = new HashSet<>();
    final List<WalkRoot> walkRoots = new ArrayList<>();
    MBeanServer mbeans = MBeanServerFactory.newMBeanServer();
    final List<Appender> appenders = new ArrayList<>();
    final List<Handler> handlers = new ArrayList<>();

    @Override
    public List<Thread> threads() {
        return threads;
    }

    @Override
    public List<BukkitWorker> workers() {
        return workers;
    }

    @Override
    public Collection<? extends ScheduledTask> asyncTasks() {
        return asyncTasks;
    }

    @Override
    public Map<String, ChannelPipeline> pipelines() {
        return pipelines;
    }

    @Override
    public Collection<? extends CommandNode<?>> commandRoots() {
        return roots;
    }

    @Override
    public ServicesManager services() {
        return (ServicesManager) Proxy.newProxyInstance(TestView.class.getClassLoader(), new Class<?>[]{ServicesManager.class}, (proxy, method, args) -> switch (method.getName()) {
            case "getKnownServices" -> registrations.stream().map(RegisteredServiceProvider::getService).collect(java.util.stream.Collectors.toCollection(java.util.LinkedHashSet::new));
            case "getRegistrations" -> registrations.stream().filter(r -> r.getService() == args[0]).toList();
            default -> throw new UnsupportedOperationException(method.getName());
        });
    }

    @Override
    public Messenger messenger() {
        return messenger;
    }

    @Override
    public Map<?, ? extends Collection<String>> outgoingChannels() {
        return outgoing;
    }

    @Override
    public Collection<HandlerList> handlerLists() {
        return lists;
    }

    @Override
    public Collection<World> worlds() {
        return worlds;
    }

    @Override
    public Map<String, ? extends Collection<PermissionAttachment>> attachments() {
        return attachments;
    }

    @Override
    public Collection<PermissionAttachment> consoleAttachments() {
        return console;
    }

    @Override
    public List<WalkRoot> walkRoots() {
        return walkRoots;
    }

    @Override
    public Set<String> loadedPluginNames() {
        return loaded;
    }

    @Override
    public MBeanServer mbeans() {
        return mbeans;
    }

    @Override
    public Collection<Appender> appenders() {
        return appenders;
    }

    @Override
    public Collection<Handler> julHandlers() {
        return handlers;
    }

    /** Drops everything the view holds and stops the threads, as the server does when the plugin is really gone. */
    void clear() throws InterruptedException {
        for (var thread : threads) {
            thread.interrupt();
            thread.join(60_000);
        }
        threads.clear();
        workers.clear();
        asyncTasks.clear();
        pipelines.clear();
        roots.clear();
        registrations.clear();
        messenger = new StandardMessenger();
        outgoing.clear();
        lists.clear();
        worlds.clear();
        attachments.clear();
        console.clear();
        loaded.clear();
        walkRoots.clear();
        mbeans = MBeanServerFactory.newMBeanServer();
        appenders.clear();
        handlers.clear();
    }
}
