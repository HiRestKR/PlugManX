package kr.hirest.plugman.paper.clean;

import kr.hirest.plugman.paper.check.Internals;
import kr.hirest.plugman.paper.engine.TargetRef;
import kr.hirest.plugman.paper.testkit.FakePlugins;
import org.bukkit.permissions.Permission;
import org.bukkit.permissions.PermissionDefault;
import org.bukkit.plugin.SimplePluginManager;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * What the permission cleaner costs for a small target on a server with about 3000 registered permissions, a third of
 * them in the default sets. Not a test; run {@link #main}. Prints the median of the timed runs, in milliseconds, of the
 * collect step (before the disable), the clean step and the settle step (at finish).
 */
@SuppressWarnings("removal")
public final class PermissionBench {
    private static final int WARM_UP = 300;
    private static final int RUNS = 50;
    private static final int OTHERS = 3000;
    private static final int OWN = 4;

    private PermissionBench() {
    }

    private static final class Wrapper {
    }

    private static void register(SimplePluginManager manager, Permission permission) {
        manager.permissions.put(permission.getName().toLowerCase(), permission);
        var value = permission.getDefault();
        if (value == PermissionDefault.TRUE || value == PermissionDefault.OP) manager.defaultPerms.get(true).add(permission);
        if (value == PermissionDefault.TRUE || value == PermissionDefault.NOT_OP) manager.defaultPerms.get(false).add(permission);
    }

    public static void main(String[] args) {
        var manager = new SimplePluginManager(null, null);
        for (var i = 0; i < OTHERS; i++) {
            var value = i % 3 == 0 ? PermissionDefault.TRUE : i % 3 == 1 ? PermissionDefault.OP : PermissionDefault.FALSE;
            register(manager, new Permission("plugin" + (i % 40) + ".node" + i, value));
        }
        var internals = Internals.resolve();
        var target = FakePlugins.plugin("Target");
        var store = new PermissionStore.Direct(manager);
        var collect = new long[WARM_UP + RUNS];
        var clean = new long[WARM_UP + RUNS];
        var settle = new long[WARM_UP + RUNS];
        for (var run = 0; run < WARM_UP + RUNS; run++) {
            var own = new ArrayList<Permission>();
            for (var i = 0; i < OWN; i++) {
                var permission = new Permission("target.node" + i, i % 2 == 0 ? PermissionDefault.TRUE : PermissionDefault.OP);
                register(manager, permission);
                own.add(permission);
            }
            var ref = new TargetRef(FakePlugins.meta("Target", own.toArray(new Permission[0])), target, List.of());
            var cleaner = new PermissionCleaner(store, internals.entities(), List::of, name -> List.of());
            var begin = System.nanoTime();
            new Cleaner(List.of(cleaner.collect()), reason -> "").run(ref);
            var mid = System.nanoTime();
            new Cleaner(List.of(cleaner), reason -> "").run(ref);
            var end = System.nanoTime();
            new Cleaner(List.of(cleaner.settle()), reason -> "").run(ref);
            var done = System.nanoTime();
            collect[run] = mid - begin;
            clean[run] = end - mid;
            settle[run] = done - end;
        }
        System.out.printf("permission-objects (collect) %.3f ms%n", median(collect));
        System.out.printf("permissions (clean)          %.3f ms%n", median(clean));
        System.out.printf("settle (finish)              %.3f ms%n", median(settle));
    }

    private static double median(long[] all) {
        var timed = Arrays.copyOfRange(all, WARM_UP, all.length);
        Arrays.sort(timed);
        return timed[timed.length / 2] / 1e6;
    }
}
