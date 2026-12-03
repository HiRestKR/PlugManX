package kr.hirest.plugman.paper.engine;

import kr.hirest.plugman.paper.check.Internals;
import kr.hirest.plugman.paper.clean.CleanRehearsal;
import kr.hirest.plugman.paper.command.CommandRehearsal;
import kr.hirest.plugman.paper.lifecycle.LifecycleHandlers;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The rehearsals do what a real cleaning does, in tables of their own: they find something, fail nowhere, and change nothing of the server. */
class RehearsalTest {
    private static final Internals INTERNALS = Internals.resolve();

    @Test
    void theCleanersFindWhatTheyWereGivenAndNothingOfTheServerChanges() {
        var handlers = new LifecycleHandlers(INTERNALS.plugins());
        var before = List.of(new ArrayList<>(INTERNALS.misc().handlerLists()), handlers.all().size(), Map.copyOf(INTERNALS.misc().serializationAliases()));
        for (var i = 0; i < 2; i++) {
            var report = CleanRehearsal.run(EmptyTarget.make().meta(), INTERNALS, handlers);
            assertEquals(List.of(), report.failures());
            var found = report.counts().stream().map(count -> count.what()).collect(Collectors.toSet());
            assertEquals(Set.of("tasks", "channels", "global-tasks", "permissions", "default-permissions", "recipes", "providers", "plugin-list",
                "dependency-nodes", "loaders"), found);
        }
        assertEquals(before, List.of(new ArrayList<>(INTERNALS.misc().handlerLists()), handlers.all().size(), Map.copyOf(INTERNALS.misc().serializationAliases())));
    }

    @Test
    void theCommandsOfAPluginThatDoesNotExistAreTakenOutAndPutIn() {
        for (var i = 0; i < 2; i++) {
            var gone = CommandRehearsal.run(EmptyTarget.make().meta());
            assertTrue(gone.containsAll(List.of("rehearsal:tp", "heal", "rehearsal:heal", "home", "rehearsal:home")), gone.toString());
            assertTrue(gone.stream().noneMatch(label -> List.of("tp", "minecraft:tp", "help", "other:home").contains(label)), gone.toString());
        }
    }
}
