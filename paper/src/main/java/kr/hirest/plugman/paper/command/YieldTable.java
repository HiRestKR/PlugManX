package kr.hirest.plugman.paper.command;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.function.Predicate;

/**
 * Which plugin leaves which plain label to which other plugin, by name: the state that the tree had at the end of the
 * last operation that touched one of the two. A data reload registers every plugin again and hands labels out by
 * handler order, so this is what puts the labels back afterwards. Part of {@link CommandLedger}.
 *
 * <p>It also knows the plugins of the running operation: those it unloaded or loaded ({@code touched}) and those that
 * are not loaded at the moment ({@code down}). Entries of a plugin that is down when the operation ends are dropped
 * then, not at the unload: inside a reload the plugin comes back and its entries must still hold. Main thread only.
 */
final class YieldTable {
    private final List<CommandLedger.Yield> yields = new ArrayList<>();
    private final Set<String> touched = new LinkedHashSet<>();
    private final Set<String> down = new LinkedHashSet<>();

    void record(String plugin, String label, String holder) {
        yields.removeIf(y -> y.plugin().equalsIgnoreCase(plugin) && y.label().equals(label));
        yields.add(new CommandLedger.Yield(plugin, label, holder));
    }

    List<CommandLedger.Yield> all() {
        return List.copyOf(yields);
    }

    void drop(String name) {
        yields.removeIf(y -> y.plugin().equalsIgnoreCase(name) || y.holder().equalsIgnoreCase(name));
    }

    /** Replaces every entry that {@code stale} matches by {@code fresh}. */
    void replace(Predicate<CommandLedger.Yield> stale, Collection<CommandLedger.Yield> fresh) {
        yields.removeIf(stale);
        yields.addAll(fresh);
    }

    /** The plugin was unloaded in this operation. */
    void unloaded(String name) {
        touched.add(key(name));
        down.add(key(name));
    }

    /** The plugin was loaded in this operation. */
    void loaded(String name) {
        touched.add(key(name));
        down.remove(key(name));
    }

    /** The lower-case names of the plugins that this operation unloaded or loaded. */
    Set<String> touched() {
        return Set.copyOf(touched);
    }

    /** The operation is over: entries of plugins that it left unloaded go, and it has no plugins any more. */
    void closeOperation() {
        for (var name : down) drop(name);
        touched.clear();
        down.clear();
    }

    static String key(String name) {
        return name.toLowerCase(Locale.ROOT);
    }
}
