package kr.hirest.plugman.paper.engine;

import kr.hirest.plugman.paper.lifecycle.EnableWindowListener;
import org.bukkit.permissions.Permission;
import org.bukkit.plugin.Plugin;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;

/**
 * What the table marks of a load cost on a server with about 3000 permissions, 1500 recipe holders and 40 plugins: the
 * baseline of the enable windows and the marks of the progress, both from tables that are read as the live server reads
 * them (the permissions as a new set each time). Not a test; run {@link #main}. Prints the median in milliseconds.
 */
public final class MarksBench {
    private static final int WARM_UP = 300;
    private static final int RUNS = 50;

    private MarksBench() {
    }

    public static void main(String[] args) {
        var table = new ArrayList<Permission>();
        for (var i = 0; i < 3000; i++) table.add(new Permission("plugin" + (i % 40) + ".node" + i));
        var recipes = new ArrayList<Object>();
        for (var i = 0; i < 1500; i++) recipes.add(new Object());
        var enabled = new ArrayList<Plugin>();
        var windows = new EnableWindowListener(new EnableWindowListener.Source() {
            @Override
            public Collection<Permission> permissions() {
                return new HashSet<>(table);
            }

            @Override
            public Collection<?> recipes() {
                return recipes;
            }
        });
        var read = new long[WARM_UP + RUNS];
        var baseline = new long[WARM_UP + RUNS];
        var mark = new long[WARM_UP + RUNS];
        for (var run = 0; run < WARM_UP + RUNS; run++) {
            var begin = System.nanoTime();
            Collection<Permission> permissions = new HashSet<>(table);
            var one = System.nanoTime();
            windows.markBaseline(permissions, recipes);
            var two = System.nanoTime();
            var progress = EnginePasses.nothing();
            progress.mark(permissions, recipes, recipes, enabled);
            var three = System.nanoTime();
            read[run] = one - begin;
            baseline[run] = two - one;
            mark[run] = three - two;
        }
        System.out.printf("read of the permission table (server) %.3f ms%n", median(read));
        System.out.printf("windows.baseline                      %.3f ms%n", median(baseline));
        System.out.printf("LoadProgress.mark                     %.3f ms%n", median(mark));
    }

    private static double median(long[] all) {
        var timed = Arrays.copyOfRange(all, WARM_UP, all.length);
        Arrays.sort(timed);
        return timed[timed.length / 2] / 1e6;
    }
}
