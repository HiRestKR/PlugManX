package kr.hirest.plugman.paper.check;

import org.bukkit.Bukkit;

import java.util.ArrayList;
import java.util.LinkedList;
import java.util.List;
import java.util.Optional;

/**
 * The checks of the self-check that need a running server: the plugin manager is the one the engine expects, and the
 * registered provider lists are lists whose iterator can remove. Reads only; nothing is added to a server list to
 * test it. Main thread, by reflection and strings, so no engine class is linked.
 */
final class LiveChecks {
    private static final String SIMPLE = "org.bukkit.plugin.SimplePluginManager";
    private static final String ENTRYPOINT = "io.papermc.paper.plugin.entrypoint.Entrypoint";
    private static final String HANDLER = "io.papermc.paper.plugin.entrypoint.LaunchEntryPointHandler";
    private static final String STORAGE = "io.papermc.paper.plugin.storage.ProviderStorage";

    private LiveChecks() {
    }

    /** Problems of the live server, all of them required. Empty when it is fine. */
    static List<String> run(ClassLoader server) {
        if (Bukkit.getServer() == null) return List.of("Bukkit.getServer() is null, the live checks need a running server");
        var problems = new ArrayList<String>();
        pluginManager(server, Bukkit.getPluginManager()).ifPresent(problems::add);
        for (var point : List.of("PLUGIN", "BOOTSTRAPPER")) {
            try {
                providerList(point, providers(server, point)).ifPresent(problems::add);
            } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
                problems.add(ENTRYPOINT + "." + point + ": registered providers cannot be read (" + e + ")");
            }
        }
        return problems;
    }

    static Optional<String> pluginManager(ClassLoader server, Object manager) {
        try {
            if (Class.forName(SIMPLE, false, server).isInstance(manager)) return Optional.empty();
        } catch (ClassNotFoundException | LinkageError e) {
            return Optional.of(SIMPLE + ": class missing");
        }
        return Optional.of("Bukkit.getPluginManager() is " + (manager == null ? "null" : manager.getClass().getName())
            + ", expected " + SIMPLE);
    }

    /** The engine removes providers through the iterator of the live list, so it must be a list that allows that. */
    static Optional<String> providerList(String point, Object providers) {
        if (providers instanceof ArrayList<?> || providers instanceof LinkedList<?>) return Optional.empty();
        return Optional.of(STORAGE + "#getRegisteredProviders of " + point + " is "
            + (providers == null ? "null" : providers.getClass().getName()) + ", expected an ArrayList or a LinkedList");
    }

    private static Object providers(ClassLoader server, String point) throws ReflectiveOperationException {
        var entrypoint = Class.forName(ENTRYPOINT, false, server);
        var handler = Class.forName(HANDLER, false, server);
        var storage = handler.getMethod("get", entrypoint)
            .invoke(handler.getField("INSTANCE").get(null), entrypoint.getField(point).get(null));
        return Class.forName(STORAGE, false, server).getMethod("getRegisteredProviders").invoke(storage);
    }
}
