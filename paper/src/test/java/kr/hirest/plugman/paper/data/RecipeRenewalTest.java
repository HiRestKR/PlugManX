package kr.hirest.plugman.paper.data;

import com.google.gson.JsonParser;
import com.mojang.serialization.JsonOps;
import kr.hirest.plugman.paper.registry.VanillaServer;
import net.minecraft.core.Holder;
import net.minecraft.core.HolderSet;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.tags.TagKey;
import net.minecraft.tags.TagLoader;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.item.crafting.RecipeHolder;
import net.minecraft.world.item.crafting.RecipeMap;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Real item tags that are reloaded as the server reloads them, real recipes and their codec. */
class RecipeRenewalTest {
    private static final TagKey<Item> TAG = TagKey.create(Registries.ITEM, Identifier.fromNamespaceAndPath("tptest", "since_a_reload"));

    private final VanillaServer server = VanillaServer.get();
    private final RecipeRenewal renewal = new RecipeRenewal(server::access);
    private Map<TagKey<Item>, List<Holder<Item>>> before;

    @BeforeEach
    void tag() {
        before = tags();
        reloadTags(List.of(Items.STICK.builtInRegistryHolder()));
    }

    @AfterEach
    void takeOut() {
        apply(before);
    }

    private static Map<TagKey<Item>, List<Holder<Item>>> tags() {
        var out = new HashMap<TagKey<Item>, List<Holder<Item>>>();
        BuiltInRegistries.ITEM.getTags().forEach(tag -> out.put(tag.key(), tag.stream().toList()));
        return out;
    }

    private void reloadTags(List<Holder<Item>> content) {
        var all = new HashMap<>(before);
        all.put(TAG, content);
        apply(all);
    }

    private static void apply(Map<TagKey<Item>, List<Holder<Item>>> tags) {
        BuiltInRegistries.ITEM.prepareTagReload(new TagLoader.LoadResult<>(Registries.ITEM, tags)).apply();
    }

    private RecipeHolder<?> recipe(String ingredient) {
        var json = JsonParser.parseString("{type:'minecraft:crafting_shapeless',ingredients:['" + ingredient + "'],result:{id:'minecraft:bread'}}");
        var value = Recipe.DIRECT_CODEC.parse(server.access().createSerializationContext(JsonOps.INSTANCE), json).getOrThrow();
        ResourceKey<Recipe<?>> key = ResourceKey.create(Registries.RECIPE, Identifier.fromNamespaceAndPath("tptest", "r"));
        return new RecipeHolder<>(key, value, true);
    }

    private static HolderSet<Item> items(RecipeHolder<?> holder) {
        return holder.value().placementInfo().ingredients().getFirst().values;
    }

    @Test
    void theServerReallyKeepsTheOldContentWithoutRenewal() {
        var old = recipe("#tptest:since_a_reload");
        reloadTags(List.of(Items.STICK.builtInRegistryHolder(), Items.BREAD.builtInRegistryHolder()));
        assertEquals(1, items(old).size(), "control");
    }

    @Test
    void anOldTagSetIsRenewedWithTheContentOfNow() {
        var old = recipe("#tptest:since_a_reload");
        reloadTags(List.of(Items.STICK.builtInRegistryHolder(), Items.BREAD.builtInRegistryHolder()));
        var renewed = renewal.current(old).orElseThrow();
        assertNotSame(old, renewed);
        assertEquals(2, items(renewed).size());
        assertSame(BuiltInRegistries.ITEM.get(TAG).orElseThrow(), items(renewed));
        assertSame(old.id(), renewed.id());
        assertTrue(renewed.runtimeAddedRecipe());
        assertSame(renewed, renewal.current(renewed).orElseThrow(), "now it is up to date");
    }

    @Test
    void aRecipeWithoutOldTagsIsTheSameObject() {
        var plain = recipe("minecraft:stick");
        var live = recipe("#tptest:since_a_reload");
        assertSame(live, renewal.current(live).orElseThrow());
        reloadTags(List.of());
        assertSame(plain, renewal.current(plain).orElseThrow());
    }

    @Test
    void anIngredientWithATestOfItsOwnIsNotChangedSilently() {
        var old = recipe("#tptest:since_a_reload");
        old.value().placementInfo().ingredients().getFirst().stackPredicate = stack -> false;
        reloadTags(List.of(Items.BREAD.builtInRegistryHolder()));
        assertEquals(Optional.empty(), renewal.current(old));
    }

    @Test
    void aTagThatIsGoneLeavesTheRecipeAsItIs() {
        var old = recipe("#tptest:since_a_reload");
        apply(before);
        assertEquals(Optional.empty(), renewal.current(old));
    }

    @Test
    void theTableKeepsTheVeryHolderAndRefusesADouble() {
        var recipes = RecipeMap.createEmpty();
        var holder = recipe("minecraft:stick");
        RecipeTable.Live.add(recipes, holder);
        assertSame(holder, recipes.byKey.get(holder.id()));
        assertSame(holder, recipes.byType.get(holder.value().getType()).iterator().next());
        assertThrows(IllegalStateException.class, () -> RecipeTable.Live.add(recipes, recipe("minecraft:stick")));
        assertTrue(recipes.removeRecipe(holder.id()));
        assertFalse(recipes.byType.containsValue(holder));
    }
}
