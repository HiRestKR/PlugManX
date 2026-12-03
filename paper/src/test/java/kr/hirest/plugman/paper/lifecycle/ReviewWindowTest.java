package kr.hirest.plugman.paper.lifecycle;

import org.bukkit.permissions.Permission;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** Findings of the L2 review about the enable window of recipes. */
class ReviewWindowTest {
    private final List<Permission> permissions = new ArrayList<>();
    private final List<Object> recipes = new ArrayList<>();
    private final EnableWindowListener windows = new EnableWindowListener(new EnableWindowListener.Source() {
        @Override
        public List<Permission> permissions() {
            return permissions;
        }

        @Override
        public List<Object> recipes() {
            return recipes;
        }
    });

    @Test
    void aPluginWithManyRecipesKeepsThemAll() {
        for (var i = 0; i < 2000; i++) recipes.add(new Object());
        windows.markBaseline();
        for (var i = 0; i < 300; i++) recipes.add(new Object());
        windows.enableEnded("Many");
        assertEquals(300, windows.recipes("Many").size());
    }

    @Test
    void aWindowInWhichMoreThanHalfTheTableChangedAttributesNoRecipes() {
        for (var i = 0; i < 20; i++) recipes.add(new Object());
        windows.markBaseline();
        recipes.clear();
        for (var i = 0; i < 20; i++) recipes.add(new Object());
        windows.enableEnded("Reload");
        assertEquals(List.of(), windows.recipes("Reload"));
    }

    @Test
    void aPluginWhoseEnableFailedLeavesNothingToTheNextOne() {
        windows.markBaseline();
        permissions.add(new Permission("failed.use"));
        recipes.add(new Object());
        windows.pluginDisabled();
        var mine = new Permission("next.use");
        permissions.add(mine);
        windows.enableEnded("Next");
        assertEquals(List.of(mine), windows.permissions("Next"));
        assertEquals(List.of(), windows.recipes("Next"));
    }

    @Test
    void theWindowsOfOtherPluginsAreTheirClaims() {
        windows.markBaseline();
        var byA = new Permission("a.use");
        var holderA = new Object();
        permissions.add(byA);
        recipes.add(holderA);
        windows.enableEnded("A");
        windows.listenersDone();
        var byB = new Permission("b.use");
        var holderB = new Object();
        permissions.add(byB);
        recipes.add(holderB);
        windows.enableEnded("B");
        windows.listenersDone();
        assertEquals(List.of(byB), windows.permissionsOfOthers("A"));
        assertEquals(List.of(holderB), windows.recipesOfOthers("A"));
        assertEquals(List.of(byA), windows.permissionsOfOthers("B"));
        assertEquals(List.of(), windows.permissionsOfOthers("C".repeat(1)).stream().filter(p -> p != byA && p != byB).toList());
    }

    @Test
    void onlyRunTimeRecipesAreAttributed() {
        var runtime = new Object();
        var fromFile = new Object();
        var filtered = new EnableWindowListener(new EnableWindowListener.Source() {
            @Override
            public List<Permission> permissions() {
                return permissions;
            }

            @Override
            public List<Object> recipes() {
                return recipes;
            }

            @Override
            public boolean runtimeAdded(Object holder) {
                return holder != fromFile;
            }
        });
        for (var i = 0; i < 200; i++) recipes.add(new Object());
        filtered.markBaseline();
        recipes.add(runtime);
        recipes.add(fromFile);
        filtered.enableEnded("Mixed");
        assertEquals(List.of(runtime), filtered.recipes("Mixed"));
    }

    @Test
    void aSmallWindowKeepsItsRecipes() {
        for (var i = 0; i < 200; i++) recipes.add(new Object());
        windows.markBaseline();
        var mine = new Object();
        recipes.add(mine);
        windows.enableEnded("Small");
        assertEquals(List.of(mine), windows.recipes("Small"));
    }
}
