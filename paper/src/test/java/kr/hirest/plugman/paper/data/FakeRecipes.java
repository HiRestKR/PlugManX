package kr.hirest.plugman.paper.data;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/** A recipe table with the rules of the server's: adding over an existing key throws, what is added counts as added in code. */
final class FakeRecipes implements RecipeTable {
    final Map<Object, Held> table = new LinkedHashMap<>();
    final Set<Object> data = new LinkedHashSet<>();
    final List<String> log = new ArrayList<>();
    final Set<Object> failing = new HashSet<>();
    /** Recipes with old tags that cannot be renewed, and those that can. */
    final Set<Object> old = new HashSet<>();
    final Map<Object, Held> renewed = new LinkedHashMap<>();
    int finished;

    /** A data load: a new table from the files, as the server makes it. */
    void load(String... keys) {
        table.clear();
        data.clear();
        for (var key : keys) {
            data.add(key);
            table.put(key, new Held(key, "file:" + key, false));
        }
    }

    Held code(String key, Object holder) {
        table.remove(key);
        var held = new Held(key, holder, true);
        table.put(key, held);
        return held;
    }

    @Override
    public List<Held> held() {
        return List.copyOf(table.values());
    }

    @Override
    public Optional<Held> held(Object key) {
        return Optional.ofNullable(table.get(key));
    }

    @Override
    public Set<Object> dataKeys() {
        return data;
    }

    @Override
    public void add(Held recipe) {
        if (failing.contains(recipe.key())) throw new IllegalStateException("refused " + recipe.key());
        if (table.containsKey(recipe.key())) throw new IllegalStateException("duplicate " + recipe.key());
        table.put(recipe.key(), recipe);
        log.add("+" + recipe.key());
    }

    @Override
    public Optional<Held> current(Held recipe) {
        return old.contains(recipe.key()) ? Optional.empty() : Optional.of(renewed.getOrDefault(recipe.key(), recipe));
    }

    @Override
    public void remove(Object key) {
        table.remove(key);
        log.add("-" + key);
    }

    @Override
    public void finish() {
        finished++;
    }
}
