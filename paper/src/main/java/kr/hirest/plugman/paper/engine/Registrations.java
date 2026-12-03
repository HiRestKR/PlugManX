package kr.hirest.plugman.paper.engine;

import kr.hirest.plugman.paper.lifecycle.EnableWindowListener;
import org.bukkit.permissions.Permission;

import java.util.Collection;
import java.util.List;
import java.util.Objects;

/**
 * Which permissions and recipes registered in code belong to a target. A plugin that ran has its enable window; a failed
 * load takes back what appeared since its marks, unless that is mixed with what others registered: another plugin was
 * enabled meanwhile, or the recipes were replaced by a data reload, after which every plugin registers its own again.
 * What the first phase of a load in two added is its own whatever happened afterwards. Main thread.
 */
final class Registrations {
    private final CleanSteps.Mode mode;
    private final EnableWindowListener windows;
    private final LoadProgress failed;
    private final LoadServer load;

    /**
     * @param failed the progress for a failed load, otherwise null
     */
    Registrations(CleanSteps.Mode mode, EnableWindowListener windows, LoadProgress failed, LoadServer load) {
        this.mode = Objects.requireNonNull(mode, "mode");
        this.windows = Objects.requireNonNull(windows, "windows");
        this.failed = failed;
        this.load = Objects.requireNonNull(load, "load");
    }

    Collection<Permission> permissions(String plugin) {
        if (!mode.failedLoad()) return windows.permissions(plugin);
        return failed.othersEnabled(load.enabledPlugins()) ? failed.begunPermissions() : failed.newPermissions(load.permissions());
    }

    Collection<Object> recipes(String plugin) {
        if (!mode.failedLoad()) return windows.recipes(plugin);
        return replaced() ? failed.begunRecipes() : failed.newRecipes(load.recipes());
    }

    /** True when a failed load cannot tell what is its own, so something of it may stay. */
    boolean mixed() {
        return mode.failedLoad() && (failed.begunMixed() || replaced());
    }

    private boolean replaced() {
        return failed.othersEnabled(load.enabledPlugins()) || failed.recipesReplaced(load.recipeTable(), load.recipes());
    }
}
