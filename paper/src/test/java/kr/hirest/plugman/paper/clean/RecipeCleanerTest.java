package kr.hirest.plugman.paper.clean;

import kr.hirest.plugman.core.model.CleanCount;
import kr.hirest.plugman.paper.clean.RecipeSelector.Candidate;
import kr.hirest.plugman.paper.engine.TargetRef;
import kr.hirest.plugman.paper.testkit.FakePlugins;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RecipeCleanerTest {
    private static Candidate recipe(String namespace, String path, boolean runtime) {
        return new Candidate("key:" + namespace + "/" + path, namespace, runtime, new Object());
    }

    @Test
    void selectsRuntimeRecipesOfTheNamespaceOnly() {
        var mine = recipe("target", "sword", true);
        var fromFile = recipe("target", "from_pack", false);
        var foreign = recipe("other", "sword", true);
        var vanilla = recipe("minecraft", "stick", false);
        assertEquals(List.of(mine), RecipeSelector.select(List.of(mine, fromFile, foreign, vanilla), "target", List.of()));
    }

    @Test
    void theLedgerSelectsByHolderIdentityButOnlyRuntimeRecipes() {
        var inLedger = recipe("minecraft", "stick", true);
        var fromFile = recipe("minecraft", "stone", false);
        var sameKeyOtherHolder = new Candidate(inLedger.key(), "minecraft", true, new Object());
        var chosen = RecipeSelector.select(List.of(inLedger, sameKeyOtherHolder, fromFile), "target", List.of(inLedger.holder(), fromFile.holder()));
        assertEquals(1, chosen.size());
        assertSame(inLedger, chosen.getFirst(), "a holder that replaced the ledger's one under the same key is another plugin's");
    }

    @Test
    void aHolderThatAnotherPluginsWindowClaimsStaysInTheTargetsNamespace() {
        var claimed = recipe("target", "by-b", true);
        var free = recipe("target", "mine", true);
        assertEquals(List.of(free), RecipeSelector.select(List.of(claimed, free), "target", List.of(), List.of(claimed.holder())));
        assertEquals(List.of(claimed, free), RecipeSelector.select(List.of(claimed, free), "target", List.of(), List.of()), "without B's claim both go");
    }

    private static final class Table implements RecipeAccess {
        final List<Candidate> all;
        final List<List<Candidate>> removals = new ArrayList<>();

        Table(List<Candidate> all) {
            this.all = all;
        }

        @Override
        public List<Candidate> candidates() {
            return all;
        }

        @Override
        public int remove(List<Candidate> chosen) {
            removals.add(List.copyOf(chosen));
            return chosen.size();
        }
    }

    private final TargetRef target = new TargetRef(FakePlugins.meta("Target"), null, List.of());

    @Test
    void allRecipesGoInOneRemovalSoTheServerFinalizesOnce() {
        var a = recipe("target", "a", true);
        var b = recipe("target", "b", true);
        var c = recipe("minecraft", "c", true);
        var table = new Table(List.of(a, b, c));
        var step = new RecipeCleaner(table, name -> name.equals("target") ? List.of(c.holder()) : List.of(), name -> List.of());
        var report = new Cleaner(List.of(step), reason -> "").run(target);
        assertEquals(List.of(List.of(a, b, c)), table.removals);
        assertEquals(List.of(new CleanCount("recipes", 3)), report.counts());
    }

    @Test
    void nothingToRemoveMeansNoRemovalAtAll() {
        var table = new Table(List.of(recipe("other", "a", true), recipe("target", "pack", false)));
        var report = new Cleaner(List.of(new RecipeCleaner(table, name -> List.of(), name -> List.of())), reason -> "").run(target);
        assertTrue(table.removals.isEmpty());
        assertEquals(List.of(), report.counts());
    }

    @Test
    void theCleanerPassesTheClaimsOfTheOtherPluginsToTheRule() {
        var byB = recipe("target", "by-b", true);
        var table = new Table(List.of(byB, recipe("target", "mine", true)));
        var step = new RecipeCleaner(table, name -> List.of(), name -> name.equals("target") ? List.of(byB.holder()) : List.of());
        new Cleaner(List.of(step), reason -> "").run(target);
        assertEquals(1, table.removals.getFirst().size());
        assertTrue(table.removals.getFirst().stream().noneMatch(candidate -> candidate == byB));
    }
}
