package kr.hirest.plugman.paper.command;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.tree.CommandNode;
import com.mojang.brigadier.tree.RootCommandNode;
import io.papermc.paper.plugin.configuration.PluginMeta;
import net.minecraft.commands.CommandSourceStack;
import org.bukkit.command.Command;
import org.bukkit.plugin.Plugin;

import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Lets the code of a reload ask the real command tree about plugins that are loaded, for
 * {@link kr.hirest.plugman.paper.engine.WarmUp}; the passes that go through the whole tree for a target that owns nothing
 * never meet an owned node. A slice of the root nodes at a time hangs under a root of its own here, so that a look is
 * short. Only questions are asked: nothing is taken out, and what could write to a node or its children is closed
 * ({@link #setCommand}, {@link #buildsInFlight}). Main thread.
 */
public final class CommandLook implements CommandSurface {
    /** Root nodes of one look. */
    static final int SLICE = 50;

    private final CommandSurface server;
    private final CommandDispatcher<CommandSourceStack> nobodys = new CommandDispatcher<>();
    private RootCommandNode<CommandSourceStack> slice = new RootCommandNode<>();
    private int tree;
    private int plugin;

    public CommandLook(CommandSurface server) {
        this.server = Objects.requireNonNull(server, "server");
    }

    /** The next slice, with questions about the next plugin that is loaded. */
    public void owners() {
        var plugins = server.plugins();
        var roots = List.copyOf(server.root().getChildren());
        if (roots.isEmpty() || plugins.isEmpty()) return;
        for (var i = 0; i < Math.min(SLICE, roots.size()); i++) slice.addChild(roots.get((tree + i) % roots.size()));
        tree = (tree + SLICE) % roots.size();
        try {
            ask(new Live(plugins.get(plugin++ % plugins.size())));
        } finally {
            slice = new RootCommandNode<>();
        }
    }

    /** Only questions, about a plugin that is loaded: code that has never met an owned node is compiled without that case. */
    private void ask(Live live) {
        var ledger = new CommandLedger();
        new CommandCleaner(this, ledger).snapshot(live);
        var pass = new NodeOwner(this).pass(live);
        ChildPruner.prune(this, pass, Collections.newSetFromMap(new IdentityHashMap<>()), false, node -> false, List.of());
        decide(CommandMarks.take(this), live, ledger);
    }

    /** A loaded plugin as a target of questions. Held for one look. */
    private record Live(Plugin plugin) implements CommandTarget {
        @Override
        public PluginMeta meta() {
            return plugin.getPluginMeta();
        }

        @Override
        public boolean classOwned(Object o) {
            return o.getClass().getClassLoader() == plugin.getClass().getClassLoader();
        }

        @Override
        public boolean owns(Plugin other) {
            return other == plugin;
        }
    }

    /** What is asked about a label that a plugin has taken. */
    private void decide(CommandMarks marks, CommandTarget target, CommandLedger ledger) {
        var owner = new NodeOwner(this);
        var pass = owner.pass(target);
        var twins = new LabelRestorer(this, owner, ledger).session(target);
        for (var node : slice.getChildren()) {
            var info = pass.classify(node);
            ServerNodes.owns(info, node.getName(), marks);
            ServerNodes.untouchedRoot(node, node.getCommand(), marks, pass);
            pass.ownerByCode(node);
            if (node.getName().indexOf(':') < 0) twins.candidates(node.getName());
        }
    }

    /** What the server does on the main thread for every player who is sent the commands: a root with the same children. */
    public void copyRoot() {
        var copy = new RootCommandNode<CommandSourceStack>();
        server.root().getChildren().forEach(copy::addChild);
    }

    // ---- the slice as a surface

    @Override
    public RootCommandNode<CommandSourceStack> root() {
        return slice;
    }

    @Override
    public Object dispatcher() {
        return nobodys;
    }

    @Override
    public Object mirroredDispatcher() {
        return nobodys;
    }

    @Override
    public RootCommandNode<io.papermc.paper.command.brigadier.CommandSourceStack> apiRoot() {
        return new RootCommandNode<>();
    }

    @Override
    public Map<String, Command> knownCommands() {
        return Map.of();
    }

    @Override
    public Map<String, String[]> commandAliases() {
        return Map.of();
    }

    @Override
    public List<Plugin> plugins() {
        return server.plugins();
    }

    @Override
    public Map<ClassLoader, Plugin> loaders() {
        return server.loaders();
    }

    @Override
    public boolean setCommand(CommandNode<?> node, Object command) {
        return false;
    }

    @Override
    public boolean bootstrapOnly(PluginMeta meta) {
        return server.bootstrapOnly(meta);
    }

    @Override
    public Command commandBehind(Object brigadierCommand) {
        return server.commandBehind(brigadierCommand);
    }

    @Override
    public boolean buildsInFlight() {
        return true;
    }
}
