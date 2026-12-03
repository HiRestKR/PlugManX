package kr.hirest.plugman.paper.command;

import io.papermc.paper.plugin.configuration.PluginMeta;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.help.HelpMap;
import org.bukkit.help.HelpTopic;
import org.bukkit.help.HelpTopicFactory;
import org.bukkit.plugin.Plugin;

import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;

/** Makes help topics for a command that exists nowhere, in a help map that exists nowhere. Changes nothing. Main thread. */
public final class HelpRehearsal {
    private static final String LABEL = "warm-up";

    private HelpRehearsal() {
    }

    /**
     * @param meta of a plugin that is not loaded
     * @return how many topics were made and thrown away
     */
    public static int run(PluginMeta meta) {
        Objects.requireNonNull(meta, "meta");
        var command = new Command(LABEL) {
            @Override
            public boolean execute(CommandSender sender, String label, String[] args) {
                return false;
            }
        };
        command.setAliases(List.of(LABEL + "-alias"));
        return new HelpTopics(new Nowhere(command)).add(new Owner(meta, command), List.of(LABEL));
    }

    private record Owner(PluginMeta meta, Command command) implements CommandTarget {
        @Override
        public Plugin plugin() {
            return null;
        }

        @Override
        public boolean classOwned(Object o) {
            return o == command;
        }

        @Override
        public boolean owns(Plugin p) {
            return false;
        }
    }

    /** A help map of its own in which the command has its label and its alias. */
    private static final class Nowhere implements HelpSurface {
        private final Command command;
        private final Map<String, HelpTopic> topics = new TreeMap<>();

        private Nowhere(Command command) {
            this.command = command;
        }

        @Override
        public Map<String, HelpTopic> topics() {
            return topics;
        }

        @Override
        @SuppressWarnings("rawtypes")
        public Map<Class, HelpTopicFactory<Command>> factories() {
            return new HashMap<>();
        }

        @Override
        public Command commandOf(HelpTopic generic) {
            return command;
        }

        @Override
        public Collection<HelpTopic> topicsOf(HelpTopic index) {
            return topics.values();
        }

        @Override
        public Object lock() {
            return this;
        }

        @Override
        public Command command(String label) {
            return label.startsWith(LABEL) ? command : null;
        }

        @Override
        public Set<String> ignoredPlugins() {
            return Set.of();
        }

        @Override
        public void amend(Collection<HelpTopic> made) {
        }

        @Override
        public HelpMap map() {
            return null;
        }

        @Override
        public void add(HelpTopic topic) {
            topics.put(topic.getName(), topic);
        }
    }
}
