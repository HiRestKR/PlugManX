package kr.hirest.plugman.paper.clean;

import org.bukkit.permissions.Permission;
import org.bukkit.permissions.PermissionDefault;
import org.bukkit.plugin.PluginManager;
import org.bukkit.plugin.SimplePluginManager;

import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Locale;

/**
 * The permission tables, reached the way the server's permission manager allows. {@link #select} picks the direct form
 * when the server uses its own manager (the plain wrapper around {@code SimplePluginManager}) and the public API when
 * another plugin replaced it (06 A14). Every method compares permission objects by identity, never by name or equals.
 * Main thread.
 */
@SuppressWarnings("removal")
interface PermissionStore {
    /** The object registered under this name now, or null. */
    Permission registered(String name);

    /** Every registered object, for finding permissions whose class belongs to the target. */
    List<Permission> all();

    /**
     * Removes the registration of {@code p} when the name still maps to this very object.
     *
     * @return true when it was removed
     */
    boolean unregister(Permission p);

    /**
     * Takes {@code p} out of the default sets, also when its name now maps to another object (06 A18).
     *
     * @return in how many of the two default sets it was; always 0 for the API form, see {@link Api}
     */
    int dropFromDefaults(Permission p);

    /** Every object of the two default sets, each once; always empty for the API form, which cannot drop any. */
    List<Permission> defaults();

    /** The objects of the default sets, one after the other and without taking out those that are in both, for asking about membership only. */
    default List<Permission> defaultsListed() {
        return defaults();
    }

    /** True when the form works through the public API only, so a replaced object's defaults cannot be dropped. */
    boolean apiOnly();

    /**
     * @param permissionManager what {@code PaperPluginManagerImpl.permissionManager} holds
     */
    static PermissionStore select(Object permissionManager, PluginManager manager) {
        var standard = permissionManager != null && permissionManager.getClass().getSimpleName().equals("StupidSPMPermissionManagerWrapper");
        if (standard && manager instanceof SimplePluginManager simple) return new Direct(simple);
        return new Api(manager);
    }

    /** Works on the public tables of {@code SimplePluginManager}, as the server's own manager does. */
    class Direct implements PermissionStore {
        private final SimplePluginManager manager;

        Direct(SimplePluginManager manager) {
            this.manager = manager;
        }

        private static String key(String name) {
            return name.toLowerCase(Locale.ENGLISH);
        }

        @Override
        public Permission registered(String name) {
            return manager.permissions.get(key(name));
        }

        @Override
        public List<Permission> all() {
            return new ArrayList<>(manager.permissions.values());
        }

        @Override
        public boolean unregister(Permission p) {
            var key = key(p.getName());
            if (manager.permissions.get(key) != p) return false;
            manager.permissions.remove(key);
            return true;
        }

        @Override
        public int dropFromDefaults(Permission p) {
            var sets = 0;
            for (var op : new boolean[]{true, false}) {
                var set = manager.defaultPerms.get(op);
                if (set != null && set.removeIf(held -> held == p)) sets++;
            }
            return sets;
        }

        @Override
        public List<Permission> defaults() {
            var size = 0;
            for (var set : manager.defaultPerms.values()) size += set.size();
            var all = Collections.<Permission>newSetFromMap(new IdentityHashMap<>(size));
            manager.defaultPerms.values().forEach(all::addAll);
            return new ArrayList<>(all);
        }

        @Override
        public List<Permission> defaultsListed() {
            var size = 0;
            for (var set : manager.defaultPerms.values()) size += set.size();
            var all = new ArrayList<Permission>(size);
            manager.defaultPerms.values().forEach(all::addAll);
            return all;
        }

        @Override
        public boolean apiOnly() {
            return false;
        }
    }

    /**
     * Works through {@code PluginManager} only. Dropping from the default sets happens inside the manager when the
     * default of a registered permission is set to FALSE, so {@link #unregister} does both and
     * {@link #dropFromDefaults} cannot reach an object that is no longer registered.
     */
    final class Api implements PermissionStore {
        private final PluginManager manager;

        Api(PluginManager manager) {
            this.manager = manager;
        }

        @Override
        public Permission registered(String name) {
            return manager.getPermission(name);
        }

        @Override
        public List<Permission> all() {
            return new ArrayList<>(manager.getPermissions());
        }

        @Override
        public boolean unregister(Permission p) {
            if (manager.getPermission(p.getName()) != p) return false;
            p.setDefault(PermissionDefault.FALSE);
            manager.removePermission(p.getName());
            return true;
        }

        @Override
        public int dropFromDefaults(Permission p) {
            return 0;
        }

        @Override
        public List<Permission> defaults() {
            return List.of();
        }

        @Override
        public boolean apiOnly() {
            return true;
        }
    }
}
