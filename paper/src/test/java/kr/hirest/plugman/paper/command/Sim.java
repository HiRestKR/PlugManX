package kr.hirest.plugman.paper.command;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.tree.CommandNode;
import com.mojang.brigadier.tree.LiteralCommandNode;
import com.mojang.brigadier.tree.RootCommandNode;
import io.papermc.paper.command.brigadier.ApiMirrorRootNode;
import io.papermc.paper.command.brigadier.PaperBrigadier;
import io.papermc.paper.command.brigadier.PaperCommands;
import io.papermc.paper.command.brigadier.bukkit.BukkitBrigForwardingMap;
import io.papermc.paper.command.brigadier.bukkit.BukkitCommandNode;
import io.papermc.paper.plugin.configuration.PluginMeta;
import kr.hirest.plugman.paper.check.Internals;
import net.minecraft.commands.CommandSourceStack;
import org.bukkit.Server;
import org.bukkit.command.Command;
import org.bukkit.command.FormattedCommandAlias;
import org.bukkit.command.PluginIdentifiableCommand;
import org.bukkit.command.SimpleCommandMap;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.PluginDescriptionFile;

import java.io.IOException;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;

/**
 * A server without a server: the real Brigadier dispatcher, the real API mirror root, the real {@code PaperCommands}
 * registrar and {@code BukkitBrigForwardingMap}, the real {@code SimpleCommandMap}, over a dispatcher of our own. Plugins
 * are simulated: each has its own class loader that defines {@link PluginCode}, so class ownership works as on a server.
 */
@SuppressWarnings({"unchecked", "rawtypes"})
final class Sim implements CommandSurface {
    static {
        try {
            var field = Class.forName("net.minecraft.commands.synchronization.ArgumentTypeInfos").getDeclaredField("BY_CLASS");
            field.setAccessible(true);
            ((Map<Object, Object>) field.get(null)).put(StringArgumentType.class, null);
        } catch (ReflectiveOperationException e) {
            throw new ExceptionInInitializerError(e);
        }
    }

    /** Defines {@link PluginCode} and its nested classes itself, everything else comes from the parent. */
    private static final class Isolated extends ClassLoader {
        Isolated() {
            super(Sim.class.getClassLoader());
        }

        @Override
        protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
            if (!name.startsWith(PluginCode.class.getName())) return super.loadClass(name, resolve);
            synchronized (getClassLoadingLock(name)) {
                var loaded = findLoadedClass(name);
                if (loaded != null) return loaded;
                try (var in = getParent().getResourceAsStream(name.replace('.', '/') + ".class")) {
                    var bytes = in.readAllBytes();
                    return defineClass(name, bytes, 0, bytes.length);
                } catch (IOException e) {
                    throw new ClassNotFoundException(name, e);
                }
            }
        }
    }

    /** One simulated plugin. */
    final class Sp implements CommandTarget {
        final String name;
        final PluginMeta meta;
        final Plugin plugin;
        final ClassLoader loader = new Isolated();
        final ClassLoader libraryLoader = new Isolated();
        private final Class<?> code;
        private final Class<?> libraryCode;

        Sp(String name) throws ReflectiveOperationException {
            this.name = name;
            this.meta = new PluginDescriptionFile(name, "1.0", "x.Main");
            this.plugin = (Plugin) Proxy.newProxyInstance(Plugin.class.getClassLoader(), new Class<?>[]{Plugin.class}, (proxy, method, args) -> switch (method.getName()) {
                case "getName" -> name;
                case "getPluginMeta", "getDescription" -> meta;
                case "hashCode" -> System.identityHashCode(proxy);
                case "equals" -> proxy == args[0];
                case "toString" -> "Plugin " + name;
                default -> throw new UnsupportedOperationException(method.getName());
            });
            this.code = loader.loadClass(PluginCode.class.getName());
            this.libraryCode = libraryLoader.loadClass(PluginCode.class.getName());
        }

        private Object call(String method, Object... args) {
            return call(code, method, args);
        }

        private Object call(Class<?> type, String method, Object... args) {
            try {
                for (var m : type.getMethods()) {
                    if (m.getName().equals(method) && m.getParameterCount() == args.length) return m.invoke(null, args);
                }
                throw new NoSuchMethodException(method);
            } catch (ReflectiveOperationException e) {
                throw new IllegalStateException(e);
            }
        }

        /** A piece of this plugin's code, by the name of the method of {@link PluginCode} that gives it. */
        Object code(String method) {
            return call(method);
        }

        /** A whole tree through the real registrar. */
        void register(LiteralCommandNode<io.papermc.paper.command.brigadier.CommandSourceStack> literal, List<String> aliases) {
            paperCommands.registerWithFlagsInternal(meta, meta.namespace(), null, literal, "d", aliases, Set.of());
        }

        /** A plugin.yml style command that is not registered anywhere yet. */
        Command makeBukkit(String label, String... aliases) {
            return (Command) call("bukkit", label, plugin, List.of(aliases));
        }

        /** A plugin.yml command through the real command map: label, aliases and their namespaced twins. */
        Command bukkit(String label, String... aliases) {
            var command = makeBukkit(label, aliases);
            commandMap.register(name.toLowerCase(Locale.ROOT), command);
            return command;
        }

        /** A Brigadier API command through the real registrar, with one child {@code sub}. */
        void api(String label, String... aliases) {
            LiteralCommandNode<io.papermc.paper.command.brigadier.CommandSourceStack> literal = (LiteralCommandNode) LiteralArgumentBuilder.<io.papermc.paper.command.brigadier.CommandSourceStack>literal(label)
                .requires((Predicate) call("requires")).executes((com.mojang.brigadier.Command) call("executes"))
                .then(LiteralArgumentBuilder.<io.papermc.paper.command.brigadier.CommandSourceStack>literal("sub").executes((com.mojang.brigadier.Command) call("executes")))
                .build();
            paperCommands.registerWithFlagsInternal(meta, meta.namespace(), null, literal, "d", List.of(aliases), Set.of());
        }

        /** Same as {@link #api} and tags the new root nodes as registered by a bootstrap-owned handler. */
        void bootstrapApi(String label, String... aliases) {
            var before = ids();
            api(label, aliases);
            ids().forEach((key, node) -> {
                if (before.get(key) != node) ledger.tagBootstrap(node);
            });
        }

        /** A node put into the dispatcher directly, as raw dispatcher users do, plus its twin {@code ns:label}. */
        void raw(String label) {
            var root = nms.getRoot();
            root.addChild(rawLiteral(label));
            root.addChild(rawLiteral(meta.namespace() + ":" + label));
        }

        /** Makes this plugin the holder of the plain label, as if it had registered first at server start. */
        void take(String label) {
            nms.getRoot().removeCommand(label);
            nms.getRoot().addChild(rawLiteral(label));
        }

        /** A class-owned child {@code child} merged into whatever node {@code label} is. */
        void mergeChild(String label, String child) {
            nms.getRoot().addChild(LiteralArgumentBuilder.<CommandSourceStack>literal(label)
                .then(LiteralArgumentBuilder.<CommandSourceStack>literal(child).executes((com.mojang.brigadier.Command) call("executes"))).build());
        }

        LiteralCommandNode<CommandSourceStack> rawLiteral(String label) {
            return (LiteralCommandNode<CommandSourceStack>) LiteralArgumentBuilder.<CommandSourceStack>literal(label).requires((Predicate) call("requires"))
                .executes((com.mojang.brigadier.Command) call("executes"))
                .then(LiteralArgumentBuilder.<CommandSourceStack>literal("sub").executes((com.mojang.brigadier.Command) call("executes"))).build();
        }

        /** A command whose class a library of this plugin defines; it names no plugin. Put into the command map's table. */
        Command libraryBukkit(String label) {
            var command = (Command) call(libraryCode, "plain", label);
            map.put(label, command);
            return command;
        }

        /** A raw node made of lambdas that a library of this plugin defines. */
        void libraryRaw(String label) {
            nms.getRoot().addChild(LiteralArgumentBuilder.<CommandSourceStack>literal(label).requires((Predicate) call(libraryCode, "requires"))
                .executes((com.mojang.brigadier.Command) call(libraryCode, "executes")).build());
        }

        /** A command of a class that no plugin defines but that names this plugin, registered through the command map. */
        Command sharedBukkit(String label) {
            var command = new SharedCmd(label, plugin);
            commandMap.register(name.toLowerCase(Locale.ROOT), command);
            return command;
        }

        /** A root with this plugin's requirement and neither command nor children. */
        void rawContainer(String label) {
            nms.getRoot().addChild(LiteralArgumentBuilder.<CommandSourceStack>literal(label).requires((Predicate) call("requires")).build());
        }

        /** A root that only redirects; it has no code of its own. */
        void rawRedirect(String label, CommandNode<CommandSourceStack> to) {
            nms.getRoot().addChild(LiteralArgumentBuilder.<CommandSourceStack>literal(label).redirect(to).build());
        }

        /** A root of this plugin that only redirects: its own requirement is code, so it is not code-less. */
        void rawRedirectOwn(String label, CommandNode<CommandSourceStack> to) {
            nms.getRoot().addChild(LiteralArgumentBuilder.<CommandSourceStack>literal(label).requires((Predicate) call("requires")).redirect(to).build());
        }

        /** A root that forks into the node with a redirect modifier of this plugin and nothing else. */
        void rawFork(String label, CommandNode<CommandSourceStack> to) {
            nms.getRoot().addChild(LiteralArgumentBuilder.<CommandSourceStack>literal(label)
                .fork(to, (com.mojang.brigadier.RedirectModifier) call("modifier")).build());
        }

        /** This plugin's command written onto whatever node {@code label} is, as a merge does. */
        void mergeCommand(String label) {
            nms.getRoot().addChild(LiteralArgumentBuilder.<CommandSourceStack>literal(label)
                .executes((com.mojang.brigadier.Command) call("executes")).build());
        }

        /** An API command that runs the given Brigadier command, as a plugin re-using another one's command object. */
        void apiExecuting(String label, Object brigadierCommand) {
            LiteralCommandNode<io.papermc.paper.command.brigadier.CommandSourceStack> literal = (LiteralCommandNode) LiteralArgumentBuilder
                .<io.papermc.paper.command.brigadier.CommandSourceStack>literal(label).executes((com.mojang.brigadier.Command) brigadierCommand).build();
            paperCommands.registerWithFlagsInternal(meta, meta.namespace(), null, literal, "d", List.of(), Set.of());
        }

        Command plain(String label) {
            return (Command) call("plain", label);
        }

        /** A raw root of this plugin behind a requirement that the server defines, as {@code Commands.hasPermission} gives; no twin. */
        void rawGuarded(String label) {
            nms.getRoot().addChild(LiteralArgumentBuilder.<CommandSourceStack>literal(label).requires(new ServerCheck())
                .executes((com.mojang.brigadier.Command) call("executes")).build());
        }

        /** A raw root behind a server requirement that has no command; only its child {@code sub} executes. */
        void rawGuardedGroup(String label) {
            nms.getRoot().addChild(LiteralArgumentBuilder.<CommandSourceStack>literal(label).requires(new ServerCheck().and(s -> true))
                .then(LiteralArgumentBuilder.<CommandSourceStack>literal("sub").executes((com.mojang.brigadier.Command) call("executes"))).build());
        }

        /** A root that only redirects, behind a requirement that the server defines. */
        void rawGuardedRedirect(String label, CommandNode<CommandSourceStack> to) {
            nms.getRoot().addChild(LiteralArgumentBuilder.<CommandSourceStack>literal(label).requires(new ServerCheck()).redirect(to).build());
        }

        /** A root with this plugin's requirement and no command; only its child {@code sub} executes. */
        void rawGroup(String label) {
            nms.getRoot().addChild(LiteralArgumentBuilder.<CommandSourceStack>literal(label).requires((Predicate) call("requires"))
                .then(LiteralArgumentBuilder.<CommandSourceStack>literal("sub").executes((com.mojang.brigadier.Command) call("executes"))).build());
        }

        /** A code-less child {@code child} below {@code label} that only redirects, merged into whatever node {@code label} is. */
        void mergeRedirectChild(String label, String child, CommandNode<CommandSourceStack> to) {
            nms.getRoot().addChild(LiteralArgumentBuilder.<CommandSourceStack>literal(label)
                .then(LiteralArgumentBuilder.<CommandSourceStack>literal(child).redirect(to)).build());
        }

        /** A child with this plugin's requirement and command, merged into whatever node {@code label} is. */
        void mergeGuardedChild(String label, String child) {
            nms.getRoot().addChild(LiteralArgumentBuilder.<CommandSourceStack>literal(label)
                .then(LiteralArgumentBuilder.<CommandSourceStack>literal(child).requires((Predicate) call("requires"))
                    .executes((com.mojang.brigadier.Command) call("executes"))).build());
        }

        /** This plugin's command at {@code label child grandchild}, merged into whatever is there. */
        void mergeGrandchild(String label, String child, String grandchild) {
            nms.getRoot().addChild(LiteralArgumentBuilder.<CommandSourceStack>literal(label)
                .then(LiteralArgumentBuilder.<CommandSourceStack>literal(child)
                    .then(LiteralArgumentBuilder.<CommandSourceStack>literal(grandchild).executes((com.mojang.brigadier.Command) call("executes")))).build());
        }

        /** This plugin's command written onto the child {@code child} of whatever node {@code label} is. */
        void mergeChildCommand(String label, String child) {
            mergeChild(label, child);
        }

        /** A Brigadier API command without code that redirects to a node of the tree, with its namespaced twin. */
        void apiRedirect(String label, String to) {
            LiteralCommandNode<io.papermc.paper.command.brigadier.CommandSourceStack> literal = (LiteralCommandNode) LiteralArgumentBuilder
                .<io.papermc.paper.command.brigadier.CommandSourceStack>literal(label).redirect(api.getRoot().getChild(to)).build();
            paperCommands.registerWithFlagsInternal(meta, meta.namespace(), null, literal, "d", List.of(), Set.of());
        }

        /** A Brigadier API command with code whose child {@code child} is code-less and redirects to a node of the tree. */
        void apiWithRedirectChild(String label, String child, String to) {
            LiteralCommandNode<io.papermc.paper.command.brigadier.CommandSourceStack> literal = (LiteralCommandNode) LiteralArgumentBuilder
                .<io.papermc.paper.command.brigadier.CommandSourceStack>literal(label).executes((com.mojang.brigadier.Command) call("executes"))
                .then(LiteralArgumentBuilder.<io.papermc.paper.command.brigadier.CommandSourceStack>literal(child).redirect(api.getRoot().getChild(to)))
                .build();
            paperCommands.registerWithFlagsInternal(meta, meta.namespace(), null, literal, "d", List.of(), Set.of());
        }

        @Override
        public PluginMeta meta() {
            return meta;
        }

        @Override
        public Plugin plugin() {
            return plugin;
        }

        @Override
        public boolean classOwned(Object o) {
            var cl = o.getClass().getClassLoader();
            return cl == loader || cl == libraryLoader;
        }

        @Override
        public boolean owns(Plugin p) {
            return p == plugin;
        }

        @Override
        public boolean classDefined(Class<?> type) {
            var cl = type.getClassLoader();
            return cl == loader || cl == libraryLoader;
        }
    }

    CommandDispatcher<CommandSourceStack> nms = new CommandDispatcher<>();
    CommandDispatcher<io.papermc.paper.command.brigadier.CommandSourceStack> api;
    final PaperCommands paperCommands;
    final BukkitBrigForwardingMap map;
    final SimpleCommandMap commandMap;
    final List<Plugin> plugins = new ArrayList<>();
    final List<Sp> sims = new ArrayList<>();
    final CommandLedger ledger = new CommandLedger();
    final Map<String, String[]> aliases = new LinkedHashMap<>();
    boolean builds;
    Object mirrored;

    Sim() {
        api = newApi();
        paperCommands = new PaperCommands() {
            @Override
            public CommandDispatcher<io.papermc.paper.command.brigadier.CommandSourceStack> getDispatcher() {
                return api;
            }
        };
        map = new BukkitBrigForwardingMap() {
            @Override
            public CommandDispatcher<io.papermc.paper.command.brigadier.CommandSourceStack> getDispatcher() {
                return api;
            }

            /**
             * For a node with API meta the server asks the registrar singleton for a usage text and the plugin manager
             * for the plugin; neither exists here, so the same wrapper is made from what the simulator knows.
             */
            @Override
            public Command get(Object key) {
                CommandNode node = api.getRoot().getChild((String) key);
                if (node == null || node instanceof BukkitCommandNode || node.apiCommandMeta == null) return super.get(key);
                var meta = node.apiCommandMeta;
                if (meta.pluginMeta() == null) {
                    return new org.bukkit.craftbukkit.command.VanillaCommandWrapper(node.getName(), meta.description(), "/" + node.getName(),
                        meta.aliases(), node, meta.helpCommandNamespace());
                }
                Plugin owner = null;
                for (var plugin : plugins) if (plugin.getPluginMeta() == meta.pluginMeta()) owner = plugin;
                return new io.papermc.paper.command.brigadier.PluginVanillaCommandWrapper(node.getName(), meta.description(),
                    "/" + node.getName(), meta.aliases(), node, owner);
            }
        };
        var server = (Server) Proxy.newProxyInstance(Server.class.getClassLoader(), new Class<?>[]{Server.class}, (proxy, method, args) -> null);
        commandMap = new SimpleCommandMap(server, map);
        ledger.beginOperation();
    }

    private CommandDispatcher<io.papermc.paper.command.brigadier.CommandSourceStack> newApi() {
        return new CommandDispatcher<>(new ApiMirrorRootNode() {
            @Override
            public CommandDispatcher<CommandSourceStack> getDispatcher() {
                return nms;
            }
        });
    }

    /**
     * A data reload: the server builds new Commands, moves the Bukkit nodes over by identity, and everything else is
     * registered again by the COMMANDS handlers, which the test plays in handler order after this call.
     */
    void replaceDispatcher() {
        var old = nms;
        nms = new CommandDispatcher<>();
        api = newApi();
        for (var child : List.copyOf(old.getRoot().getChildren())) {
            Object command = child.getCommand();
            if (command instanceof BukkitCommandNode.BukkitBrigCommand) nms.getRoot().addChild(child);
        }
    }

    Sp plugin(String name) {
        try {
            var sp = new Sp(name);
            sims.add(sp);
            plugins.add(sp.plugin);
            return sp;
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
    }

    /** Removes the plugin from the loaded list, as the server does after unload; its nodes are not touched. */
    void unlist(Sp sp) {
        plugins.removeIf(p -> p == sp.plugin);
    }

    /** A vanilla command with its {@code minecraft:} twin, made of the test's own lambdas. */
    CommandNode<CommandSourceStack> vanilla(String label) {
        var node = LiteralArgumentBuilder.<CommandSourceStack>literal(label).executes(c -> 1).build();
        nms.getRoot().addChild(node);
        nms.getRoot().addChild(PaperBrigadier.copyLiteral("minecraft:" + label, node));
        return node;
    }

    /** A requirement of a class that the server defines, never a plugin: what {@code Commands.hasPermission} returns. */
    static final class ServerCheck implements Predicate<CommandSourceStack> {
        @Override
        public boolean test(CommandSourceStack source) {
            return true;
        }
    }

    /** A vanilla command as the server makes it: a requirement of the server's own, shared with its {@code minecraft:} twin. */
    CommandNode<CommandSourceStack> vanillaGuarded(String label) {
        var node = LiteralArgumentBuilder.<CommandSourceStack>literal(label).requires(new ServerCheck()).executes(c -> 1).build();
        nms.getRoot().addChild(node);
        nms.getRoot().addChild(PaperBrigadier.copyLiteral("minecraft:" + label, node));
        return node;
    }

    /** A vanilla command with a child {@code child} below it, shared with its {@code minecraft:} twin. */
    CommandNode<CommandSourceStack> vanillaWithChild(String label, String child) {
        var node = LiteralArgumentBuilder.<CommandSourceStack>literal(label).executes(c -> 1)
            .then(LiteralArgumentBuilder.<CommandSourceStack>literal(child).executes(c -> 1)).build();
        nms.getRoot().addChild(node);
        nms.getRoot().addChild(PaperBrigadier.copyLiteral("minecraft:" + label, node));
        return node;
    }

    /** Every loader of every loaded plugin, library loaders included. */
    public Map<ClassLoader, Plugin> loaders() {
        var out = new java.util.IdentityHashMap<ClassLoader, Plugin>();
        for (var sp : sims) {
            if (!plugins.contains(sp.plugin)) continue;
            out.put(sp.loader, sp.plugin);
            out.put(sp.libraryLoader, sp.plugin);
        }
        return out;
    }

    /** Writes the command field of a node through the real handle. */
    public boolean setCommand(CommandNode<?> node, Object command) {
        return Internals.resolve().commands().setNodeCommand(node, command);
    }

    /** A command of the server itself, registered through the Brigadier API without a plugin, with its {@code paper:} twin. */
    void internalApi(String label) {
        var literal = LiteralArgumentBuilder.<io.papermc.paper.command.brigadier.CommandSourceStack>literal(label).executes(c -> 1).build();
        paperCommands.registerWithFlagsInternal(null, "paper", null, literal, "d", List.of(), Set.of());
    }

    /** A commands.yml alias through the command map's table. */
    void alias(String alias, String target) {
        map.put(alias, new FormattedCommandAlias(alias, new String[]{target}));
    }

    /** What the command map answers for the label; like the server it makes a wrapper with a usage text for a node with API meta. */
    Command command(String label) {
        CommandNode node = api.getRoot().getChild(label);
        if (node != null && !(node instanceof BukkitCommandNode) && node.apiCommandMeta != null) {
            api.getSmartUsage(node.getRedirect() != null ? node.getRedirect() : node, null);
        }
        return map.get(label);
    }

    /** What the command map holds for the label, without making anything. */
    Command stored(String label) {
        CommandNode node = api.getRoot().getChild(label);
        return node instanceof BukkitCommandNode bukkit ? bukkit.getBukkitCommand() : null;
    }

    Map<String, CommandNode<CommandSourceStack>> ids() {
        var out = new LinkedHashMap<String, CommandNode<CommandSourceStack>>();
        for (var child : nms.getRoot().getChildren()) out.put(child.getName(), child);
        return out;
    }

    CommandNode<CommandSourceStack> at(String label) {
        return nms.getRoot().getChild(label);
    }

    /** The plugin name, "internal", "alias" or "vanilla" that the node at the label belongs to; "none" when empty. */
    String who(String label) {
        var node = at(label);
        if (node == null) return "none";
        CommandNode<?> wrapped = node.wrappedCached;
        if (wrapped instanceof BukkitCommandNode bukkit) {
            var command = bukkit.getBukkitCommand();
            if (command instanceof PluginIdentifiableCommand identifiable) return identifiable.getPlugin().getName();
            return command instanceof FormattedCommandAlias ? "alias" : "internal";
        }
        if (wrapped != null && wrapped.apiCommandMeta != null) {
            var meta = wrapped.apiCommandMeta.pluginMeta();
            return meta == null ? "internal" : meta.getName();
        }
        for (var sp : sims) if (node.getCommand() != null && sp.classOwned(node.getCommand())) return sp.name;
        return "vanilla";
    }

    /** Every root label other than the given ones still has the node it had in {@code before}. */
    void assertOthersSame(Map<String, CommandNode<CommandSourceStack>> before, String... except) {
        var skip = Set.of(except);
        for (var entry : before.entrySet()) {
            if (skip.contains(entry.getKey())) continue;
            org.junit.jupiter.api.Assertions.assertSame(entry.getValue(), at(entry.getKey()), "node of " + entry.getKey());
        }
    }

    @Override
    public RootCommandNode<CommandSourceStack> root() {
        return nms.getRoot();
    }

    @Override
    public Object dispatcher() {
        return nms;
    }

    @Override
    public Object mirroredDispatcher() {
        if (mirrored != null) return mirrored;
        return ((ApiMirrorRootNode) api.getRoot()).getDispatcher();
    }

    @Override
    public RootCommandNode<io.papermc.paper.command.brigadier.CommandSourceStack> apiRoot() {
        return api.getRoot();
    }

    @Override
    public Map<String, Command> knownCommands() {
        return map;
    }

    @Override
    public Map<String, String[]> commandAliases() {
        return aliases;
    }

    @Override
    public List<Plugin> plugins() {
        return plugins;
    }

    /** What the server did before the loader map: only the main loader of a plugin counts. */
    public Plugin pluginOwning(Object o) {
        for (var sp : sims) if (plugins.contains(sp.plugin) && o.getClass().getClassLoader() == sp.loader) return sp.plugin;
        return null;
    }

    final Set<PluginMeta> bootstrapOnlyMetas = java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>());

    @Override
    public boolean bootstrapOnly(PluginMeta meta) {
        return bootstrapOnlyMetas.contains(meta);
    }

    @Override
    public Command commandBehind(Object brigadierCommand) {
        return Internals.resolve().commands().bukkitCommandOf(brigadierCommand);
    }

    @Override
    public boolean buildsInFlight() {
        return builds;
    }
}
