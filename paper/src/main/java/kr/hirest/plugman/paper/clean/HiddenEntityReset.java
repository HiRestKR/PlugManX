package kr.hirest.plugman.paper.clean;

import kr.hirest.plugman.core.model.MessageKey;
import kr.hirest.plugman.paper.check.EntityInternals;
import kr.hirest.plugman.paper.check.MissingInternalException;
import org.bukkit.Bukkit;
import org.bukkit.craftbukkit.entity.CraftPlayer;
import org.bukkit.entity.Entity;
import org.bukkit.plugin.Plugin;

import java.lang.ref.WeakReference;
import java.util.AbstractMap;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.function.Supplier;

/**
 * Finish step F2: undoes what the old plugin instance did with {@code hideEntity} and {@code showEntity}.
 *
 * <p>The server records, per player, which plugins changed an entity's visibility as weak references, and it hands out
 * ONE reference per plugin name from a static table whose keys compare by name. A new instance of the same name would
 * therefore get the old instance's reference, and every identity test on the old plugin would also hit what the new one
 * did. So the cleanup has two phases. {@link #capture()} runs after {@code disablePlugin} (its {@code onDisable} may
 * still call {@code showEntity}) and before the new instance exists: it records, per player, the entries that hold the
 * old reference object, and removes the old name from the table, so the new instance gets references of its own.
 * {@link #reset()} runs at finish, after the new instance is enabled: it removes exactly the recorded reference object.
 * Where other references remain (the new instance hid the entity again, or another plugin did) nothing else happens,
 * which is what the server itself does; where the old reference was the last, the server's own show or hide runs with
 * the recorded reference bound to the old plugin for that one call, so the entity is shown or hidden with its packets.
 * An entity that is no longer loaded just loses the reference.
 *
 * <p>Without the static table (optional member) nothing is done: the hidden entities are kept and reported. Main thread.
 */
public final class HiddenEntityReset {
    /** One player's view of visibility. */
    public interface Viewer {
        /** The server's live record: entity id to the plugins that changed its visibility. */
        Map<UUID, Set<WeakReference<Plugin>>> hidden();

        /** The loaded entity with this id, or null. */
        Entity find(UUID id);

        /** {@code showEntity}, which accepts a disabled plugin. */
        void show(Plugin plugin, Entity entity);

        /** {@code hideEntity0}, the server's private form without the check that the plugin is enabled. */
        void hide(Plugin plugin, Entity entity);
    }

    private record Captured(Viewer viewer, UUID entity, WeakReference<Plugin> reference) {
    }

    private final Supplier<? extends Collection<? extends Viewer>> viewers;
    private final Supplier<Map<Plugin, WeakReference<Plugin>>> references;
    private final List<Captured> captured = new ArrayList<>();

    /**
     * @param references the server's static table of one reference per plugin name, or null when this server lacks it
     */
    public HiddenEntityReset(Supplier<? extends Collection<? extends Viewer>> viewers, Supplier<Map<Plugin, WeakReference<Plugin>>> references) {
        this.viewers = Objects.requireNonNull(viewers, "viewers");
        this.references = Objects.requireNonNull(references, "references");
    }

    /** The online players of the running server. */
    public static HiddenEntityReset live(EntityInternals entities) {
        return new HiddenEntityReset(() -> {
            var out = new ArrayList<Viewer>();
            for (var player : Bukkit.getOnlinePlayers()) if (player instanceof CraftPlayer craft) out.add(viewer(craft, entities));
            return out;
        }, () -> {
            try {
                return entities.pluginReferences();
            } catch (MissingInternalException absent) {
                return null;
            }
        });
    }

    private static Viewer viewer(CraftPlayer player, EntityInternals entities) {
        return new Viewer() {
            @Override
            public Map<UUID, Set<WeakReference<Plugin>>> hidden() {
                return entities.hiddenEntities(player);
            }

            @Override
            public Entity find(UUID id) {
                return Bukkit.getEntity(id);
            }

            @Override
            public void show(Plugin plugin, Entity entity) {
                player.showEntity(plugin, entity);
            }

            @Override
            public void hide(Plugin plugin, Entity entity) {
                entities.hideEntity(player, plugin, entity);
            }
        };
    }

    /** Phase one, after {@code disablePlugin} and before the new instance is made. */
    public CleanStep capture() {
        return new CleanStep() {
            @Override
            public String name() {
                return "hidden-entities-capture";
            }

            @Override
            public void run(CleanRun run) {
                var plugin = run.target().plugin();
                if (plugin != null) capture(run, plugin);
            }
        };
    }

    /** Phase two, at finish. Needs the old plugin object, which the engine holds until then. */
    public CleanStep reset() {
        return new CleanStep() {
            @Override
            public String name() {
                return "hidden-entities";
            }

            @Override
            public void run(CleanRun run) {
                var plugin = run.target().plugin();
                if (plugin != null) run.count(MessageKey.CLEAN_HIDDEN_ENTITIES, reset(plugin));
            }
        };
    }

    private void capture(CleanRun run, Plugin old) {
        captured.clear();
        var table = references.get();
        if (table == null) {
            var kept = 0;
            for (var viewer : List.copyOf(viewers.get())) {
                for (var set : viewer.hidden().values()) if (holdsReferent(set, old)) kept++;
            }
            if (kept > 0) run.residue(MessageKey.RESIDUE_REMAINING, "숨긴 엔티티", String.valueOf(kept), "플레이어 가시성");
            return;
        }
        var shared = table.get(old);
        if (shared == null) return;
        for (var viewer : List.copyOf(viewers.get())) {
            for (var entry : viewer.hidden().entrySet()) {
                if (holds(entry.getValue(), shared)) captured.add(new Captured(viewer, entry.getKey(), shared));
            }
        }
        table.remove(old);
    }

    /**
     * @return how many (player, entity) entries of the old instance were undone
     */
    public int reset(Plugin old) {
        var undone = 0;
        var failures = new Failures();
        var list = List.copyOf(captured);
        captured.clear();
        for (var entry : list) {
            var count = new int[1];
            failures.attempt(() -> count[0] = undo(entry, old));
            undone += count[0];
        }
        failures.rethrow();
        return undone;
    }

    private int undo(Captured entry, Plugin old) {
        var hidden = entry.viewer().hidden();
        var set = hidden.get(entry.entity());
        if (set == null || !holds(set, entry.reference())) return 0;
        var entity = entry.viewer().find(entry.entity());
        if (entity == null || set.size() > 1) {
            set.removeIf(held -> held == entry.reference());
            if (set.isEmpty()) hidden.remove(entry.entity());
            return 1;
        }
        var table = references.get();
        if (table == null) return 0;
        Map.Entry<Plugin, WeakReference<Plugin>> displaced = null;
        for (var held : table.entrySet()) {
            if (held.getKey().equals(old)) displaced = new AbstractMap.SimpleEntry<>(held.getKey(), held.getValue());
        }
        if (displaced != null) table.remove(displaced.getKey());
        table.put(old, entry.reference());
        try {
            if (entity.isVisibleByDefault()) entry.viewer().show(old, entity);
            else entry.viewer().hide(old, entity);
        } finally {
            table.remove(old);
            if (displaced != null) table.put(displaced.getKey(), displaced.getValue());
        }
        return 1;
    }

    private static boolean holds(Set<WeakReference<Plugin>> set, WeakReference<Plugin> reference) {
        for (var held : set) if (held == reference) return true;
        return false;
    }

    private static boolean holdsReferent(Set<WeakReference<Plugin>> set, Plugin plugin) {
        for (var held : set) if (held.get() == plugin) return true;
        return false;
    }
}
