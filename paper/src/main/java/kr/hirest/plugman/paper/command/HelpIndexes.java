package kr.hirest.plugman.paper.command;

import org.bukkit.craftbukkit.help.CustomIndexHelpTopic;
import org.bukkit.help.HelpTopic;

import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
import java.util.function.Predicate;

/**
 * The entries of help indexes that other plugins or {@code help.yml} made. An index that stays lets go of the topics of
 * an old instance, and gets the new topic of the same name when there is one: an index of {@code help.yml} looks its
 * topics up only once. What an index let go of is kept by name, with the index held weakly, so nothing here keeps a
 * class loader alive, and is forgotten when the operation ends. Called inside the help map's lock.
 */
final class HelpIndexes {
    /** One entry that an index let go of; {@code at} is its place in a list, -1 when the index keeps no order. */
    private record Entry(WeakReference<HelpTopic> index, String topic, String plugin, int at) {
    }

    private final HelpSurface help;
    private final Consumer<String> problems;
    private final List<Entry> entries = new ArrayList<>();

    HelpIndexes(HelpSurface help, Consumer<String> problems) {
        this.help = help;
        this.problems = problems;
    }

    /** An index that stays must not hold topics of an old instance; its collection is whatever its maker gave it. */
    void letGo(HelpTopic index, String plugin, Predicate<HelpTopic> old) {
        try {
            var topics = help.topicsOf(index);
            boolean ordered = topics instanceof List<?>;
            var went = new ArrayList<Entry>();
            int at = 0;
            for (var topic : topics) {
                if (old.test(topic)) went.add(new Entry(new WeakReference<>(index), topic.getName(), plugin, ordered ? at : -1));
                at++;
            }
            if (went.isEmpty()) return;
            topics.removeIf(old);
            entries.removeIf(entry -> entry.index.get() == index && went.stream().anyMatch(other -> other.topic.equals(entry.topic)));
            entries.addAll(went);
        } catch (RuntimeException e) {
            problems.accept(index.getName() + ": " + e);
        }
    }

    void endOperation() {
        entries.clear();
    }

    /** The topic of this name is replaced: the indexes of {@code help.yml} that list it take the new one at its place. */
    void replaced(HelpTopic held, String plugin) {
        for (var topic : help.topics().values()) {
            if (topic instanceof CustomIndexHelpTopic) letGo(topic, plugin, listed -> listed == held);
        }
    }

    /**
     * Puts the topics that the help map has now back where a topic of that name was. An index of {@code help.yml} takes
     * anybody's, as it would at a start; any other index takes only those of the plugin whose topic it listed.
     *
     * @param plugin whose topics were added; null when they are of several
     */
    void putBack(String plugin) {
        for (var entry : List.copyOf(entries)) {
            var index = entry.index.get();
            if (index == null) {
                entries.remove(entry);
                continue;
            }
            var topic = help.topics().get(entry.topic);
            if (topic == null || !(index instanceof CustomIndexHelpTopic) && !entry.plugin.equals(plugin)) continue;
            entries.remove(entry);
            try {
                var topics = help.topicsOf(index);
                if (topics.stream().anyMatch(listed -> listed == topic)) continue;
                if (entry.at >= 0 && topics instanceof List<HelpTopic> list) list.add(Math.min(entry.at, list.size()), topic);
                else topics.add(topic);
            } catch (RuntimeException e) {
                problems.accept(index.getName() + ": " + e);
            }
        }
    }
}
