package kr.hirest.plugman.paper.leak;

import com.mojang.brigadier.tree.CommandNode;
import io.netty.channel.ChannelPipeline;
import io.papermc.paper.command.brigadier.PaperCommands;
import io.papermc.paper.threadedregions.scheduler.FoliaAsyncScheduler;
import io.papermc.paper.threadedregions.scheduler.ScheduledTask;
import kr.hirest.plugman.paper.check.Internals;
import kr.hirest.plugman.paper.check.MissingInternalException;
import kr.hirest.plugman.paper.clean.QuietCheck;
import kr.hirest.plugman.paper.clean.ResidualDisable;
import org.apache.logging.log4j.core.Appender;
import org.apache.logging.log4j.core.LoggerContext;
import io.netty.channel.Channel;
import net.minecraft.server.network.ServerGamePacketListenerImpl;
import org.bukkit.Bukkit;
import org.bukkit.World;
import org.bukkit.command.Command;
import org.bukkit.craftbukkit.CraftServer;
import org.bukkit.craftbukkit.command.ServerCommandSender;
import org.bukkit.craftbukkit.entity.CraftHumanEntity;
import org.bukkit.craftbukkit.entity.CraftPlayer;
import org.bukkit.event.HandlerList;
import org.bukkit.permissions.PermissionAttachment;
import org.bukkit.plugin.ServicesManager;
import org.bukkit.plugin.messaging.Messenger;
import org.bukkit.scheduler.BukkitWorker;

import javax.management.MBeanServer;
import java.lang.management.ManagementFactory;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.logging.Handler;
import java.util.logging.LogManager;

/**
 * The running server as {@link ServerView}. Main thread. Needs the resolved {@link Internals}; the members that are
 * optional there make only their own group "not checked" when this server lacks them.
 */
public final class LiveServerView implements ServerView {
    /** How deep the walk looks from the server objects, which hold almost everything. */
    private static final int SERVER_DEPTH = 6;
    private static final int TASKS_DEPTH = 12;

    private final Internals internals;

    public LiveServerView(Internals internals) {
        this.internals = internals;
    }

    @Override
    public List<Thread> threads() {
        return QuietCheck.liveThreads();
    }

    @Override
    public List<BukkitWorker> workers() {
        return QuietCheck.activeWorkers();
    }

    @Override
    public Collection<? extends ScheduledTask> asyncTasks() {
        return internals.schedulers().asyncTasks((FoliaAsyncScheduler) Bukkit.getAsyncScheduler());
    }

    @Override
    public Map<String, ChannelPipeline> pipelines() {
        var out = new LinkedHashMap<String, ChannelPipeline>();
        for (var player : Bukkit.getOnlinePlayers()) {
            if (!(player instanceof CraftPlayer craft)) continue;
            var pipeline = pipelineOf(craft.getHandle().connection);
            if (pipeline != null) out.put(player.getName(), pipeline);
        }
        return out;
    }

    /**
     * The pipeline of the connection of a player, or null when the player has none yet or a plugin that fakes players left
     * it out: a player without a channel must not make the whole group fail.
     */
    static ChannelPipeline pipelineOf(ServerGamePacketListenerImpl listener) {
        return listener == null || listener.connection == null ? null : pipelineOf(listener.connection.channel);
    }

    static ChannelPipeline pipelineOf(Channel channel) {
        return channel == null ? null : channel.pipeline();
    }

    @Override
    public Collection<? extends CommandNode<?>> commandRoots() {
        return PaperCommands.INSTANCE.getDispatcherInternal().getRoot().getChildren();
    }

    @Override
    public ServicesManager services() {
        return Bukkit.getServicesManager();
    }

    @Override
    public Messenger messenger() {
        return Bukkit.getMessenger();
    }

    @Override
    public Map<?, ? extends Collection<String>> outgoingChannels() {
        return internals.misc().outgoingChannels(Bukkit.getMessenger());
    }

    @Override
    public Collection<HandlerList> handlerLists() {
        return HandlerList.getHandlerLists();
    }

    @Override
    public Collection<World> worlds() {
        return Bukkit.getWorlds();
    }

    @Override
    public Map<String, ? extends Collection<PermissionAttachment>> attachments() {
        var out = new LinkedHashMap<String, List<PermissionAttachment>>();
        var entities = internals.entities();
        for (var player : Bukkit.getOnlinePlayers()) {
            if (player instanceof CraftHumanEntity human) out.put(player.getName(), entities.attachments(entities.permissible(human)));
        }
        return out;
    }

    @Override
    public Collection<PermissionAttachment> consoleAttachments() {
        var entities = internals.entities();
        return Bukkit.getConsoleSender() instanceof ServerCommandSender console ? entities.attachments(console.perm) : List.of();
    }

    @Override
    public List<WalkRoot> walkRoots() {
        var roots = new ArrayList<WalkRoot>();
        for (var plugin : Bukkit.getPluginManager().getPlugins()) {
            roots.add(new WalkRoot(HolderText.ROOT_PLUGIN.text(Names.plugin(plugin, LoaderSet.none())), plugin, WalkRoot.UNLIMITED));
        }
        var server = Bukkit.getServer();
        roots.add(new WalkRoot(HolderText.ROOT_CRAFT_SERVER.text(), server, SERVER_DEPTH));
        if (server instanceof CraftServer craft) roots.add(new WalkRoot(HolderText.ROOT_MINECRAFT_SERVER.text(), craft.getServer(), SERVER_DEPTH));
        try {
            roots.add(new WalkRoot(HolderText.ROOT_ASYNC_TASKS.text(), internals.schedulers().asyncTasks((FoliaAsyncScheduler) Bukkit.getAsyncScheduler()), TASKS_DEPTH));
        } catch (MissingInternalException absent) {
            // An optional member: Internals lists it as absent, and the walk goes on without this start.
        }
        var extra = new ExtraRoots();
        extra.listeners(HandlerList.getHandlerLists());
        extra.services(Bukkit.getServicesManager());
        extra.commands(knownCommands());
        extra.tasks(ResidualDisable.Server.live().bukkit().getPendingTasks());
        roots.addAll(extra.roots());
        return roots;
    }

    /** The commands of the command map; it is changed on the main thread, so a failed copy is tried again, and then given up. */
    private static List<Command> knownCommands() {
        for (var attempt = 0; attempt < 3; attempt++) {
            try {
                return new ArrayList<>(Bukkit.getCommandMap().getKnownCommands().values());
            } catch (RuntimeException changing) {
                continue;
            }
        }
        return List.of();
    }

    @Override
    public Set<String> loadedPluginNames() {
        var names = new HashSet<String>();
        for (var plugin : Bukkit.getPluginManager().getPlugins()) names.add(Names.plugin(plugin, LoaderSet.none()).toLowerCase(Locale.ROOT));
        return names;
    }

    @Override
    public MBeanServer mbeans() {
        return ManagementFactory.getPlatformMBeanServer();
    }

    @Override
    public Collection<Appender> appenders() {
        var context = (LoggerContext) org.apache.logging.log4j.LogManager.getContext(false);
        return context.getConfiguration().getAppenders().values();
    }

    @Override
    public Collection<Handler> julHandlers() {
        var manager = LogManager.getLogManager();
        var out = new ArrayList<Handler>();
        for (var names = manager.getLoggerNames(); names.hasMoreElements(); ) {
            var logger = manager.getLogger(names.nextElement());
            if (logger != null) Collections.addAll(out, logger.getHandlers());
        }
        return out;
    }
}
