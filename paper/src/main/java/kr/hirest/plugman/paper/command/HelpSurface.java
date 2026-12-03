package kr.hirest.plugman.paper.command;

import org.bukkit.command.Command;
import org.bukkit.help.HelpMap;
import org.bukkit.help.HelpTopic;
import org.bukkit.help.HelpTopicFactory;

import java.util.Collection;
import java.util.Map;
import java.util.Set;

/**
 * The server's help map as {@link HelpTopics} needs it. {@link ServerHelp} is the production adapter; tests bring a
 * plain map. Main thread only; callers synchronize on {@link #lock()} as the server's own code does.
 */
public interface HelpSurface {
    /** Live topics by name ({@code /label} for commands). */
    Map<String, HelpTopic> topics();

    /** Live topic factories by command class. */
    @SuppressWarnings("rawtypes")
    Map<Class, HelpTopicFactory<Command>> factories();

    /** The command a generic help topic describes. */
    Command commandOf(HelpTopic generic);

    /** The topics an index help topic lists. */
    Collection<HelpTopic> topicsOf(HelpTopic index);

    /** What the help map synchronizes on. */
    Object lock();

    /** The command map's command for a label, or null. */
    Command command(String label);

    /** The command map's command for a label, when the map holds it: null for one that it makes anew on every lookup. */
    default Command stored(String label) {
        return command(label);
    }

    /** The plugins whose commands {@code help.yml} keeps out of the help ({@code All} for every one). */
    Set<String> ignoredPlugins();

    /** Applies the topic amendments of {@code help.yml} to the given topics, by name. */
    void amend(Collection<HelpTopic> topics);

    /** The server's help map, handed to alias topics; may be null in tests. */
    HelpMap map();

    void add(HelpTopic topic);
}
