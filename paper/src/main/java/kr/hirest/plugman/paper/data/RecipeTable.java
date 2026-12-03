package kr.hirest.plugman.paper.data;

import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.item.crafting.RecipeHolder;
import net.minecraft.world.item.crafting.RecipeMap;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;

/**
 * The server's recipes as {@link RecipeKeeper} needs them. {@link #live()} is the only form that touches the server.
 * Main thread. Nothing here sends anything, except {@link #finish()}.
 */
interface RecipeTable {
    /**
     * One recipe.
     *
     * @param runtimeAdded added by plugin code, not read from a recipe file
     */
    record Held(Object key, Object holder, boolean runtimeAdded) {
    }

    /** Every recipe, in the order of the table. */
    List<Held> held();

    Optional<Held> held(Object key);

    /** The keys that the last data load produced, whether or not the recipe is still in the table. */
    Set<Object> dataKeys();

    /** Puts this very holder in, so that whoever remembers it by identity still finds it. */
    void add(Held recipe);

    /** The recipe with the tags of now: itself, a new one, or empty when it has old ones and cannot be renewed. */
    Optional<Held> current(Held recipe);

    void remove(Object key);

    /** Rebuilds what the server derives from the table and sends it to the players; once after all changes (06 A17). */
    void finish();

    /** The current recipe manager on every call, so it is right before and after a reload. */
    static RecipeTable live() {
        return new Live();
    }

    /** The running server. */
    final class Live implements RecipeTable {
        private final RecipeRenewal renewal = new RecipeRenewal(() -> MinecraftServer.getServer().reloadableRegistries().lookup());

        @Override
        public List<Held> held() {
            var out = new ArrayList<Held>();
            for (var holder : MinecraftServer.getServer().getRecipeManager().recipes.byKey.values()) out.add(held(holder));
            return out;
        }

        @Override
        public Optional<Held> held(Object key) {
            return Optional.ofNullable(MinecraftServer.getServer().getRecipeManager().recipes.byKey.get(key)).map(Live::held);
        }

        @Override
        public Set<Object> dataKeys() {
            var out = new HashSet<>();
            MinecraftServer.getServer().reloadableRegistries().lookup().lookupOrThrow(Registries.RECIPE).listElements()
                .forEach(entry -> out.add(entry.key()));
            return out;
        }

        @Override
        public void add(Held recipe) {
            add(MinecraftServer.getServer().getRecipeManager().recipes, (RecipeHolder<?>) recipe.holder());
        }

        /** Like {@code RecipeMap.addRecipe}, which would put a copy of the holder in. */
        static void add(RecipeMap recipes, RecipeHolder<?> holder) {
            if (recipes.byKey.containsKey(holder.id())) throw new IllegalStateException("duplicate recipe " + holder.id().identifier());
            recipes.byType.get(holder.value().getType()).add(holder);
            recipes.byKey.put(holder.id(), holder);
        }

        @Override
        public Optional<Held> current(Held recipe) {
            return renewal.current((RecipeHolder<?>) recipe.holder()).map(Live::held);
        }

        @Override
        @SuppressWarnings("unchecked")
        public void remove(Object key) {
            MinecraftServer.getServer().getRecipeManager().recipes.removeRecipe((ResourceKey<Recipe<?>>) key);
        }

        @Override
        public void finish() {
            MinecraftServer.getServer().getRecipeManager().finalizeRecipeLoading();
        }

        private static Held held(RecipeHolder<?> holder) {
            return new Held(holder.id(), holder, holder.runtimeAddedRecipe());
        }
    }
}
