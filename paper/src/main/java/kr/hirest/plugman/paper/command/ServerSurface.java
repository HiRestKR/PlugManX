package kr.hirest.plugman.paper.command;

import com.mojang.brigadier.tree.CommandNode;
import com.mojang.brigadier.tree.RootCommandNode;
import io.papermc.paper.plugin.bootstrap.BootstrapContext;
import io.papermc.paper.plugin.configuration.PluginMeta;
import io.papermc.paper.plugin.lifecycle.event.types.AbstractLifecycleEventType;
import io.papermc.paper.plugin.lifecycle.event.types.LifecycleEvents;
import io.papermc.paper.plugin.entrypoint.classloader.PaperPluginClassLoader;
import org.bukkit.plugin.java.PluginClassLoader;
import io.papermc.paper.command.brigadier.ApiMirrorRootNode;
import io.papermc.paper.command.brigadier.PaperCommands;
import kr.hirest.plugman.paper.check.Internals;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.server.MinecraftServer;
import org.bukkit.Bukkit;
import org.bukkit.command.Command;
import org.bukkit.plugin.Plugin;

import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ThreadPoolExecutor;

/**
 * {@link CommandSurface} of the running server. With {@link ServerRegistrar} it is the only place in the command code
 * that reaches {@code MinecraftServer} or {@code PaperCommands.INSTANCE}. Main thread only.
 *
 * <p>A client command tree is built off the main thread by the server's command sending pool; it counts as in flight
 * while a worker is active or a build is queued. If that pool is not an ordinary thread pool, or the member is
 * missing on this server, nothing is known and no build is reported. Gaps that are accepted: a task that a worker has just
 * taken is not yet counted, and the asynchronous tab completion of a player also reads the tree off the main thread; a
 * player who meets one of them gets no tree or no completion once, and the resend at the end of the operation fixes it.
 */
public final class ServerSurface implements CommandSurface {
    private final Internals internals;

    public ServerSurface(Internals internals) {
        this.internals = internals;
    }

    @Override
    public RootCommandNode<CommandSourceStack> root() {
        return MinecraftServer.getServer().getCommands().getDispatcher().getRoot();
    }

    @Override
    public Object dispatcher() {
        return MinecraftServer.getServer().getCommands().getDispatcher();
    }

    @Override
    public Object mirroredDispatcher() {
        return ((ApiMirrorRootNode) PaperCommands.INSTANCE.getDispatcherInternal().getRoot()).getDispatcher();
    }

    @Override
    public RootCommandNode<io.papermc.paper.command.brigadier.CommandSourceStack> apiRoot() {
        return PaperCommands.INSTANCE.getDispatcherInternal().getRoot();
    }

    @Override
    public Map<String, Command> knownCommands() {
        return Bukkit.getCommandMap().getKnownCommands();
    }

    @Override
    public Map<String, String[]> commandAliases() {
        return Bukkit.getCommandAliases();
    }

    @Override
    public List<Plugin> plugins() {
        return Collections.unmodifiableList(internals.plugins().plugins());
    }

    @Override
    public Map<ClassLoader, Plugin> loaders() {
        var out = new IdentityHashMap<ClassLoader, Plugin>();
        for (var plugin : plugins()) {
            var loader = plugin.getClass().getClassLoader();
            if (loader == null) continue;
            out.put(loader, plugin);
            ClassLoader library = null;
            if (loader instanceof PluginClassLoader spigot) library = internals.classLoaders().spigotLibraries(spigot);
            else if (loader instanceof PaperPluginClassLoader paper) library = internals.classLoaders().paperLibraries(paper);
            if (library != null) out.put(library, plugin);
        }
        return out;
    }

    @Override
    public boolean setCommand(CommandNode<?> node, Object command) {
        return internals.commands().setNodeCommand(node, command);
    }

    @Override
    @SuppressWarnings({"unchecked", "rawtypes"})
    public boolean bootstrapOnly(PluginMeta meta) {
        boolean bootstrap = false;
        boolean plugin = false;
        for (Object type : internals.plugins().lifecycleEventTypes()) {
            if (type != (Object) LifecycleEvents.COMMANDS) continue;
            var seen = new boolean[2];
            ((AbstractLifecycleEventType) type).removeMatching(handler -> {
                var owner = ((AbstractLifecycleEventType.RegisteredHandler) handler).owner();
                if (owner instanceof Plugin live && live.getPluginMeta() == meta) seen[1] = true;
                else if (owner instanceof BootstrapContext context && context.getPluginMeta() == meta) seen[0] = true;
                return false;
            });
            bootstrap |= seen[0];
            plugin |= seen[1];
        }
        return bootstrap && !plugin;
    }

    @Override
    public Command commandBehind(Object brigadierCommand) {
        return internals.commands().bukkitCommandOf(brigadierCommand);
    }

    @Override
    public boolean buildsInFlight() {
        try {
            if (Commands.COMMAND_SENDING_POOL instanceof ThreadPoolExecutor pool) {
                return pool.getActiveCount() > 0 || !pool.getQueue().isEmpty();
            }
            return false;
        } catch (LinkageError missing) {
            return false;
        }
    }
}
