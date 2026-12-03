package kr.hirest.plugman.velocity.clean;

import com.velocitypowered.api.event.EventManager;
import com.velocitypowered.api.proxy.ProxyServer;
import kr.hirest.plugman.core.model.MessageKey;
import kr.hirest.plugman.velocity.internals.CapturedValues;
import kr.hirest.plugman.velocity.internals.EventHandles;
import kr.hirest.plugman.velocity.internals.PlayerHandles;
import kr.hirest.plugman.velocity.internals.PluginHandles;
import kr.hirest.plugman.velocity.internals.VelocityInternals;
import net.kyori.adventure.bossbar.BossBar;
import net.kyori.adventure.translation.GlobalTranslator;

import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.Objects;
import java.util.Set;

/**
 * What a plugin leaves in static places of the proxy: click callbacks (a cache that holds the plugin's lambdas, also when
 * adventure's own {@code filter}, {@code requiringPermission} or {@code widen} wrapped them: the captured values of such a
 * lambda are followed a few levels), translator sources of the global translator, event handler adapters (Kotlin support,
 * for one) and listeners on the boss bars that players see. Each entry is matched by the class loader of the object (or a
 * loader below it), never by calling it. A boss bar counts once however many players see it; a bar that has a listener of
 * the target loses that listener, and bars without an owner stay and are counted in {@link Result#unownedBossBars}. A
 * translation store that adventure itself made cannot be attributed to a plugin: it is left, and when its key namespace is
 * the plugin's id one residue says so. A part whose proxy member is missing is off (the start-up report already named it).
 * Engine thread; idempotent; an error on one entry is recorded and the next one runs.
 */
public final class StaticLeftovers {
    /** What was removed per kind, and how many boss bars of players are left that nobody can be blamed for. */
    public record Result(int clickCallbacks, int translators, int adapters, int bossBarListeners, int unownedBossBars) {
    }

    private static final String PREFIX = "com.velocitypowered.proxy.";
    private static final String CALLBACKS = PREFIX + "adventure.ClickCallbackManager#registrations";
    private static final String ADAPTERS = PREFIX + "event.VelocityEventManager#handlerAdapters";
    private static final String BARS = PREFIX + "connection.client.ConnectedPlayer#bossBars";
    private static final String BAR_VIEW = PREFIX + "adventure.VelocityBossBarImplementation#bar";
    private static final String BAR_LISTENERS = "net.kyori.adventure.bossbar.BossBarImpl#listeners";
    private static final int WRAPPED_DEEP = 4;

    private final PlayerHandles players;
    private final EventHandles events;
    private final PluginHandles plugins;
    private final EventManager manager;
    private final ProxyServer server;
    private final Set<String> absent;

    public StaticLeftovers(VelocityInternals internals, EventManager manager, ProxyServer server) {
        players = internals.players();
        events = internals.events();
        plugins = internals.plugins();
        this.manager = Objects.requireNonNull(manager, "manager");
        this.server = Objects.requireNonNull(server, "server");
        absent = internals.absentOptional();
    }

    public Result clean(CleanTarget target, CleanLog log) {
        var result = clean(target.loader(), log);
        log.guard(MessageKey.CLEAN_TRANSLATORS, () -> {
            var stores = unattributedStores(target.id());
            if (stores > 0) log.residue(MessageKey.RESIDUE_REMAINING, MessageKey.CLEAN_TRANSLATORS, stores, target.id());
        });
        return result;
    }

    public Result clean(ClassLoader loader, CleanLog log) {
        var result = new int[5];
        log.guard(MessageKey.CLEAN_CLICK_CALLBACKS, () -> result[0] = clickCallbacks(loader, log, true));
        log.guard(MessageKey.CLEAN_TRANSLATORS, () -> result[1] = translators(loader, log, true));
        log.guard(MessageKey.CLEAN_HANDLER_ADAPTERS, () -> result[2] = adapters(loader, log, true));
        log.guard(MessageKey.CLEAN_BOSS_BAR_LISTENERS, () -> {
            var bars = bossBars(loader, log, true);
            result[3] = bars[0];
            result[4] = bars[1];
        });
        log.count(MessageKey.CLEAN_CLICK_CALLBACKS, result[0]);
        log.count(MessageKey.CLEAN_TRANSLATORS, result[1]);
        log.count(MessageKey.CLEAN_HANDLER_ADAPTERS, result[2]);
        log.count(MessageKey.CLEAN_BOSS_BAR_LISTENERS, result[3]);
        return new Result(result[0], result[1], result[2], result[3], result[4]);
    }

    /** How many entries of the four kinds still belong to the loader. */
    public int remaining(ClassLoader loader) {
        return clickCallbacks(loader, null, false) + translators(loader, null, false) + adapters(loader, null, false)
            + bossBars(loader, null, false)[0];
    }

    private int clickCallbacks(ClassLoader loader, CleanLog log, boolean remove) {
        if (absent.contains(CALLBACKS)) return 0;
        var cache = players.clickCallbacks().asMap();
        var n = new int[1];
        for (var entry : Snapshots.copy(cache::entrySet)) {
            each(log, MessageKey.CLEAN_CLICK_CALLBACKS, () -> {
                if (!wrapsOwned(loader, players.callbackOf(entry.getValue()), 0)) return;
                if (!remove || cache.remove(entry.getKey(), entry.getValue())) n[0]++;
            });
        }
        return n[0];
    }

    /**
     * Whether the callback, or a lambda of adventure or the proxy that captured it, is the loader's. A callback of another
     * plugin is that plugin's whatever it holds.
     */
    private boolean wrapsOwned(ClassLoader loader, Object callback, int depth) {
        if (callback == null) return false;
        if (CleanTarget.ownedBy(loader, callback)) return true;
        if (ofAPlugin(callback)) return false;
        if (depth >= WRAPPED_DEEP || !callback.getClass().isHidden()) return false;
        var values = CapturedValues.read(callback);
        if (values.isEmpty()) return false;
        for (var value : values.get()) {
            if (wrapsOwned(loader, value, depth + 1)) return true;
        }
        return false;
    }

    private int translators(ClassLoader loader, CleanLog log, boolean remove) {
        var translator = GlobalTranslator.translator();
        var n = new int[1];
        for (var source : toList(translator.sources())) {
            each(log, MessageKey.CLEAN_TRANSLATORS, () -> {
                if (!CleanTarget.ownedBy(loader, source)) return;
                if (!remove || translator.removeSource(source)) n[0]++;
            });
        }
        return n[0];
    }

    /** Sources that no plugin class defines (adventure's own stores) whose key namespace is {@code pluginId}. */
    private int unattributedStores(String pluginId) {
        var n = 0;
        for (var source : toList(GlobalTranslator.translator().sources())) {
            if (ofAPlugin(source)) continue;
            if (source.name().namespace().equals(pluginId)) n++;
        }
        return n;
    }

    private boolean ofAPlugin(Object object) {
        for (var loader = object.getClass().getClassLoader(); loader != null; loader = loader.getParent()) {
            if (plugins.isPluginLoader(loader)) return true;
        }
        return false;
    }

    private static <T> ArrayList<T> toList(Iterable<? extends T> items) {
        var list = new ArrayList<T>();
        items.forEach(list::add);
        return list;
    }

    private int adapters(ClassLoader loader, CleanLog log, boolean remove) {
        if (absent.contains(ADAPTERS)) return 0;
        var list = events.handlerAdapters(manager);
        var n = new int[1];
        for (var adapter : Snapshots.copy(() -> list)) {
            each(log, MessageKey.CLEAN_HANDLER_ADAPTERS, () -> {
                if (!CleanTarget.ownedBy(loader, events.adapterFilter(adapter)) && !CleanTarget.ownedBy(loader, events.adapterValidator(adapter))
                    && !CleanTarget.ownedBy(loader, events.adapterBuilder(adapter))) return;
                if (!remove || list.removeIf(candidate -> candidate == adapter)) n[0]++;
            });
        }
        return n[0];
    }

    /** @return {listeners of the loader found, boss bars that players see and that have none of the loader's}, each bar once */
    private int[] bossBars(ClassLoader loader, CleanLog log, boolean remove) {
        if (absent.contains(BARS) || absent.contains(BAR_VIEW) || absent.contains(BAR_LISTENERS)) return new int[2];
        var counts = new int[2];
        Set<Object> seen = Collections.newSetFromMap(new IdentityHashMap<>());
        for (var player : new ArrayList<>(server.getAllPlayers())) {
            for (var view : Snapshots.copy(() -> players.bossBars(player))) {
                each(log, MessageKey.CLEAN_BOSS_BAR_LISTENERS, () -> {
                    var bar = (BossBar) players.barOf(view);
                    if (!seen.add(bar)) return;
                    var mine = new ArrayList<>();
                    for (var listener : Snapshots.copy(() -> players.bossBarListeners(bar))) {
                        if (CleanTarget.ownedBy(loader, listener)) mine.add(listener);
                    }
                    if (remove) {
                        for (var listener : mine) bar.removeListener((BossBar.Listener) listener);
                    }
                    counts[0] += mine.size();
                    if (mine.isEmpty()) counts[1]++;
                });
            }
        }
        return counts;
    }

    /** One entry, guarded when there is a log; a pass that only counts lets the error out. */
    private static void each(CleanLog log, MessageKey step, CleanLog.Attempt item) {
        if (log != null) {
            log.guard(step, item);
            return;
        }
        try {
            item.run();
        } catch (RuntimeException | Error e) {
            throw e;
        } catch (Throwable checked) {
            throw new IllegalStateException(checked);
        }
    }
}
