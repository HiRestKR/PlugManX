package kr.hirest.plugman.velocity.internals;

import com.velocitypowered.api.plugin.PluginManager;
import com.velocitypowered.api.proxy.messages.ChannelRegistrar;

import java.lang.invoke.VarHandle;
import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CopyOnWriteArraySet;
import java.util.function.Consumer;
import java.util.function.Predicate;
import java.util.function.Supplier;
import java.util.function.UnaryOperator;

/**
 * Replaces the plugin registry and the channel table of the proxy, which are plain unsynchronised collections that
 * netty threads read while a plugin is loaded or unloaded, by thread safe ones with the same content (06-amendments B5):
 * {@code pluginsById} a synchronized {@code LinkedHashMap}, {@code pluginInstances} a synchronized
 * {@code IdentityHashMap}, {@code plugins} a {@code CopyOnWriteArraySet}, and {@code identifierMap} of the channel registrar a
 * {@code ConcurrentHashMap} (4.3.1 has one already, so it is kept), and (when the event manager is given)
 * {@code handlerAdapters} of the event manager a {@code CopyOnWriteArrayList}, because the proxy iterates that list without a
 * lock while another plugin registers listeners. The old collections are cleared after the copy, so a stale holder fails visibly. Reads
 * through the public API need nothing; iterating a synchronized map needs {@code synchronized (map)}.
 *
 * <p>{@code pluginInstances} is required and goes first, so a failure changes nothing; the others fall back to the
 * proxy's own collections and are reported. Idempotent. Only after the self-check passed; engine thread or the proxy's
 * start thread.
 */
public final class ConcurrentRegistries {
    private static final Class<?> SYNCHRONIZED_MAP = Collections.synchronizedMap(new IdentityHashMap<>()).getClass();

    /**
     * @param problems   required swaps that failed: operations stay off
     * @param notSwapped optional swaps that were not done and stay as the proxy has them
     */
    public record Result(List<String> problems, List<String> notSwapped) {
        public Result {
            problems = List.copyOf(problems);
            notSwapped = List.copyOf(notSwapped);
        }

        public boolean ok() {
            return problems.isEmpty();
        }
    }

    private ConcurrentRegistries() {
    }

    public static Result install(VelocityInternals internals, PluginManager manager, ChannelRegistrar registrar) {
        return install(internals, manager, registrar, null);
    }

    /**
     * Same, and the handler adapter list of the event manager becomes a copy-on-write list too ({@code events} may be null: the
     * list stays as the proxy has it).
     */
    public static Result install(VelocityInternals internals, PluginManager manager, ChannelRegistrar registrar,
                                 com.velocitypowered.api.event.EventManager events) {
        var plugins = internals.plugins();
        var problems = new ArrayList<String>();
        var notSwapped = new ArrayList<String>();
        var instances = swap("pluginInstances", () -> plugins.pluginInstances(manager), old -> old.getClass() == SYNCHRONIZED_MAP,
            old -> Collections.synchronizedMap(new IdentityHashMap<>(old)), fresh -> plugins.setPluginInstances(manager, fresh),
            map -> map.clear());
        if (instances != null) {
            problems.add(instances);
            return new Result(problems, notSwapped);
        }
        add(notSwapped, swap("pluginsById", () -> plugins.pluginsById(manager), old -> old.getClass() == SYNCHRONIZED_MAP,
            old -> Collections.synchronizedMap(new LinkedHashMap<>(old)), fresh -> plugins.setPluginsById(manager, fresh),
            map -> map.clear()));
        add(notSwapped, swap("plugins", () -> plugins.plugins(manager), old -> old instanceof CopyOnWriteArraySet<?>,
            old -> new CopyOnWriteArraySet<>(old), fresh -> plugins.setPlugins(manager, fresh), set -> set.clear()));
        var packets = internals.packets();
        add(notSwapped, swap("identifierMap", () -> packets.identifierMap(registrar), old -> old instanceof ConcurrentHashMap<?, ?>,
            old -> new ConcurrentHashMap<>(old), fresh -> packets.setIdentifierMap(registrar, fresh), map -> map.clear()));
        if (events != null) {
            var adapters = internals.events();
            add(notSwapped, swap("handlerAdapters", () -> adapters.handlerAdapters(events), old -> old instanceof CopyOnWriteArrayList<?>,
                old -> new CopyOnWriteArrayList<>(old), fresh -> adapters.setHandlerAdapters(events, fresh), list -> list.clear()));
        }
        return new Result(problems, notSwapped);
    }

    private static void add(List<String> into, String text) {
        if (text != null) into.add(text);
    }

    /** Null when the collection is as wanted afterwards, otherwise what went wrong. */
    private static <C> String swap(String name, Supplier<C> read, Predicate<C> installed, UnaryOperator<C> copy, Consumer<C> write,
                                   Consumer<C> clear) {
        try {
            var old = read.get();
            if (installed.test(old)) return null;
            var fresh = copy.apply(old);
            write.accept(fresh);
            VarHandle.fullFence();
            if (read.get() != fresh) return name + ": the proxy does not read back the new collection, left as it was";
            clear.accept(old);
            return null;
        } catch (RuntimeException | LinkageError e) {
            return name + ": cannot be replaced (" + e + ")";
        }
    }
}
