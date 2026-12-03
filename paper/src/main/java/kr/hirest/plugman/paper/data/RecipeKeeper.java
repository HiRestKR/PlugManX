package kr.hirest.plugman.paper.data;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.BiConsumer;
import java.util.function.Predicate;

/**
 * Carries over a data reload what plugins did to the recipes in code (06 A17): recipes they added and recipes of the data
 * they removed. Recipes of a plugin that this operation unloaded are not carried over. A key that only the new data
 * brought keeps the new recipe; a recipe that a plugin had put in place of one of the old data is put in place again.
 * Main thread.
 */
final class RecipeKeeper {
    /**
     * @param added    the recipes that plugin code added, in table order
     * @param removed  keys of the data that were not in the table
     * @param dataKeys keys of the data before the reload
     */
    record Snapshot(List<RecipeTable.Held> added, List<Object> removed, Set<Object> dataKeys) {
    }

    /**
     * How many were put back, and how many were taken out again.
     *
     * @param old the keys of the recipes put back with tag sets of before the reload
     */
    record Restored(int added, int removed, Set<String> old) {
        static final Restored NOTHING = new Restored(0, 0, Set.of());

        boolean changed() {
            return added + removed > 0;
        }

        Restored plus(Restored other) {
            var both = new TreeSet<>(old);
            both.addAll(other.old);
            return new Restored(added + other.added, removed + other.removed, both);
        }
    }

    private final RecipeTable table;
    private final Predicate<Object> unloaded;

    /** @param unloaded true for a recipe holder that belongs to a plugin unloaded in this operation */
    RecipeKeeper(RecipeTable table, Predicate<Object> unloaded) {
        this.table = Objects.requireNonNull(table, "table");
        this.unloaded = Objects.requireNonNull(unloaded, "unloaded");
    }

    Snapshot snapshot() {
        var added = new ArrayList<RecipeTable.Held>();
        for (var recipe : table.held()) if (recipe.runtimeAdded() && !unloaded.test(recipe.holder())) added.add(recipe);
        var dataKeys = Set.copyOf(table.dataKeys());
        var removed = new ArrayList<Object>();
        for (var key : dataKeys) if (table.held(key).isEmpty()) removed.add(key);
        return new Snapshot(List.copyOf(added), List.copyOf(removed), dataKeys);
    }

    /**
     * Running it twice with the same snapshot is safe; the second run finds nothing to do.
     *
     * @param failed told of each recipe that could not be put back; the others go on
     */
    Restored restore(Snapshot before, BiConsumer<Object, RuntimeException> failed) {
        var added = 0;
        var removed = 0;
        var old = new TreeSet<String>();
        for (var recipe : before.added()) {
            try {
                if (put(before, recipe, old)) added++;
            } catch (RuntimeException e) {
                failed.accept(recipe.key(), e);
            }
        }
        for (var key : before.removed()) {
            var now = table.held(key);
            if (now.isEmpty() || now.get().runtimeAdded()) continue;
            table.remove(key);
            removed++;
        }
        var result = new Restored(added, removed, old);
        if (result.changed()) table.finish();
        return result;
    }

    private boolean put(Snapshot before, RecipeTable.Held recipe, Set<String> old) {
        var now = table.held(recipe.key());
        if (now.isPresent() && (now.get().runtimeAdded() || !before.dataKeys().contains(recipe.key()))) return false;
        var current = table.current(recipe);
        if (now.isPresent()) table.remove(recipe.key());
        if (current.isEmpty()) old.add(String.valueOf(recipe.key()));
        table.add(current.orElse(recipe));
        return true;
    }
}
