package kr.hirest.plugman.velocity.probe;

import org.junit.jupiter.api.Test;

import java.lang.ref.Reference;
import java.time.Duration;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Review finding 1: reading the fields of a class asks its loader for every field type, and a loader that was asked
 * keeps the answer for good. The walk must not make links between plugins that were not there.
 */
class FieldTypesTest {
    private final OwnedWorld world = new OwnedWorld();

    /** The test classes are on the class path of the test, so the application loader would know the names that a plugin loader does not. */
    static FieldGuard serverWithoutTheTestClasses() {
        return new FieldGuard(FieldGuard.NOTHING, ClassLoader.getPlatformClassLoader());
    }

    @Test
    void aDeepWalkLeavesTheFieldTypesOfAnotherPluginUnresolvedAndItsLoaderCollectable() throws Exception {
        var pair = Links.pair();
        var name = Links.A.class.getName();
        assertNull(pair.pluginB().recorded(name), "the test setup resolved the type itself");

        var holders = new GraphWalk(LoaderSet.of(world.ticket()), GraphWalkTest.SETTINGS, () -> false, System::nanoTime, serverWithoutTheTestClasses())
            .run(List.of(new WalkRoot("plugin B", pair.instance(), WalkRoot.UNLIMITED)));

        assertNull(pair.pluginB().recorded(name), "the walk made plugin B resolve a class of plugin A: " + holders);
        assertTrue(kr.hirest.plugman.velocity.testkit.Collect.awaitCleared(Duration.ofSeconds(30), pair.pluginA()), "plugin A is held by plugin B after the walk");
        Reference.reachabilityFence(pair);
    }
}
