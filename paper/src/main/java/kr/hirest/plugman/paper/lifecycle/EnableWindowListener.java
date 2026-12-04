package kr.hirest.plugman.paper.lifecycle;

import io.papermc.paper.plugin.provider.classloader.ConfiguredPluginClassLoader;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.item.crafting.RecipeHolder;
import org.bukkit.Bukkit;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.server.PluginDisableEvent;
import org.bukkit.event.server.PluginEnableEvent;
import org.bukkit.permissions.Permission;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.BooleanSupplier;
import java.util.stream.Stream;

/**
 * Remembers which permissions and recipes a plugin registered while it was enabling (design section 3 step 11), because
 * the server cannot say who registered a permission or recipe in code.
 *
 * <p>The listener runs twice per {@code PluginEnableEvent}: at LOWEST, where the server state is the end of
 * {@code onEnable}, and at MONITOR, after all other listeners. What appeared since the previous MONITOR belongs to the
 * plugin that is enabling: the difference is its window. Plugins enabled before this listener existed have none.
 *
 * <p>Windows that nest are never attributed (06 A29): when a plugin enables another one inside its own
 * {@code onEnable}, or a listener of the enable event enables one, the inner window would hold what the outer plugin
 * registered. The inner enable is recognised by an enable event that arrives before the previous one was settled, or by
 * plugin code on the stack when the event fires; the inner plugin then has no window, and what it registered stays and
 * is reported. The outer plugin gets what appeared after the inner one settled, which is correct but may be partial.
 *
 * <p>Nothing here holds a plugin or a registered object strongly: windows are keyed by lower-case plugin name and
 * hold weak references, the baseline is a hash set of identity hashes. A new object whose hash equals an old one's is
 * treated as old, which only ever leaves something unattributed. Windows are removed by {@link #forget}, called by the
 * unload, not at disable: the cleaner still needs them after the plugin is disabled. Main thread for the events and the
 * baseline; the readers may run anywhere.
 */
public final class EnableWindowListener implements Listener {
    /** The live tables the windows are taken from. Both are read on the main thread. */
    public interface Source {
        /** Every registered permission. */
        Collection<Permission> permissions();

        /** Every recipe holder. */
        Collection<?> recipes();

        /** True when the holder was added by plugin code and not read from a recipe file; only those are ever attributed. */
        default boolean runtimeAdded(Object holder) {
            return true;
        }
    }

    private record Window(List<WeakIdentity> permissions, List<WeakIdentity> recipes) {
        Window plus(Window later) {
            return new Window(join(permissions, later.permissions), join(recipes, later.recipes));
        }

        private static List<WeakIdentity> join(List<WeakIdentity> first, List<WeakIdentity> second) {
            return Stream.concat(first.stream(), second.stream()).toList();
        }
    }

    private record Baseline(HashedIdentities permissions, HashedIdentities recipes) {
    }

    /** The identity hashes of a table: a plain open-addressing set, made in one pass, where sorting thousands of them was most of a baseline. */
    private static final class HashedIdentities {
        private final int[] slots;
        private boolean zero;

        HashedIdentities(Collection<?> items) {
            // a copy: a collection that grew while it is read could fill the table, and the probe would never end
            var copy = items.toArray();
            slots = new int[Integer.highestOneBit(Math.max(copy.length, 4) * 2 - 1) << 1];
            var mask = slots.length - 1;
            for (var item : copy) {
                var hash = System.identityHashCode(item);
                if (hash == 0) {
                    zero = true;
                    continue;
                }
                var at = mix(hash) & mask;
                while (slots[at] != 0 && slots[at] != hash) at = (at + 1) & mask;
                slots[at] = hash;
            }
        }

        boolean contains(Object item) {
            var hash = System.identityHashCode(item);
            if (hash == 0) return zero;
            var mask = slots.length - 1;
            for (var at = mix(hash) & mask; slots[at] != 0; at = (at + 1) & mask) if (slots[at] == hash) return true;
            return false;
        }

        private static int mix(int hash) {
            return hash ^ (hash >>> 15);
        }
    }

    private final Source source;
    private final BooleanSupplier pluginCodeOnStack;
    private final Map<String, Window> windows = new ConcurrentHashMap<>();
    private final Map<String, Window> begun = new ConcurrentHashMap<>();
    private final Set<String> unattributed = ConcurrentHashMap.newKeySet();
    private Baseline previous;
    private int unsettled;

    public EnableWindowListener(Source source) {
        this(source, EnableWindowListener::pluginCodeOnTheStack);
    }

    EnableWindowListener(Source source, BooleanSupplier pluginCodeOnStack) {
        this.source = Objects.requireNonNull(source, "source");
        this.pluginCodeOnStack = Objects.requireNonNull(pluginCodeOnStack, "pluginCodeOnStack");
    }

    /** The tables of the running server: Bukkit's permissions and the recipe manager's holders. */
    public static Source live() {
        return new Source() {
            @Override
            public Collection<Permission> permissions() {
                return Bukkit.getPluginManager().getPermissions();
            }

            @Override
            public Collection<?> recipes() {
                return MinecraftServer.getServer().getRecipeManager().recipes.byKey.values();
            }

            @Override
            public boolean runtimeAdded(Object holder) {
                return holder instanceof RecipeHolder<?> recipe && recipe.runtimeAddedRecipe();
            }
        };
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void enabled(PluginEnableEvent event) {
        enableEnded(event.getPlugin().getName());
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void settled(PluginEnableEvent event) {
        listenersDone();
    }

    /** The plugin named here has just finished {@code onEnable}: what is new since the last baseline is its window. */
    void enableEnded(String plugin) {
        var key = key(plugin);
        var nested = unsettled > 0 || pluginCodeOnStack.getAsBoolean();
        unsettled++;
        windows.remove(key);
        var own = begun.remove(key);
        if (own != null) windows.put(key, own);
        if (nested) {
            unattributed.add(key);
            return;
        }
        unattributed.remove(key);
        if (previous == null) return;
        var window = new Window(added(source.permissions(), previous.permissions), recipesAdded());
        windows.put(key, own == null ? window : own.plus(window));
    }

    /**
     * What a plugin registered before its enable, in the first phase of a load in two: its own from now on, and part of
     * its window when it is enabled.
     */
    public void begun(String plugin, Collection<Permission> permissions, Collection<?> recipes) {
        var window = new Window(permissions.stream().map(WeakIdentity::new).toList(),
            recipes.stream().filter(source::runtimeAdded).map(WeakIdentity::new).toList());
        begun.put(key(plugin), window);
        windows.put(key(plugin), window);
    }

    /**
     * A plugin whose {@code onEnable} threw is disabled before any enable event, so what it registered is nobody's: the
     * baseline moves past it and the next plugin does not inherit it (06 A29, when in doubt nothing).
     */
    @EventHandler(priority = EventPriority.LOWEST)
    public void disabled(PluginDisableEvent event) {
        pluginDisabled();
    }

    void pluginDisabled() {
        markBaseline();
    }

    /** Every listener of the enable event has run: the server state is the baseline for the next plugin. */
    void listenersDone() {
        if (unsettled > 0) unsettled--;
        markBaseline();
    }

    /**
     * Takes the baseline now. Addition to the design: the engine calls it at the start of a runtime load, because the
     * baseline of the last enable event may be hours old, and whatever any plugin registered since then would otherwise
     * be attributed to the plugin that loads now and removed again when it unloads.
     */
    public void markBaseline() {
        markBaseline(source.permissions(), source.recipes());
    }

    /** {@link #markBaseline()} from tables the caller has read already. */
    public void markBaseline(Collection<Permission> permissions, Collection<?> recipes) {
        previous = new Baseline(new HashedIdentities(permissions), new HashedIdentities(recipes));
    }

    /** The permissions the plugin registered in its enable window that are still alive; empty without a window. */
    public List<Permission> permissions(String plugin) {
        var window = windows.get(key(plugin));
        var out = new ArrayList<Permission>();
        if (window == null) return out;
        for (var held : window.permissions) if (held.get() instanceof Permission permission) out.add(permission);
        return out;
    }

    /** The recipe holders the plugin registered in its enable window that are still alive. */
    public List<Object> recipes(String plugin) {
        var window = windows.get(key(plugin));
        var out = new ArrayList<Object>();
        if (window == null) return out;
        for (var held : window.recipes) {
            var holder = held.get();
            if (holder != null) out.add(holder);
        }
        return out;
    }

    /** The permissions that the windows of all other plugins claim: not this plugin's, even if its description lists them. */
    public List<Permission> permissionsOfOthers(String plugin) {
        var out = new ArrayList<Permission>();
        windows.forEach((name, window) -> {
            if (name.equals(key(plugin))) return;
            for (var held : window.permissions) if (held.get() instanceof Permission permission) out.add(permission);
        });
        return out;
    }

    /** The recipe holders that the windows of all other plugins claim, for example in the namespace of this plugin. */
    public List<Object> recipesOfOthers(String plugin) {
        var out = new ArrayList<Object>();
        windows.forEach((name, window) -> {
            if (name.equals(key(plugin))) return;
            for (var held : window.recipes) {
                var holder = held.get();
                if (holder != null) out.add(holder);
            }
        });
        return out;
    }

    /** True when a window was taken for the plugin. */
    public boolean hasWindow(String plugin) {
        return windows.containsKey(key(plugin));
    }

    /** True when the plugin enabled inside another enable: its registrations are unknown and stay, reported. */
    public boolean unattributed(String plugin) {
        return unattributed.contains(key(plugin));
    }

    /** Drops the window of an unloaded plugin. */
    public void forget(String plugin) {
        windows.remove(key(plugin));
        begun.remove(key(plugin));
        unattributed.remove(key(plugin));
    }

    /**
     * The recipes of a window: only run-time holders, and none when more than half of the table is new, as when a plugin
     * reloads data in its onEnable.
     */
    private List<WeakIdentity> recipesAdded() {
        var now = source.recipes();
        var fresh = new ArrayList<Object>();
        for (var item : now) if (!previous.recipes.contains(item)) fresh.add(item);
        if (fresh.size() * 2 > now.size()) return List.of();
        var out = new ArrayList<WeakIdentity>();
        for (var item : fresh) if (source.runtimeAdded(item)) out.add(new WeakIdentity(item));
        return out;
    }

    private static List<WeakIdentity> added(Collection<?> now, HashedIdentities before) {
        var out = new ArrayList<WeakIdentity>();
        for (var item : now) if (!before.contains(item)) out.add(new WeakIdentity(item));
        return out;
    }

    /** Plugin code other than PlugManX's own on the stack: someone's {@code onEnable} or command enables a plugin. */
    private static boolean pluginCodeOnTheStack() {
        var own = EnableWindowListener.class.getClassLoader();
        return StackWalker.getInstance(StackWalker.Option.RETAIN_CLASS_REFERENCE).walk(frames -> frames.anyMatch(frame -> {
            var loader = frame.getDeclaringClass().getClassLoader();
            return loader instanceof ConfiguredPluginClassLoader && loader != own;
        }));
    }

    private static String key(String plugin) {
        return plugin.toLowerCase(Locale.ROOT);
    }
}
