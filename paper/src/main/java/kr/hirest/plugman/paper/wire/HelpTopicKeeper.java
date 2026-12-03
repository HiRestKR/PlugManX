package kr.hirest.plugman.paper.wire;

import kr.hirest.plugman.paper.command.HelpSurface;
import kr.hirest.plugman.paper.data.HelpKeeper;
import org.bukkit.command.PluginCommand;
import org.bukkit.craftbukkit.help.CommandAliasHelpTopic;
import org.bukkit.help.GenericCommandHelpTopic;
import org.bukkit.help.HelpTopic;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

/**
 * {@link HelpKeeper} on the server's help map. Kept are the topics that the server does not make again itself: everything
 * but the generic topic of a command and the topic of an alias. After the reload only names that are missing are put
 * back, so what the server or help.yml made anew stays. Main thread.
 */
final class HelpTopicKeeper implements HelpKeeper {
    private record Kept(Map<String, HelpTopic> topics) {
    }

    private final HelpSurface help;

    HelpTopicKeeper(HelpSurface help) {
        this.help = Objects.requireNonNull(help, "help");
    }

    @Override
    public Object snapshot() {
        var kept = new LinkedHashMap<String, HelpTopic>();
        synchronized (help.lock()) {
            help.topics().forEach((name, topic) -> {
                var server = topic instanceof GenericCommandHelpTopic || topic instanceof CommandAliasHelpTopic;
                if (!server) kept.put(name, topic);
            });
        }
        return new Kept(kept);
    }

    @Override
    public void restore(Object snapshot) {
        if (!(snapshot instanceof Kept kept)) throw new IllegalArgumentException("not a snapshot of this keeper");
        synchronized (help.lock()) {
            kept.topics.forEach((name, topic) -> {
                if (!help.topics().containsKey(name)) help.add(topic);
            });
        }
    }
}
