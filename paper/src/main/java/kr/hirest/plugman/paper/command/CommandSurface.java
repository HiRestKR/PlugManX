package kr.hirest.plugman.paper.command;

import com.mojang.brigadier.tree.RootCommandNode;
import net.minecraft.commands.CommandSourceStack;
import org.bukkit.command.Command;
import org.bukkit.plugin.Plugin;

import java.util.List;
import java.util.Map;

/**
 * The one seam between the command code and the running server. {@link ServerSurface} is the production adapter; tests
 * bring a dispatcher of their own. Everything here is main-thread only and live: no method copies the server's state.
 */
public interface CommandSurface {
    /** The root of the server's own command tree, the one clients are sent. Never the API mirror. */
    RootCommandNode<CommandSourceStack> root();

    /** Identity of the live dispatcher: a data reload replaces it. */
    Object dispatcher();

    /** Identity of the dispatcher the Brigadier API registrar currently writes to. */
    Object mirroredDispatcher();

    /** The API view of the tree: nodes added here are converted and added to {@link #root()} as the registrar does. */
    RootCommandNode<io.papermc.paper.command.brigadier.CommandSourceStack> apiRoot();

    /** The Bukkit command map's live table: {@code put} converts the command into a root node. */
    Map<String, Command> knownCommands();

    /** The commands.yml aliases: alias label to the command lines it runs. */
    Map<String, String[]> commandAliases();

    /** Every loaded plugin, live. */
    List<Plugin> plugins();

    /** Every loader of every loaded plugin, library loaders included, to its plugin. An identity map, made for one step. */
    Map<ClassLoader, Plugin> loaders();

    /**
     * Writes the command of a node, which Brigadier overwrites when it merges a node into an existing one.
     * Returns false when this server cannot do it.
     */
    boolean setCommand(com.mojang.brigadier.tree.CommandNode<?> node, Object command);

    /** True when the plugin's COMMANDS handlers all belong to its bootstrap context, none to the plugin itself. */
    boolean bootstrapOnly(io.papermc.paper.plugin.configuration.PluginMeta meta);

    /** The Bukkit command a server-made Brigadier command runs, or null when {@code brigadierCommand} is none. */
    Command commandBehind(Object brigadierCommand);

    /** True while a client command tree is being built off the main thread; children must not be pruned then. */
    boolean buildsInFlight();
}
