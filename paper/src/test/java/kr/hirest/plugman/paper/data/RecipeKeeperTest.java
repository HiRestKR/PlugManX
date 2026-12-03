package kr.hirest.plugman.paper.data;

import kr.hirest.plugman.paper.data.RecipeKeeper.Restored;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.function.BiConsumer;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;

class RecipeKeeperTest {
    private final FakeRecipes recipes = new FakeRecipes();
    private final List<String> failed = new ArrayList<>();
    private final BiConsumer<Object, RuntimeException> onFail = (key, thrown) -> failed.add(key + ": " + thrown.getMessage());
    private final RecipeKeeper keeper = new RecipeKeeper(recipes, holder -> holder.equals("of unloaded"));

    @Test
    void addedRecipesComeBackInTheirOrderAndRemovedOnesGoAgainWithOneFinish() {
        recipes.load("bread", "torch");
        recipes.remove("torch");
        var second = recipes.code("z:two", "z2");
        var first = recipes.code("a:one", "a1");
        recipes.log.clear();
        var before = keeper.snapshot();
        recipes.load("bread", "torch");
        assertEquals(new Restored(2, 1, Set.of()), keeper.restore(before, onFail));
        assertEquals(List.of("+z:two", "+a:one", "-torch"), recipes.log);
        assertSame(second, recipes.table.get("z:two"));
        assertSame(first, recipes.table.get("a:one"));
        assertEquals(1, recipes.finished);
    }

    @Test
    void nothingToDoMeansNoFinishAndASecondRunFindsNothing() {
        recipes.load("bread");
        var empty = keeper.snapshot();
        recipes.load("bread");
        assertEquals(new Restored(0, 0, Set.of()), keeper.restore(empty, onFail));
        assertEquals(0, recipes.finished);

        recipes.code("a:one", "a1");
        var before = keeper.snapshot();
        recipes.load("bread");
        keeper.restore(before, onFail);
        assertEquals(new Restored(0, 0, Set.of()), keeper.restore(before, onFail));
        assertEquals(1, recipes.finished);
    }

    @Test
    void recipesOfAPluginUnloadedInThisOperationDoNotComeBack() {
        recipes.load();
        recipes.code("x:gone", "of unloaded");
        recipes.code("x:kept", "of another");
        var before = keeper.snapshot();
        recipes.load();
        keeper.restore(before, onFail);
        assertEquals(Set.of("x:kept"), recipes.table.keySet());
    }

    @Test
    void aKeyThatOnlyTheNewDataBroughtKeepsTheNewRecipe() {
        recipes.load();
        recipes.code("pack:sword", "code");
        var before = keeper.snapshot();
        recipes.load("pack:sword");
        assertEquals(new Restored(0, 0, Set.of()), keeper.restore(before, onFail));
        assertEquals("file:pack:sword", recipes.table.get("pack:sword").holder());
    }

    @Test
    void aRecipeInPlaceOfOneOfTheOldDataIsPutInPlaceAgain() {
        recipes.load("stick");
        var override = recipes.code("stick", "seven sticks");
        var before = keeper.snapshot();
        recipes.load("stick");
        assertEquals(new Restored(1, 0, Set.of()), keeper.restore(before, onFail));
        assertSame(override, recipes.table.get("stick"));
    }

    @Test
    void whatAPluginAddedAgainInTheReloadEventIsLeftAlone() {
        recipes.load("stick", "torch");
        recipes.code("a:one", "old object");
        recipes.remove("torch");
        var before = keeper.snapshot();
        recipes.load("stick", "torch");
        recipes.code("a:one", "new object");
        recipes.code("torch", "own torch");
        assertEquals(new Restored(0, 0, Set.of()), keeper.restore(before, onFail));
        assertEquals("new object", recipes.table.get("a:one").holder());
        assertEquals("own torch", recipes.table.get("torch").holder());
    }

    @Test
    void aRemovedKeyThatTheNewDataDoesNotHaveIsNotCounted() {
        recipes.load("torch");
        recipes.remove("torch");
        var before = keeper.snapshot();
        recipes.load("bread");
        assertEquals(new Restored(0, 0, Set.of()), keeper.restore(before, onFail));
    }

    @Test
    void oneRecipeThatCannotBeAddedDoesNotStopTheOthers() {
        recipes.load();
        recipes.code("a:one", "1");
        recipes.code("a:two", "2");
        var before = keeper.snapshot();
        recipes.load();
        recipes.failing.add("a:one");
        assertEquals(new Restored(1, 0, Set.of()), keeper.restore(before, onFail));
        assertEquals(List.of("a:one: refused a:one"), failed);
        assertFalse(recipes.table.containsKey("a:one"));
        assertEquals(1, recipes.finished);
    }

    @Test
    void aRecipeWithOldTagsIsPutBackRenewedOrAsItIsAndNamed() {
        recipes.load("bread");
        recipes.code("a:renewed", "old");
        var kept = recipes.code("a:kept", "old");
        var override = recipes.code("bread", "old bread");
        var before = keeper.snapshot();
        recipes.load("bread");
        recipes.renewed.put("a:renewed", new RecipeTable.Held("a:renewed", "new", true));
        recipes.old.addAll(Set.of("a:kept", "bread"));
        var first = keeper.restore(before, onFail);
        assertEquals(new Restored(3, 0, Set.of("a:kept", "bread")), first);
        assertEquals("new", recipes.table.get("a:renewed").holder());
        assertSame(kept, recipes.table.get("a:kept"));
        assertSame(override, recipes.table.get("bread"));
        assertEquals(new Restored(3, 0, Set.of("a:kept", "bread")), first.plus(keeper.restore(before, onFail)), "named once");
    }
}
