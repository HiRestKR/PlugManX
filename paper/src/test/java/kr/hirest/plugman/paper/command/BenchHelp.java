package kr.hirest.plugman.paper.command;

import kr.hirest.plugman.paper.check.Internals;
import org.bukkit.command.Command;
import org.bukkit.help.HelpMap;
import org.bukkit.help.HelpTopic;
import org.bukkit.help.HelpTopicComparator;
import org.bukkit.help.HelpTopicFactory;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.HashMap;

/** A help map over {@link Sim}. A Brigadier command is wrapped anew with its usage text on every lookup, as the server does it. */
final class BenchHelp implements HelpSurface {
    final Map<String, HelpTopic> topics = new TreeMap<>(HelpTopicComparator.topicNameComparatorInstance());
    @SuppressWarnings("rawtypes")
    final Map<Class, HelpTopicFactory<Command>> factories = new HashMap<>();
    final List<String> added = new ArrayList<>();
    private final Sim sim;

    BenchHelp(Sim sim) {
        this.sim = sim;
    }

    @Override
    public Map<String, HelpTopic> topics() {
        return topics;
    }

    @Override
    @SuppressWarnings("rawtypes")
    public Map<Class, HelpTopicFactory<Command>> factories() {
        return factories;
    }

    @Override
    public Command commandOf(HelpTopic generic) {
        return Internals.resolve().commands().commandOf(generic);
    }

    @Override
    public Collection<HelpTopic> topicsOf(HelpTopic index) {
        return Internals.resolve().commands().topicsOf(index);
    }

    @Override
    public Set<String> ignoredPlugins() {
        return Set.of();
    }

    @Override
    public void amend(Collection<HelpTopic> made) {
    }

    @Override
    public Object lock() {
        return topics;
    }

    @Override
    public Command command(String label) {
        return sim.command(label.toLowerCase(Locale.ENGLISH));
    }

    @Override
    public Command stored(String label) {
        return sim.stored(label.toLowerCase(Locale.ENGLISH));
    }

    @Override
    public HelpMap map() {
        return null;
    }

    @Override
    public void add(HelpTopic topic) {
        if (topics.putIfAbsent(topic.getName(), topic) == null) added.add(topic.getName());
    }
}
