package kr.hirest.plugman.paper.command;

import com.mojang.brigadier.tree.CommandNode;
import io.papermc.paper.plugin.configuration.PluginMeta;

import java.util.ArrayList;
import java.util.List;

/**
 * Commands of a runtime-loaded plugin that sit on a root node of the server because the plugin merged a node of the
 * same name into it: vanilla labels are overridden as at server start (contract rule 11), and the unload must write the
 * server's command back. Part of {@link CommandLedger}; entries belong to one dispatcher. Main thread only.
 */
final class CommandOverrides {
    /** {@code owner} put its command on {@code node}, which ran {@code before} (null: nothing) until then. */
    record Entry(PluginMeta owner, CommandNode<?> node, Object before, Object dispatcher) {
    }

    private final List<Entry> entries = new ArrayList<>();

    /** Records an override; an earlier one of the same owner on the same node keeps its older {@code before}. */
    void record(PluginMeta owner, CommandNode<?> node, Object before, Object dispatcher) {
        for (var e : entries) if (e.owner() == owner && e.node() == node) return;
        entries.add(new Entry(owner, node, before, dispatcher));
    }

    /** The overrides of the plugin, which are forgotten with this call. */
    List<Entry> take(PluginMeta owner) {
        var out = new ArrayList<Entry>();
        entries.removeIf(e -> e.owner() == owner && out.add(e));
        return out;
    }

    void clear() {
        entries.clear();
    }
}
