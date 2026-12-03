package kr.hirest.plugman.paper.data;

import net.minecraft.core.HolderLookup;
import net.minecraft.core.HolderSet;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.NbtOps;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.item.crafting.RecipeHolder;

import java.util.Objects;
import java.util.Optional;
import java.util.function.Supplier;

/**
 * A recipe holds the tag sets of the time it was made; a data reload may have made new set objects for the same tags
 * (06 A25). Such a recipe is made again through its codec. Nothing is lost on the way or the recipe is not changed:
 * ingredients that plugins gave exact items or a test of their own have no form in the codec. Main thread.
 */
final class RecipeRenewal {
    private final Supplier<? extends HolderLookup.Provider> registries;

    /** @param registries the registries after the reload, on every call */
    RecipeRenewal(Supplier<? extends HolderLookup.Provider> registries) {
        this.registries = Objects.requireNonNull(registries, "registries");
    }

    /** The same holder when no tag set is old, a new one, or empty when the recipe needs a new one and cannot have it. */
    Optional<RecipeHolder<?>> current(RecipeHolder<?> holder) {
        try {
            var ingredients = holder.value().placementInfo().ingredients();
            if (ingredients.stream().noneMatch(RecipeRenewal::old)) return Optional.of(holder);
            if (ingredients.stream().anyMatch(i -> i.isExact() || i.stackPredicate != null)) return Optional.empty();
            return again(holder.value()).map(recipe -> new RecipeHolder<>(holder.id(), recipe, holder.runtimeAddedRecipe()));
        } catch (RuntimeException notEncodable) {
            return Optional.empty();
        }
    }

    private static boolean old(Ingredient ingredient) {
        return ingredient.values instanceof HolderSet.Named<?> set
            && BuiltInRegistries.ITEM.getTags().noneMatch(live -> live == set);
    }

    private Optional<Recipe<?>> again(Recipe<?> recipe) {
        var ops = registries.get().createSerializationContext(NbtOps.INSTANCE);
        var encoded = Recipe.DIRECT_CODEC.encodeStart(ops, recipe).result();
        if (encoded.isEmpty()) return Optional.empty();
        var decoded = Recipe.DIRECT_CODEC.parse(ops, encoded.get()).result();
        if (decoded.isEmpty() || decoded.get().getClass() != recipe.getClass()) return Optional.empty();
        return encoded.equals(Recipe.DIRECT_CODEC.encodeStart(ops, decoded.get()).result()) ? Optional.of(decoded.get()) : Optional.empty();
    }
}
