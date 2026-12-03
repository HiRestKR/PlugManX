package kr.hirest.plugman.paper.check;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.LinkedList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class LiveChecksTest {
    private static final ClassLoader SERVER = LiveChecksTest.class.getClassLoader();

    @Test
    void pluginManagerOfAnotherKindIsReported() {
        var problem = LiveChecks.pluginManager(SERVER, "not a manager").orElseThrow();
        assertEquals("Bukkit.getPluginManager() is java.lang.String, expected org.bukkit.plugin.SimplePluginManager", problem);
        assertTrue(LiveChecks.pluginManager(SERVER, null).orElseThrow().contains("is null"));
    }

    @Test
    void providerListMustAllowIteratorRemoval() {
        assertTrue(LiveChecks.providerList("PLUGIN", new ArrayList<>()).isEmpty());
        assertTrue(LiveChecks.providerList("PLUGIN", new LinkedList<>()).isEmpty());
        for (Object bad : new Object[] {List.of(), new CopyOnWriteArrayList<>(), "text", null}) {
            var problem = LiveChecks.providerList("BOOTSTRAPPER", bad).orElseThrow();
            assertTrue(problem.contains("of BOOTSTRAPPER is "), problem);
            assertTrue(problem.endsWith("expected an ArrayList or a LinkedList"), problem);
        }
    }

    @Test
    void withoutAServerTheLivePartSaysSo() {
        assertEquals(List.of("Bukkit.getServer() is null, the live checks need a running server"),
            LiveChecks.run(SERVER));
    }
}
