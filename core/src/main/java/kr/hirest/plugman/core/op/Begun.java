package kr.hirest.plugman.core.op;

import kr.hirest.plugman.core.model.OpOptions;
import kr.hirest.plugman.core.model.PluginId;
import kr.hirest.plugman.core.model.PluginInfo;
import kr.hirest.plugman.core.model.Step;
import kr.hirest.plugman.core.platform.Left;
import kr.hirest.plugman.core.platform.LoadedPlugin;
import kr.hirest.plugman.core.platform.PreparedJar;

import java.util.ArrayDeque;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * The plugins of a bundle that the engine has begun and not completed (K30), and the way to take them down again. None
 * of them may outlive the main task it was begun in: whoever stops half way calls {@link #withdrawAll}. Main thread.
 */
final class Begun {
    private final BundleState s;
    private final Set<PluginId> ids = new LinkedHashSet<>();

    Begun(BundleState s) {
        this.s = s;
    }

    /**
     * Whether these plugins load in two phases. One plugin alone is loaded at once.
     */
    boolean applies(List<PluginId> order) {
        return order.size() > 1 && s.env.platform().engine().staged();
    }

    boolean contains(PluginId id) {
        return ids.contains(id);
    }

    /**
     * @param step what an undeclared failure is reported under
     * @return why it failed, empty when the plugin is begun now
     */
    Optional<Fault> begin(Step step, PluginId id, PreparedJar jar, OpOptions options) {
        var done = s.attempt(step, id, () -> {
            s.env.platform().engine().begin(jar, options, s.clock);
            return true;
        });
        if (done.ok()) ids.add(id);
        return Optional.ofNullable(done.fault());
    }

    /**
     * Either way the plugin is not begun any more: after a failure only {@link Fault#left} says what there is of it.
     */
    BundleState.Attempt<LoadedPlugin> complete(Step step, PluginId id) {
        var done = s.attempt(step, id, () -> s.env.platform().engine().complete(id, s.clock));
        ids.remove(id);
        return done;
    }

    /**
     * Takes down everything that is begun, the last one first.
     */
    void withdrawAll() {
        for (var id : List.copyOf(ids).reversed()) withdraw(id);
    }

    /**
     * Takes one begun plugin down; it must be quiet before anything loads in a later task (K12). A plugin that was
     * disabled before the operation stays listed as disabled. What cannot be removed is stuck, and named.
     */
    void withdraw(PluginId id) {
        var rollback = s.rollback;
        var keep = rollback.disabledBefore(id);
        ids.remove(id);
        s.dirty.add(id);
        var done = s.attempt(Step.ROLLBACK, id, () -> s.env.platform().engine().withdraw(id, keep, s.clock));
        if (done.ok()) {
            s.ledger.ticket(done.value());
            if (keep) rollback.disabledAgain(id);
            return;
        }
        s.ledger.fault(done.fault());
        switch (done.fault().left()) {
            case Left.INTACT -> rollback.stuck.add(id);
            case Left.DISABLED_LISTED -> {
                if (keep && s.listed(id).isPresent()) rollback.disabledAgain(id);
                else rollback.removeDead(id);
            }
            case Left.REMOVED -> {
            }
        }
    }

    /**
     * The begun plugins that use {@code id}, directly or through another begun plugin, the last one first, each with the
     * plugin it uses: required, declared or linked (D4).
     */
    Map<PluginId, PluginId> users(PluginId id) {
        var because = new LinkedHashMap<PluginId, PluginId>();
        var queue = new ArrayDeque<>(List.of(id));
        while (!queue.isEmpty()) {
            var used = queue.poll();
            var users = direct(used);
            for (var user : ids) {
                if (users.contains(user) && because.putIfAbsent(user, used) == null) queue.add(user);
            }
        }
        var ordered = new LinkedHashMap<PluginId, PluginId>();
        for (var user : List.copyOf(ids).reversed()) if (because.containsKey(user)) ordered.put(user, because.get(user));
        return ordered;
    }

    private Set<PluginId> direct(PluginId used) {
        var users = new LinkedHashSet<PluginId>();
        s.guard("users", () -> users.addAll(s.env.fingerprintNow().users(s.plan, used)));
        var names = new LinkedHashSet<>(List.of(used));
        info(used).ifPresent(info -> info.provides().forEach(name -> names.add(new PluginId(name))));
        for (var id : ids) {
            if (info(id).filter(info -> any(info.required(), names) || any(info.optional(), names)).isPresent()) users.add(id);
        }
        return users;
    }

    private static boolean any(Set<PluginId> needed, Set<PluginId> names) {
        return needed.stream().anyMatch(names::contains);
    }

    private Optional<PluginInfo> info(PluginId id) {
        return s.before.getOrDefault(id, Optional.empty());
    }
}
