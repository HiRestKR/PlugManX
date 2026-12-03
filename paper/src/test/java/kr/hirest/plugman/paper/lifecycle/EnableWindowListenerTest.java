package kr.hirest.plugman.paper.lifecycle;

import kr.hirest.plugman.paper.testkit.FakePlugins;
import org.bukkit.permissions.Permission;
import org.bukkit.plugin.Plugin;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class EnableWindowListenerTest {
    private final List<Permission> permissions = new ArrayList<>();
    private final List<Object> recipes = new ArrayList<>();
    private final EnableWindowListener listener = new EnableWindowListener(new EnableWindowListener.Source() {
        @Override
        public List<Permission> permissions() {
            return permissions;
        }

        @Override
        public List<Object> recipes() {
            return recipes;
        }
    });

    private void enable(Plugin plugin, Runnable onEnable, Runnable otherListener) {
        onEnable.run();
        listener.enableEnded(plugin.getName());
        otherListener.run();
        listener.listenersDone();
    }

    private static void nothing() {
    }

    @Test
    void whatAppearedSinceTheLastSettledStateBelongsToTheEnablingPlugin() {
        var base = new Permission("base");
        permissions.add(base);
        for (var i = 0; i < 10; i++) recipes.add(new Object());
        listener.listenersDone();

        var a = FakePlugins.plugin("Alpha");
        var b = FakePlugins.plugin("Beta");
        var pa = new Permission("alpha.use");
        var ra = new Object();
        var pb = new Permission("beta.use");
        var late = new Permission("alpha.by-listener");
        enable(a, () -> {
            permissions.add(pa);
            recipes.add(ra);
        }, () -> permissions.add(late));
        enable(b, () -> permissions.add(pb), EnableWindowListenerTest::nothing);

        assertEquals(List.of(pa), listener.permissions("Alpha"));
        assertEquals(List.of(pa), listener.permissions("alpha"), "names are case-insensitive");
        assertEquals(List.of(ra), listener.recipes("alpha"));
        assertEquals(List.of(pb), listener.permissions("Beta"), "what another listener added after Alpha's onEnable is nobody's");
        assertEquals(List.of(), listener.recipes("beta"));
        assertTrue(listener.hasWindow("beta"));
    }

    @Test
    void whatWasBegunIsPartOfTheWindowAlsoOfANestedEnableAndGoesWithThePlugin() {
        for (var i = 0; i < 10; i++) recipes.add(new Object());
        listener.listenersDone();
        var early = new Permission("alpha.early");
        var recipe = new Object();
        permissions.add(early);
        recipes.add(recipe);
        listener.begun("Alpha", List.of(early), List.of(recipe));
        assertEquals(List.of(early), listener.permissions("alpha"));
        assertEquals(List.of(early), listener.permissionsOfOthers("Beta"));
        listener.markBaseline();
        var late = new Permission("alpha.late");
        enable(FakePlugins.plugin("Alpha"), () -> permissions.add(late), EnableWindowListenerTest::nothing);
        assertEquals(List.of(early, late), listener.permissions("Alpha"));
        assertEquals(List.of(recipe), listener.recipes("Alpha"));
        listener.forget("Alpha");
        assertEquals(List.of(), listener.permissions("Alpha"));

        listener.begun("Beta", List.of(early), List.of());
        listener.enableEnded("Outer");
        listener.enableEnded("Beta");
        assertTrue(listener.unattributed("Beta"));
        assertEquals(List.of(early), listener.permissions("Beta"), "its first phase is known all the same");
        listener.forget("Beta");
        enable(FakePlugins.plugin("Beta"), EnableWindowListenerTest::nothing, EnableWindowListenerTest::nothing);
        assertEquals(List.of(), listener.permissions("Beta"), "nothing of an earlier begin is left");
    }

    @Test
    void withoutABaselineNothingIsAttributed() {
        var first = FakePlugins.plugin("Early");
        enable(first, () -> permissions.add(new Permission("early.use")), EnableWindowListenerTest::nothing);
        assertFalse(listener.hasWindow("Early"));
        assertEquals(List.of(), listener.permissions("Early"));
        var next = FakePlugins.plugin("Next");
        var pn = new Permission("next.use");
        enable(next, () -> permissions.add(pn), EnableWindowListenerTest::nothing);
        assertEquals(List.of(pn), listener.permissions("Next"));
    }

    @Test
    void markingTheBaselineNowMakesEarlierRegistrationsNobodys() {
        listener.listenersDone();
        permissions.add(new Permission("core.registered-hours-later"));
        recipes.add(new Object());
        listener.markBaseline();
        var plugin = FakePlugins.plugin("RuntimeLoaded");
        var own = new Permission("runtime.use");
        enable(plugin, () -> permissions.add(own), EnableWindowListenerTest::nothing);
        assertEquals(List.of(own), listener.permissions("RuntimeLoaded"));
        assertEquals(List.of(), listener.recipes("RuntimeLoaded"));
    }

    @Test
    void aPluginThatRegisteredNothingHasAnEmptyWindow() {
        listener.listenersDone();
        enable(FakePlugins.plugin("Quiet"), EnableWindowListenerTest::nothing, EnableWindowListenerTest::nothing);
        assertTrue(listener.hasWindow("Quiet"));
        assertEquals(List.of(), listener.permissions("Quiet"));
    }

    @Test
    void forgetDropsTheWindowAndNothingElse() {
        listener.listenersDone();
        var p1 = new Permission("one.use");
        var p2 = new Permission("two.use");
        enable(FakePlugins.plugin("One"), () -> permissions.add(p1), EnableWindowListenerTest::nothing);
        enable(FakePlugins.plugin("Two"), () -> permissions.add(p2), EnableWindowListenerTest::nothing);
        listener.forget("ONE");
        assertFalse(listener.hasWindow("one"));
        assertEquals(List.of(), listener.permissions("one"));
        assertEquals(List.of(p2), listener.permissions("two"));
        listener.forget("never-seen");
    }

    private EnableWindowListener listenerWithProbe(java.util.function.BooleanSupplier probe) {
        return new EnableWindowListener(new EnableWindowListener.Source() {
            @Override
            public List<Permission> permissions() {
                return permissions;
            }

            @Override
            public List<Object> recipes() {
                return recipes;
            }
        }, probe);
    }

    @Test
    void anEnableInsideAnotherEnableGetsNoWindowAndTheOuterOneKeepsOnlyWhatCameAfter() {
        var probe = new boolean[1];
        var nested = listenerWithProbe(() -> probe[0]);
        nested.listenersDone();
        var beforeInner = new Permission("outer.before-inner");
        var byInner = new Permission("inner.use");
        var afterInner = new Permission("outer.after-inner");
        permissions.add(beforeInner);
        probe[0] = true;
        permissions.add(byInner);
        nested.enableEnded("Inner");
        probe[0] = false;
        nested.listenersDone();
        permissions.add(afterInner);
        nested.enableEnded("Outer");
        nested.listenersDone();

        assertFalse(nested.hasWindow("Inner"));
        assertTrue(nested.unattributed("Inner"), "the inner plugin's registrations stay and are reported");
        assertEquals(List.of(), nested.permissions("Inner"));
        assertEquals(List.of(afterInner), nested.permissions("Outer"), "never what the inner enable registered, possibly less than its own");
        assertFalse(nested.unattributed("Outer"));
    }

    @Test
    void anEnableFromAListenerOfAnotherEnableEventIsNestedToo() {
        var nested = listenerWithProbe(() -> false);
        nested.listenersDone();
        var outerPermission = new Permission("outer.use");
        permissions.add(outerPermission);
        nested.enableEnded("Outer");
        permissions.add(new Permission("inner.use"));
        nested.enableEnded("Inner");
        nested.listenersDone();
        nested.listenersDone();

        assertEquals(List.of(outerPermission), nested.permissions("Outer").stream().filter(p -> p == outerPermission).toList());
        assertFalse(nested.hasWindow("Inner"));
        assertTrue(nested.unattributed("Inner"));
        var later = new Permission("later.use");
        permissions.add(later);
        nested.enableEnded("Later");
        nested.listenersDone();
        assertEquals(List.of(later), nested.permissions("Later"), "the nesting is over: the depth is back at zero");
    }

    @Test
    void theBaselineAndTheWindowCostLittleWithManyRecipes() {
        for (var i = 0; i < 100; i++) permissions.add(new Permission("bulk." + i));
        for (var i = 0; i < 2000; i++) recipes.add(new Object());
        listener.listenersDone();
        var plugin = FakePlugins.plugin("Timed");
        var rounds = 300;
        for (var i = 0; i < 50; i++) {
            listener.enableEnded("Timed" + i);
            listener.listenersDone();
        }
        var from = System.nanoTime();
        for (var i = 0; i < rounds; i++) {
            listener.enableEnded(plugin.getName());
            listener.listenersDone();
        }
        var perEnable = (System.nanoTime() - from) / rounds / 1000.0;
        System.out.println("EnableWindowListener: " + perEnable + " us per enable with 2000 recipes and 100 permissions");
        assertTrue(perEnable < 3000, perEnable + " us");
    }

    @Test
    void aReloadedPluginGetsANewWindow() {
        listener.listenersDone();
        var old = new Permission("tp.old");
        enable(FakePlugins.plugin("Tp"), () -> permissions.add(old), EnableWindowListenerTest::nothing);
        permissions.remove(old);
        var fresh = new Permission("tp.new");
        enable(FakePlugins.plugin("Tp"), () -> permissions.add(fresh), EnableWindowListenerTest::nothing);
        assertEquals(List.of(fresh), listener.permissions("Tp"));
    }
}
