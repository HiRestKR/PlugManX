package kr.hirest.plugman.paper.wire;

import kr.hirest.plugman.core.model.PluginId;
import kr.hirest.plugman.paper.command.CommandSurface;
import kr.hirest.plugman.paper.command.NodeOwner;
import kr.hirest.plugman.paper.engine.TargetRef;
import org.bukkit.plugin.PluginDescriptionFile;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;
import java.util.function.IntSupplier;

/**
 * Who owns which command label, read from the server's own tree. {@link #byPlugin} is asked with every listing of the
 * plugins, so its answer is used again for a second; {@link #owners} is always a
 * full look. Main thread.
 */
final class CommandTable {
    private static final int FRESH_TICKS = 20;

    private final CommandSurface surface;
    private final NodeOwner owner;
    private final IntSupplier tick;
    private final TargetRef nobody = new TargetRef(new PluginDescriptionFile("-", "0", "-"), null, List.of());
    private Map<PluginId, List<String>> known = Map.of();
    private int takenAt;
    private boolean valid;

    CommandTable(CommandSurface surface, IntSupplier tick) {
        this.surface = Objects.requireNonNull(surface, "surface");
        this.tick = Objects.requireNonNull(tick, "tick");
        owner = new NodeOwner(surface);
    }

    /** Plugins or commands have changed: the next listing looks again. */
    void changed() {
        valid = false;
    }

    Map<PluginId, List<String>> byPlugin() {
        var now = tick.getAsInt();
        if (valid && now - takenAt < FRESH_TICKS) return known;
        var found = new HashMap<PluginId, List<String>>();
        var pass = owner.pass(nobody);
        for (var node : surface.root().getChildren()) {
            var info = pass.classify(node);
            if (info.owner() != null) found.computeIfAbsent(new PluginId(info.owner().getName()), key -> new ArrayList<>()).add(node.getName());
        }
        found.replaceAll((id, labels) -> labels.stream().sorted().toList());
        known = Map.copyOf(found);
        takenAt = now;
        valid = true;
        return known;
    }

    Map<String, PluginId> owners() {
        var out = new TreeMap<String, PluginId>();
        var pass = owner.pass(nobody);
        for (var node : surface.root().getChildren()) {
            var plugin = pass.classify(node).owner();
            if (plugin != null) out.put(node.getName(), new PluginId(plugin.getName()));
        }
        return out;
    }
}
