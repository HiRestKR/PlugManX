package kr.hirest.plugman.paper.clean;

import kr.hirest.plugman.core.model.MessageKey;

import java.util.Collection;
import java.util.Locale;
import java.util.Objects;
import java.util.function.Function;

/**
 * Design step 10 with 06 A17: removes the recipes of the target ({@link RecipeSelector}) in one go, so the server
 * finalizes its recipe table once and sends the clients one update. Nothing else calls {@code updateRecipes}. A recipe
 * that another live plugin registered in the target's namespace during its own enable is kept; one added after that
 * enable cannot be told apart and is removed (documented limit). Main thread.
 */
public final class RecipeCleaner implements CleanStep {
    private final RecipeAccess recipes;
    private final Function<String, ? extends Collection<?>> ledger;
    private final Function<String, ? extends Collection<?>> claimed;

    /**
     * @param ledger  the recipe holders registered in the plugin's enable window, by plugin name
     * @param claimed the holders that the enable windows of the other plugins claim, by this plugin's name
     */
    public RecipeCleaner(RecipeRefresh refresh, Function<String, ? extends Collection<?>> ledger, Function<String, ? extends Collection<?>> claimed) {
        this(RecipeAccess.live(refresh), ledger, claimed);
    }

    RecipeCleaner(RecipeAccess recipes, Function<String, ? extends Collection<?>> ledger, Function<String, ? extends Collection<?>> claimed) {
        this.recipes = Objects.requireNonNull(recipes, "recipes");
        this.ledger = Objects.requireNonNull(ledger, "ledger");
        this.claimed = Objects.requireNonNull(claimed, "claimed");
    }

    @Override
    public String name() {
        return "recipes";
    }

    @Override
    public void run(CleanRun run) {
        var target = run.target();
        var key = target.name().toLowerCase(Locale.ROOT);
        var chosen = RecipeSelector.select(recipes.candidates(), target.meta().namespace(), ledger.apply(key), claimed.apply(key));
        if (chosen.isEmpty()) return;
        run.count(MessageKey.CLEAN_RECIPES, recipes.remove(chosen));
    }
}
