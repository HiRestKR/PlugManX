package kr.hirest.plugman.paper.command;

import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.builder.RequiredArgumentBuilder;
import com.mojang.brigadier.tree.CommandNode;
import com.mojang.brigadier.tree.LiteralCommandNode;
import net.minecraft.commands.CommandSourceStack;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.command.PluginIdentifiableCommand;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.PluginDescriptionFile;

import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Predicate;

/**
 * Commands of nobody the rehearsal knows, as many as the tree of a server with many plugins has, so that the code that
 * looks at every node is run often enough to be compiled: roots of the server with their {@code minecraft:} twins, and
 * Bukkit commands of simulated plugins with their namespaced labels. The nodes of the server's kind are made once and
 * shared by every rehearsal that uses the filler; nothing of the code ever writes to a node that is not the target's.
 * Made of objects of its own only. Any thread.
 */
final class RehearsalFiller {
    static final RehearsalFiller NONE = new RehearsalFiller(List.of(), List.of(), Map.of());
    /** Roots of the server, each with a twin that shares its children. */
    private static final int SERVER_ROOTS = 100;
    private static final int PLUGINS = 20;
    private static final int COMMANDS = 8;

    private final List<CommandNode<CommandSourceStack>> roots;
    private final List<Plugin> plugins;
    private final Map<String, Command> commands;

    private RehearsalFiller(List<CommandNode<CommandSourceStack>> roots, List<Plugin> plugins, Map<String, Command> commands) {
        this.roots = roots;
        this.plugins = plugins;
        this.commands = commands;
    }

    /** About 4500 nodes. */
    static RehearsalFiller make() {
        var roots = new ArrayList<CommandNode<CommandSourceStack>>();
        var check = new Check();
        com.mojang.brigadier.Command<CommandSourceStack> run = context -> 1;
        for (var i = 0; i < SERVER_ROOTS; i++) {
            var builder = LiteralArgumentBuilder.<CommandSourceStack>literal("v" + i).requires(check).executes(run)
                .then(RequiredArgumentBuilder.<CommandSourceStack, Integer>argument("n", IntegerArgumentType.integer()).executes(run));
            for (var c = 0; c < 7; c++) {
                var child = LiteralArgumentBuilder.<CommandSourceStack>literal("c" + c).executes(run);
                for (var d = 0; d < 4; d++) child.then(LiteralArgumentBuilder.<CommandSourceStack>literal("d" + d).executes(run));
                builder.then(child);
            }
            var root = builder.build();
            var twin = new LiteralCommandNode<>("minecraft:v" + i, root.getCommand(), root.getRequirement(), null, null, false);
            for (var child : root.getChildren()) twin.addChild(child);
            roots.add(root);
            roots.add(twin);
        }
        var plugins = new ArrayList<Plugin>();
        var commands = new java.util.LinkedHashMap<String, Command>();
        for (var p = 0; p < PLUGINS; p++) {
            var plugin = plugin("Filler" + p);
            plugins.add(plugin);
            for (var k = 0; k < COMMANDS; k++) {
                var command = new Other("f" + p + "x" + k, plugin);
                commands.put(command.getName(), command);
                commands.put("filler" + p + ":" + command.getName(), command);
            }
        }
        return new RehearsalFiller(List.copyOf(roots), List.copyOf(plugins), commands);
    }

    boolean isEmpty() {
        return roots.isEmpty();
    }

    /** The plugins that own the commands of the filler. */
    List<Plugin> plugins() {
        return plugins;
    }

    /** Puts the roots into the tree and the commands into the table of the rehearsal; the table makes their nodes. */
    void addTo(com.mojang.brigadier.tree.RootCommandNode<CommandSourceStack> root, Map<String, Command> known) {
        for (var node : roots) root.addChild(node);
        commands.forEach(known::put);
    }

    /** One command through the Brigadier API for every simulated plugin, with the meta of that plugin. */
    @SuppressWarnings({"unchecked", "rawtypes"})
    void registerApi(io.papermc.paper.command.brigadier.PaperCommands registrar) {
        com.mojang.brigadier.Command<io.papermc.paper.command.brigadier.CommandSourceStack> run = context -> 1;
        for (var plugin : plugins) {
            var meta = plugin.getPluginMeta();
            var literal = (com.mojang.brigadier.tree.LiteralCommandNode<io.papermc.paper.command.brigadier.CommandSourceStack>) (com.mojang.brigadier.tree.LiteralCommandNode) LiteralArgumentBuilder
                .<io.papermc.paper.command.brigadier.CommandSourceStack>literal("api" + plugin.getName()).executes(run)
                .then(LiteralArgumentBuilder.<io.papermc.paper.command.brigadier.CommandSourceStack>literal("sub").executes(run)).build();
            registrar.registerWithFlagsInternal(meta, meta.namespace(), null, literal, "d", List.of(), java.util.Set.of());
        }
    }

    /** How many nodes the tree gets, counted by what it holds, not by what it shares; a Bukkit command is a root with one child. */
    int nodes() {
        var sum = 2 * commands.size();
        for (var root : roots) sum += 1 + (root.getName().startsWith("minecraft:") ? 0 : below(root));
        return sum;
    }

    private static int below(CommandNode<?> node) {
        var sum = 0;
        for (var child : node.getChildren()) sum += 1 + below(child);
        return sum;
    }

    /** The requirement of the server's own roots; a twin shares it. */
    private static final class Check implements Predicate<CommandSourceStack> {
        @Override
        public boolean test(CommandSourceStack source) {
            return true;
        }
    }

    /** A plugin that answers nothing but its name. */
    private static Plugin plugin(String name) {
        var meta = new PluginDescriptionFile(name, "1", "x.Main");
        return (Plugin) Proxy.newProxyInstance(Plugin.class.getClassLoader(), new Class<?>[]{Plugin.class}, (proxy, method, args) -> switch (method.getName()) {
            case "getName" -> name;
            case "getPluginMeta", "getDescription" -> meta;
            case "hashCode" -> System.identityHashCode(proxy);
            case "equals" -> proxy == args[0];
            case "toString" -> "Plugin " + name;
            default -> defaults(method.getReturnType());
        });
    }

    private static Object defaults(Class<?> type) {
        if (type == boolean.class) return false;
        if (type == int.class) return 0;
        if (type == long.class) return 0L;
        return null;
    }

    /** A command that a simulated plugin made. */
    private static final class Other extends Command implements PluginIdentifiableCommand {
        private final Plugin plugin;

        private Other(String name, Plugin plugin) {
            super(name);
            this.plugin = plugin;
        }

        @Override
        public boolean execute(CommandSender sender, String label, String[] args) {
            return false;
        }

        @Override
        public Plugin getPlugin() {
            return plugin;
        }
    }
}
