package kr.hirest.plugman.paper.command;

import kr.hirest.plugman.paper.check.Internals;
import io.papermc.paper.command.brigadier.bukkit.BukkitBrigForwardingMap;
import io.papermc.paper.command.brigadier.bukkit.BukkitCommandNode;
import org.bukkit.Bukkit;
import org.bukkit.command.Command;
import org.bukkit.craftbukkit.help.HelpTopicAmendment;
import org.bukkit.craftbukkit.help.HelpYamlReader;
import org.bukkit.help.HelpMap;
import org.bukkit.help.HelpTopic;
import org.bukkit.help.HelpTopicFactory;

import java.io.File;
import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/** {@link HelpSurface} of the running server. Main thread only. */
public final class ServerHelp implements HelpSurface {
    private final Internals internals;
    private HelpYamlReader reader;
    private long stamp;

    public ServerHelp(Internals internals) {
        this.internals = internals;
    }

    @Override
    public Map<String, HelpTopic> topics() {
        return internals.commands().helpTopics(Bukkit.getHelpMap());
    }

    @Override
    @SuppressWarnings("rawtypes")
    public Map<Class, HelpTopicFactory<Command>> factories() {
        return internals.commands().topicFactories(Bukkit.getHelpMap());
    }

    @Override
    public Command commandOf(HelpTopic generic) {
        return internals.commands().commandOf(generic);
    }

    @Override
    public Collection<HelpTopic> topicsOf(HelpTopic index) {
        return internals.commands().topicsOf(index);
    }

    /** The reader of {@code help.yml}, parsed again only when the file changed: a load must not read it from disk every time. */
    private HelpYamlReader reader() {
        var file = new File("help.yml");
        long now = file.lastModified() * 31 + file.length();
        if (reader == null || now != stamp) {
            reader = new HelpYamlReader(Bukkit.getServer());
            stamp = now;
        }
        return reader;
    }

    @Override
    public Set<String> ignoredPlugins() {
        try {
            return Set.copyOf(reader().getIgnoredPlugins());
        } catch (RuntimeException e) {
            return Set.of();
        }
    }

    @Override
    public void amend(Collection<HelpTopic> topics) {
        if (topics.isEmpty()) return;
        List<HelpTopicAmendment> amendments;
        try {
            amendments = reader().getTopicAmendments();
        } catch (RuntimeException e) {
            return;
        }
        for (var topic : topics) {
            for (var amendment : amendments) {
                if (!amendment.getTopicName().equals(topic.getName())) continue;
                topic.amendTopic(amendment.getShortText(), amendment.getFullText());
                if (amendment.getPermission() != null) topic.amendCanSee(amendment.getPermission());
            }
        }
    }

    @Override
    public Object lock() {
        return Bukkit.getHelpMap();
    }

    @Override
    public Command command(String label) {
        return Bukkit.getCommandMap().getCommand(label);
    }

    @Override
    public Command stored(String label) {
        var node = BukkitBrigForwardingMap.INSTANCE.getDispatcher().getRoot().getChild(label.toLowerCase(Locale.ENGLISH));
        return node instanceof BukkitCommandNode bukkit ? bukkit.getBukkitCommand() : null;
    }

    @Override
    public HelpMap map() {
        return Bukkit.getHelpMap();
    }

    @Override
    public void add(HelpTopic topic) {
        Bukkit.getHelpMap().addTopic(topic);
    }
}
