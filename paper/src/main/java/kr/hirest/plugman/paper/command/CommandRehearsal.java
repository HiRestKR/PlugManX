package kr.hirest.plugman.paper.command;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.builder.RequiredArgumentBuilder;
import com.mojang.brigadier.tree.CommandNode;
import com.mojang.brigadier.tree.LiteralCommandNode;
import com.mojang.brigadier.tree.RootCommandNode;
import io.papermc.paper.command.brigadier.ApiMirrorRootNode;
import io.papermc.paper.command.brigadier.PaperCommands;
import io.papermc.paper.command.brigadier.bukkit.BukkitCommandNode;
import io.papermc.paper.plugin.configuration.PluginMeta;
import net.minecraft.commands.CommandSourceStack;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.plugin.Plugin;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Predicate;

/**
 * Takes the commands of a plugin that does not exist out of a command tree that does not exist, and puts them in again.
 * The tree, the ledger and the commands are made here and forgotten here; nothing of the server is read or changed.
 * With a {@link RehearsalFiller} the tree is as big as a server's, the target also registers through the Brigadier API, and
 * the load goes through both of its phases, so that
 * what a reload runs is run often enough to be compiled. Any thread: all it touches is its own.
 */
public final class CommandRehearsal implements CommandSurface {
    /** Labels that the plugin has plain and namespaced; the first is also a label of the server. */
    private static final List<String> LABELS = labels();
    /** As many as a plugin with many commands has: with fewer the code of a reload would run, but not often. */
    private static final int MORE = 40;

    private static List<String> labels() {
        var out = new ArrayList<>(List.of("tp", "heal", "home"));
        for (var i = 0; i < MORE; i++) out.add("label" + i);
        return List.copyOf(out);
    }

    private final CommandDispatcher<CommandSourceStack> dispatcher = new CommandDispatcher<>();
    /** As on the server, a command that is put in has a node. */
    private final Map<String, Command> known = new HashMap<>() {
        @Override
        @SuppressWarnings({"unchecked", "rawtypes"})
        public Command put(String label, Command command) {
            root().removeCommand(label);
            root().addChild((CommandNode) BukkitCommandNode.of(label, command));
            return super.put(label, command);
        }
    };
    private final CommandLedger ledger = new CommandLedger();
    private final Owner target;
    private final RehearsalFiller filler;
    /** The registrar of the Brigadier API over a mirror of our own, only for a rehearsal with a filler. */
    private final CommandDispatcher<io.papermc.paper.command.brigadier.CommandSourceStack> api;
    private final PaperCommands registrar;

    private CommandRehearsal(PluginMeta meta, RehearsalFiller filler) {
        target = new Owner(Objects.requireNonNull(meta, "meta"));
        this.filler = filler;
        if (filler.isEmpty()) {
            api = null;
            registrar = null;
            return;
        }
        api = new CommandDispatcher<>(new ApiMirrorRootNode() {
            @Override
            public CommandDispatcher<CommandSourceStack> getDispatcher() {
                return dispatcher;
            }
        });
        registrar = new PaperCommands() {
            @Override
            public CommandDispatcher<io.papermc.paper.command.brigadier.CommandSourceStack> getDispatcher() {
                return api;
            }
        };
    }

    /**
     * @param meta of a plugin that is not loaded
     * @return the labels that were taken out
     */
    public static List<String> run(PluginMeta meta) {
        return run(meta, RehearsalFiller.NONE);
    }

    static List<String> run(PluginMeta meta, RehearsalFiller filler) {
        return new CommandRehearsal(meta, filler).reload();
    }

    private List<String> reload() {
        for (var label : List.of("minecraft:tp", "tp", "other:home", "help")) add(label, false);
        filler.addTo(root(), known);
        if (registrar != null) filler.registerApi(registrar);
        var precedence = new CommandPrecedence(this, ledger);
        var cleaner = new CommandCleaner(this, ledger);
        ledger.beginOperation();
        var first = precedence.begin(target.meta().getName());
        register();
        precedence.apply(first, target);
        ledger.endOperation();

        ledger.beginOperation();
        var gone = cleaner.unload(target);
        cleaner.pruneChildren(target).close();
        gone.close();
        var marks = precedence.begin(target.meta().getName());
        register();
        if (!filler.isEmpty()) marks = staged(marks, new BegunCommands(this, ledger, precedence));
        new CommandEvents(this, ledger, new Silent()).fire(null, Plugin.class, CommandEvents.OwnerKind.PLUGIN, registrar != null ? marks : CommandMarks.take(this), new Owner(target.meta()));
        precedence.apply(marks, target);
        cleaner.namedLabels(target);
        precedence.settle();
        ledger.endOperation();

        ledger.beginOperation();
        cleaner.unload(target).close();
        var failed = precedence.begin(target.meta().getName());
        register();
        cleaner.abandonLoad(target, failed).close();
        precedence.afterDataReload();
        ledger.endOperation();
        return gone.removedLabels();
    }

    /** What the plugin registered in the first phase is looked at, and the second phase takes its marks again. */
    private CommandMarks staged(CommandMarks marks, BegunCommands phases) {
        return phases.resume(phases.pause(marks, target), target).marks();
    }

    /** A Bukkit command, Brigadier trees of its own, and a child merged into a tree of the server. */
    private void register() {
        for (var label : LABELS) {
            add("rehearsal:" + label, true);
            if (!label.equals("tp") || root().getChild(label) == null) add(label, true);
        }
        var command = new Command("kit") {
            @Override
            public boolean execute(CommandSender sender, String label, String[] args) {
                return false;
            }
        };
        target.own(command);
        known.put("kit", command);
        known.put("rehearsal:kit", command);
        com.mojang.brigadier.Command<CommandSourceStack> merged = context -> command.hashCode();
        target.own(merged);
        if (registrar != null) registerApi();
        var child = LiteralArgumentBuilder.<CommandSourceStack>literal("extra").executes(merged).build();
        root().getChild("help").addChild(child);
    }

    /** A command of the target through the registrar of the API, with an alias and the namespaced twins that go with it. */
    @SuppressWarnings({"unchecked", "rawtypes"})
    private void registerApi() {
        com.mojang.brigadier.Command<io.papermc.paper.command.brigadier.CommandSourceStack> code = context -> 1;
        Predicate<io.papermc.paper.command.brigadier.CommandSourceStack> guard = source -> true;
        target.own(code);
        target.own(guard);
        LiteralCommandNode<io.papermc.paper.command.brigadier.CommandSourceStack> literal = (LiteralCommandNode) LiteralArgumentBuilder
            .<io.papermc.paper.command.brigadier.CommandSourceStack>literal("rehearsal-api").requires(guard).executes(code)
            .then(LiteralArgumentBuilder.<io.papermc.paper.command.brigadier.CommandSourceStack>literal("sub").executes(code)).build();
        registrar.registerWithFlagsInternal(target.meta(), target.meta().namespace(), null, literal, "d", List.of("rehearsal-alias"), Set.of());
    }

    private void add(String label, boolean own) {
        // what is captured makes it an object of its own: whose a node is depends on it
        com.mojang.brigadier.Command<CommandSourceStack> code = context -> label.length();
        if (own) target.own(code);
        root().addChild(LiteralArgumentBuilder.<CommandSourceStack>literal(label).executes(code)
            .then(LiteralArgumentBuilder.<CommandSourceStack>literal("sub").executes(code)
                .then(RequiredArgumentBuilder.<CommandSourceStack, Integer>argument("n", IntegerArgumentType.integer()).executes(code)))
            .build());
    }

    /** What the plugin owns is what it was given. */
    private static final class Owner implements CommandTarget {
        private final PluginMeta meta;
        private final Set<Object> code = Collections.newSetFromMap(new IdentityHashMap<>());

        private Owner(PluginMeta meta) {
            this.meta = meta;
        }

        private void own(Object object) {
            code.add(object);
        }

        @Override
        public PluginMeta meta() {
            return meta;
        }

        @Override
        public Plugin plugin() {
            return null;
        }

        @Override
        public boolean classOwned(Object o) {
            return code.contains(o);
        }

        @Override
        public boolean owns(Plugin p) {
            return false;
        }
    }

    /** Has no handlers. */
    private static final class Silent implements CommandEvents.Registrar {
        @Override
        public boolean invalid() {
            return true;
        }

        @Override
        public void setValid() {
        }

        @Override
        public void invalidate() {
        }

        @Override
        public void fire(io.papermc.paper.plugin.lifecycle.event.LifecycleEventOwner owner,
                         Class<? extends io.papermc.paper.plugin.lifecycle.event.LifecycleEventOwner> ownerClass) {
        }
    }

    // ---- the server that is none ----

    @Override
    public RootCommandNode<CommandSourceStack> root() {
        return dispatcher.getRoot();
    }

    @Override
    public Object dispatcher() {
        return dispatcher;
    }

    @Override
    public Object mirroredDispatcher() {
        return dispatcher;
    }

    @Override
    @SuppressWarnings({"unchecked", "rawtypes"})
    public RootCommandNode<io.papermc.paper.command.brigadier.CommandSourceStack> apiRoot() {
        if (api != null) return api.getRoot();
        return (RootCommandNode) dispatcher.getRoot();
    }

    @Override
    public Map<String, Command> knownCommands() {
        return known;
    }

    @Override
    public Map<String, String[]> commandAliases() {
        return Map.of("go", new String[]{"home"});
    }

    @Override
    public List<Plugin> plugins() {
        return filler.plugins();
    }

    @Override
    public Map<ClassLoader, Plugin> loaders() {
        return Map.of();
    }

    @Override
    public boolean setCommand(CommandNode<?> node, Object command) {
        return false;
    }

    @Override
    public boolean bootstrapOnly(PluginMeta meta) {
        return false;
    }

    @Override
    public Command commandBehind(Object brigadierCommand) {
        return null;
    }

    @Override
    public boolean buildsInFlight() {
        return false;
    }
}
