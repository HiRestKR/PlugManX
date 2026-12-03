package kr.hirest.plugman.paper.engine;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.tree.CommandNode;
import io.papermc.paper.plugin.lifecycle.event.LifecycleEventOwner;
import kr.hirest.plugman.core.model.MessageKey;
import kr.hirest.plugman.core.model.PluginId;
import kr.hirest.plugman.paper.command.CommandCleaner;
import kr.hirest.plugman.paper.command.CommandEvents;
import kr.hirest.plugman.paper.command.NodeOwner;
import kr.hirest.plugman.paper.command.CommandLedger;
import kr.hirest.plugman.paper.command.CommandSurface;
import kr.hirest.plugman.paper.command.HelpSurface;
import kr.hirest.plugman.paper.command.HelpTopics;
import net.minecraft.commands.CommandSourceStack;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;

class ServerLoadCommandsTest {
    private final LoadRig rig = new LoadRig(false);
    private CommandDispatcher<CommandSourceStack> dispatcher = new CommandDispatcher<>();
    private Runnable handlers = () -> {
    };
    private final CommandEvents.Registrar registrar = new CommandEvents.Registrar() {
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
        public void fire(LifecycleEventOwner owner, Class<? extends LifecycleEventOwner> ownerClass) {
            rig.log.add("handlers of " + (owner == rig.instance));
            handlers.run();
        }
    };
    private final CommandSurface surface = (CommandSurface) Proxy.newProxyInstance(getClass().getClassLoader(), new Class<?>[]{CommandSurface.class},
        (proxy, method, args) -> switch (method.getName()) {
            case "root" -> dispatcher.getRoot();
            case "dispatcher", "mirroredDispatcher" -> dispatcher;
            case "plugins" -> List.of();
            case "commandAliases", "knownCommands", "loaders" -> Map.of();
            case "commandBehind" -> null;
            case "buildsInFlight", "setCommand", "bootstrapOnly" -> false;
            default -> throw new UnsupportedOperationException(method.toString());
        });
    private final Map<String, org.bukkit.help.HelpTopic> topics = new TreeMap<>();
    /** What every index lists. */
    private final List<org.bukkit.help.HelpTopic> listed = new java.util.ArrayList<>();
    /** A command of some plugin that throws when it is asked for it. */
    private boolean helpFails;
    private final Broken broken = new Broken();
    private final HelpSurface help = (HelpSurface) Proxy.newProxyInstance(getClass().getClassLoader(), new Class<?>[]{HelpSurface.class},
        (proxy, method, args) -> switch (method.getName()) {
            case "topics" -> topics;
            case "factories" -> new HashMap<>();
            case "lock" -> this;
            case "command" -> null;
            case "ignoredPlugins" -> java.util.Set.of();
            case "amend" -> null;
            case "topicsOf" -> listed;
            case "commandOf" -> {
                if (helpFails) throw new IllegalStateException("help");
                yield broken;
            }
            default -> throw new UnsupportedOperationException(method.toString());
        });
    private final TargetRef target = new TargetRef(rig.meta, rig.instance, List.of());
    private CommandNode<CommandSourceStack> vanilla;
    private final List<kr.hirest.plugman.core.model.Reason> residues = new java.util.ArrayList<>();
    private LoadCommands.Session session;

    @BeforeEach
    void begin() {
        vanilla = put("tp");
        put("minecraft:tp");
        var ledger = new CommandLedger();
        ledger.beginOperation();
        session = new ServerLoadCommands(surface, ledger, registrar, new HelpTopics(help), residues::add).begin(new PluginId("Target"), rig);
    }

    private CommandNode<CommandSourceStack> put(String label) {
        var node = LiteralArgumentBuilder.<CommandSourceStack>literal(label).executes(c -> 1).build();
        dispatcher.getRoot().removeCommand(label);
        dispatcher.getRoot().addChild(node);
        return node;
    }

    private Object marks() throws ReflectiveOperationException {
        var field = session.getClass().getDeclaredField("marks");
        field.setAccessible(true);
        return field.get(session);
    }

    @Test
    void onlyTheHandlersAreTimedAsPluginCodeAlsoWhenOneThrows() {
        session.fire(rig.instance, target);
        assertEquals(List.of("[COMMANDS code", "handlers of true", "]COMMANDS code"), rig.log);
        handlers = () -> {
            throw new NoClassDefFoundError("tp/X");
        };
        assertThrows(NoClassDefFoundError.class, () -> session.fire(rig.instance, target));
        assertEquals(true, rig.balanced());
    }

    @Test
    void afterADataReloadTheServerHasDeliveredTheEventItself() {
        dispatcher = new CommandDispatcher<>();
        session.fire(rig.instance, target);
        assertEquals(List.of(), rig.log);
        assertEquals(List.of(), session.apply(target));
    }

    @Test
    void theMarksAreGoneAfterApplyAndAfterAbandon() throws Exception {
        assertNotNull(marks());
        session.apply(target);
        assertNull(marks());
        session.abandon(target);
        begin();
        session.abandon(target);
        assertNull(marks());
    }

    @Test
    void theResultOfTheCleanerIsLetGoOnceTheHelpIsDone() {
        var node = put("old");
        var removed = new java.util.ArrayList<>(List.of(new CommandCleaner.Removed("old", node,
            new NodeOwner.Info(NodeOwner.Kind.VANILLA, NodeOwner.Relation.TARGET, null, null, null))));
        var result = new CommandCleaner.Result(null, removed, List.of("old"), List.of(), 0, 0, true, new java.util.ArrayList<>());
        var gone = ServerCommands.gone(new HelpTopics(help), target, result);
        assertEquals(List.of(), removed, "it refers to the old command objects");
        assertEquals("commands", gone.counts().getFirst().what());
        assertEquals(true, gone.prunePending());
    }

    @Test
    void abandonPutsTheMarkedNodeBackAsTheSameObject() {
        handlers = () -> put("tp");
        session.fire(rig.instance, target);
        session.abandon(target);
        assertSame(vanilla, dispatcher.getRoot().getChild("tp"));
    }

    @Test
    void aPausedSessionHoldsNoMarksAndCanBeAbandoned() throws Exception {
        handlers = () -> put("tp");
        session.fire(rig.instance, target);
        session.pause(target);
        assertNull(marks());
        session.abandon(target);
        assertNull(marks());
        assertSame(vanilla, dispatcher.getRoot().getChild("tp"), "the marked node is back");
    }

    @Test
    void aResumedSessionDeliversTheEventAndSettlesTheLabels() throws Exception {
        session.pause(target);
        session.resume(target);
        session.fire(rig.instance, target);
        assertTrue(rig.log.contains("handlers of true"));
        assertEquals(List.of(), session.apply(target));
        assertNull(marks());
        assertEquals(List.of(), residues);
        assertSame(vanilla, dispatcher.getRoot().getChild("tp"));
    }

    @Test
    void aPausedSessionCountsWhereItGaveWayInTheFirstPhase() {
        put("free");
        session.abandon(target);
        session = new ServerLoadCommands(surface, operationLedger(), registrar, new HelpTopics(help), residues::add).begin(new PluginId("Target"), rig);
        var held = dispatcher.getRoot().getChild("free");
        handlers = () -> put("free");
        session.fire(rig.instance, target);
        session.pause(target);
        assertSame(held, dispatcher.getRoot().getChild("free"), "a label of an unknown owner is never taken");
        session.resume(target);
        assertEquals(List.of(new kr.hirest.plugman.core.model.CleanCount("displaced-labels", 1)), session.apply(target));
    }

    private static CommandLedger operationLedger() {
        var ledger = new CommandLedger();
        ledger.beginOperation();
        return ledger;
    }

    private static final class Broken extends org.bukkit.command.Command implements org.bukkit.command.PluginIdentifiableCommand {
        Broken() {
            super("broken");
        }

        @Override
        public boolean execute(org.bukkit.command.CommandSender sender, String label, String[] args) {
            return false;
        }

        @Override
        public org.bukkit.plugin.Plugin getPlugin() {
            throw new NoClassDefFoundError("gone");
        }
    }

    private ServerCommands serverCommands() {
        return new ServerCommands(surface, operationLedger(), new HelpTopics(help), new kr.hirest.plugman.paper.command.CommandResend(null), List::of, () -> {
        });
    }

    @Test
    void theEndOfTheOperationEndsWhatTheHelpRemembers() {
        for (boolean ended : List.of(false, true)) {
            var topicsOfHelp = new HelpTopics(help);
            var commands = new ServerCommands(surface, operationLedger(), topicsOfHelp, new kr.hirest.plugman.paper.command.CommandResend(null), List::of, () -> {
            });
            topics.clear();
            listed.clear();
            topics.put("/old", new org.bukkit.craftbukkit.help.CommandAliasHelpTopic("/old", "/x", null));
            listed.add(topics.get("/old"));
            var index = new org.bukkit.craftbukkit.help.CustomIndexHelpTopic(null, "Market", "", null, List.of(), "");
            topics.put("Market", index);
            var removed = new java.util.ArrayList<>(List.of(new CommandCleaner.Removed("old", put("old"),
                new NodeOwner.Info(NodeOwner.Kind.VANILLA, NodeOwner.Relation.TARGET, null, null, null))));
            ServerCommands.gone(topicsOfHelp, target, new CommandCleaner.Result(null, removed, List.of("old"), List.of(), 0, 0, false, new java.util.ArrayList<>()));
            assertEquals(List.of(), listed);
            if (ended) commands.endOperation();
            topics.put("/old", new org.bukkit.craftbukkit.help.CommandAliasHelpTopic("/old", "/x", null));
            topicsOfHelp.restore(List.of());
            assertEquals(ended ? List.of() : List.of(topics.get("/old")), listed);
        }
    }

    /** A topic of a command that cannot be asked, and an alias topic of the very label that goes. */
    private void brokenTopic() {
        topics.put("/broken", new org.bukkit.help.GenericCommandHelpTopic(broken));
    }

    @Test
    void aTopicOfABrokenCommandStopsNeitherAnUnloadNorAnUndo() {
        brokenTopic();
        var gone = serverCommands().unload(target);
        assertEquals(List.of(), gone.residues());
        assertTrue(topics.containsKey("/broken"), "nobody can tell whose it is, so it stays");
        session.abandon(target);
        assertTrue(topics.containsKey("/broken"));
    }

    @Test
    void whatTheHelpThrowsIsAResidueAndTheResultIsClosedAllTheSame() {
        topics.put("/x", new org.bukkit.help.GenericCommandHelpTopic(broken));
        helpFails = true;
        var gone = serverCommands().unload(target);
        assertEquals(List.of(MessageKey.RESIDUE_STEP_FAILED), gone.residues().stream().map(kr.hirest.plugman.core.model.Reason::key).toList());
        assertEquals(List.of(MessageKey.RESIDUE_STEP_FAILED), session.abandon(target).residues().stream().map(kr.hirest.plugman.core.model.Reason::key).toList());
    }
}
