package kr.hirest.plugman.paper.engine;

import kr.hirest.plugman.core.model.PluginId;

import java.util.Collection;

/**
 * The class names that the cleaners of a running plugin ask the plugin's loaders about on the main thread. Each answer is
 * a superset of the classes the check accepts, taken from the class index of the plugin's own jar (never a library); where
 * no narrower answer is known, all names of the jar, and none while even those are not known. Any thread.
 */
public interface CleanNames {
    /** Classes that may be events with a handler list of their own. */
    Collection<String> events(PluginId id);

    /** Classes that may be mob goals, or have one above them. */
    Collection<String> goals(PluginId id);
}
