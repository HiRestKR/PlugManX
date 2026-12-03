package kr.hirest.plugman.paper.clean;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Objects;

/**
 * The rule of design step 10 with 06 A17: which recipes belong to a target. Only a recipe that was added at run time
 * (not read from a data pack file) can be the target's, and then it is when its key sits in the target's namespace and
 * no other live plugin's enable window claims it, or when the very holder object is in the target's own enable window.
 * A holder that another plugin put under the same key later is not the ledger's object and stays. Pure; the server types
 * are behind {@link Candidate#key()} and {@link Candidate#holder()}.
 */
final class RecipeSelector {
    /**
     * @param key          the registry key, handed back to the remover unchanged
     * @param runtimeAdded the holder was added by plugin code, not loaded from a recipe file
     * @param holder       the recipe holder; compared by identity
     */
    record Candidate(Object key, String namespace, boolean runtimeAdded, Object holder) {
    }

    private RecipeSelector() {
    }

    static List<Candidate> select(Collection<Candidate> all, String namespace, Collection<?> ledgerHolders) {
        return select(all, namespace, ledgerHolders, List.of());
    }

    static List<Candidate> select(Collection<Candidate> all, String namespace, Collection<?> ledgerHolders, Collection<?> claimedByOthers) {
        Objects.requireNonNull(namespace, "namespace");
        var chosen = new ArrayList<Candidate>();
        for (var candidate : all) {
            if (!candidate.runtimeAdded()) continue;
            var holder = candidate.holder();
            var byNamespace = candidate.namespace().equals(namespace) && !contains(claimedByOthers, holder);
            if (byNamespace || contains(ledgerHolders, holder)) chosen.add(candidate);
        }
        return chosen;
    }

    private static boolean contains(Collection<?> holders, Object holder) {
        for (var held : holders) if (held == holder) return true;
        return false;
    }
}
