package kr.hirest.plugman.paper.command;

import org.bukkit.command.Command;
import org.bukkit.command.PluginCommand;
import org.bukkit.command.PluginIdentifiableCommand;
import org.bukkit.craftbukkit.command.VanillaCommandWrapper;
import org.bukkit.craftbukkit.help.CommandAliasHelpTopic;
import org.bukkit.craftbukkit.help.CustomHelpTopic;
import org.bukkit.craftbukkit.help.CustomIndexHelpTopic;
import org.bukkit.help.GenericCommandHelpTopic;
import org.bukkit.help.HelpTopic;
import org.bukkit.help.HelpTopicComparator;
import org.bukkit.help.HelpTopicFactory;
import org.bukkit.help.IndexHelpTopic;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.Function;
import java.util.function.Predicate;

/**
 * The help map side of commands: takes the help topics of an unloaded plugin out, gives restored labels their topic
 * again, and makes the topics of a loaded plugin's own commands with the rules of the server's
 * {@code SimpleHelpMap.initializeCommands}, including the ignored plugins and the amendments of {@code help.yml}. It
 * never calls that method, which would touch every plugin's topics. Everything runs inside
 * {@code synchronized (help.lock())}. A factory of another plugin that throws costs only that topic; the cause is kept
 * in {@link #problems()}. Main thread only.
 */
public final class HelpTopics {
    private final HelpSurface help;
    private final List<String> problems = new ArrayList<>();
    private final HelpIndexes indexes;

    public HelpTopics(HelpSurface help) {
        this.help = help;
        this.indexes = new HelpIndexes(help, problems::add);
    }

    /** What went wrong while making topics, one line each: the label and the cause. */
    public List<String> problems() {
        return List.copyOf(problems);
    }

    /** Forgets what indexes let go of and no new topic took the place of. */
    public void endOperation() {
        synchronized (help.lock()) {
            indexes.endOperation();
        }
    }

    /**
     * Unload step 8, run after {@link CommandCleaner#unload} and before {@link CommandCleaner.Result#close}: removes the
     * generic topics of commands the target owned, the alias topics of the removed labels, the index named after the
     * plugin when everything in it went, any topic of a class the target defined, and the topic factories whose object
     * or key the target defined. Returns how many topics and factories were removed.
     */
    public int remove(CommandTarget target, CommandCleaner.Result cleaned) {
        var labels = new ArrayList<String>();
        var commands = Collections.<Command>newSetFromMap(new IdentityHashMap<>());
        var factories = new HashMap<String, HelpTopicFactory<?>>();
        for (var removed : cleaned.removed()) {
            labels.add(removed.label());
            var command = removed.info().command();
            if (command == null) continue;
            commands.add(command);
            var factory = factoryFor(command);
            if (factory != null) factories.put("/" + removed.label(), factory);
        }
        synchronized (help.lock()) {
            var topics = help.topics();
            var indexed = new ArrayList<HelpTopic>();
            var before = new IdentityHashMap<HelpTopic, List<HelpTopic>>();
            for (var topic : topics.values()) {
                if (topic instanceof IndexHelpTopic) {
                    indexed.add(topic);
                    before.put(topic, List.copyOf(help.topicsOf(topic)));
                }
            }
            var stays = new IdentityHashMap<HelpTopic, Predicate<HelpTopic>>();
            var gone = Collections.<HelpTopic>newSetFromMap(new IdentityHashMap<>());
            for (var entry : List.copyOf(topics.entrySet())) {
                var topic = entry.getValue();
                if (topic instanceof IndexHelpTopic) continue;
                if (dropsTopic(topic, target, commands, labels) || madeBy(factories.get(entry.getKey()), topic)) {
                    topics.remove(entry.getKey());
                    gone.add(topic);
                }
            }
            for (var index : indexed) {
                var listed = before.get(index);
                boolean named = index.getName().equals(target.meta().getName()) && !(index instanceof CustomIndexHelpTopic);
                Predicate<HelpTopic> old = topic -> gone.contains(topic) || dropsTopic(topic, target, commands, labels)
                    || named && topics.get(topic.getName()) != topic;
                boolean allGone = !listed.isEmpty() && listed.stream().allMatch(old);
                if ((named && allGone) || target.classOwned(index)) {
                    topics.entrySet().removeIf(e -> e.getValue() == index);
                    gone.add(index);
                } else {
                    stays.put(index, old);
                }
            }
            for (var index : indexed) {
                var old = stays.get(index);
                if (old != null && before.get(index).stream().anyMatch(old)) indexes.letGo(index, target.meta().getName(), old);
            }
            int factoriesGone = 0;
            for (var entry : List.copyOf(help.factories().entrySet())) {
                if (target.classOwned(entry.getValue()) || target.classDefined(entry.getKey())) {
                    help.factories().remove(entry.getKey());
                    factoriesGone++;
                }
            }
            return gone.size() + factoriesGone;
        }
    }

    /**
     * Gives each restored label the topic of its command, unless that command's topic exists: the server names a topic
     * after the command's own label, which for a restored twin is the namespaced one. Returns how many were added.
     */
    public int restore(Collection<String> labels) {
        int added = 0;
        var made = new ArrayList<HelpTopic>();
        synchronized (help.lock()) {
            for (var label : labels) {
                var command = help.command(label);
                if (command == null) continue;
                var topic = topicFor(command, label);
                if (topic == null || help.topics().containsKey(topic.getName())) continue;
                help.add(topic);
                made.add(topic);
                added++;
            }
            indexes.putBack(null);
            help.amend(made);
        }
        return added;
    }

    /** {@link #add(CommandTarget, Collection, Function)} when nobody held the labels before. */
    public int add(CommandTarget target, Collection<String> ownLabels) {
        return add(target, ownLabels, label -> null);
    }

    /**
     * Load step 14: topics for the commands at {@code ownLabels} that the target owns and holds under their own label,
     * their alias topics, and an index named after the plugin. Nothing is made for a plugin that {@code help.yml}
     * ignores. Returns how many topics were added.
     *
     * @param previous the command that held a label until now; null when none did
     */
    public int add(CommandTarget target, Collection<String> ownLabels, Function<String, Command> previous) {
        var ignored = help.ignoredPlugins();
        if (ignored.contains("All") || ignored.contains(target.meta().getName())) return 0;
        int added = 0;
        var made = new ArrayList<HelpTopic>();
        synchronized (help.lock()) {
            var own = new ArrayList<Command>();
            var known = Collections.<Command>newSetFromMap(new IdentityHashMap<>());
            var plain = new TreeSet<HelpTopic>(HelpTopicComparator.helpTopicComparatorInstance());
            for (var label : ownLabels) {
                var command = help.command(label);
                if (command == null || known.contains(command) || !owned(command, target)) continue;
                // the server names the topic after the command's own label; a command that gave the label way has none
                if (!holdsOwnLabel(command, label, target)) continue;
                own.add(command);
                known.add(command);
                var topic = topicFor(command, label);
                if (topic == null) continue;
                displace(topic.getName(), target, made, previous);
                help.add(topic);
                made.add(topic);
                plain.add(topic);
                added++;
            }
            for (var command : own) {
                for (var alias : command.getAliases()) {
                    if (help.stored(alias) != command) continue;
                    var topic = new CommandAliasHelpTopic("/" + alias, "/" + command.getLabel(), help.map());
                    displace(topic.getName(), target, made, previous);
                    help.add(topic);
                    made.add(topic);
                    added++;
                }
            }
            if (!plain.isEmpty()) {
                var name = target.meta().getName();
                var index = new IndexHelpTopic(name, "All commands for " + name, null, plain, "Below is a list of all " + name + " commands:");
                help.add(index);
                made.add(index);
                added++;
            }
            indexes.putBack(target.meta().getName());
            help.amend(made);
        }
        return added;
    }

    /**
     * The help map keeps a topic that it has: the one of the command that held the label until now goes, because at a
     * start it would not be made; the same for the topic that the factory for that command made. Topics that somebody
     * wrote (an index, help.yml, another plugin) and the target's own stay.
     */
    private void displace(String name, CommandTarget target, List<HelpTopic> made, Function<String, Command> previous) {
        var held = help.topics().get(name);
        if (held == null || !gives(held, target, made, previous)) return;
        help.topics().remove(name);
        indexes.replaced(held, target.meta().getName());
    }

    private boolean gives(HelpTopic held, CommandTarget target, List<HelpTopic> made, Function<String, Command> previous) {
        if (held instanceof GenericCommandHelpTopic) {
            var command = help.commandOf(held);
            return command == null || !owned(command, target);
        }
        if (held instanceof CommandAliasHelpTopic) return true;
        if (held instanceof IndexHelpTopic || target.classOwned(held) || made.stream().anyMatch(topic -> topic == held)) return false;
        var name = held.getName();
        var before = name.startsWith("/") ? previous.apply(name.substring(1)) : null;
        return before != null && madeBy(factoryFor(before), held);
    }

    /**
     * Whether the factory can have made the topic: they are of one class loader. A topic of help.yml or one that another
     * plugin wrote is not, although the factory would have answered.
     */
    private static boolean madeBy(HelpTopicFactory<?> factory, HelpTopic topic) {
        return factory != null && !(topic instanceof CustomHelpTopic) && !(topic instanceof IndexHelpTopic)
            && factory.getClass().getClassLoader() == topic.getClass().getClassLoader();
    }

    private boolean dropsTopic(HelpTopic topic, CommandTarget target, Set<Command> commands, List<String> labels) {
        if (target.classOwned(topic)) return true;
        if (topic instanceof GenericCommandHelpTopic) {
            var command = help.commandOf(topic);
            return command != null && (commands.contains(command) || owned(command, target));
        }
        if (topic instanceof CommandAliasHelpTopic) {
            var name = topic.getName();
            return name.startsWith("/") && labels.contains(name.substring(1));
        }
        return false;
    }

    /**
     * Whether the command map answers the command's own label with this command. For a Brigadier command the map makes
     * a new wrapper on every lookup, so there the answer counts when it is a wrapper that the target owns.
     */
    private boolean holdsOwnLabel(Command command, String label, CommandTarget target) {
        // the map has just answered this very label with it; asking again would make the usage text of the whole command again
        if (command instanceof VanillaCommandWrapper && command.getLabel().equals(label)) return true;
        var held = help.command(command.getLabel());
        if (held == command) return true;
        return command instanceof VanillaCommandWrapper && held instanceof VanillaCommandWrapper && owned(held, target);
    }

    private static boolean owned(Command command, CommandTarget target) {
        if (target.classOwned(command)) return true;
        if (!(command instanceof PluginIdentifiableCommand identifiable)) return false;
        try {
            return target.owns(identifiable.getPlugin());
        } catch (RuntimeException | LinkageError e) {
            // it may be anybody's code, also that of a plugin that is gone: nobody can tell whose it is
            return false;
        }
    }

    /** The factory that answers for the command, as in the server; null when none does. */
    @SuppressWarnings({"rawtypes", "unchecked"})
    private HelpTopicFactory<Command> factoryFor(Command command) {
        for (var entry : help.factories().entrySet()) {
            Class factoryClass = entry.getKey();
            boolean byClass = factoryClass.isAssignableFrom(command.getClass());
            boolean byExecutor = command instanceof PluginCommand plugin && plugin.getExecutor() != null
                && factoryClass.isAssignableFrom(plugin.getExecutor().getClass());
            if (byClass || byExecutor) return entry.getValue();
        }
        return null;
    }

    /** The topic the server would make: a factory's, else the generic one. A factory that throws is recorded and skipped. */
    private HelpTopic topicFor(Command command, String label) {
        var factory = factoryFor(command);
        if (factory == null) return new GenericCommandHelpTopic(command);
        try {
            return factory.createTopic(command);
        } catch (RuntimeException e) {
            problems.add(label + ": " + e);
            return null;
        }
    }
}
