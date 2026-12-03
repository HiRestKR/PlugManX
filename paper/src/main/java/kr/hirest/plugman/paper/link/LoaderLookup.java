package kr.hirest.plugman.paper.link;

import kr.hirest.plugman.core.model.PluginId;

import java.util.Collection;
import java.util.List;
import java.util.Optional;

/**
 * The class loaders of loaded plugins. Answers on any thread, from a snapshot or a concurrent map: it never asks the main
 * thread.
 */
public interface LoaderLookup {
    /**
     * @return the plugin class loader, empty when the plugin is not loaded or has no loader of its own
     */
    Optional<ClassLoader> loader(PluginId id);

    /**
     * Child loaders of the plugin's loader that the engine knows about, for example those of the listeners, commands and task
     * owners whose class loader has the plugin's loader as an ancestor (an addon or expansion loaded by a plugin). A class
     * of another plugin that such a loader resolved is recorded in that loader, not in the plugin's. {@link LoadedClasses}
     * must be able to ask them, which the server's plugin loaders allow and plain URL class loaders do not.
     */
    default Collection<ClassLoader> extra(PluginId id) {
        return List.of();
    }
}
