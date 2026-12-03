package kr.hirest.plugman.paper.leak;

import com.mojang.brigadier.tree.CommandNode;
import io.netty.channel.ChannelPipeline;
import io.papermc.paper.threadedregions.scheduler.ScheduledTask;
import org.bukkit.World;
import org.bukkit.event.HandlerList;
import org.bukkit.permissions.PermissionAttachment;
import org.bukkit.plugin.ServicesManager;
import org.bukkit.plugin.messaging.Messenger;
import org.bukkit.scheduler.BukkitWorker;

import javax.management.MBeanServer;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * The live objects the cheap probe looks at, behind one seam so that tests can offer real objects of throw-away class
 * loaders without a server. Main thread. A method may throw: the probe then reports its group as not checked.
 */
public interface ServerView {
    /** Every live platform thread. */
    List<Thread> threads();

    /** Active Bukkit workers. */
    List<BukkitWorker> workers();

    /** The async scheduler's tasks, running or not. */
    Collection<? extends ScheduledTask> asyncTasks();

    /** The netty pipeline of every online player, by player name. */
    Map<String, ChannelPipeline> pipelines();

    /** The children of the root command node. */
    Collection<? extends CommandNode<?>> commandRoots();

    ServicesManager services();

    Messenger messenger();

    /** Plugin to the outgoing plugin channels it registered. */
    Map<?, ? extends Collection<String>> outgoingChannels();

    Collection<HandlerList> handlerLists();

    Collection<World> worlds();

    /** Permission attachments of every online player, by player name. */
    Map<String, ? extends Collection<PermissionAttachment>> attachments();

    /** Permission attachments of the console sender. */
    Collection<PermissionAttachment> consoleAttachments();

    /**
     * Where the graph walk starts: every other plugin instance, the server objects and the async scheduler tasks. Unlike
     * the other methods this one is called on the walk thread, so it may only read what any thread may read.
     */
    List<WalkRoot> walkRoots();

    /** The lower-case names of the plugins that are loaded now. Any thread, like {@link #walkRoots}. */
    Set<String> loadedPluginNames();

    MBeanServer mbeans();

    /** The appenders of the Log4j configuration. */
    Collection<org.apache.logging.log4j.core.Appender> appenders();

    /** The handlers of every JUL logger. */
    Collection<java.util.logging.Handler> julHandlers();
}
