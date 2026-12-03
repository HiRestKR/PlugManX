package kr.hirest.plugman.paper.clean;

import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.item.crafting.RecipeHolder;

import java.util.ArrayList;
import java.util.List;

/**
 * The server's recipe table as {@link RecipeCleaner} needs it. {@link #live()} is the only form that touches the
 * server; tests use a table of their own.
 */
interface RecipeAccess {
    /** A snapshot of the recipe holders that code added; the others are never removed. */
    List<RecipeSelector.Candidate> candidates();

    /**
     * Removes the recipes by key. What the server derives from the table is brought up to date at the end of the
     * operation, see {@link RecipeRefresh}.
     *
     * @return how many were removed
     */
    int remove(List<RecipeSelector.Candidate> chosen);

    /** The recipe manager of the running server. */
    static RecipeAccess live(RecipeRefresh refresh) {
        return new RecipeAccess() {
            @Override
            public List<RecipeSelector.Candidate> candidates() {
                var out = new ArrayList<RecipeSelector.Candidate>();
                for (var holder : MinecraftServer.getServer().getRecipeManager().recipes.byKey.values()) {
                    if (!holder.runtimeAddedRecipe()) continue;
                    out.add(new RecipeSelector.Candidate(holder.id(), holder.id().identifier().getNamespace(), true, holder));
                }
                return out;
            }

            @Override
            @SuppressWarnings("unchecked")
            public int remove(List<RecipeSelector.Candidate> chosen) {
                var manager = MinecraftServer.getServer().getRecipeManager();
                var removed = 0;
                for (var candidate : chosen) {
                    if (manager.recipes.removeRecipe((ResourceKey<Recipe<?>>) candidate.key())) removed++;
                }
                if (removed > 0) refresh.removed();
                return removed;
            }
        };
    }
}
