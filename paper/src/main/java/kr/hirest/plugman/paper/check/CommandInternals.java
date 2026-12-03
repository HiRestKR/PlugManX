package kr.hirest.plugman.paper.check;

import io.papermc.paper.command.brigadier.PaperCommands;
import org.bukkit.command.Command;
import org.bukkit.help.HelpTopic;
import org.bukkit.help.HelpTopicFactory;

import java.lang.invoke.VarHandle;
import java.util.Collection;
import java.util.Map;

/**
 * Command state the server keeps private: the validity flag of the command registrar and the help map with its topics.
 */
public final class CommandInternals {
    private static final String HELP_MAP = "org.bukkit.craftbukkit.help.SimpleHelpMap";
    private static final String GENERIC = "org.bukkit.help.GenericCommandHelpTopic";
    private static final String INDEX = "org.bukkit.help.IndexHelpTopic";
    private static final String BUKKIT_BRIGADIER = "io.papermc.paper.command.brigadier.bukkit.BukkitCommandNode$BukkitBrigCommand";

    private final VarHandle invalid;
    private final VarHandle helpTopics;
    private final VarHandle topicFactories;
    private final VarHandle genericCommand;
    private final VarHandle indexTopics;
    private final VarHandle brigadierCommand;
    private final VarHandle nodeCommand;

    CommandInternals(Handles h) {
        brigadierCommand = h.field(BUKKIT_BRIGADIER, "command", true);
        nodeCommand = h.field(com.mojang.brigadier.tree.CommandNode.class, "command", false);
        invalid = h.field(PaperCommands.class, "invalid", true);
        helpTopics = h.field(HELP_MAP, "helpTopics", true);
        topicFactories = h.field(HELP_MAP, "topicFactoryMap", true);
        genericCommand = h.field(GENERIC, "command", true);
        indexTopics = h.field(INDEX, "allTopics", true);
    }

    /** True while the registrar refuses new registrations, as before the first start-up event. */
    public boolean commandsInvalid() {
        return (boolean) invalid.get(PaperCommands.INSTANCE);
    }

    /** Help topics by name; {@code helpMap} is the server's {@code SimpleHelpMap}. Live map. */
    @SuppressWarnings("unchecked")
    public Map<String, HelpTopic> helpTopics(Object helpMap) {
        return (Map<String, HelpTopic>) helpTopics.get(helpMap);
    }

    /** Help topic factories by command class, live. */
    @SuppressWarnings({"unchecked", "rawtypes"})
    public Map<Class, HelpTopicFactory<Command>> topicFactories(Object helpMap) {
        return (Map<Class, HelpTopicFactory<Command>>) topicFactories.get(helpMap);
    }

    /** The command a generic help topic describes. */
    public Command commandOf(Object genericTopic) {
        return (Command) genericCommand.get(genericTopic);
    }

    /**
     * Optional: writes the command of a node, which Brigadier overwrites when it merges a node into an existing one.
     * Returns false when this server does not have the field.
     */
    public boolean setNodeCommand(com.mojang.brigadier.tree.CommandNode<?> node, Object command) {
        if (nodeCommand == null) return false;
        nodeCommand.set(node, command);
        return true;
    }

    /** The Bukkit command that a server-made Brigadier command ({@code BukkitBrigCommand}) runs. */
    public Command bukkitCommandOf(Object brigadierCommand) {
        return (Command) this.brigadierCommand.get(brigadierCommand);
    }

    /** The topics an index help topic lists. */
    @SuppressWarnings("unchecked")
    public Collection<HelpTopic> topicsOf(Object indexTopic) {
        return (Collection<HelpTopic>) indexTopics.get(indexTopic);
    }
}
