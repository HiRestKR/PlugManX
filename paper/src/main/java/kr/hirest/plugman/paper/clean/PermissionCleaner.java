package kr.hirest.plugman.paper.clean;

import kr.hirest.plugman.core.model.MessageKey;
import kr.hirest.plugman.paper.check.EntityInternals;
import org.bukkit.Bukkit;
import org.bukkit.craftbukkit.entity.CraftHumanEntity;
import org.bukkit.permissions.Permissible;
import org.bukkit.permissions.PermissibleBase;
import org.bukkit.permissions.Permission;
import org.bukkit.plugin.PluginManager;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.stream.Collectors;

/**
 * Design step 9 with 06 A14 and A18. The permissions of a target are the objects of its description, the objects of
 * the enable-window ledger and every registered object whose class its loaders defined, minus every object that the
 * enable window of another live plugin claims. What the plugin replaced or took out of the table itself is found in the
 * default sets. Each is removed by identity: from the default sets always, from the name
 * table only while the name still maps to that object, so another plugin's object under the same name stays.
 * Attachments of the target on players and the console are removed through {@code PermissionAttachment.remove()}, which
 * runs the plugin's removal callback; that call is guarded per attachment, and an attachment that a throwing callback
 * left behind is removed from the list directly. Recalculation for default subscribers is not done here: the engine
 * calls {@link #recalculateDefaults} once at finish.
 *
 * <p>A plugin that was enabled before PlugManX has no enable window, so the permissions it registered in code stay
 * registered through its disable. Its next instance then leaves two objects of one name in the default sets, in one of
 * two ways: it removes the name and adds its own object, and the server's {@code removePermission} leaves the old one
 * in the default sets; or it keeps the registered object and only links its own to parents or children, and the
 * server's {@code recalculatePermissionDefaults} adds that never registered object, because it looks the registration
 * up by name. Both happen during the enable, after the steps above, so {@link #settle} runs at finish.
 *
 * <p>Runs after {@code disablePlugin} and before the loaders are closed, because the removal callbacks are plugin code.
 * Main thread.
 */
public final class PermissionCleaner implements CleanStep {
    private final PermissionStore store;
    private final Supplier<? extends Collection<? extends PermissibleBase>> subjects;
    private final EntityInternals entities;
    private final Function<String, ? extends Collection<Permission>> ledger;
    private final Function<String, ? extends Collection<Permission>> claimed;
    private final Runnable recalculate;
    private Held before = Held.NONE;
    private Held defaultsBefore = Held.NONE;
    private boolean collected;

    /**
     * @param permissionManager what {@code PluginLists.permissionManager()} returns; decides between direct and API form
     * @param subjects          every permissible that can hold attachments: online players and the console
     * @param ledger            the permissions registered in the plugin's enable window, by plugin name
     * @param claimed           the permissions that the enable windows of the other plugins claim, by this plugin's name
     */
    public PermissionCleaner(Object permissionManager, PluginManager manager, EntityInternals entities,
                             Supplier<? extends Collection<? extends PermissibleBase>> subjects,
                             Function<String, ? extends Collection<Permission>> ledger,
                             Function<String, ? extends Collection<Permission>> claimed) {
        this(PermissionStore.select(permissionManager, manager), entities, subjects, ledger, claimed, () -> recalculateDefaults(manager));
    }

    PermissionCleaner(PermissionStore store, EntityInternals entities,
                      Supplier<? extends Collection<? extends PermissibleBase>> subjects,
                      Function<String, ? extends Collection<Permission>> ledger,
                      Function<String, ? extends Collection<Permission>> claimed) {
        this(store, entities, subjects, ledger, claimed, () -> {
        });
    }

    /**
     * @param recalculate recalculates the default subscribers; run by {@link #settle} when it dropped something, because
     *                    the engine's own recalculation at finish comes before it
     */
    PermissionCleaner(PermissionStore store, EntityInternals entities,
                      Supplier<? extends Collection<? extends PermissibleBase>> subjects,
                      Function<String, ? extends Collection<Permission>> ledger,
                      Function<String, ? extends Collection<Permission>> claimed, Runnable recalculate) {
        this.recalculate = Objects.requireNonNull(recalculate, "recalculate");
        this.store = Objects.requireNonNull(store, "store");
        this.entities = Objects.requireNonNull(entities, "entities");
        this.subjects = Objects.requireNonNull(subjects, "subjects");
        this.ledger = Objects.requireNonNull(ledger, "ledger");
        this.claimed = Objects.requireNonNull(claimed, "claimed");
    }

    /** No other plugin claims anything. */
    PermissionCleaner(PermissionStore store, EntityInternals entities,
                      Supplier<? extends Collection<? extends PermissibleBase>> subjects,
                      Function<String, ? extends Collection<Permission>> ledger) {
        this(store, entities, subjects, ledger, name -> List.of());
    }

    /** Online players and the console: the permissibles that can hold attachments. Needs a running server. */
    public static List<PermissibleBase> liveSubjects(EntityInternals entities) {
        var out = new ArrayList<PermissibleBase>();
        for (var player : Bukkit.getOnlinePlayers()) {
            if (player instanceof CraftHumanEntity human) out.add(entities.permissible(human));
        }
        if (Bukkit.getConsoleSender() instanceof org.bukkit.craftbukkit.command.ServerCommandSender console) out.add(console.perm);
        return out;
    }

    @Override
    public String name() {
        return "permissions";
    }

    /** The step before the disable: notes the registered objects, because a plugin may take its own out of the table there. */
    public CleanStep collect() {
        return new Collect();
    }

    private final class Collect implements CleanStep {
        @Override
        public String name() {
            return "permission-objects";
        }

        @Override
        public void run(CleanRun run) {
            before = new Held(store.all());
            defaultsBefore = new Held(store.defaultsListed());
            collected = true;
        }
    }

    /**
     * The step at finish, when the new instances are enabled: drops the objects that their enable left in the default
     * sets next to the registered object of the same name.
     */
    public CleanStep settle() {
        return new Settle();
    }

    /**
     * Only an object whose name is registered to another object goes, and only when this operation made it so: it was
     * registered before the disable, or it was not in the default sets then. What was like that before stays, and so does
     * everything that the window of another plugin claims, the object or the one registered under its name.
     */
    private final class Settle implements CleanStep {
        @Override
        public String name() {
            return "permission-doubles";
        }

        @Override
        public void run(CleanRun run) {
            if (!collected) return;
            var others = claimed.apply(key(run.target().name()));
            var dropped = 0;
            for (var permission : store.defaults()) {
                var current = store.registered(permission.getName());
                if (current == null || current == permission) continue;
                if (defaultsBefore.contains(permission) && !before.contains(permission)) continue;
                if (others.stream().anyMatch(other -> other == permission || other == current)) continue;
                dropped += store.dropFromDefaults(permission);
            }
            if (dropped == 0) return;
            run.count(MessageKey.CLEAN_DEFAULT_PERMISSIONS, dropped);
            recalculate.run();
        }
    }

    @Override
    public void run(CleanRun run) {
        var failures = new Failures();
        failures.attempt(() -> permissions(run, failures));
        failures.attempt(() -> attachments(run, failures));
        failures.rethrow();
    }

    private void permissions(CleanRun run, Failures failures) {
        var target = run.target();
        var key = target.name().toLowerCase(Locale.ROOT);
        var owned = Collections.newSetFromMap(new IdentityHashMap<Permission, Boolean>());
        owned.addAll(target.meta().getPermissions());
        owned.addAll(ledger.apply(key));
        for (var registered : store.all()) if (target.classOwned(registered)) owned.add(registered);
        var others = claimed.apply(key);
        for (var other : others) owned.remove(other);
        for (var permission : owned) {
            failures.attempt(() -> {
                if (store.unregister(permission)) run.count(MessageKey.CLEAN_PERMISSIONS, 1);
                run.count(MessageKey.CLEAN_DEFAULT_PERMISSIONS, store.dropFromDefaults(permission));
                var current = store.registered(permission.getName());
                if (store.apiOnly() && current != null && current != permission) {
                    run.residue(MessageKey.RESIDUE_PERMISSION, permission.getName());
                }
            });
        }
        failures.attempt(() -> leftInDefaults(run, owned, others));
    }

    /**
     * Objects that are not registered any more but still in the default sets, because the plugin replaced or removed them
     * itself: those with the name of a permission of the target, and those that went during its disable and have the
     * plugin's own name in front.
     */
    private void leftInDefaults(CleanRun run, Set<Permission> owned, Collection<Permission> others) {
        var names = owned.stream().map(permission -> key(permission.getName())).collect(Collectors.toSet());
        var prefix = key(run.target().name()) + ".";
        for (var permission : store.defaults()) {
            var name = key(permission.getName());
            // the cheap tests first: most of the table has nothing to do with the target
            if (!names.contains(name) && !(name.startsWith(prefix) && before.contains(permission))) continue;
            if (store.registered(permission.getName()) == permission || others.stream().anyMatch(other -> other == permission)) continue;
            run.count(MessageKey.CLEAN_DEFAULT_PERMISSIONS, store.dropFromDefaults(permission));
        }
    }

    private static String key(String name) {
        return name.toLowerCase(Locale.ROOT);
    }

    /**
     * What was registered before the disable, as a list: the table of a server holds thousands of objects and the cleaner
     * asks about a handful, so the identity set is made only when somebody asks.
     */
    private static final class Held {
        static final Held NONE = new Held(List.of());

        private final List<Permission> items;
        private Set<Permission> set;

        Held(List<Permission> items) {
            this.items = items;
        }

        boolean contains(Permission permission) {
            if (set == null) {
                set = Collections.newSetFromMap(new IdentityHashMap<>(items.size()));
                set.addAll(items);
            }
            return set.contains(permission);
        }
    }

    private void attachments(CleanRun run, Failures failures) {
        for (var subject : subjects.get()) {
            var recalculate = false;
            for (var attachment : new ArrayList<>(entities.attachments(subject))) {
                var raised = new Throwable[1];
                var seen = new boolean[1];
                failures.attempt(() -> {
                    if (!run.target().owns(attachment.getPlugin())) return;
                    seen[0] = true;
                    try {
                        attachment.remove();
                    } catch (Throwable thrown) {
                        raised[0] = thrown;
                    }
                });
                if (!seen[0]) continue;
                if (raised[0] != null) {
                    failures.record(raised[0]);
                    entities.attachments(subject).removeIf(held -> held == attachment);
                    recalculate = true;
                }
                if (entities.attachments(subject).stream().anyMatch(held -> held == attachment)) {
                    run.residue(MessageKey.RESIDUE_REMAINING, "부여한 권한", "1", subject.getClass().getSimpleName());
                } else {
                    run.count(MessageKey.CLEAN_ATTACHMENTS, 1);
                }
            }
            if (recalculate) failures.attempt(subject::recalculatePermissions);
        }
    }

    /**
     * Recalculates every permissible that follows the default sets, once after the permission tables changed. The
     * engine calls it at finish when {@code clean.permissions}, {@code clean.default-permissions} or an added
     * permission changed anything.
     *
     * @return how many permissibles were recalculated
     */
    public static int recalculateDefaults(PluginManager manager) {
        var all = Collections.newSetFromMap(new IdentityHashMap<Permissible, Boolean>());
        all.addAll(manager.getDefaultPermSubscriptions(true));
        all.addAll(manager.getDefaultPermSubscriptions(false));
        all.forEach(Permissible::recalculatePermissions);
        return all.size();
    }
}
